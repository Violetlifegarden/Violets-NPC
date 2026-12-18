package com.huashanlunjian.glbrender.npc.script

import com.huashanlunjian.glbrender.npc.GlbNpc
import com.huashanlunjian.glbrender.stage.model.CameraIntentSpec
import com.huashanlunjian.glbrender.stage.model.StageClipLoopMode
import com.huashanlunjian.glbrender.stage.model.StageEffectSpec
import com.huashanlunjian.glbrender.stage.model.StageMoveSpec
import com.huashanlunjian.glbrender.stage.model.StagePerceptionSpec
import com.huashanlunjian.glbrender.stage.service.StageActor
import com.huashanlunjian.glbrender.stage.service.StageAudience
import com.huashanlunjian.glbrender.stage.service.StageCombatTarget
import com.huashanlunjian.glbrender.stage.service.StageWorld
import net.minecraft.world.damagesource.DamageSource
import net.minecraft.world.entity.player.Player

/**
 * Thin JavaScript-facing adapter over [StageActor].
 *
 * Exposes every verb as a plain Java method (with `@JvmOverloads` for optional arguments) so Nashorn scripts keep
 * their exact calling convention (`event.getNpc().walkTo(...)`) while all domain logic, validation, and transport live
 * in `com.huashanlunjian.glbrender.stage.*`.
 */
class GlbScriptNpc(@get:JvmSynthetic internal val actor: StageActor) {
    constructor(npc: GlbNpc) : this(StageWorld.actor(npc))

    @get:JvmSynthetic
    internal val npc: GlbNpc
        get() = actor.npc

    // ---- Identity & basic state ----

    fun getUuid(): String = actor.perception.uuid

    fun getNameId(): String = npc.nameId

    fun getWorldScriptId(): String = npc.worldScriptId

    fun getPythonScriptId(): String = npc.pythonScriptId

    fun getActivePythonScriptId(): String? = npc.activePythonScriptId

    fun getModelId(): String = actor.perception.modelId

    fun getDisplayName(): String = actor.perception.displayName

    fun isAlive(): Boolean = actor.perception.isAlive

    fun getHealth(): Float = actor.perception.health

    fun getMaxHealth(): Float = actor.perception.maxHealth

    fun getX(): Double = actor.perception.x

    fun getY(): Double = actor.perception.y

    fun getZ(): Double = actor.perception.z

    fun say(text: String) = actor.effects.say(text)

    // ---- Perception (queries) ----

    fun getHealthFraction(): Double = actor.perception.healthFraction

    fun getFactionId(): Int = actor.perception.factionId

    fun getFactionName(): String = actor.perception.factionName

    fun getDimension(): String = actor.perception.dimension

    fun getDayTime(): Long = actor.perception.dayTime

    fun isDaytime(): Boolean = actor.perception.isDaytime

    fun isRaining(): Boolean = actor.perception.isRaining

    fun getDistanceTo(other: GlbScriptNpc): Double = actor.perception.distanceTo(other.npc)

    fun getDistanceTo(player: GlbScriptPlayer): Double = actor.perception.distanceTo(player.entity)

    fun canSee(other: GlbScriptNpc): Boolean = actor.perception.canSee(other.npc)

    fun canSee(player: GlbScriptPlayer): Boolean = actor.perception.canSee(player.entity)

    @JvmOverloads
    fun nearbyActors(range: Double = StagePerceptionSpec.DEFAULT_RANGE): Array<GlbScriptNpc> =
        actor.perception.nearbyActors(range).map { GlbScriptNpc(it) }.toTypedArray()

    @JvmOverloads
    fun nearbyPlayers(range: Double = StagePerceptionSpec.DEFAULT_RANGE): Array<GlbScriptPlayer> =
        actor.perception.nearbyPlayers(range).map { GlbScriptPlayer(it) }.toTypedArray()

    fun getTarget(): Any? = when (val target = actor.perception.combatTarget()) {
        is StageCombatTarget.Actor -> GlbScriptNpc(target.actor)
        is StageCombatTarget.Audience -> GlbScriptPlayer(target.audience)
        null -> null
    }

    // ---- Stage effects ----

    @JvmOverloads
    fun flash(color: Int, ticks: Int = StageEffectSpec.DEFAULT_FLASH_TICKS) = actor.effects.flash(color, ticks)

    @JvmOverloads
    fun bubble(text: String, ticks: Int = StageEffectSpec.DEFAULT_BUBBLE_TICKS) = actor.effects.bubble(text, ticks)

    @JvmOverloads
    fun particles(
        name: String,
        count: Int = StageEffectSpec.DEFAULT_PARTICLE_COUNT,
        spread: Double = StageEffectSpec.DEFAULT_PARTICLE_SPREAD,
        speed: Double = 0.0,
    ) = actor.effects.particles(name, count, spread, speed)

    // ---- Movement, look, facing, teleport, combat ----

    @JvmOverloads
    fun walkTo(
        x: Double,
        y: Double,
        z: Double,
        speed: Double = 1.0,
        radius: Double = StageMoveSpec.DEFAULT_ARRIVE_RADIUS,
    ) = actor.movement.walkTo(x, y, z, speed, radius)

