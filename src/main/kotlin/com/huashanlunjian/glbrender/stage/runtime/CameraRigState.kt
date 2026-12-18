package com.huashanlunjian.glbrender.stage.runtime

import com.huashanlunjian.glbrender.stage.model.CameraIntentSpec
import com.huashanlunjian.glbrender.stage.model.CameraLensIntent
import com.huashanlunjian.glbrender.stage.model.CameraShot
import com.huashanlunjian.glbrender.stage.model.StageMath
import com.huashanlunjian.glbrender.stage.model.StageVec3

/** Resolved per-frame camera pose produced by [CameraRigState]. */
data class CameraPose(val position: StageVec3, val yaw: Float, val pitch: Float, val roll: Float)

/** Live entity head geometry needed for first-person possession (`AttachEntity`). */
data class EntityHeadPose(val eye: StageVec3, val viewDirection: StageVec3)

/**
 * Environment adapter read by [CameraRigState] so the entire camera interpolation, tracking, possession,
 * lens, and obstacle-avoidance state machine runs without Minecraft dependencies.
 */
interface CameraWorldView<W : Any> {
    fun currentWorld(): W?
    fun isPlayerAlive(): Boolean
    fun playerEyePosition(): StageVec3?
    fun liveCameraPose(): Pair<StageVec3, StageVec3>
    fun entityEyePosition(entityId: Int, partialTick: Float): StageVec3?
    fun entityHeadPose(entityId: Int, partialTick: Float): EntityHeadPose?
    fun clearFraction(anchor: StageVec3, offset: StageVec3, distance: Double): Double
}

/**
 * Pure-JVM client camera & lens state machine.
 *
 * Stores shots as eye + look-at points (interpolating points avoids ±180° yaw seam glitches), tracks live
 * entities per frame (`TrackEntity` / `AttachEntity` / `FrameEntities`), maintains independent lens state
 * (FOV, roll, obstacle avoidance) across shots, and releases cleanly on reset, world change, or player death.
 */
class CameraRigState<W : Any>(private val nanoClock: () -> Long = System::nanoTime) {
    private var active = false
    private var resetting = false
    private var fromPosition = StageVec3.ZERO
    private var fromLook = StageVec3.ZERO
    private var toPosition = StageVec3.ZERO
    private var toLook = StageVec3.ZERO
    private var trackId = CameraIntentSpec.NO_ENTITY
    private var attachId = CameraIntentSpec.NO_ENTITY
    private var frameIds: List<Int> = emptyList()
    private var startNanos = 0L
    private var durationNanos = 0L
    private var boundWorld: W? = null

    private var lastPosition = StageVec3.ZERO
    private var lastLook = StageVec3.ZERO

    private var fovActive = false
    private var fovFrom = 0.0
    private var fovTarget = Double.NaN
    private var fovStartNanos = 0L
    private var fovDurationNanos = 0L
    private var fovLast = 0.0
    private var lastVanillaFov = Double.NaN

    private var rollActive = false
    private var rollFrom = 0f
    private var rollTarget = 0f
    private var rollStartNanos = 0L
    private var rollDurationNanos = 0L
    private var rollLast = 0f

    private var obstacleEnabled = false
    private var obstacleFraction = 1.0
    private var obstacleLastNanos = 0L

    val isActive: Boolean get() = active
    val isResetting: Boolean get() = resetting
    val isFovActive: Boolean get() = fovActive
    val isRollActive: Boolean get() = rollActive
    val isObstacleAvoidanceEnabled: Boolean get() = obstacleEnabled

