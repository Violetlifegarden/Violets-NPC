package com.huashanlunjian.glbrender.stage.model

/**
 * Strongly-typed camera shot intents shared between server directors and the client camera rig.
 * Pure JVM, zero Minecraft dependency.
 */
sealed interface CameraShot {
    val ticks: Int

    /** Fixed shot: eye at [eye], aiming at [lookAt]. */
    data class Fixed(val eye: StageVec3, val lookAt: StageVec3, override val ticks: Int) : CameraShot

    /** Holds the current camera eye position and tracks [entityId]'s eye every frame. */
    data class TrackEntity(val entityId: Int, val initialLookAt: StageVec3, override val ticks: Int) : CameraShot

    /** First-person possession of [entityId]: eye and aim follow its head every frame. */
    data class AttachEntity(val entityId: Int, override val ticks: Int) : CameraShot

    /** Fixed eye at [eye] aiming at the live eye centroid of [focusIds]. */
    data class FrameEntities(val eye: StageVec3, val focusIds: List<Int>, override val ticks: Int) : CameraShot

    /** Smoothly returns both the camera and its lens back to vanilla control. */
    data class Reset(override val ticks: Int) : CameraShot
}

/**
 * Optional lens updates (FOV, roll, obstacle avoidance) that outlive individual shots until reset.
 * A `null` field means "keep current value".
 */
data class CameraLensIntent(
    val fov: Float? = null,
    val roll: Float? = null,
    val obstacleAvoidance: Boolean? = null,
    val ticks: Int = 0,
) {
    val isEmpty: Boolean
        get() = fov == null && roll == null && obstacleAvoidance == null
}

/**
 * Single source of truth for camera and lens bounds and intent construction.
 */
object CameraIntentSpec {
    const val DEFAULT_TICKS = 20
    const val MAX_TICKS = 200
    const val MAX_FOCUS = 16
    const val NO_ENTITY = -1

    const val MIN_FOV = 10f
    const val MAX_FOV = 170f
    const val MAX_ROLL = 180f

    fun clampTicks(ticks: Int): Int = ticks.coerceIn(0, MAX_TICKS)

    fun fixed(
        x: Double,
        y: Double,
        z: Double,
        lookX: Double,
        lookY: Double,
        lookZ: Double,
        ticks: Int = DEFAULT_TICKS,
    ): CameraShot.Fixed? {
        val eye = StageVec3(x, y, z)
        val look = StageVec3(lookX, lookY, lookZ)
        if (!eye.isFinite || !look.isFinite) return null
        return CameraShot.Fixed(eye, look, clampTicks(ticks))
    }

    fun track(
        entityId: Int,
        initialLookX: Double,
        initialLookY: Double,
        initialLookZ: Double,
        ticks: Int = DEFAULT_TICKS,
    ): CameraShot.TrackEntity? {
        if (entityId == NO_ENTITY) return null
        val look = StageVec3(initialLookX, initialLookY, initialLookZ)
        if (!look.isFinite) return null
        return CameraShot.TrackEntity(entityId, look, clampTicks(ticks))
    }

    fun attach(entityId: Int, ticks: Int = DEFAULT_TICKS): CameraShot.AttachEntity? {
        if (entityId == NO_ENTITY) return null
        return CameraShot.AttachEntity(entityId, clampTicks(ticks))
    }

    fun frame(
        x: Double,
        y: Double,
        z: Double,
        focusIds: List<Int>,
        ticks: Int = DEFAULT_TICKS,
    ): CameraShot.FrameEntities? {
        val eye = StageVec3(x, y, z)
        if (!eye.isFinite) return null
        val bounded = focusIds.take(MAX_FOCUS)
        if (bounded.isEmpty()) return null
        return CameraShot.FrameEntities(eye, bounded, clampTicks(ticks))
    }

    fun reset(ticks: Int = DEFAULT_TICKS): CameraShot.Reset = CameraShot.Reset(clampTicks(ticks))

    fun fov(fov: Double, ticks: Int = DEFAULT_TICKS): CameraLensIntent? {
        if (!fov.isFinite()) return null
        val clamped = fov.coerceIn(MIN_FOV.toDouble(), MAX_FOV.toDouble()).toFloat()
        return CameraLensIntent(fov = clamped, ticks = clampTicks(ticks))
    }

    fun roll(degrees: Double, ticks: Int = DEFAULT_TICKS): CameraLensIntent? {
        if (!degrees.isFinite()) return null
        val clamped = degrees.coerceIn(-MAX_ROLL.toDouble(), MAX_ROLL.toDouble()).toFloat()
        return CameraLensIntent(roll = clamped, ticks = clampTicks(ticks))
    }

    fun obstacleAvoidance(enabled: Boolean): CameraLensIntent =
        CameraLensIntent(obstacleAvoidance = enabled, ticks = 0)
}