    @JvmOverloads
    fun walkToPlayer(player: GlbScriptPlayer, speed: Double = 1.0) =
        actor.movement.walkToPlayer(player.entity, speed)

    @JvmOverloads
    fun walkToActor(
        actor: GlbScriptNpc,
        speed: Double = 1.0,
        radius: Double = StageMoveSpec.DEFAULT_ARRIVE_RADIUS,
    ) = this.actor.movement.walkToActor(actor.npc, speed, radius)

    @JvmOverloads
    fun walkPath(
        points: Array<DoubleArray>,
        speed: Double = 1.0,
        mode: String = "once",
        radius: Double = StageMoveSpec.DEFAULT_ARRIVE_RADIUS,
    ): Boolean = actor.movement.walkPath(points, speed, mode, radius)

    fun stopPath() = actor.movement.stopPath()

    fun getPathIndex(): Int = actor.movement.pathIndex

    @JvmOverloads
    fun walkForward(blocks: Double, speed: Double = 1.0) = actor.movement.walkForward(blocks, speed)

    @JvmOverloads
    fun walkRelative(
        dx: Double,
        dy: Double,
        dz: Double,
        speed: Double = 1.0,
        radius: Double = StageMoveSpec.DEFAULT_ARRIVE_RADIUS,
    ) = actor.movement.walkRelative(dx, dy, dz, speed, radius)

    fun jump(): Boolean = actor.movement.jump()

    @JvmOverloads
    fun followPlayer(player: GlbScriptPlayer, speed: Double = 1.0) =
        actor.movement.followPlayer(player.entity, speed)

    @JvmOverloads
    fun followActor(actor: GlbScriptNpc, speed: Double = 1.0) =
        this.actor.movement.followActor(actor.npc, speed)

    fun setFollowDistance(blocks: Double) = actor.movement.setFollowDistance(blocks)

    fun stopMoving() = actor.movement.stopMoving()

    fun setSprint(on: Boolean) = actor.movement.setSprint(on)

    fun releaseMovement() = actor.movement.release()

    fun isMoving(): Boolean = actor.movement.isMoving

    fun getMoveState(): String = actor.movement.moveStateName

    fun getMoveError(): Double = actor.movement.moveError

    @JvmOverloads
    fun attack(target: GlbScriptNpc, range: Double = StageMoveSpec.DEFAULT_ATTACK_RANGE): Boolean =
        actor.movement.attack(target.npc, range)

    fun lookAt(x: Double, y: Double, z: Double) = actor.movement.lookAt(x, y, z)

    fun lookAtPlayer(player: GlbScriptPlayer) = actor.movement.lookAtPlayer(player.entity)

    @JvmOverloads
    fun face(yaw: Double, turnTicks: Int = StageMoveSpec.DEFAULT_FACE_TICKS) =
        actor.movement.face(yaw, turnTicks)

    @JvmOverloads
    fun facePoint(x: Double, z: Double, turnTicks: Int = StageMoveSpec.DEFAULT_FACE_TICKS) =
        actor.movement.facePoint(x, z, turnTicks)

    @JvmOverloads
    fun faceActor(actor: GlbScriptNpc, turnTicks: Int = StageMoveSpec.DEFAULT_FACE_TICKS) =
        this.actor.movement.faceActor(actor.npc, turnTicks)

    @JvmOverloads
    fun facePlayer(player: GlbScriptPlayer, turnTicks: Int = StageMoveSpec.DEFAULT_FACE_TICKS) =
        actor.movement.facePlayer(player.entity, turnTicks)

    fun clearFace() = actor.movement.clearFace()

    fun getYaw(): Double = actor.perception.bodyYaw

    fun teleport(x: Double, y: Double, z: Double) = actor.movement.teleport(x, y, z)

    // ---- One-shot actions, forced clips & staging clock ----

    fun perform(action: String): Boolean = actor.performance.perform(action)

    fun cancelAction() = actor.performance.cancelAction()

    fun getAction(): String = actor.performance.currentAction

    fun playClip(name: String) = actor.performance.playClip(name, StageClipLoopMode.LOOP)

    fun playClip(name: String, mode: String) = actor.performance.playClip(name, mode)

    fun clearClip() = actor.performance.clearClip()

    fun setClipSpeed(speed: Double) = actor.performance.setClipSpeed(speed)

    fun syncClip(phase: Double) = actor.performance.syncClip(phase)

    fun setAnimPaused(paused: Boolean) = actor.performance.setAnimPaused(paused)

    fun setAnimSpeed(scale: Double) = actor.performance.setAnimSpeed(scale)

    // ---- Render appearance intents ----

    fun setVisible(visible: Boolean) = actor.appearance.setVisible(visible)

    fun setTint(rgb: Int) = actor.appearance.setTint(rgb)

    fun clearTint() = actor.appearance.clearTint()

    fun setGlow(glow: Boolean) = actor.appearance.setGlow(glow)

