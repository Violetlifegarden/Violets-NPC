package com.huashanlunjian.glbrender.stage.service

import com.huashanlunjian.glbrender.npc.GlbModels
import com.huashanlunjian.glbrender.npc.GlbNpc
import com.huashanlunjian.glbrender.npc.GlbNpcAdvanced
import com.huashanlunjian.glbrender.npc.control.RouteMode
import com.huashanlunjian.glbrender.npc.control.Waypoint
import com.huashanlunjian.glbrender.npc.world.GlbNpcWorldData
import com.huashanlunjian.glbrender.stage.model.StageAppearanceSpec
import com.huashanlunjian.glbrender.stage.model.StageClipLoopMode
import com.huashanlunjian.glbrender.stage.model.StageEffectSpec
import com.huashanlunjian.glbrender.stage.model.StageMath
import com.huashanlunjian.glbrender.stage.model.StageMoveSpec
import com.huashanlunjian.glbrender.stage.model.StagePathRepeat
import com.huashanlunjian.glbrender.stage.model.StagePerceptionSpec
import com.huashanlunjian.glbrender.stage.model.StageShadingMode
import com.mojang.logging.LogUtils
import net.minecraft.locale.Language
import net.minecraft.world.InteractionHand
import net.minecraft.world.entity.player.Player

/** Current combat target of a [StageActor], typed to stage domain handles. */
sealed interface StageCombatTarget {
    data class Actor(val actor: StageActor) : StageCombatTarget
    data class Audience(val audience: StageAudience) : StageCombatTarget
}

/**
 * Read-only world and entity perception queries for a [GlbNpc].
 * Directly reads N0 entity data and Minecraft world state with zero script dependency.
 */
class ActorPerception(val npc: GlbNpc) {
    val uuid: String get() = npc.uuid.toString()

    val modelId: String get() = npc.modelId.ifEmpty { GlbModels.defaultId.orEmpty() }

    val displayName: String
        get() {
            npc.displayName?.let { return it.string }
            return Language.getInstance().getOrDefault(npc.type.descriptionId)
        }

    val isAlive: Boolean get() = npc.isAlive
    val health: Float get() = npc.health
    val maxHealth: Float get() = npc.maxHealth
    val healthFraction: Double get() = StagePerceptionSpec.healthFraction(npc.health, npc.maxHealth)

    val x: Double get() = npc.x
    val y: Double get() = npc.y
    val z: Double get() = npc.z
    val bodyYaw: Double get() = StageMath.wrapDegrees(npc.yBodyRot.toDouble())

    val factionId: Int get() = npc.data.social.advanced.faction

    val factionName: String
        get() {
            val id = factionId
            if (id == GlbNpcAdvanced.FACTION_NONE) return ""
            val server = npc.level().server ?: return ""
            return GlbNpcWorldData.get(server).faction(id)?.name ?: ""
        }

    val dimension: String get() = npc.level().dimension().location().toString()
    val dayTime: Long get() = StagePerceptionSpec.timeOfDay(npc.level().dayTime)
    val isDaytime: Boolean get() = npc.level().isDay
    val isRaining: Boolean get() = npc.level().isRaining

    fun distanceTo(other: GlbNpc): Double = kotlin.math.sqrt(npc.distanceToSqr(other))

    fun distanceTo(player: Player): Double = kotlin.math.sqrt(npc.distanceToSqr(player))

    fun canSee(other: GlbNpc): Boolean = npc.sensing.hasLineOfSight(other)

    fun canSee(player: Player): Boolean = npc.sensing.hasLineOfSight(player)

    fun nearbyActors(range: Double = StagePerceptionSpec.DEFAULT_RANGE): List<StageActor> {
        val r = StagePerceptionSpec.clampRange(range)
        if (r <= 0.0) return emptyList()
        val rSqr = r * r
        return npc.level()
            .getEntitiesOfClass(GlbNpc::class.java, npc.boundingBox.inflate(r)) {
                it !== npc && it.isAlive && it.distanceToSqr(npc) <= rSqr
            }
            .sortedBy { it.distanceToSqr(npc) }
            .map { StageWorld.actor(it) }
    }

