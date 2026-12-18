package com.huashanlunjian.glbrender.npc.movement

import com.huashanlunjian.glbrender.npc.control.Waypoint
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * Configuration parameters for [ReturnHomeStateMachine].
 */
data class ReturnHomeConfig(
    val smoothArrival: Boolean = true,
    val timeoutTicks: Int = DEFAULT_TIMEOUT_TICKS,
    val retryTolerance: Double = DEFAULT_RETRY_TOLERANCE,
    val finalApproachRange: Double = DEFAULT_FINAL_APPROACH_RANGE,
    val arrivalHorizEpsilon: Double = DEFAULT_ARRIVAL_HORIZ_EPSILON,
    val arrivalVertEpsilon: Double = DEFAULT_ARRIVAL_VERT_EPSILON,
    val maxRetries: Int = DEFAULT_MAX_RETRIES,
) {
    companion object {
        const val DEFAULT_TIMEOUT_TICKS = 30 * 20
        const val MIN_TIMEOUT_TICKS = 20
        const val MAX_TIMEOUT_TICKS = 3600 * 20
        const val DEFAULT_RETRY_TOLERANCE = 3.0
        const val DEFAULT_FINAL_APPROACH_RANGE = 1.5
        const val DEFAULT_ARRIVAL_HORIZ_EPSILON = 0.02
        const val DEFAULT_ARRIVAL_VERT_EPSILON = 1.0
        const val DEFAULT_MAX_RETRIES = 6
        const val MIN_FINAL_APPROACH_SPEED = 0.08
    }
}

/**
 * Per-tick kinematic & navigation snapshot fed into [ReturnHomeStateMachine.tick].
 */
data class ReturnHomeTickInput(
    val x: Double,
    val y: Double,
    val z: Double,
    val onGround: Boolean,
    val inWaterOrBubble: Boolean,
    val onClimbable: Boolean,
    val maxUpStep: Double,
    val navigationDone: Boolean,
    val attributeMoveSpeed: Double,
    val speedScale: Double,
    val isGroundMedium: Boolean,
)

/**
 * Deterministic action returned by [ReturnHomeStateMachine.tick].
 */
sealed interface ReturnHomeAction {
    data object None : ReturnHomeAction
    data class PathTo(val x: Double, val y: Double, val z: Double, val speed: Double) : ReturnHomeAction
    data class SteerDirect(val x: Double, val y: Double, val z: Double, val speedModifier: Double) : ReturnHomeAction
    data class TeleportSnap(val x: Double, val y: Double, val z: Double) : ReturnHomeAction
    data object CompleteArrival : ReturnHomeAction
}

/**
 * Pure-JVM smooth return-home state machine (ported cleanly from CNPC-plus-Fix 1.21.1 `ReturnHomeState`
 * with deterministic lifecycle cleanup and zero WeakHashMap thread-collision risks).
 *
 * Lifecycle:
 * 1. [begin] starts a return to an exact surface-projected [Waypoint].
 * 2. While pathing, if navigation stops short within [ReturnHomeConfig.finalApproachRange] on ground,
 *    hands off to damped direct `MoveControl` steering (`min(1.0, dist * 0.6 / (attrSpeed * max(1, scale)))`).
 * 3. If navigation stops short within [ReturnHomeConfig.retryTolerance] before timeout, retries pathing up to
 *    [ReturnHomeConfig.maxRetries] times instead of snapping immediately.
 * 4. On timeout or exhausted retries, emits [ReturnHomeAction.TeleportSnap].
 * 5. [reset] clears all state unconditionally (invoked on stop, AI rebuild, medium switch, or script claim).
 */
class ReturnHomeStateMachine {
    enum class Phase { IDLE, PATHING, FINAL_APPROACH, ARRIVED }

    var phase: Phase = Phase.IDLE
        private set

    var target: Waypoint? = null
        private set

    var forced: Boolean = false
        private set

    var totalTicks: Int = 0
        private set

    var retryCount: Int = 0
        private set

    private var repathCooldown: Int = 0

    val isActive: Boolean
        get() = phase == Phase.PATHING || phase == Phase.FINAL_APPROACH

    /** Defers idle fixed-facing rotation while actively walking home so the NPC looks where it walks. */
    fun shouldDeferStandingLook(policy: StandingPolicy): Boolean =
        isActive && policy == StandingPolicy.FIXED_FACING