    fun setShading(mode: String) = actor.appearance.setShading(mode)

    fun setScale(scale: Double) = actor.appearance.setScale(scale)

    fun clearScale() = actor.appearance.clearScale()

    fun setYawOffset(degrees: Double) = actor.appearance.setYawOffset(degrees)

    fun setGroundOffset(blocks: Double) = actor.appearance.setGroundOffset(blocks)

    fun clearOffsets() = actor.appearance.clearOffsets()

    // ---- Timers ----

    @JvmOverloads
    fun startTimer(id: String, ticks: Int, repeat: Boolean = false) {
        actor.startTimer(id, ticks, repeat)
    }

    fun stopTimer(id: String) = actor.stopTimer(id)

    fun isTimerRunning(id: String): Boolean = actor.isTimerRunning(id)
}

/**
 * Thin JavaScript-facing adapter over [StageAudience] and its [com.huashanlunjian.glbrender.stage.service.CameraDirector].
 */
class GlbScriptPlayer(@get:JvmSynthetic internal val audience: StageAudience) {
    constructor(entity: Player) : this(StageWorld.audience(entity))

    @get:JvmSynthetic
    internal val entity: Player
        get() = audience.player

    fun getUuid(): String = audience.uuid

    fun getName(): String = audience.name

    fun getX(): Double = audience.x

    fun getY(): Double = audience.y

    fun getZ(): Double = audience.z

    fun getHealth(): Float = audience.health

    fun getYaw(): Double = audience.yaw

    fun getHealthFraction(): Double = audience.healthFraction

    fun sendMessage(text: String) = audience.sendMessage(text)

    // ---- Camera directing ----

    @JvmOverloads
    fun cameraTo(
        x: Double,
        y: Double,
        z: Double,
        lookX: Double,
        lookY: Double,
        lookZ: Double,
        ticks: Int = DEFAULT_CAMERA_TICKS,
    ) = audience.camera.cameraTo(x, y, z, lookX, lookY, lookZ, ticks)

    @JvmOverloads
    fun cameraTrack(actor: GlbScriptNpc, ticks: Int = DEFAULT_CAMERA_TICKS) =
        audience.camera.cameraTrack(actor.npc, ticks)

    @JvmOverloads
    fun cameraReset(ticks: Int = DEFAULT_CAMERA_TICKS) = audience.camera.cameraReset(ticks)

    @JvmOverloads
    fun cameraAttach(actor: GlbScriptNpc, ticks: Int = DEFAULT_CAMERA_TICKS) =
        audience.camera.cameraAttach(actor.npc, ticks)

    @JvmOverloads
    fun cameraFrame(
        x: Double,
        y: Double,
        z: Double,
        actors: Array<GlbScriptNpc>,
        ticks: Int = DEFAULT_CAMERA_TICKS,
    ) = audience.camera.cameraFrame(x, y, z, actors.map { it.npc }, ticks)

    @JvmOverloads
    fun cameraFov(fov: Double, ticks: Int = DEFAULT_CAMERA_TICKS) = audience.camera.cameraFov(fov, ticks)

    @JvmOverloads
    fun cameraRoll(degrees: Double, ticks: Int = DEFAULT_CAMERA_TICKS) = audience.camera.cameraRoll(degrees, ticks)

    fun cameraClip(enabled: Boolean) = audience.camera.cameraClip(enabled)

    companion object {
        const val DEFAULT_CAMERA_TICKS = CameraIntentSpec.DEFAULT_TICKS
    }
}

open class GlbScriptEvent(private val npc: GlbScriptNpc) {
    fun getNpc(): GlbScriptNpc = npc
}

class GlbScriptCueEvent(npc: GlbScriptNpc, private val id: String) : GlbScriptEvent(npc) {
    fun getId(): String = id
}

class GlbScriptInteractEvent(npc: GlbScriptNpc, private val player: GlbScriptPlayer) : GlbScriptEvent(npc) {
    fun getPlayer(): GlbScriptPlayer = player
}

/** Shared surface of damage-driven events (`damaged` and `death`). Non-cancellable reaction hooks. */
open class GlbScriptHurtEvent(npc: GlbScriptNpc, private val source: DamageSource) : GlbScriptEvent(npc) {
    fun getSource(): String = source.msgId

    fun getAttackerName(): String? = source.entity?.name?.string

    fun getAttacker(): GlbScriptPlayer? = (source.entity as? Player)?.let { GlbScriptPlayer(it) }
}

class GlbScriptDamagedEvent(npc: GlbScriptNpc, source: DamageSource, private val amount: Float) :
    GlbScriptHurtEvent(npc, source) {
    fun getAmount(): Float = amount
}

class GlbScriptDeathEvent(npc: GlbScriptNpc, source: DamageSource) : GlbScriptHurtEvent(npc, source)

/** Fired once per elapsed timer; [getId] is the id passed to `startTimer`. */
class GlbScriptTimerEvent(npc: GlbScriptNpc, private val timerId: String) : GlbScriptEvent(npc) {
    fun getId(): String = timerId
}