    fun nearbyPlayers(range: Double = StagePerceptionSpec.DEFAULT_RANGE): List<StageAudience> {
        val r = StagePerceptionSpec.clampRange(range)
        if (r <= 0.0) return emptyList()
        val rSqr = r * r
        return npc.level().players()
            .filter { it.isAlive && it.distanceToSqr(npc) <= rSqr }
            .sortedBy { it.distanceToSqr(npc) }
            .map { StageWorld.audience(it) }
    }

    fun combatTarget(): StageCombatTarget? = when (val target = npc.target) {
        is GlbNpc -> StageCombatTarget.Actor(StageWorld.actor(target))
        is Player -> StageCombatTarget.Audience(StageWorld.audience(target))
        else -> null
    }
}

/**
 * Locomotion, following, head-look, body-facing, teleportation, and staged melee strike service for a [GlbNpc].
 * Connects directly to the N1 [com.huashanlunjian.glbrender.npc.control.NpcControlHub].
 */
class ActorMovement(val npc: GlbNpc) {
    private val controls get() = npc.controls

    val isMoving: Boolean get() = controls.locomotion.isMoving
    val moveStateName: String get() = controls.locomotion.moveState.name.lowercase()
    val moveError: Double get() = controls.locomotion.arriveError
    val pathIndex: Int get() = controls.locomotion.routeIndex

    fun walkTo(
        x: Double,
        y: Double,
        z: Double,
        speed: Double = 1.0,
        radius: Double = StageMoveSpec.DEFAULT_ARRIVE_RADIUS,
    ) {
        controls.locomotion.moveTo(x, y, z, speed, radius)
    }

    fun walkToPlayer(player: Player, speed: Double = 1.0) {
        walkTo(player.x, player.y, player.z, speed)
    }

    fun walkToActor(
        other: GlbNpc,
        speed: Double = 1.0,
        radius: Double = StageMoveSpec.DEFAULT_ARRIVE_RADIUS,
    ) {
        walkTo(other.x, other.y, other.z, speed, radius)
    }

    fun walkPath(
        points: Array<DoubleArray>,
        speed: Double = 1.0,
        mode: String = "once",
        radius: Double = StageMoveSpec.DEFAULT_ARRIVE_RADIUS,
    ): Boolean {
        if (npc.level().isClientSide) return false
        val parsed = StageMoveSpec.parsePath(points) ?: return false
        val repeat = StagePathRepeat.parse(mode)
        return controls.locomotion.walkPath(
            points = parsed.map { Waypoint(it.x, it.y, it.z) },
            speed = speed,
            mode = RouteMode.fromWireId(repeat.wireId),
            radius = radius,
        )
    }

    fun stopPath() {
        controls.locomotion.hold()
    }

    fun stopMoving() {
        controls.locomotion.hold()
    }

    fun walkForward(blocks: Double, speed: Double = 1.0) {
        if (!blocks.isFinite()) return
        val dest = StageMath.forwardStep(npc.x, npc.y, npc.z, npc.yBodyRot.toDouble(), blocks)
        walkTo(dest.x, dest.y, dest.z, speed)
    }

    fun walkRelative(
        dx: Double,
        dy: Double,
        dz: Double,
        speed: Double = 1.0,
        radius: Double = StageMoveSpec.DEFAULT_ARRIVE_RADIUS,
    ) {
        if (!dx.isFinite() || !dy.isFinite() || !dz.isFinite()) return
        walkTo(npc.x + dx, npc.y + dy, npc.z + dz, speed, radius)
    }

    fun jump(): Boolean = controls.locomotion.jump()

    fun followPlayer(player: Player, speed: Double = 1.0) {
        controls.locomotion.follow(controls.followTargetOf(player), speed)
    }

    fun followActor(other: GlbNpc, speed: Double = 1.0) {
        controls.locomotion.follow(controls.followTargetOf(other), speed)
    }

    fun setFollowDistance(blocks: Double) {
        controls.locomotion.setFollowDistance(blocks)
    }

    fun setSprint(on: Boolean) {
        controls.locomotion.setSprint(on)
    }

    fun release() {
        controls.release()
    }

    fun lookAt(x: Double, y: Double, z: Double) {
        controls.look.lookAt(x, y, z)
    }

    fun lookAtPlayer(player: Player) {
        controls.look.lookAt(player)
    }

    fun face(yaw: Double, turnTicks: Int = StageMoveSpec.DEFAULT_FACE_TICKS) {
        controls.facing.face(yaw, turnTicks)
    }

