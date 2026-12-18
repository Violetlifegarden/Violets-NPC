package com.huashanlunjian.glbrender.npc.remote

import com.google.gson.JsonElement
import com.google.gson.JsonNull
import com.google.gson.JsonObject
import com.google.gson.JsonPrimitive
import com.huashanlunjian.glbrender.npc.GlbNpc
import com.huashanlunjian.glbrender.npc.GlbNpcActions
import com.huashanlunjian.glbrender.npc.control.ControlChannel
import com.huashanlunjian.glbrender.npc.control.ControlPriority.EXTERNAL
import com.huashanlunjian.glbrender.npc.control.FacingMath
import com.huashanlunjian.glbrender.npc.control.LocomotionController
import com.huashanlunjian.glbrender.npc.control.MoveState
import com.huashanlunjian.glbrender.npc.control.RouteMode
import com.huashanlunjian.glbrender.npc.control.Waypoint
import com.huashanlunjian.glbrender.npc.data.NpcScriptData
import com.huashanlunjian.glbrender.npc.event.NpcEventBus
import com.huashanlunjian.glbrender.stage.service.StageWorld
import net.minecraft.core.BlockPos
import net.minecraft.world.InteractionHand
import net.minecraft.world.phys.Vec3
import java.util.concurrent.CancellationException
import java.util.concurrent.TimeoutException
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2

internal sealed interface BotResult {
    data class Now(val value: JsonElement = JsonNull.INSTANCE) : BotResult
    data class Later(val ticks: Int, val poll: () -> JsonElement?) : BotResult
}

/** A transient controller for the bound mob. The stage scripting runtime remains independent. */
internal class NpcBot(val npc: GlbNpc) {
    private val level = npc.level()
    private val boundNameId = npc.nameId
    private val assignedScript = npc.pythonScriptId
    private val actor = StageWorld.actor(npc)
    private val controls = npc.controls
    private val motion = controls.locomotion
    private val mining = NpcMining(npc)
    private val held = mutableSetOf<String>()
    private val previousSneak = npc.isShiftKeyDown
    private var ownAction: Int? = null
    private var walkGeneration = 0
    private var lookGeneration = 0
    private var rotation: Rotation? = null
    private data class Rotation(val yaw: Float, val pitch: Float, var currentYaw: Float, var currentPitch: Float)

    fun inControl(): Boolean {
        val arb = controls.arbitrator
        return npc.nameId == boundNameId && npc.pythonScriptId == assignedScript &&
            npc.level() === level && !npc.isVehicle && !npc.isPassenger && !npc.movement.isMovementPaused() &&
            arb.ownerPriority(ControlChannel.MOVEMENT) == EXTERNAL && !controls.lookClaimed &&
            (!controls.facingClaimed || arb.ownerPriority(ControlChannel.FACING) == EXTERNAL) &&
            (controls.action.currentAction == null || npc.actionEpoch == ownAction)
    }

    fun state(tick: Long): JsonObject = obj(
        "tick" to tick, "username" to actor.perception.displayName, "modelId" to actor.perception.modelId,
        "entity" to NpcWorld.describe(npc), "dimension" to actor.perception.dimension,
        "health" to npc.health, "maxHealth" to npc.maxHealth, "isAlive" to npc.isAlive,
        "oxygenLevel" to 20.0 * npc.airSupply / npc.maxAirSupply.coerceAtLeast(1),
        "effects" to npc.activeEffects.map { obj("name" to it.effect.registeredName, "amplifier" to it.amplifier, "duration" to it.duration) },
        "heldItem" to stack(npc.mainHandItem), "offhand" to stack(npc.offhandItem),
        "usingHeldItem" to npc.isUsingItem, "isBlocking" to npc.isBlocking, "isSleeping" to npc.isSleeping,
        "controlState" to controlState(), "moveState" to actor.movement.moveStateName,
        "targetDigBlock" to mining.target?.let { obj("x" to it.x, "y" to it.y, "z" to it.z) },
        "moveError" to motion.arriveError, "pathIndex" to motion.routeIndex,
        "action" to controls.action.currentAction, "factionId" to actor.perception.factionId,
    ).withScripts(npc)

