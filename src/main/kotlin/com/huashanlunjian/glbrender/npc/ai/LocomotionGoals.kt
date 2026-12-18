package com.huashanlunjian.glbrender.npc.ai

import com.huashanlunjian.glbrender.npc.GlbNpc
import com.huashanlunjian.glbrender.npc.control.RouteCursor
import com.huashanlunjian.glbrender.npc.control.RouteMode
import com.huashanlunjian.glbrender.npc.control.Waypoint
import com.huashanlunjian.glbrender.npc.movement.MovementPatterns
import com.huashanlunjian.glbrender.npc.movement.ReturnHomeAction
import com.huashanlunjian.glbrender.npc.movement.ReturnHomeTickInput
import com.huashanlunjian.glbrender.npc.movement.StandingPolicy
import com.huashanlunjian.glbrender.npc.movement.SurfaceProjection
import net.minecraft.world.entity.ai.attributes.Attributes
import net.minecraft.world.entity.ai.goal.Goal
import net.minecraft.world.entity.ai.goal.WaterAvoidingRandomStrollGoal
import net.minecraft.world.entity.player.Player
import net.minecraft.world.phys.Vec3
import java.util.EnumSet
import kotlin.math.sqrt

/**
 * Wanders randomly while movement pattern is [MovementPatterns.WANDERING] and `wander` is on,
 * clamping targets into the `walkingRange` circle around the NPC's home anchor.
 */
class GlbWanderGoal(private val npc: GlbNpc) : WaterAvoidingRandomStrollGoal(npc, 1.0) {
    override fun canUse(): Boolean =
        !npc.controls.movementClaimed &&
            !npc.movement.isMovementPaused() &&
            npc.data.ai.wander &&
            npc.data.ai.ai.movingType == MovementPatterns.WANDERING &&
            !npc.data.ai.ai.speedProfile().isStationary &&
            super.canUse()

    override fun canContinueToUse(): Boolean =
        !npc.controls.movementClaimed &&
            !npc.movement.isMovementPaused() &&
            npc.data.ai.wander &&
            npc.data.ai.ai.movingType == MovementPatterns.WANDERING &&
            super.canContinueToUse()

    override fun getPosition(): Vec3? {
        val position = super.getPosition() ?: return null
        val home = npc.movement.homeAnchor() ?: return position
        val range = npc.data.ai.ai.walkingRange.toDouble()
        val dx = position.x - home.x
        val dz = position.z - home.z
        val distSq = dx * dx + dz * dz
        if (distSq <= range * range) return position
        val scale = range / sqrt(distSq)
        return Vec3(home.x + dx * scale, position.y, home.z + dz * scale)
    }
}

/**
 * Autonomous patrol goal traversing `GlbNpcAi.movingPath` via the shared pure-JVM [RouteCursor],
 * supporting [RouteMode.ONCE], [RouteMode.LOOP], and [RouteMode.PINGPONG] plus per-waypoint pause ticks.
 */
class GlbPatrolPathGoal(private val npc: GlbNpc) : Goal() {
    init {
        setFlags(EnumSet.of(Goal.Flag.MOVE))
    }

    private val cursor = RouteCursor()
    private var loadedWaypoints: List<Waypoint> = emptyList()
    private var loadedMode: RouteMode = RouteMode.LOOP
    private var activePoint: Waypoint? = null
    private var pauseRemaining = 0
    private var repathCooldown = 0
    private var completedOnce = false

    override fun canUse(): Boolean {
        if (npc.controls.movementClaimed || npc.movement.isMovementPaused()) return false
        if (npc.isVehicle && npc.data.ai.ai.mountControl) return false
        val ai = npc.data.ai.ai
        if (ai.movingType != MovementPatterns.PATROL_PATH || ai.movingPath.isEmpty()) return false
        if (ai.speedProfile().isStationary) return false
        syncRouteIfChanged(ai.movingPath, RouteMode.fromWireId(ai.movingPattern))
        if (completedOnce) return false
        return activePoint != null
    }

