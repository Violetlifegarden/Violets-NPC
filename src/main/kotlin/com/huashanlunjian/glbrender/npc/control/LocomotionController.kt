package com.huashanlunjian.glbrender.npc.control

import kotlin.math.sqrt

/**
 * Readable locomotion status; scripts wait on [ARRIVED] / [BLOCKED] via `stage.until`.
 */
enum class MoveState {
    AI,
    HOLD,
    WALK,
    ARRIVED,
    BLOCKED,
    FOLLOW,
}

/** Multi-point route traversal mode. */
enum class RouteMode(val wireId: Int) {
    ONCE(0),
    LOOP(1),
    PINGPONG(2),
    ;

    companion object {
        fun fromWireId(id: Int): RouteMode = when (id) {
            LOOP.wireId -> LOOP
            PINGPONG.wireId -> PINGPONG
            else -> ONCE
        }
    }
}

/** Pure-JVM 3D position mark used by [LocomotionController] and [RouteCursor]. */
data class Waypoint(val x: Double, val y: Double, val z: Double) {
    fun isFinite(): Boolean = x.isFinite() && y.isFinite() && z.isFinite()
}

/**
 * Pure-JVM multi-waypoint cursor supporting [RouteMode.ONCE], [RouteMode.LOOP], and [RouteMode.PINGPONG].
 */
class RouteCursor {
    private var points: List<Waypoint> = emptyList()
    private var cursor = 0
    private var mode = RouteMode.ONCE
    private var forward = true

    var speed: Double = 1.0
        private set

    var radius: Double = LocomotionController.ARRIVE_RADIUS
        private set

    val isEmpty: Boolean get() = points.isEmpty()

    /** Current waypoint index (0-based), or -1 when no route is active. */
    val index: Int get() = if (points.isEmpty()) -1 else cursor

    fun start(route: List<Waypoint>, speed: Double, mode: RouteMode, radius: Double): Waypoint? {
        if (route.isEmpty()) {
            clear()
            return null
        }
        points = route.toList()
        cursor = 0
        this.mode = mode
        this.speed = speed
        this.radius = radius
        forward = true
        return points[0]
    }

    /** Advances to the next waypoint or clears and returns null when the route ends. */
    fun advance(): Waypoint? {
        if (points.isEmpty()) return null
        val next = computeNextIndex()
        if (next < 0) {
            clear()
            return null
        }
        cursor = next
        return points[next]
    }

    fun clear() {
        points = emptyList()
        cursor = 0
        forward = true
    }

    private fun computeNextIndex(): Int {
        val size = points.size
        if (size <= 1) return -1
        return when (mode) {
            RouteMode.LOOP -> (cursor + 1) % size
            RouteMode.PINGPONG -> if (forward) {
                if (cursor + 1 < size) cursor + 1 else {
                    forward = false
                    cursor - 1
                }
            } else {
                if (cursor - 1 >= 0) cursor - 1 else {
                    forward = true
                    cursor + 1
                }
            }
            RouteMode.ONCE -> if (cursor + 1 < size) cursor + 1 else -1
        }
    }
}

/** Opaque target tracked by [LocomotionController.follow]. */
interface FollowTarget {
    val isRemoved: Boolean
    val isAlive: Boolean
    fun sameLevelAsHost(): Boolean
    fun isSelf(): Boolean
    fun distanceSqrFromHost(): Double
}

/**
 * Minimal host contract isolating [LocomotionController] from Minecraft's `Mob`/`PathNavigation`
 * so the full GOTO / retry / blocked / route / follow state machine is headless-testable.
 */
interface LocomotionHost {
    val isClientSide: Boolean
    val isDeadOrDying: Boolean
    val onGround: Boolean
    fun distanceToSqr(x: Double, y: Double, z: Double): Double
    fun jump()
    fun setSprinting(sprinting: Boolean)

    /**
     * Issues a path to `(x, y, z)` at [speed]. Returns an identity token for the installed path on success,
     * or null when no route could be found.
     */
    fun moveToPoint(x: Double, y: Double, z: Double, speed: Double): Any?