    fun call(method: String, args: JsonObject): BotResult {
        val result = when (method) {
            in NpcWorld.methods -> NpcWorld.call(npc, method, args)
            in NpcMining.methods -> return mining.call(method, args)
            in NpcCrafting.methods -> NpcCrafting.call(npc, method, args)
            in NpcItems.methods -> {
                check(mining.target == null || method !in setOf("equip", "unequip", "putAway", "moveSlotItem", "placeBlock", "till")) { "Stop digging first" }
                NpcItems.call(npc, method, args)
            }
            "entity" -> NpcWorld.describe(npc)
            "cue" -> {
                val id = args.str("id")
                require(id.isNotEmpty() && NpcScriptData.validId(id)) { "Expected a cue ID of 1..64 letters, digits, _ . or -" }
                NpcEventBus.fireCue(npc, id)
                JsonPrimitive(id)
            }
            "controlState" -> controlState()
            "getControlState" -> JsonPrimitive(control(args) in held)
            "setControlState" -> {
                val key = control(args)
                require(args.has("state")) { "Missing state" }
                if (args.bool("state")) {
                    check(!controls.action.isRooted) { "NPC is performing a rooted action" }
                    if (held.isEmpty()) hold()
                    if (held.add(key) && key == "jump") motion.jump()
                } else held.remove(key)
                applyKeys()
                controlState()
            }
            "clearControlStates" -> { clearKeys(); controlState() }
            "look", "lookAt" -> return look(method, args)
            "clearFace" -> { clearRotation(); JsonNull.INSTANCE }
            "walkTo", "walkPath" -> return walk(method, args)
            "follow" -> {
                val target = NpcWorld.resolve(npc, args)
                require(target !== npc && target.isAlive) { "Expected another living target" }
                val speed = speed(args)
                beginRoute()
                motion.follow(controls.followTargetOf(target), speed, EXTERNAL)
                JsonNull.INSTANCE
            }
            "stopMoving" -> { hold(); JsonNull.INSTANCE }
            "jump" -> JsonPrimitive(!controls.action.isRooted && motion.jump())
            "chat", "say", "bubble" -> {
                val text = args.str(if (method == "chat") "message" else "text")
                require(text.isNotBlank() && text.length <= 256 && text.none { it.isISOControl() }) { "Expected one line of 1..256 characters" }
                if (method == "bubble") actor.effects.bubble(text, args.int("ticks", 60)) else actor.effects.say(text)
                JsonNull.INSTANCE
            }
            "perform" -> {
                val action = requireNotNull(GlbNpcActions.resolve(args.str("action"))) { "Invalid action" }
                if (action.roots) hold()
                check(actor.performance.perform(action.id)) { "Action unavailable" }
                ownAction = npc.actionEpoch
                JsonNull.INSTANCE
            }
            "cancelAction" -> { cancelAction(); JsonNull.INSTANCE }
            "swingArm" -> {
                val hand = when (args.str("hand", if (args.bool("offhand")) "left" else "right")) {
                    "right", "main", "mainHand" -> InteractionHand.MAIN_HAND
                    "left", "off", "offHand" -> InteractionHand.OFF_HAND
                    else -> throw IllegalArgumentException("Unknown hand")
                }
                npc.swing(hand, true)
                JsonNull.INSTANCE
            }
            "attack" -> {
                val target = NpcWorld.resolve(npc, args) as? GlbNpc ?: throw IllegalArgumentException("Expected another GLB NPC")
                check(npc.hasLineOfSight(target) && actor.movement.attack(target)) { "NPC strike unavailable or rejected" }
                JsonNull.INSTANCE
            }
            else -> throw IllegalArgumentException("Unknown method")
        }
        return BotResult.Now(result)
    }

    private fun control(args: JsonObject) = args.str("control").also { require(it in keys) { "Unknown control" } }
    private fun controlState() = JsonObject().apply { keys.forEach { addProperty(it, it in held) } }

    private fun applyKeys() {
        fun axis(positive: String, negative: String) = (positive in held).compareTo(negative in held).toDouble()
        val forward = axis("forward", "back")
        val sneak = "sneak" in held
        npc.isShiftKeyDown = if (held.isEmpty()) previousSneak else sneak
        motion.setSprint("sprint" in held && forward > 0 && !sneak)
        val axes = Vec3(axis("left", "right"), 0.0, forward)
        npc.movement.manualTravel = if (held.isEmpty()) null else axes.normalize().scale(if (sneak) 0.3 else 1.0)
    }

    private fun clearKeys() {
        if (held.isNotEmpty()) {
            held.clear()
            applyKeys()
        }
    }

    private fun hold() {
        clearKeys()
        walkGeneration++
        motion.hold(EXTERNAL)
    }

    private fun beginRoute() {
        check(!controls.action.isRooted) { "NPC is performing a rooted action" }
        hold()
        clearRotation()
    }

    private fun speed(args: JsonObject) = args.num("speed", 1.0).also {
        require(it in LocomotionController.MIN_SPEED..LocomotionController.MAX_SPEED) { "speed must be 0.05..5" }
    }