    override fun canContinueToUse(): Boolean {
        if (npc.controls.movementClaimed || npc.movement.isMovementPaused()) return false
        if (npc.isVehicle && npc.data.ai.ai.mountControl) return false
        val ai = npc.data.ai.ai
        if (ai.movingType != MovementPatterns.PATROL_PATH || ai.movingPath.isEmpty()) return false
        if (ai.speedProfile().isStationary) return false
        syncRouteIfChanged(ai.movingPath, RouteMode.fromWireId(ai.movingPattern))
        return !completedOnce && activePoint != null
    }

    override fun start() {
        repathCooldown = 0
        pauseRemaining = 0
        npc.movement.updatePatrolStatus(active = true, index = cursor.index)
        issueMoveToCurrent()
    }

    override fun tick() {
        val target = activePoint ?: return
        npc.movement.updatePatrolStatus(active = true, index = cursor.index)
        if (pauseRemaining > 0) {
            pauseRemaining--
            if (pauseRemaining == 0) {
                advanceWaypoint()
            }
            return
        }
        val distSq = npc.distanceToSqr(target.x, target.y, target.z)
        if (distSq <= ARRIVE_DISTANCE_SQ) {
            npc.navigation.stop()
            val pause = npc.data.ai.ai.movingPause.coerceAtLeast(0)
            if (pause > 0) {
                pauseRemaining = pause
            } else {
                advanceWaypoint()
            }
            return
        }
        if (repathCooldown-- <= 0 || npc.navigation.isDone) {
            repathCooldown = REPATH_INTERVAL
            issueMoveToCurrent()
        }
    }

    override fun stop() {
        npc.navigation.stop()
        npc.movement.updatePatrolStatus(active = false, index = -1)
    }

    private fun syncRouteIfChanged(waypoints: List<Waypoint>, mode: RouteMode) {
        if (waypoints == loadedWaypoints && mode == loadedMode) return
        loadedWaypoints = waypoints.toList()
        loadedMode = mode
        completedOnce = false
        pauseRemaining = 0
        activePoint = cursor.start(loadedWaypoints, 1.0, mode, ARRIVE_DISTANCE)
    }

    private fun advanceWaypoint() {
        val next = cursor.advance()
        if (next == null) {
            activePoint = null
            completedOnce = true
            npc.movement.updatePatrolStatus(active = false, index = -1)
            return
        }
        activePoint = next
        repathCooldown = 0
        npc.movement.updatePatrolStatus(active = true, index = cursor.index)
        issueMoveToCurrent()
    }

    private fun issueMoveToCurrent() {
        val target = activePoint ?: return
        npc.navigation.moveTo(target.x, target.y, target.z, 0, 1.0)
    }

    private companion object {
        const val ARRIVE_DISTANCE = 1.15
        const val ARRIVE_DISTANCE_SQ = ARRIVE_DISTANCE * ARRIVE_DISTANCE
        const val REPATH_INTERVAL = 20
    }
}

/**
 * Follows the nearest player within [FOLLOW_RANGE] while [com.huashanlunjian.glbrender.npc.data.NpcAiData.followOwner]
 * is on, stopping once inside [STOP_DISTANCE].
 */
class GlbFollowPlayerGoal(private val npc: GlbNpc) : Goal() {
    init {
        setFlags(EnumSet.of(Goal.Flag.MOVE, Goal.Flag.LOOK))
    }

    private var target: Player? = null
    private var repathCooldown = 0

    override fun canUse(): Boolean {
        if (npc.controls.movementClaimed || npc.movement.isMovementPaused() || !npc.data.ai.followOwner) return false
        val player = nearestPlayer() ?: return false
        if (player.distanceToSqr(npc) < STOP_DISTANCE * STOP_DISTANCE) return false
        target = player
        return true
    }

