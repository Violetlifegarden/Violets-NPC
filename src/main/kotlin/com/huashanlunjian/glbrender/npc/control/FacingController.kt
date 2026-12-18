package com.huashanlunjian.glbrender.npc.control

import kotlin.math.abs
import kotlin.math.atan2

/**
 * Pure-JVM yaw angle math matching Minecraft's `Mth.wrapDegrees` / `Mth.degreesDifference` / `LookControl` convention
 * (`0° = +Z south`, `90° = -X west`).
 */
object FacingMath {
    const val DEFAULT_FACE_TICKS = 10
    const val MAX_FACE_TICKS = 200
    const val DEFAULT_FACE_STEP = 12f
    const val MIN_FACE_STEP = 0.01f
    const val SNAP_FACE_STEP = 360f

    fun wrapDegrees(degrees: Float): Float {
        var wrapped = degrees % 360.0f
        if (wrapped >= 180.0f) wrapped -= 360.0f
        if (wrapped < -180.0f) wrapped += 360.0f
        return wrapped
    }

    fun degreesDifference(from: Float, to: Float): Float = wrapDegrees(to - from)

    fun rotateTowards(current: Float, target: Float, maxStep: Float): Float =
        wrapDegrees(current + degreesDifference(current, target).coerceIn(-maxStep, maxStep))

    /** Horizontal yaw in degrees from `(0, 0)` toward `(dx, dz)`, or null if coincident. */
    fun yawTo(dx: Double, dz: Double): Float? {
        if (abs(dx) < 1e-5 && abs(dz) < 1e-5) return null
        return (atan2(dz, dx) * 180.0 / Math.PI - 90.0).toFloat()
    }

    /** Per-tick angular step size to turn from [current] to [target] in [turnTicks] (`0` snaps immediately). */
    fun stepForTurn(current: Float, target: Float, turnTicks: Int): Float {
        val ticks = turnTicks.coerceIn(0, MAX_FACE_TICKS)
        if (ticks == 0) return SNAP_FACE_STEP
        val diff = abs(degreesDifference(current, target))
        return (diff / ticks).coerceAtLeast(MIN_FACE_STEP)
    }
}

/** Opaque target entity for [FacingController.faceEntity]. */
interface FacingTarget {
    val isRemoved: Boolean
    val isAlive: Boolean
    val x: Double
    val z: Double
    fun isSelf(): Boolean
    fun sameLevelAsHost(): Boolean
}

/** Minimal host contract isolating [FacingController] from Minecraft entities for headless testing. */
interface FacingHost {
    val isClientSide: Boolean
    val x: Double
    val z: Double
    val currentBodyYaw: Float
    fun applyBodyYaw(yaw: Float, syncHead: Boolean)
    fun writeSyncedFacing(yaw: Float)
}

/**
 * Pure-JVM body-orientation controller owning [ControlChannel.FACING] claims and synced facing updates.
 */
class FacingController(
    private val host: FacingHost,
    private val arbitrator: ControlArbitrator,
) {
    private var targetYaw: Float? = null
    private var targetEntity: FacingTarget? = null
    private var currentYaw = 0f
    private var step = FacingMath.DEFAULT_FACE_STEP

    val isClaimed: Boolean
        get() = arbitrator.isClaimed(ControlChannel.FACING)

    fun face(
        yaw: Double,
        turnTicks: Int = FacingMath.DEFAULT_FACE_TICKS,
        priority: ControlPriority = ControlPriority.SCRIPT,
    ) {
        if (host.isClientSide || !yaw.isFinite()) return
        beginFacing()
        arbitrator.acquire(ControlChannel.FACING, priority, "faceYaw")
        targetEntity = null
        val wrapped = FacingMath.wrapDegrees(yaw.toFloat())
        targetYaw = wrapped
        step = FacingMath.stepForTurn(currentYaw, wrapped, turnTicks)
    }

    fun facePoint(
        x: Double,
        z: Double,
        turnTicks: Int = FacingMath.DEFAULT_FACE_TICKS,
        priority: ControlPriority = ControlPriority.SCRIPT,
    ) {
        if (host.isClientSide || !x.isFinite() || !z.isFinite()) return
        val yaw = FacingMath.yawTo(x - host.x, z - host.z) ?: return
        face(yaw.toDouble(), turnTicks, priority)
    }

    fun faceEntity(
        entity: FacingTarget,
        turnTicks: Int = FacingMath.DEFAULT_FACE_TICKS,
        priority: ControlPriority = ControlPriority.SCRIPT,
    ) {
        if (host.isClientSide || entity.isSelf() || !entity.sameLevelAsHost()) return
        beginFacing()
        arbitrator.acquire(ControlChannel.FACING, priority, "faceEntity")
        targetEntity = entity
        val target = FacingMath.yawTo(entity.x - host.x, entity.z - host.z) ?: host.currentBodyYaw
        targetYaw = target
        step = FacingMath.stepForTurn(currentYaw, target, turnTicks)
    }

    fun clear(priority: ControlPriority = ControlPriority.SCRIPT) {
        arbitrator.release(ControlChannel.FACING, priority)
        if (!arbitrator.isClaimed(ControlChannel.FACING)) {
            clearState()
        }
    }

    fun clearAll() {
        for (priority in ControlPriority.entries) {
            if (priority != ControlPriority.AI) arbitrator.release(ControlChannel.FACING, priority)
        }
        clearState()
    }

    fun tick() {
        if (!isClaimed) return
        val entity = targetEntity
        if (entity != null) {
            if (entity.isRemoved || !entity.isAlive) {
                clearAll()
                return
            }
            FacingMath.yawTo(entity.x - host.x, entity.z - host.z)?.let { targetYaw = it }
        }
        val target = targetYaw ?: return
        currentYaw = FacingMath.rotateTowards(currentYaw, target, step)
        // With a look claim the head belongs to LookController; otherwise the whole actor faces the same way.
        host.applyBodyYaw(currentYaw, syncHead = !arbitrator.isClaimed(ControlChannel.LOOK))
        host.writeSyncedFacing(currentYaw)
    }

    private fun beginFacing() {
        if (!isClaimed) currentYaw = host.currentBodyYaw
    }

    private fun clearState() {
        targetYaw = null
        targetEntity = null
        if (!host.isClientSide) host.writeSyncedFacing(Float.NaN)
    }
}