    private fun walk(method: String, args: JsonObject): BotResult {
        val speed = speed(args)
        val radius = args.num("radius", 0.5)
        require(radius in LocomotionController.MIN_ARRIVE_RADIUS..LocomotionController.MAX_ARRIVE_RADIUS) { "radius must be 0.1..8" }
        val timeout = args.int("timeoutTicks", 400)
        require(timeout in 1..72000) { "timeoutTicks must be 1..72000" }
        val wait = args.bool("wait", false)
        val path = if (method == "walkTo") listOf(args.vec("point")) else {
            val points = args.get("points")
            require(points?.isJsonArray == true && points.asJsonArray.size() in 1..64) { "Expected 1..64 points" }
            points.asJsonArray.map { obj("point" to it).vec("point") }
        }
        for (point in path) {
            val pos = BlockPos.containing(point)
            require(npc.distanceToSqr(point) <= 128.0 * 128 && level.isInWorldBounds(pos) && level.worldBorder.isWithinBounds(pos)) { "Point outside local bounds" }
            check(level.isLoaded(pos)) { "Destination is unloaded" }
        }
        beginRoute()
        if (path.size == 1) {
            val p = path.first()
            motion.moveTo(p.x, p.y, p.z, speed, radius, EXTERNAL)
        } else {
            check(motion.walkPath(path.map { Waypoint(it.x, it.y, it.z) }, speed, RouteMode.ONCE, radius, EXTERNAL))
        }
        if (!wait) return BotResult.Now()
        val generation = walkGeneration
        var remaining = timeout
        return BotResult.Later(timeout) {
            if (walkGeneration != generation) throw CancellationException("Route replaced")
            when (motion.moveState) {
                MoveState.ARRIVED -> {
                    check(motion.arriveError <= radius) { "Stopped ${motion.arriveError} blocks from destination" }
                    obj("moveError" to motion.arriveError)
                }
                MoveState.BLOCKED -> error("Route blocked")
                MoveState.WALK -> {
                    if (--remaining <= 0) { hold(); throw TimeoutException("Route timed out") }
                    null
                }
                else -> throw CancellationException("Route interrupted")
            }
        }
    }

    private fun look(method: String, args: JsonObject): BotResult {
        val force = args.bool("force")
        val yaw: Float
        val pitch: Float
        if (method == "lookAt") {
            val d = args.vec("point").subtract(npc.eyePosition)
            yaw = FacingMath.yawTo(d.x, d.z) ?: npc.yRot
            pitch = -Math.toDegrees(atan2(d.y, d.horizontalDistance())).toFloat()
        } else {
            val radians = args.num("pitch")
            require(abs(radians) <= PI / 2 + 1e-6) { "pitch must be within ±π/2 radians" }
            yaw = Math.toDegrees(PI - args.num("yaw") % (2 * PI)).toFloat()
            pitch = -Math.toDegrees(radians).toFloat().coerceIn(-90f, 90f)
        }
        val next = Rotation(FacingMath.wrapDegrees(yaw), pitch, npc.yRot, npc.xRot)
        rotation = next
        val generation = ++lookGeneration
        if (force) { rotate(next, 360f); return BotResult.Now() }
        return BotResult.Later(40) {
            if (generation != lookGeneration) throw CancellationException("Look replaced")
            if (abs(FacingMath.degreesDifference(next.currentYaw, next.yaw)) < 0.001 && next.currentPitch == pitch) JsonNull.INSTANCE else null
        }
    }

    private fun rotate(r: Rotation, step: Float) {
        r.currentYaw = FacingMath.rotateTowards(r.currentYaw, r.yaw, step)
        r.currentPitch += (r.pitch - r.currentPitch).coerceIn(-step, step)
        controls.facing.face(r.currentYaw.toDouble(), 0, EXTERNAL)
        controls.facing.tick()
        npc.xRot = r.currentPitch
    }

    fun tick() {
        rotation?.let { rotate(it, 20f) }
        if (held.isNotEmpty()) {
            applyKeys()
            if ("jump" in held) motion.jump()
        }
    }

    private fun clearRotation() {
        rotation = null
        lookGeneration++
        if (controls.arbitrator.hasLease(ControlChannel.FACING, EXTERNAL)) controls.facing.clear(EXTERNAL)
    }

    private fun cancelAction() {
        if (npc.actionEpoch == ownAction && controls.action.currentAction != null) actor.performance.cancelAction()
        ownAction = null
    }

    fun reset(release: Boolean) {
        mining.stop()
        cancelAction()
        clearRotation()
        clearKeys()
        if (!release) hold()
        else if (controls.arbitrator.hasLease(ControlChannel.MOVEMENT, EXTERNAL)) motion.release(EXTERNAL)
    }

    companion object {
        private val keys = setOf("forward", "back", "left", "right", "jump", "sprint", "sneak")
        val methods = setOf("entity", "cue", "controlState", "getControlState", "setControlState", "clearControlStates",
            "look", "lookAt", "clearFace", "walkTo", "walkPath", "follow", "stopMoving", "jump", "chat", "say",
            "bubble", "perform", "cancelAction", "swingArm", "attack") + NpcMining.methods + NpcCrafting.methods
    }
}