    override fun canContinueToUse(): Boolean {
        if (npc.controls.movementClaimed || npc.movement.isMovementPaused() || !npc.data.ai.followOwner) return false
        val player = target ?: return false
        return !player.isRemoved && player.distanceToSqr(npc) > STOP_DISTANCE * STOP_DISTANCE
    }

    override fun start() {
        repathCooldown = 0
        moveToTarget()
    }

    override fun tick() {
        if (repathCooldown-- <= 0) {
            repathCooldown = REPATH_INTERVAL
            moveToTarget()
        }
    }

    override fun stop() {
        target = null
        npc.navigation.stop()
    }

    private fun moveToTarget() {
        val player = target ?: return
        npc.navigation.moveTo(player, SPEED)
        npc.lookControl.setLookAt(player)
    }

    private fun nearestPlayer(): Player? {
        var best: Player? = null
        var bestDist = FOLLOW_RANGE * FOLLOW_RANGE
        for (player in npc.level().players()) {
            if (player.isSpectator || player.isRemoved) continue
            val dist = player.distanceToSqr(npc)
            if (dist < bestDist) {
                bestDist = dist
                best = player
            }
        }
        return best
    }

    companion object {
        private const val FOLLOW_RANGE = 16.0
        private const val STOP_DISTANCE = 3.0
        private const val SPEED = 1.0
        private const val REPATH_INTERVAL = 10
    }
}

/**
 * Holds MOVE + JUMP goal flags while [com.huashanlunjian.glbrender.npc.data.NpcAiData.sit] is on,
 * outranking wander/follow/attack while remaining below `FloatGoal`.
 */
class GlbSitGoal(private val npc: GlbNpc) : Goal() {
    init {
        setFlags(EnumSet.of(Goal.Flag.MOVE, Goal.Flag.JUMP))
    }

    override fun canUse(): Boolean =
        !npc.controls.movementClaimed && (npc.data.ai.sit || npc.movement.isMovementPaused())

    override fun canContinueToUse(): Boolean =
        !npc.controls.movementClaimed && (npc.data.ai.sit || npc.movement.isMovementPaused())

    override fun start() {
        npc.navigation.stop()
    }

    override fun tick() {
        npc.navigation.stop()
    }
}

/**
 * Smooth return-home goal powered by [com.huashanlunjian.glbrender.npc.movement.ReturnHomeStateMachine]:
 * - Surface-projects ground home Y without CNPC's `+1.0` hop bug.
 * - Hands off to damped `MoveControl` steering inside 1.5 blocks on ground.
 * - Retries within 3.0 blocks before falling back to teleport on timeout.
 * - Supports forced return requests (used by B2 `PursuitLimit` disengage).
 */
class GlbReturnHomeGoal(private val npc: GlbNpc) : Goal() {
    init {
        setFlags(EnumSet.of(Goal.Flag.MOVE))
    }

    private var retryCooldown = 0

    override fun canUse(): Boolean {
        if (npc.controls.movementClaimed || npc.movement.isMovementPaused()) return false
        if (npc.isVehicle && npc.data.ai.ai.mountControl) return false
        val forced = npc.movement.hasForcedReturnRequest()
        if (!forced && !npc.data.ai.ai.returnToStart) return false
        if (!forced && retryCooldown > 0) {
            retryCooldown--
            return false
        }
        val home = npc.movement.homeAnchor() ?: return false
        if (!forced) {
            if (!npc.navigation.isDone) return false
            if (npc.movement.distanceToHomeSqr() <= npc.movement.homeRangeSqr()) return false
        } else {
            if (npc.target != null || npc.isDeadOrDying || npc.isPassenger) return false
            val dest = projectedHome(home.x + 0.5, home.y.toDouble(), home.z + 0.5)
            val machine = npc.movement.returnHomeMachine
            if (machine.isArrived(dest.x - npc.x, dest.y - npc.y, dest.z - npc.z, npc.data.ai.ai.returnHomeConfig())) {
                npc.movement.clearForcedReturnRequest()
                return false
            }
        }
        return true
    }

