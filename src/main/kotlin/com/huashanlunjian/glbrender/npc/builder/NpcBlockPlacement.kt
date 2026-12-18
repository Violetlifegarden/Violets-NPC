package com.huashanlunjian.glbrender.npc.builder

import com.huashanlunjian.glbrender.npc.GlbNpc
import net.minecraft.core.BlockPos
import net.minecraft.core.Direction
import net.minecraft.server.level.ServerLevel
import net.minecraft.sounds.SoundSource
import net.minecraft.world.InteractionHand
import net.minecraft.world.item.BlockItem
import net.minecraft.world.level.ClipContext
import net.minecraft.world.level.block.BedBlock
import net.minecraft.world.level.block.Block
import net.minecraft.world.level.block.state.BlockState
import net.minecraft.world.level.block.state.properties.BlockStateProperties
import net.minecraft.world.level.gameevent.GameEvent
import net.minecraft.world.phys.AABB
import net.minecraft.world.phys.HitResult
import net.minecraft.world.phys.Vec3
import net.minecraft.world.phys.shapes.CollisionContext
import net.neoforged.neoforge.common.util.BlockSnapshot
import net.neoforged.neoforge.common.util.FakePlayerFactory
import net.neoforged.neoforge.event.EventHooks

/** Shared, server-authoritative single-cell placement primitive. The caller owns material supply. */
object NpcBlockPlacement {
    const val REACH = 4.5
    enum class Result { PLACED, ALREADY_MATCHES, BLOCKED, UNSUPPORTED, NO_REACH_OR_SUPPORT, DENIED, UNAVAILABLE }

    fun canReachFrom(npc: GlbNpc, eye: Vec3, target: BlockPos): Boolean {
        val level = npc.level() as? ServerLevel ?: return false
        return level.server.isSameThread && visibleFace(level, npc, eye, target) != null
    }

    fun hasSupport(npc: GlbNpc, target: BlockPos): Boolean {
        val level = npc.level() as? ServerLevel ?: return false
        return level.server.isSameThread && available(level, target) && Direction.entries.any { direction ->
            val support = target.relative(direction)
            available(level, support) && level.getBlockState(support).isFaceSturdy(level, support, direction.opposite)
        }
    }

    private fun visibleFace(level: ServerLevel, npc: GlbNpc, eye: Vec3, target: BlockPos, requiredFace: Direction? = null): Direction? {
        val center = Vec3.atCenterOf(target)
        if (eye.distanceToSqr(center) > (REACH + 0.5) * (REACH + 0.5) || !available(level, target)) return null
        val start = BlockPos.containing(eye)
        for (offset in Direction.entries) {
            if (requiredFace != null && offset.opposite != requiredFace) continue
            val support = target.relative(offset)
            if (!available(level, support)) continue
            val min = BlockPos(minOf(start.x, support.x), minOf(start.y, support.y), minOf(start.z, support.z))
            val max = BlockPos(maxOf(start.x, support.x), maxOf(start.y, support.y), maxOf(start.z, support.z))
            if (!level.hasChunksAt(min, max)) continue
            val face = offset.opposite
            val normal = Vec3.atLowerCornerOf(face.normal)
            val hit = center.subtract(normal.scale(0.5))
            if (eye.distanceToSqr(hit) > REACH * REACH || eye.subtract(hit).dot(normal) <= 0.0) continue
            if (!level.getBlockState(support).isFaceSturdy(level, support, face)) continue
            val ray = level.clip(ClipContext(eye, hit.subtract(normal.scale(0.001)), ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE, npc))
            if (ray.type == HitResult.Type.BLOCK && ray.blockPos == support && ray.direction == face) return face
        }
        return null
    }

    private fun available(level: ServerLevel, pos: BlockPos): Boolean =
        level.isInWorldBounds(pos) && level.worldBorder.isWithinBounds(pos) && level.isLoaded(pos)