    fun facePoint(x: Double, z: Double, turnTicks: Int = StageMoveSpec.DEFAULT_FACE_TICKS) {
        controls.facing.facePoint(x, z, turnTicks)
    }

    fun faceActor(other: GlbNpc, turnTicks: Int = StageMoveSpec.DEFAULT_FACE_TICKS) {
        controls.facing.faceEntity(controls.facingTargetOf(other), turnTicks)
    }

    fun facePlayer(player: Player, turnTicks: Int = StageMoveSpec.DEFAULT_FACE_TICKS) {
        controls.facing.faceEntity(controls.facingTargetOf(player), turnTicks)
    }

    fun clearFace() {
        controls.facing.clear()
    }

    fun teleport(x: Double, y: Double, z: Double) {
        if (npc.level().isClientSide || !x.isFinite() || !y.isFinite() || !z.isFinite()) return
        controls.locomotion.hold()
        npc.teleportTo(x, y, z)
    }

    fun attack(target: GlbNpc, range: Double = StageMoveSpec.DEFAULT_ATTACK_RANGE): Boolean {
        if (npc.level().isClientSide) return false
        if (target === npc || !target.isAlive || !npc.isAlive) return false
        if (target.level() !== npc.level()) return false
        val reach = StageMoveSpec.clampAttackRange(range) ?: return false
        if (npc.distanceToSqr(target) > reach * reach) return false
        npc.swing(InteractionHand.MAIN_HAND)
        return npc.doHurtTarget(target)
    }
}

/**
 * One-shot action performance, forced clip control, and staging animation clock service for a [GlbNpc].
 * Connects directly to N0 [com.huashanlunjian.glbrender.npc.data.NpcDataStore] and N1 [com.huashanlunjian.glbrender.npc.control.ActionController].
 */
class ActorPerformance(val npc: GlbNpc) {
    val currentAction: String get() = npc.controls.action.currentAction ?: ""

    fun perform(action: String): Boolean = npc.controls.action.perform(action)

    fun cancelAction() {
        npc.controls.action.cancelAction()
    }

    fun playClip(name: String, mode: StageClipLoopMode = StageClipLoopMode.LOOP) {
        if (npc.level().isClientSide) return
        npc.data.updateClip { it.forceClip(name, mode.code) }
    }

    fun playClip(name: String, modeName: String) {
        playClip(name, StageClipLoopMode.parse(modeName))
    }

    fun clearClip() {
        if (npc.level().isClientSide) return
        npc.data.updateClip { it.cleared() }
    }

    fun setClipSpeed(speed: Double) {
        if (npc.level().isClientSide || !speed.isFinite()) return
        npc.data.updateClip { it.copy(clipSpeed = speed.toFloat()) }
    }

    fun syncClip(phase: Double) {
        if (npc.level().isClientSide || !phase.isFinite()) return
        npc.data.updateClip { it.syncPhase(phase.toFloat()) }
    }

    fun setAnimPaused(paused: Boolean) {
        if (!npc.level().isClientSide) npc.data.animPaused = paused
    }

    fun setAnimSpeed(scale: Double) {
        if (npc.level().isClientSide || !scale.isFinite()) return
        npc.data.animSpeed = scale.toFloat()
    }
}

/**
 * Synced visual appearance intent service for a [GlbNpc].
 * Connects directly to N0 [com.huashanlunjian.glbrender.npc.data.NpcDataStore].
 */
class ActorAppearance(val npc: GlbNpc) {
    fun setVisible(visible: Boolean) {
        if (npc.level().isClientSide) return
        npc.data.updateAppearance { it.copy(visible = visible) }
    }

    fun setTint(rgb: Int) {
        if (npc.level().isClientSide) return
        npc.data.updateAppearance { it.copy(tint = StageAppearanceSpec.opaqueTint(rgb)) }
    }

    fun clearTint() {
        if (npc.level().isClientSide) return
        npc.data.updateAppearance { it.copy(tint = StageAppearanceSpec.NO_TINT) }
    }

    fun setGlow(glow: Boolean) {
        if (npc.level().isClientSide) return
        npc.data.updateAppearance { it.copy(glowing = glow) }
    }

    fun setShading(mode: StageShadingMode) {
        if (npc.level().isClientSide) return
        npc.data.updateAppearance { it.copy(materialMode = mode.code) }
    }

