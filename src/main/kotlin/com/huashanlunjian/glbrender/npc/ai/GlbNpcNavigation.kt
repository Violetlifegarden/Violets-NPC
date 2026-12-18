package com.huashanlunjian.glbrender.npc.ai

import com.huashanlunjian.glbrender.npc.GlbNpc
import com.huashanlunjian.glbrender.npc.movement.ReturnHomeStateMachine
import net.minecraft.core.BlockPos
import net.minecraft.world.entity.Mob
import net.minecraft.world.entity.ai.navigation.FlyingPathNavigation
import net.minecraft.world.entity.ai.navigation.GroundPathNavigation
import net.minecraft.world.level.Level
import net.minecraft.world.level.PathNavigationRegion
import net.minecraft.world.level.block.DoorBlock
import net.minecraft.world.level.block.FenceGateBlock
import net.minecraft.world.level.pathfinder.FlyNodeEvaluator
import net.minecraft.world.level.pathfinder.Node
import net.minecraft.world.level.pathfinder.NodeEvaluator
import net.minecraft.world.level.pathfinder.Path
import net.minecraft.world.level.pathfinder.PathFinder
import net.minecraft.world.level.pathfinder.PathType
import net.minecraft.world.level.pathfinder.PathfindingContext
import net.minecraft.world.level.pathfinder.WalkNodeEvaluator
import net.minecraft.world.phys.Vec3

/** Multi-destination A* with a fixed search radius independent of combat follow range. */
interface WorkPathNavigation {
    fun pathToWorkStance(candidates: Set<BlockPos>): Path?

    companion object {
        const val SEARCH_RANGE = 32f
    }
}

private class WorkDestinations(positions: Set<BlockPos>) : Set<BlockPos> by positions

// Vanilla derives maxVisitedNodes from combat follow range. Zero-aggro NPCs still need to walk to work.
private class NpcPathFinder(evaluator: NodeEvaluator, maxVisitedNodes: Int) : PathFinder(evaluator, maxVisitedNodes) {
    private val workFinder = PathFinder(evaluator, 384)

    override fun findPath(region: PathNavigationRegion, mob: Mob, targets: Set<BlockPos>, range: Float,
                          accuracy: Int, multiplier: Float): Path? =
        if (targets is WorkDestinations) workFinder.findPath(region, mob, targets, range, accuracy, 1f)
        else super.findPath(region, mob, targets, range, accuracy, multiplier)
}

/**
 * Ground navigation for [GlbNpc]:
 * - [GlbNpcNodeEvaluator] makes closed wooden doors & fence gates pathable when door interaction is enabled,
 *   and fixes start-node resolution when standing on low furniture/slabs/carpets.
 * - During smooth return-home, aligns node follow checks with wide-mob bounding width (`(int)(bbWidth + 1) * 0.5`).
 */
class GlbNpcNavigation(mob: Mob, level: Level) : GroundPathNavigation(mob, level), WorkPathNavigation {
    override fun pathToWorkStance(candidates: Set<BlockPos>): Path? =
        createPath(WorkDestinations(candidates), 4, false, 0, WorkPathNavigation.SEARCH_RANGE)

    override fun createPathFinder(maxVisitedNodes: Int): PathFinder {
        val evaluator = GlbNpcNodeEvaluator()
        evaluator.setCanPassDoors(true)
        nodeEvaluator = evaluator
        return NpcPathFinder(evaluator, maxVisitedNodes)
    }

    override fun followThePath() {
        val npc = mob as? GlbNpc
        if (npc == null || !npc.movement.isReturningHome()) {
            super.followThePath()
            return
        }
        val activePath = path ?: return
        val tempPos = tempMobPos
        maxDistanceToWaypoint = if (mob.bbWidth > 0.75f) mob.bbWidth / 2.0f else 0.75f - mob.bbWidth / 2.0f
        val node = activePath.nextNodePos
        val offset = ReturnHomeStateMachine.wideWaypointOffset(mob.bbWidth)
        val dx = kotlin.math.abs(mob.x - (node.x + offset))
        val dy = kotlin.math.abs(mob.y - node.y)
        val dz = kotlin.math.abs(mob.z - (node.z + offset))
        if (dx < maxDistanceToWaypoint.toDouble() && dz < maxDistanceToWaypoint.toDouble() && dy < 1.0) {
            activePath.advance()
        }
        doStuckDetection(tempPos)
    }

    override fun getTempMobPos(): Vec3 {
        if (!mob.isInWater) {
            val baseY = kotlin.math.floor(mob.y + 0.5).toInt()
            val pos = BlockPos(mob.blockX, baseY, mob.blockZ)
            if (level.isLoaded(pos)) {
                val shape = level.getBlockState(pos).getCollisionShape(level, pos)
                if (!shape.isEmpty && shape.max(net.minecraft.core.Direction.Axis.Y) <= 0.5) {
                    return Vec3(mob.x, baseY.toDouble(), mob.z)
                }
            }
        }
        return super.getTempMobPos()
    }
}

/**
 * 3D Flying navigation for [GlbNpc] when `movementMedium == FLYING`.
 * Treats any non-solid air block as a valid destination (`isStableDestination -> true`).
 */
class GlbFlyingNavigation(mob: Mob, level: Level) : FlyingPathNavigation(mob, level), WorkPathNavigation {
    override fun createPathFinder(maxVisitedNodes: Int): PathFinder {
        val evaluator = FlyNodeEvaluator()
        evaluator.setCanPassDoors(true)
        nodeEvaluator = evaluator
        return NpcPathFinder(evaluator, maxVisitedNodes)
    }

    override fun pathToWorkStance(candidates: Set<BlockPos>): Path? =
        createPath(WorkDestinations(candidates), 4, false, 0, WorkPathNavigation.SEARCH_RANGE)

    override fun isStableDestination(pos: BlockPos): Boolean =
        level.isLoaded(pos) && !level.getBlockState(pos).isSolidRender(level, pos)
}

private class GlbNpcNodeEvaluator : WalkNodeEvaluator() {
    override fun getStart(): Node {
        val node = super.getStart()
        // Furniture/slab start-node guard: if standing on a partial-height block causes vanilla getStart() to mark
        // the start node BLOCKED, check the block directly above and use it if walkable.
        val startType = getCachedPathType(node.x, node.y, node.z)
        if (startType == PathType.BLOCKED) {
            val aboveType = getCachedPathType(node.x, node.y + 1, node.z)
            if (aboveType != PathType.BLOCKED && mob.getPathfindingMalus(aboveType) >= 0f) {
                return getStartNode(BlockPos(node.x, node.y + 1, node.z))
            }
        }
        return node
    }

    override fun getPathType(context: PathfindingContext, x: Int, y: Int, z: Int): PathType {
        val type = super.getPathType(context, x, y, z)
        if (!canOpenDoors) return type
        if (type != PathType.FENCE && type != PathType.DOOR_WOOD_CLOSED) return type
        val state = context.getBlockState(BlockPos(x, y, z))
        val block = state.block
        if (block is FenceGateBlock && !state.getValue(FenceGateBlock.OPEN)) return PathType.WALKABLE_DOOR
        if (block is DoorBlock && type == PathType.DOOR_WOOD_CLOSED &&
            DoorBlock.isWoodenDoor(state) && !state.getValue(DoorBlock.OPEN)
        ) {
            return PathType.WALKABLE_DOOR
        }
        return type
    }
}