    /** [requiredFace] is the outward face of the support. [consumeMaterial] may veto before commit. */
    @JvmOverloads
    fun tryPlace(
        npc: GlbNpc, target: BlockPos, desired: BlockState,
        requiredFace: Direction? = null, consumeMaterial: (() -> Boolean)? = null,
    ): Result {
        val level = npc.level() as? ServerLevel ?: return Result.UNAVAILABLE
        if (!level.server.isSameThread || !npc.isAlive || !available(level, target) || level.captureBlockSnapshots || level.restoringBlockSnapshots) return Result.UNAVAILABLE
        val old = level.getBlockState(target)
        if (old == desired) return Result.ALREADY_MATCHES
        if (desired.isAir || desired.hasBlockEntity() || desired.block is BedBlock || desired.hasProperty(BlockStateProperties.DOUBLE_BLOCK_HALF) ||
            !desired.fluidState.isEmpty || desired.block.asItem() !is BlockItem || !desired.block.isEnabled(level.enabledFeatures())) return Result.UNSUPPORTED
        if (!old.canBeReplaced() || old.hasBlockEntity() || !old.fluidState.isEmpty ||
            !old.getCollisionShape(level, target).isEmpty || npc.boundingBox.intersects(AABB(target))) return Result.BLOCKED
        val face = visibleFace(level, npc, npc.eyePosition, target, requiredFace) ?: return Result.NO_REACH_OR_SUPPORT
        if (!level.hasChunksAt(target.offset(-1, 0, -1), target.offset(1, 0, 1))) return Result.UNAVAILABLE
        if (!desired.canSurvive(level, target) || !level.isUnobstructed(desired, target, CollisionContext.empty())) return Result.BLOCKED
        if (!EventHooks.canEntityGrief(level, npc)) return Result.DENIED
        val actor = FakePlayerFactory.getMinecraft(level)
        if (!level.mayInteract(actor, target) || !level.mayInteract(actor, target.relative(face.opposite))) return Result.DENIED
        if (level.getBlockState(target) != old) return Result.BLOCKED

        // Match NeoForge item placement semantics: capture first, post EntityPlaceEvent with the real NPC,
        // then notify neighbours and clients only after protection handlers accept the change.
        val first = level.capturedBlockSnapshots.size
        val snapshots = ArrayList<BlockSnapshot>()
        var approved = false
        try {
            level.captureBlockSnapshots = true
            val changed = try {
                level.setBlock(target, desired, Block.UPDATE_ALL)
            } finally {
                level.captureBlockSnapshots = false
                val captured = level.capturedBlockSnapshots.subList(first, level.capturedBlockSnapshots.size)
                snapshots.addAll(captured)
                captured.clear()
            }
            if (!changed || snapshots.size != 1 || level.getBlockState(target) != desired) return Result.BLOCKED
            // For non-player actors NeoForge reads the snapshot's recorded state, not its live state.
            // Report the new block to listeners and retain the original snapshot for rollback.
            val placed = BlockSnapshot.create(level.dimension(), level, target)
            if (EventHooks.onBlockPlace(npc, placed, face)) return Result.DENIED
            // Debit once, after protection checks and before neighbour updates can change or drop the block.
            if (consumeMaterial != null && (level.getBlockState(target) != desired || !consumeMaterial())) return Result.BLOCKED
            approved = true
        } finally {
            if (!approved) {
                level.restoringBlockSnapshots = true
                try { snapshots.asReversed().forEach { it.restore() } } finally { level.restoringBlockSnapshots = false }
            }
        }
        val current = level.getBlockState(target)
        current.onPlace(level, target, old, false)
        level.markAndNotifyBlock(target, level.getChunkAt(target), old, current, Block.UPDATE_ALL, 512)
        if (level.getBlockState(target) != desired) return Result.BLOCKED
        val sound = desired.getSoundType(level, target, npc)
        level.playSound(null, target, sound.placeSound, SoundSource.BLOCKS, (sound.volume + 1f) / 2f, sound.pitch * 0.8f)
        level.gameEvent(GameEvent.BLOCK_PLACE, target, GameEvent.Context.of(npc, desired))
        npc.lookControl.setLookAt(target.x + 0.5, target.y + 0.5, target.z + 0.5)
        npc.swing(InteractionHand.MAIN_HAND, true)
        return Result.PLACED
    }
}