    fun setShading(modeName: String) {
        if (npc.level().isClientSide) return
        val mode = StageShadingMode.parse(modeName) ?: return
        setShading(mode)
    }

    fun setScale(scale: Double) {
        if (npc.level().isClientSide) return
        val clamped = StageAppearanceSpec.clampScale(scale) ?: return
        npc.data.updateAppearance { it.copy(scale = clamped) }
    }

    fun clearScale() {
        if (npc.level().isClientSide) return
        npc.data.updateAppearance { it.copy(scale = Float.NaN) }
    }

    fun setYawOffset(degrees: Double) {
        if (npc.level().isClientSide) return
        val clamped = StageAppearanceSpec.clampYawOffset(degrees) ?: return
        npc.data.updateAppearance { it.copy(yawOffset = clamped) }
    }

    fun setGroundOffset(blocks: Double) {
        if (npc.level().isClientSide) return
        val clamped = StageAppearanceSpec.clampGroundOffset(blocks) ?: return
        npc.data.updateAppearance { it.copy(groundOffsetY = clamped) }
    }

    fun clearOffsets() {
        if (npc.level().isClientSide) return
        npc.data.updateAppearance { it.copy(yawOffset = Float.NaN, groundOffsetY = Float.NaN) }
    }
}

/**
 * Transient stage effects (chat broadcast, hit-flash, speech bubble, particles) for a [GlbNpc].
 */
class ActorEffects(
    val npc: GlbNpc,
    private val transportProvider: () -> StageTransport = { StageWorld.transport },
) {
    fun say(text: String) {
        npc.dialogueVoice.broadcastNearby(text)
    }

    fun flash(rgb: Int, ticks: Int = StageEffectSpec.DEFAULT_FLASH_TICKS) {
        if (npc.level().isClientSide) return
        transportProvider().sendActorEffect(npc, StageEffectSpec.flash(rgb, ticks))
    }

    fun bubble(text: String, ticks: Int = StageEffectSpec.DEFAULT_BUBBLE_TICKS) {
        if (npc.level().isClientSide) return
        val command = StageEffectSpec.bubble(text, ticks) ?: return
        transportProvider().sendActorEffect(npc, command)
    }

    fun particles(
        name: String,
        count: Int = StageEffectSpec.DEFAULT_PARTICLE_COUNT,
        spread: Double = StageEffectSpec.DEFAULT_PARTICLE_SPREAD,
        speed: Double = 0.0,
    ) {
        if (npc.level().isClientSide) return
        val command = StageEffectSpec.particles(name, count, spread, speed) ?: return
        val transport = transportProvider()
        val reason = when (transport.spawnParticles(npc, command)) {
            ParticleSpawnResult.SPAWNED, ParticleSpawnResult.SKIPPED -> return
            ParticleSpawnResult.UNKNOWN -> "unknown particle"
            ParticleSpawnResult.UNSUPPORTED_PARAMETERIZED -> "needs parameters, unsupported"
        }
        if (!StageWorld.particleWarnings.shouldWarn(npc, command.rawName)) return
        LOGGER.warn("glbrender: npc {}: particle \"{}\" ignored: {}", npc.uuid.toString().take(8), command.rawName, reason)
        transport.notifyNearby(npc, "[glbrender] particle \"${command.rawName}\" ignored: $reason (try minecraft:flame)")
    }

    private companion object {
        val LOGGER = LogUtils.getLogger()
    }
}

/**
 * Server-side domain facade for one NPC actor, reusable across scripts, commands, and future cue players.
 */
class StageActor(
    val npc: GlbNpc,
    transportProvider: () -> StageTransport = { StageWorld.transport },
) {
    val perception = ActorPerception(npc)
    val movement = ActorMovement(npc)
    val performance = ActorPerformance(npc)
    val appearance = ActorAppearance(npc)
    val effects = ActorEffects(npc, transportProvider)

    fun startTimer(id: String, ticks: Int, repeat: Boolean = false) {
        StageWorld.startTimer(npc, id, ticks, repeat)
    }

    fun stopTimer(id: String) {
        StageWorld.stopTimer(npc, id)
    }

    fun isTimerRunning(id: String): Boolean = StageWorld.hasTimer(npc, id)
}