    /** Issues a path toward [target] at [speed]. */
    fun moveToTarget(target: FollowTarget, speed: Double)

    val isNavigationInProgress: Boolean
    val isNavigationDone: Boolean

    /** Identity token of whichever path is currently installed on navigation (used to detect AI stop() erasure). */
    val currentPathToken: Any?

    fun stopNavigation()

    /**
     * Direct sub-block steering used for the final approach onto a fractional stage mark after
     * integer-grid pathfinding finishes at the destination block center. Returns false when the
     * host does not support direct steering.
     */
    fun steerDirectlyTo(x: Double, y: Double, z: Double, speed: Double): Boolean = false
}

/**
 * Pure-JVM locomotion controller owning single-leg GOTO, multi-waypoint routes, entity follow, and HOLD.
 */
class LocomotionController(
    private val host: LocomotionHost,
    private val arbitrator: ControlArbitrator,
) {
    private enum class MoveKind { AI, HOLD, GOTO, FOLLOW }

    private var kind = MoveKind.AI
    private var target: Waypoint? = null
    private var followTarget: FollowTarget? = null
    private var speed = 1.0
    private var repathCooldown = 0
    private var arriveSqr = ARRIVE_RADIUS * ARRIVE_RADIUS
    private var issuedPath: Any? = null
    private var gotoRetries = 0
    private var blocked = false
    private var finalApproach = false
    private var approachTicks = 0
    private var approachStallTicks = 0
    private var bestApproachDist = Double.POSITIVE_INFINITY
    private var followStopSqr = FOLLOW_STOP_SQR
    private val route = RouteCursor()

    /** Residual distance to the last leg's target when it ended (`0.0` while walking or unclaimed). */
    var arriveError: Double = 0.0
        private set

    val movementClaimed: Boolean
        get() = arbitrator.isClaimed(ControlChannel.MOVEMENT)

    val routeIndex: Int
        get() = route.index

    val moveState: MoveState
        get() = when (kind) {
            MoveKind.AI -> if (movementClaimed) MoveState.HOLD else MoveState.AI
            MoveKind.HOLD -> MoveState.HOLD
            MoveKind.FOLLOW -> MoveState.FOLLOW
            MoveKind.GOTO -> when {
                blocked -> MoveState.BLOCKED
                target != null -> MoveState.WALK
                else -> MoveState.ARRIVED
            }
        }

    val isMoving: Boolean
        get() = when (moveState) {
            MoveState.WALK -> true
            MoveState.FOLLOW -> {
                val entity = followTarget
                entity != null && !entity.isRemoved && entity.distanceSqrFromHost() > followStopSqr
            }
            else -> false
        }

    fun moveTo(
        x: Double,
        y: Double,
        z: Double,
        speed: Double = 1.0,
        radius: Double = ARRIVE_RADIUS,
        priority: ControlPriority = ControlPriority.SCRIPT,
    ) {
        val point = Waypoint(x, y, z)
        if (host.isClientSide || !point.isFinite()) return
        arbitrator.acquire(ControlChannel.MOVEMENT, priority, "moveTo")
        route.clear()
        startLeg(point, speed, radius)
    }

    fun walkPath(
        points: List<Waypoint>,
        speed: Double = 1.0,
        mode: RouteMode = RouteMode.ONCE,
        radius: Double = ARRIVE_RADIUS,
        priority: ControlPriority = ControlPriority.SCRIPT,
    ): Boolean {
        if (host.isClientSide || points.isEmpty() || points.any { !it.isFinite() }) return false
        val clampedSpeed = speed.coerceIn(MIN_SPEED, MAX_SPEED)
        val clampedRadius = clampRadius(radius)
        val first = route.start(points, clampedSpeed, mode, clampedRadius) ?: return false
        arbitrator.acquire(ControlChannel.MOVEMENT, priority, "walkPath")
        startLeg(first, clampedSpeed, clampedRadius)
        return true
    }

    fun follow(
        target: FollowTarget,
        speed: Double = 1.0,
        priority: ControlPriority = ControlPriority.SCRIPT,
    ) {
        if (host.isClientSide || target.isSelf() || !target.sameLevelAsHost()) return
        arbitrator.acquire(ControlChannel.MOVEMENT, priority, "follow")
        kind = MoveKind.FOLLOW
        followTarget = target
        this.target = null
        this.speed = speed.coerceIn(MIN_SPEED, MAX_SPEED)
        route.clear()
        resetGoto()
        host.moveToTarget(target, this.speed)
    }

    fun hold(priority: ControlPriority = ControlPriority.SCRIPT) {
        if (host.isClientSide) return
        arbitrator.acquire(ControlChannel.MOVEMENT, priority, "hold")
        kind = MoveKind.HOLD
        target = null
        followTarget = null
        route.clear()
        resetGoto()
        host.stopNavigation()
        host.setSprinting(false)
    }

    /** Releases [priority]'s movement lease; returns to AI only if no higher/other movement lease remains. */
    fun release(priority: ControlPriority) {
        arbitrator.release(ControlChannel.MOVEMENT, priority)
        if (!arbitrator.isClaimed(ControlChannel.MOVEMENT)) {
            resetToAi()
        }
    }

    /** Drops every movement lease and hands locomotion back to AI. */
    fun releaseAll() {
        for (priority in ControlPriority.entries) {
            if (priority != ControlPriority.AI) arbitrator.release(ControlChannel.MOVEMENT, priority)
        }
        resetToAi()
    }

    fun jump(): Boolean {
        if (host.isClientSide || !host.onGround) return false
        host.jump()
        return true
    }

    fun setFollowDistance(blocks: Double) {
        if (host.isClientSide || !blocks.isFinite()) return
        val d = blocks.coerceIn(MIN_FOLLOW_STOP, MAX_FOLLOW_STOP)
        followStopSqr = d * d
    }

    fun setSprint(on: Boolean) {
        if (host.isClientSide) return
        host.setSprinting(on)
    }

    fun tick() {
        if (!movementClaimed || host.isDeadOrDying) return
        when (kind) {
            MoveKind.GOTO -> maintainGoto()
            MoveKind.FOLLOW -> maintainFollow()
            MoveKind.AI, MoveKind.HOLD -> {}
        }
    }

    private fun resetToAi() {
        kind = MoveKind.AI
        target = null
        followTarget = null
        route.clear()
        resetGoto()
        if (!host.isClientSide) {
            host.stopNavigation()
            host.setSprinting(false)
        }
    }

    private fun startLeg(point: Waypoint, speed: Double, radius: Double) {
        kind = MoveKind.GOTO
        target = point
        followTarget = null
        this.speed = speed.coerceIn(MIN_SPEED, MAX_SPEED)
        val r = clampRadius(radius)
        arriveSqr = r * r
        resetGoto()
        issuedPath = host.moveToPoint(point.x, point.y, point.z, this.speed)
    }

    private fun resetGoto() {
        repathCooldown = 0
        issuedPath = null
        gotoRetries = 0
        blocked = false
        finalApproach = false
        approachTicks = 0
        approachStallTicks = 0
        bestApproachDist = Double.POSITIVE_INFINITY
        arriveError = 0.0
    }

    private fun maintainGoto() {
        val currentTarget = target ?: return
        if (repathCooldown > 0) {
            repathCooldown--
            return
        }
        val distSqr = host.distanceToSqr(currentTarget.x, currentTarget.y, currentTarget.z)
        if (distSqr <= arriveSqr) {
            finishGoto(currentTarget)
            return
        }
        if (finalApproach) {
            maintainFinalApproach(currentTarget, distSqr)
            return
        }
        if (host.isNavigationInProgress) return
        val issued = issuedPath
        if (issued != null) {
            if (host.currentPathToken === issued) {
                if (tryStartFinalApproach(currentTarget, distSqr)) return
                finishGoto(currentTarget)
                return
            }
            // Path was cleared/replaced (e.g. by an interrupted AI goal's stop()): re-issue instead of finishing.
            issuedPath = null
        }
        val token = host.moveToPoint(currentTarget.x, currentTarget.y, currentTarget.z, speed)
        if (token == null) {
            if (++gotoRetries >= MAX_GOTO_RETRIES) {
                blocked = true
                arriveError = sqrt(distSqr)
                target = null
                route.clear()
            } else {
                repathCooldown = GOTO_REPATH_RETRY
            }
            return
        }
        issuedPath = token
        if (host.isNavigationDone) {
            if (tryStartFinalApproach(currentTarget, distSqr)) return
            finishGoto(currentTarget)
        }
    }

    private fun tryStartFinalApproach(point: Waypoint, distSqr: Double): Boolean {
        val dist = sqrt(distSqr)
        if (dist > FINAL_APPROACH_MAX_DIST) return false
        if (!host.steerDirectlyTo(point.x, point.y, point.z, speed)) return false
        finalApproach = true
        approachTicks = 0
        approachStallTicks = 0
        bestApproachDist = dist
        return true
    }

    private fun maintainFinalApproach(point: Waypoint, distSqr: Double) {
        val dist = sqrt(distSqr)
        approachTicks++
        if (dist < bestApproachDist - FINAL_APPROACH_MIN_PROGRESS) {
            bestApproachDist = dist
            approachStallTicks = 0
        } else {
            approachStallTicks++
        }
        if (
            dist > FINAL_APPROACH_ABORT_DIST ||
            approachTicks >= FINAL_APPROACH_MAX_TICKS ||
            approachStallTicks >= FINAL_APPROACH_STALL_TICKS
        ) {
            finishGoto(point)
            return
        }
        if (!host.steerDirectlyTo(point.x, point.y, point.z, speed)) {
            finishGoto(point)
        }
    }

    private fun finishGoto(point: Waypoint) {
        arriveError = sqrt(host.distanceToSqr(point.x, point.y, point.z))
        target = null
        issuedPath = null
        gotoRetries = 0
        finalApproach = false
        approachTicks = 0
        approachStallTicks = 0
        bestApproachDist = Double.POSITIVE_INFINITY
        if (host.isNavigationInProgress) host.stopNavigation()
        val next = route.advance() ?: return
        startLeg(next, route.speed, route.radius)
    }

    private fun maintainFollow() {
        val entity = followTarget
        if (entity == null || entity.isRemoved || !entity.isAlive) {
            followTarget = null
            host.stopNavigation()
            return
        }
        if (entity.distanceSqrFromHost() <= followStopSqr) {
            if (host.isNavigationInProgress) host.stopNavigation()
            return
        }
        if (repathCooldown > 0) {
            repathCooldown--
            return
        }
        if (host.isNavigationInProgress) return
        host.moveToTarget(entity, speed)
        if (!host.isNavigationInProgress) repathCooldown = FOLLOW_REPATH_RETRY
    }

    private fun clampRadius(radius: Double): Double =
        if (radius.isFinite()) radius.coerceIn(MIN_ARRIVE_RADIUS, MAX_ARRIVE_RADIUS) else ARRIVE_RADIUS

    companion object {
        const val ARRIVE_RADIUS = 1.5
        const val MIN_SPEED = 0.05
        const val MAX_SPEED = 5.0
        const val MIN_ARRIVE_RADIUS = 0.1
        const val MAX_ARRIVE_RADIUS = 8.0
        const val GOTO_REPATH_RETRY = 20
        const val MAX_GOTO_RETRIES = 3
        const val FOLLOW_REPATH_RETRY = 10
        const val FOLLOW_STOP_SQR = 3.0 * 3.0
        const val MIN_FOLLOW_STOP = 0.5
        const val MAX_FOLLOW_STOP = 16.0
        /** Max distance at which direct sub-block steering finishes a leg after A* reaches the target block. */
        const val FINAL_APPROACH_MAX_DIST = 2.25
        /** Abort direct steering if knocked/pushed far away from the destination. */
        const val FINAL_APPROACH_ABORT_DIST = 3.5
        /** Hard tick cap on sub-block final approach so tight radii can never stall a scene. */
        const val FINAL_APPROACH_MAX_TICKS = 30
        /** Consecutive ticks without closing distance before giving up against a solid obstacle. */
        const val FINAL_APPROACH_STALL_TICKS = 8
        const val FINAL_APPROACH_MIN_PROGRESS = 0.02
    }
}