    fun applyShot(shot: CameraShot, world: CameraWorldView<W>) {
        if (shot is CameraShot.Reset) {
            // The lens returns with the camera even if no shot was active (e.g. a zoom-only beat).
            resetLens(shot.ticks)
            if (!active) return
            startGlide(lastPosition, lastLook, durationOf(shot.ticks))
            resetting = true
            trackId = CameraIntentSpec.NO_ENTITY
            attachId = CameraIntentSpec.NO_ENTITY
            frameIds = emptyList()
            if (shot.ticks <= 0) release()
            return
        }

        val ownShot = active
        val (startPosition, startLook) = if (ownShot) lastPosition to lastLook else world.liveCameraPose()
        startGlide(startPosition, startLook, durationOf(shot.ticks))
        resetting = false
        active = true
        boundWorld = world.currentWorld()
        obstacleFraction = 1.0
        obstacleLastNanos = nanoClock()

        when (shot) {
            is CameraShot.AttachEntity -> {
                attachId = shot.entityId
                trackId = CameraIntentSpec.NO_ENTITY
                frameIds = emptyList()
                toPosition = startPosition
                toLook = lastLook
            }
            is CameraShot.FrameEntities -> {
                toPosition = shot.eye
                toLook = centroid(shot.focusIds, 1.0f, world) ?: lastLook
                trackId = CameraIntentSpec.NO_ENTITY
                attachId = CameraIntentSpec.NO_ENTITY
                frameIds = shot.focusIds
            }
            is CameraShot.TrackEntity -> {
                toPosition = startPosition
                trackId = shot.entityId
                attachId = CameraIntentSpec.NO_ENTITY
                frameIds = emptyList()
                toLook = world.entityEyePosition(shot.entityId, 1.0f) ?: shot.initialLookAt
            }
            is CameraShot.Fixed -> {
                toPosition = shot.eye
                toLook = shot.lookAt
                trackId = CameraIntentSpec.NO_ENTITY
                attachId = CameraIntentSpec.NO_ENTITY
                frameIds = emptyList()
            }
            is CameraShot.Reset -> Unit
        }
    }

    fun applyLens(lens: CameraLensIntent) {
        val now = nanoClock()
        val duration = durationOf(lens.ticks)
        lens.fov?.let { rawFov ->
            if (rawFov.isFinite()) {
                val fov = rawFov.toDouble().coerceIn(
                    CameraIntentSpec.MIN_FOV.toDouble(),
                    CameraIntentSpec.MAX_FOV.toDouble(),
                )
                fovFrom = when {
                    fovActive && fovLast.isFinite() -> fovLast
                    lastVanillaFov.isFinite() -> lastVanillaFov
                    else -> fov
                }
                fovTarget = fov
                fovStartNanos = now
                fovDurationNanos = duration
                fovActive = true
                fovLast = fovFrom
            }
        }
        lens.roll?.let { rawRoll ->
            if (rawRoll.isFinite()) {
                rollFrom = rollLast
                rollTarget = rawRoll.coerceIn(-CameraIntentSpec.MAX_ROLL, CameraIntentSpec.MAX_ROLL)
                rollStartNanos = now
                rollDurationNanos = duration
                rollActive = true
                rollLast = rollFrom
            }
        }
        lens.obstacleAvoidance?.let { obstacleEnabled = it }
    }

    /** Evaluates this frame's FOV override, or null when vanilla should keep control. */
    fun evaluateFov(vanillaFov: Double): Double? {
        lastVanillaFov = vanillaFov
        if (!fovActive) return null
        val progress = progressOf(fovStartNanos, fovDurationNanos)
        val target = if (fovTarget.isFinite()) fovTarget else vanillaFov
        val value = StageMath.lerp(fovFrom, target, StageMath.easeSmoothstep(progress))
        if (!fovTarget.isFinite() && progress >= 1.0) {
            fovActive = false
            fovLast = vanillaFov
            return null
        }
        fovLast = value
        return value
    }

    /** Evaluates this frame's camera pose override, or null when vanilla should keep control. */
    fun evaluatePose(
        vanillaPosition: StageVec3,
        vanillaYaw: Float,
        vanillaPitch: Float,
        partialTick: Float,
        world: CameraWorldView<W>,
    ): CameraPose? {
        if (!active) return null
        if (world.currentWorld() !== boundWorld) {
            release()
            return null
        }
        if (!world.isPlayerAlive()) {
            release()
            return null
        }

        if (resetting) {
            toPosition = vanillaPosition
            toLook = StageMath.lookPoint(vanillaPosition, vanillaYaw, vanillaPitch)
        } else if (attachId != CameraIntentSpec.NO_ENTITY) {
            val head = world.entityHeadPose(attachId, partialTick)
            if (head == null) {
                release()
                return null
            }
            toPosition = head.eye.add(head.viewDirection.scale(ATTACH_EYE_OFFSET))
            toLook = toPosition.add(head.viewDirection.scale(ATTACH_LOOK_AHEAD))
        } else if (frameIds.isNotEmpty()) {
            centroid(frameIds, partialTick, world)?.let { toLook = it }
        } else if (trackId != CameraIntentSpec.NO_ENTITY) {
            world.entityEyePosition(trackId, partialTick)?.let { toLook = it }
        }

        val progress = progressOf(startNanos, durationNanos)
        if (resetting && progress >= 1.0) {
            release()
            return null
        }

        val eased = StageMath.easeSmoothstep(progress)
        var position = fromPosition.lerp(toPosition, eased)
        if (!resetting && attachId == CameraIntentSpec.NO_ENTITY) {
            world.playerEyePosition()?.let { anchor ->
                position = avoidObstacles(anchor, position, world)
            }
        }
        val look = fromLook.lerp(toLook, eased)
        lastPosition = position
        lastLook = look
        val angles = StageMath.lookAngles(position, look)
        return CameraPose(position, angles[0].toFloat(), angles[1].toFloat(), rollValue())
    }