    override fun canContinueToUse(): Boolean {
        if (npc.controls.movementClaimed || npc.movement.isMovementPaused()) return false
        if (npc.isVehicle && npc.data.ai.ai.mountControl) return false
        val machine = npc.movement.returnHomeMachine
        if (!machine.isActive) return false
        if (!machine.forced && !npc.data.ai.ai.returnToStart) return false
        return true
    }

    override fun start() {
        val home = npc.movement.homeAnchor() ?: return
        val forced = npc.movement.hasForcedReturnRequest()
        val dest = projectedHome(home.x + 0.5, home.y.toDouble(), home.z + 0.5)
        val action = npc.movement.returnHomeMachine.begin(dest, forced = forced)
        executeAction(action)
    }

    override fun tick() {
        val machine = npc.movement.returnHomeMachine
        val ai = npc.data.ai.ai
        val attrSpeed = npc.getAttributeValue(Attributes.MOVEMENT_SPEED)
        val input = ReturnHomeTickInput(
            x = npc.x,
            y = npc.y,
            z = npc.z,
            onGround = npc.onGround(),
            inWaterOrBubble = npc.isInWaterOrBubble,
            onClimbable = npc.onClimbable(),
            maxUpStep = npc.maxUpStep().toDouble(),
            navigationDone = npc.navigation.isDone,
            attributeMoveSpeed = attrSpeed,
            speedScale = ai.speedProfile().groundAttributeSpeed,
            isGroundMedium = npc.movement.activeMediumAdapter().supportsGroundFinalApproach,
        )
        val action = machine.tick(input, ai.returnHomeConfig())
        executeAction(action)
    }

    override fun stop() {
        val arrived = npc.movement.returnHomeMachine.phase ==
            com.huashanlunjian.glbrender.npc.movement.ReturnHomeStateMachine.Phase.ARRIVED
        npc.movement.returnHomeMachine.reset()
        npc.movement.clearForcedReturnRequest()
        npc.navigation.stop()
        if (arrived) {
            npc.xxa = 0f
            npc.zza = 0f
            val vel = npc.deltaMovement
            npc.deltaMovement = Vec3(0.0, vel.y, 0.0)
            val ai = npc.data.ai.ai
            if (ai.standingPolicy() == StandingPolicy.FIXED_FACING && !npc.controls.headClaimed) {
                val yaw = ai.orientation
                npc.setYRot(yaw)
                npc.yBodyRot = yaw
                npc.yHeadRot = yaw
            }
        }
        retryCooldown = RETRY_TICKS
    }

    private fun projectedHome(x: Double, y: Double, z: Double): Waypoint {
        val targetY = if (npc.movement.activeMediumAdapter().supportsGroundFinalApproach) {
            SurfaceProjection.projectGroundY(npc.level(), x, y, z)
        } else {
            y
        }
        return Waypoint(x, targetY, z)
    }

    private fun executeAction(action: ReturnHomeAction) {
        when (action) {
            ReturnHomeAction.None -> Unit
            is ReturnHomeAction.PathTo -> {
                npc.navigation.moveTo(action.x, action.y, action.z, 0, action.speed)
            }
            is ReturnHomeAction.SteerDirect -> {
                npc.xxa = 0f
                npc.moveControl.setWantedPosition(action.x, action.y, action.z, action.speedModifier)
            }
            is ReturnHomeAction.TeleportSnap -> {
                npc.navigation.stop()
                npc.setPos(action.x, action.y, action.z)
                npc.deltaMovement = Vec3.ZERO
                npc.movement.clearForcedReturnRequest()
            }
            ReturnHomeAction.CompleteArrival -> {
                npc.navigation.stop()
                npc.movement.clearForcedReturnRequest()
            }
        }
    }

    private companion object {
        const val RETRY_TICKS = 40
    }
}
