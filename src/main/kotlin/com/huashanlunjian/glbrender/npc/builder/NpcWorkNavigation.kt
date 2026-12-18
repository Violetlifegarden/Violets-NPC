package com.huashanlunjian.glbrender.npc.builder

import com.huashanlunjian.glbrender.npc.GlbNpc
import com.huashanlunjian.glbrender.npc.ai.WorkPathNavigation
import com.huashanlunjian.glbrender.npc.movement.MovementMedia
import net.minecraft.core.BlockPos
import net.minecraft.core.Direction
import net.minecraft.server.level.ServerLevel
import net.minecraft.world.phys.AABB
import net.minecraft.world.phys.Vec3
import kotlin.math.abs

/** UNREACHABLE ends this attempt. The job may retry after other cells change the available supports or routes. */
enum class WorkApproach { READY, MOVING, UNREACHABLE }

/** Owned by the job's MOVE goal. Close on suspension, preemption, or completion to restore configured locomotion. */
class NpcWorkNavigation(private val npc: GlbNpc, private val flying: Boolean) : AutoCloseable {
    private var target: BlockPos? = null
    private var deadline = 0L
    private var cursor = 0
    private var lastSearchTick = Long.MIN_VALUE
    private var finalFeet: Vec3? = null
    private var approachTicks = 0

    fun approach(target: BlockPos): WorkApproach {
        val level = npc.level() as? ServerLevel ?: return WorkApproach.UNREACHABLE
        if (!level.isLoaded(target) || !level.worldBorder.isWithinBounds(target) || level.isOutsideBuildHeight(target) ||
            !npc.isAlive || npc.isPassenger || npc.isVehicle || npc.movement.isMovementPaused()) {
            close()
            return WorkApproach.UNREACHABLE
        }
        val medium = if (flying) MovementMedia.FLYING else MovementMedia.GROUND
        if (!npc.movement.acquireWorkMedium(this, medium)) return WorkApproach.UNREACHABLE
        if (this.target != target) {
            resetSearch()
            this.target = target.immutable()
            deadline = level.gameTime + ATTEMPT_TICKS
        }
        val targetBox = AABB(target)
        if ((flying || (npc.onGround() && !npc.isInLiquid)) && !npc.boundingBox.intersects(targetBox) &&
            NpcBlockPlacement.canReachFrom(npc, npc.eyePosition, target)) {
            resetSearch()
            return WorkApproach.READY
        }
        if (npc.movement.speedProfile().isStationary || level.gameTime >= deadline) return defer()
        // A walker switched out of flight must physically land before ground A* can find its start.
        if (!flying && !npc.onGround() && !npc.isInLiquid) return WorkApproach.MOVING
        if (!npc.navigation.isDone) return WorkApproach.MOVING

        // Vanilla considers a node reached within a fraction of a block. That can still leave the face occluded.
        val feet = finalFeet
        if (feet != null) {
            if (approachTicks++ < FINAL_APPROACH_TICKS && npc.position().distanceToSqr(feet) in 0.0025..1.44) {
                npc.moveControl.setWantedPosition(feet.x, feet.y, feet.z, 1.0)
                return WorkApproach.MOVING
            }
            finalFeet = null
        }
        if (level.gameTime == lastSearchTick) return WorkApproach.MOVING
        lastSearchTick = level.gameTime
        val candidates = LinkedHashMap<BlockPos, Vec3>()
        val batchStart = cursor
        repeat(minOf(CELLS_PER_TICK, OFFSETS.size - cursor)) {
            val node = target.offset(OFFSETS[cursor++])
            stanceFeet(level, node, target, targetBox)?.let { candidates[node] = it }
        }
        if (candidates.isNotEmpty()) {
            val nav = npc.navigation as? WorkPathNavigation ?: return defer()
            val path = nav.pathToWorkStance(candidates.keys)
            if (path != null && path.nodeCount > 0) {
                val end = path.getNodePos(path.nodeCount - 1)
                val exact = path.canReach() && end in candidates
                // A bounded search can return a frontier node for a far-away site. Walk that leg only when
                // it actually brings us closer. A partial path never authorizes placement.
                val goal = Vec3.atCenterOf(target)
                val advances = !exact && npc.position().distanceTo(goal) > 12.0 &&
                    Vec3.atBottomCenterOf(end).distanceTo(goal) + 4.0 < npc.position().distanceTo(goal)
                if ((exact || advances) && (0 until path.nodeCount).all { level.isLoaded(path.getNodePos(it)) } &&
                    npc.navigation.moveTo(path, 1.0)) {
                    if (exact) {
                        finalFeet = candidates[end]
                        approachTicks = 0
                    } else {
                        cursor = batchStart
                    }
                    return WorkApproach.MOVING
                }
            }
        }
        return if (cursor == OFFSETS.size) defer() else WorkApproach.MOVING
    }

    private fun stanceFeet(level: ServerLevel, node: BlockPos, target: BlockPos, targetBox: AABB): Vec3? {
        if (!level.isLoaded(node) || level.isOutsideBuildHeight(node) || !level.getFluidState(node).isEmpty) return null
        // Vanilla path node coordinates describe the minimum X/Z occupied by the mob, also for wide NPCs.
        val offset = (npc.bbWidth + 1f).toInt() * 0.5
        val y = if (flying) node.y.toDouble() else {
            val below = node.below()
            if (level.isOutsideBuildHeight(below)) return null
            val shape = level.getBlockState(below).getCollisionShape(level, below)
            if (shape.isEmpty) return null
            below.y + shape.max(Direction.Axis.Y)
        }
        val feet = Vec3(node.x + offset, y, node.z + offset)
        val eye = feet.add(0.0, npc.eyeHeight.toDouble(), 0.0)
        // Cheap broad-phase before asking the world for collisions and visible supporting faces.
        if (targetBox.distanceToSqr(eye) > NpcBlockPlacement.REACH * NpcBlockPlacement.REACH) return null
        val box = npc.boundingBox.move(feet.subtract(npc.position()))
        if (box.intersects(targetBox) || box.maxY > level.maxBuildHeight || !level.worldBorder.isWithinBounds(box)) return null
        if (!level.hasChunksAt(BlockPos.containing(box.minX - 1, y, box.minZ - 1),
                BlockPos.containing(box.maxX + 1, box.maxY, box.maxZ + 1))) return null
        if (!level.noCollision(npc, box)) return null
        if (!flying && !level.getBlockCollisions(npc, box.move(0.0, -0.04, 0.0)).iterator().hasNext()) return null
        return if (NpcBlockPlacement.canReachFrom(npc, eye, target)) feet else null
    }

    private fun defer(): WorkApproach {
        resetSearch()
        return WorkApproach.UNREACHABLE
    }

    private fun resetSearch() {
        npc.navigation.stop()
        target = null
        cursor = 0
        finalFeet = null
        approachTicks = 0
    }

    override fun close() {
        // releaseWorkMedium checks owner identity before touching another task's path or medium.
        npc.movement.releaseWorkMedium(this)
        target = null
        cursor = 0
        finalFeet = null
        approachTicks = 0
    }

    private companion object {
        const val CELLS_PER_TICK = 24
        const val FINAL_APPROACH_TICKS = 12
        const val ATTEMPT_TICKS = 600L

        // Cover both sides, overhead, and below the target. Test common same-level stances first.
        val OFFSETS = buildList {
            for (y in -6..4) for (z in -5..5) for (x in -5..5) {
                if (x * x + z * z <= 30) add(BlockPos(x, y, z))
            }
        }.sortedBy { it.x * it.x + it.z * it.z + 2 * abs(it.y) + it.y * it.y }
    }
}