    /** Releases both shot and lens immediately. */
    fun release() {
        active = false
        resetting = false
        boundWorld = null
        trackId = CameraIntentSpec.NO_ENTITY
        attachId = CameraIntentSpec.NO_ENTITY
        frameIds = emptyList()
        durationNanos = 0L
        fovActive = false
        rollActive = false
        rollLast = 0f
        obstacleEnabled = false
        obstacleFraction = 1.0
    }

    private fun startGlide(position: StageVec3, look: StageVec3, duration: Long) {
        fromPosition = position
        fromLook = look
        lastPosition = position
        lastLook = look
        startNanos = nanoClock()
        durationNanos = duration
    }

    private fun progressOf(start: Long, duration: Long): Double {
        if (duration <= 0L) return 1.0
        return ((nanoClock() - start).toDouble() / duration).coerceIn(0.0, 1.0)
    }

    private fun resetLens(ticks: Int) {
        val now = nanoClock()
        val duration = durationOf(ticks)
        if (fovActive) {
            fovFrom = fovLast
            fovTarget = Double.NaN
            fovStartNanos = now
            fovDurationNanos = duration
            if (duration <= 0L) fovActive = false
        }
        if (rollActive) {
            rollFrom = rollLast
            rollTarget = 0f
            rollStartNanos = now
            rollDurationNanos = duration
            if (duration <= 0L) {
                rollActive = false
                rollLast = 0f
            }
        }
        obstacleEnabled = false
    }

    private fun rollValue(): Float {
        if (!rollActive) return 0f
        val progress = progressOf(rollStartNanos, rollDurationNanos)
        val value = rollFrom + (rollTarget - rollFrom) * StageMath.easeSmoothstep(progress).toFloat()
        rollLast = value
        if (progress >= 1.0 && rollTarget == 0f) {
            rollActive = false
            rollLast = 0f
            return 0f
        }
        return value
    }

    private fun avoidObstacles(anchor: StageVec3, desired: StageVec3, world: CameraWorldView<W>): StageVec3 {
        val offset = desired.subtract(anchor)
        val distance = offset.length()
        val now = nanoClock()
        val deltaSeconds = ((now - obstacleLastNanos).toDouble() / 1_000_000_000.0).coerceIn(0.0, MAX_OBSTACLE_DT_SECONDS)
        obstacleLastNanos = now
        if (distance < MIN_SEGMENT) {
            obstacleFraction = 1.0
            return desired
        }
        val allowed = if (obstacleEnabled) world.clearFraction(anchor, offset, distance).coerceIn(0.0, 1.0) else 1.0
        obstacleFraction = if (allowed < obstacleFraction) {
            allowed
        } else {
            (obstacleFraction + deltaSeconds * OBSTACLE_RECOVERY_PER_SECOND).coerceAtMost(allowed)
        }
        return anchor.add(offset.scale(obstacleFraction))
    }

    private fun centroid(ids: List<Int>, partialTick: Float, world: CameraWorldView<W>): StageVec3? {
        var x = 0.0
        var y = 0.0
        var z = 0.0
        var count = 0
        for (id in ids) {
            val eye = world.entityEyePosition(id, partialTick) ?: continue
            x += eye.x
            y += eye.y
            z += eye.z
            count++
        }
        return if (count == 0) null else StageVec3(x / count, y / count, z / count)
    }

    private fun durationOf(ticks: Int): Long = CameraIntentSpec.clampTicks(ticks) * NANOS_PER_TICK

    companion object {
        const val NANOS_PER_TICK = 50_000_000L
        const val MIN_SEGMENT = 0.05
        const val MAX_OBSTACLE_DT_SECONDS = 0.25
        const val OBSTACLE_RECOVERY_PER_SECOND = 2.5
        const val ATTACH_EYE_OFFSET = 0.45
        const val ATTACH_LOOK_AHEAD = 4.0
    }
}