    fun begin(destination: Waypoint, forced: Boolean = false): ReturnHomeAction {
        if (!destination.isFinite()) {
            reset()
            return ReturnHomeAction.None
        }
        target = destination
        this.forced = forced
        phase = Phase.PATHING
        totalTicks = 0
        retryCount = 0
        repathCooldown = 0
        return ReturnHomeAction.PathTo(destination.x, destination.y, destination.z, 1.0)
    }

    fun tick(input: ReturnHomeTickInput, config: ReturnHomeConfig): ReturnHomeAction {
        val dest = target ?: return ReturnHomeAction.None
        if (!isActive) return ReturnHomeAction.None

        totalTicks++
        val dx = dest.x - input.x
        val dy = dest.y - input.y
        val dz = dest.z - input.z
        val horizDistSq = dx * dx + dz * dz

        // 1. Exact arrival check.
        if (isArrived(dx, dy, dz, config)) {
            phase = Phase.ARRIVED
            return ReturnHomeAction.CompleteArrival
        }

        // 2. Timeout snap safety net.
        val timeout = config.timeoutTicks.coerceIn(
            ReturnHomeConfig.MIN_TIMEOUT_TICKS,
            ReturnHomeConfig.MAX_TIMEOUT_TICKS,
        )
        if (totalTicks > timeout) {
            phase = Phase.ARRIVED
            return ReturnHomeAction.TeleportSnap(dest.x, dest.y, dest.z)
        }

        // 3. Smooth damped final-approach handoff (ground medium only).
        val finalRangeSq = config.finalApproachRange * config.finalApproachRange
        val canFinalApproach = config.smoothArrival &&
            input.isGroundMedium &&
            input.navigationDone &&
            input.onGround &&
            !input.inWaterOrBubble &&
            !input.onClimbable &&
            abs(dy) <= input.maxUpStep &&
            horizDistSq <= finalRangeSq

        if (canFinalApproach) {
            phase = Phase.FINAL_APPROACH
            val horizDist = sqrt(horizDistSq)
            val denom = max(1e-4, input.attributeMoveSpeed * max(1.0, input.speedScale))
            val dampedSpeed = min(1.0, (horizDist * 0.6) / denom)
                .coerceAtLeast(ReturnHomeConfig.MIN_FINAL_APPROACH_SPEED)
            return ReturnHomeAction.SteerDirect(dest.x, dest.y, dest.z, dampedSpeed)
        }

        // Dropped out of final approach (e.g. bumped off ground or pushed away) -> resume pathing.
        if (phase == Phase.FINAL_APPROACH) {
            phase = Phase.PATHING
        }

        // 4. Navigation still running -> wait.
        if (!input.navigationDone) {
            repathCooldown = 0
            return ReturnHomeAction.None
        }

        // 5. Navigation finished early -> retry within tolerance before falling back to teleport.
        if (repathCooldown > 0) {
            repathCooldown--
            return ReturnHomeAction.None
        }

        val retryTolSq = config.retryTolerance * config.retryTolerance
        if (retryCount < config.maxRetries && (horizDistSq <= retryTolSq || !config.smoothArrival)) {
            retryCount++
            repathCooldown = RETRY_COOLDOWN_TICKS
            return ReturnHomeAction.PathTo(dest.x, dest.y, dest.z, 1.0)
        }

        // Far away and navigation gave up repeatedly -> snap home if forced or out of retries.
        if (retryCount < config.maxRetries) {
            retryCount++
            repathCooldown = RETRY_COOLDOWN_TICKS
            return ReturnHomeAction.PathTo(dest.x, dest.y, dest.z, 1.0)
        }

        phase = Phase.ARRIVED
        return ReturnHomeAction.TeleportSnap(dest.x, dest.y, dest.z)
    }

    fun isArrived(
        dx: Double,
        dy: Double,
        dz: Double,
        config: ReturnHomeConfig = ReturnHomeConfig(),
    ): Boolean = abs(dx) <= config.arrivalHorizEpsilon &&
        abs(dz) <= config.arrivalHorizEpsilon &&
        abs(dy) <= config.arrivalVertEpsilon

    fun reset() {
        phase = Phase.IDLE
        target = null
        forced = false
        totalTicks = 0
        retryCount = 0
        repathCooldown = 0
    }

    companion object {
        private const val RETRY_COOLDOWN_TICKS = 8

        /** Wide-mob waypoint centering matching MC 1.21.1 `Path.getEntityPosAtNode` (CNPC-plus-Fix). */
        fun wideWaypointOffset(bbWidth: Float): Double = ((bbWidth + 1.0f).toInt()) * 0.5
    }
}
