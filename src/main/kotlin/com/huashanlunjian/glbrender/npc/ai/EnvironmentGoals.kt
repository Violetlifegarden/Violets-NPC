package com.huashanlunjian.glbrender.npc.ai

import com.huashanlunjian.glbrender.npc.GlbNpc
import com.huashanlunjian.glbrender.npc.GlbNpcAi
import net.minecraft.core.BlockPos
import net.minecraft.sounds.SoundSource
import net.minecraft.world.InteractionHand
import net.minecraft.world.entity.ai.goal.Goal
import net.minecraft.world.entity.ai.goal.RestrictSunGoal
import net.minecraft.world.level.GameRules
import net.minecraft.world.level.block.Block
import net.minecraft.world.level.block.DoorBlock
import net.minecraft.world.level.block.FenceGateBlock
import net.minecraft.world.level.block.state.BlockState
import java.util.EnumSet

/**
 * Opens (or destroys in break mode) the next closed wooden door or fence gate on the NPC's path.
 */
class GlbDoorGoal(private val npc: GlbNpc) : Goal() {
    private var doorPos: BlockPos? = null
    private var opened = false
    private var breakTicks = 0
    private var lastBreakStage = -1

    override fun canUse(): Boolean {
        val mode = npc.data.ai.ai.doorMode
        if (mode == GlbNpcAi.DOOR_DISABLED) return false
        if (mode == GlbNpcAi.DOOR_BREAK && !npc.level().gameRules.getBoolean(GameRules.RULE_MOBGRIEFING)) return false
        val target = findClosedDoor() ?: return false
        doorPos = target
        return true
    }

    override fun canContinueToUse(): Boolean {
        val pos = doorPos ?: return false
        if (npc.data.ai.ai.doorMode == GlbNpcAi.DOOR_DISABLED) return false
        if (npc.blockPosition().distSqr(pos) > LEAVE_RANGE_SQR) return false
        val state = npc.level().getBlockState(pos)
        return if (isClosedBarrier(state)) true else opened
    }

    override fun start() {
        opened = false
        breakTicks = 0
        lastBreakStage = -1
    }

    override fun tick() {
        val pos = doorPos ?: return
        val level = npc.level()
        val state = level.getBlockState(pos)
        if (!isClosedBarrier(state)) return
        if (npc.data.ai.ai.doorMode == GlbNpcAi.DOOR_BREAK) {
            tickBreak(pos, state)
            return
        }
        when (val block = state.block) {
            is DoorBlock -> if (!state.getValue(DoorBlock.OPEN)) {
                block.setOpen(npc, level, state, pos, true)
                opened = true
                npc.swing(InteractionHand.MAIN_HAND)
            }
            is FenceGateBlock -> if (!state.getValue(FenceGateBlock.OPEN)) {
                level.setBlock(pos, state.setValue(FenceGateBlock.OPEN, true), UPDATE_CLIENTS)
                level.playSound(
                    null, pos, block.openSound, SoundSource.BLOCKS,
                    1.0f, level.random.nextFloat() * 0.1f + 0.9f,
                )
                opened = true
                npc.swing(InteractionHand.MAIN_HAND)
            }
        }
    }

    override fun stop() {
        val pos = doorPos ?: return
        val level = npc.level()
        level.destroyBlockProgress(npc.id, pos, -1)
        if (opened) closeDoor(pos)
        doorPos = null
        opened = false
        breakTicks = 0
        lastBreakStage = -1
    }

    private fun tickBreak(pos: BlockPos, state: BlockState) {
        val level = npc.level()
        if (breakTicks % 20 == 0) {
            npc.swing(InteractionHand.MAIN_HAND)
            level.levelEvent(null, 1010, pos, 0)
        }
        breakTicks++
        val stage = (breakTicks.toFloat() / BREAK_TICKS * 10f).toInt()
        if (stage != lastBreakStage) {
            level.destroyBlockProgress(npc.id, pos, stage)
            lastBreakStage = stage
        }
        if (breakTicks < BREAK_TICKS) return
        level.destroyBlockProgress(npc.id, pos, -1)
        level.destroyBlock(pos, false)
        level.levelEvent(null, 2001, pos, Block.getId(state))
    }

    private fun closeDoor(pos: BlockPos) {
        val level = npc.level()
        val state = level.getBlockState(pos)
        when (val block = state.block) {
            is DoorBlock -> if (state.getValue(DoorBlock.OPEN)) {
                block.setOpen(npc, level, state, pos, false)
            }
            is FenceGateBlock -> if (state.getValue(FenceGateBlock.OPEN)) {
                level.setBlock(pos, state.setValue(FenceGateBlock.OPEN, false), UPDATE_CLIENTS)
                level.playSound(
                    null, pos, block.closeSound, SoundSource.BLOCKS,
                    1.0f, level.random.nextFloat() * 0.1f + 0.9f,
                )
            }
        }
    }

    private fun findClosedDoor(): BlockPos? {
        val level = npc.level()
        val path = npc.navigation.path
        if (path != null && !path.isDone) {
            val start = path.nextNodeIndex
            val end = minOf(start + 2, path.nodeCount - 1)
            for (i in start..end) {
                val node = path.getNode(i)
                if (npc.distanceToSqr(node.x.toDouble(), npc.y, node.z.toDouble()) > OPEN_RANGE_SQR) continue
                for (dy in 0..1) {
                    val pos = BlockPos(node.x, node.y + dy, node.z)
                    if (isClosedBarrier(level.getBlockState(pos))) return pos
                }
            }
        }
        val base = npc.blockPosition()
        val ahead = base.relative(npc.direction)
        for (column in arrayOf(ahead, base)) {
            for (dy in 0..1) {
                val pos = column.above(dy)
                if (isClosedBarrier(level.getBlockState(pos))) return pos
            }
        }
        return null
    }

    private fun isClosedBarrier(state: BlockState): Boolean = when (state.block) {
        is DoorBlock -> DoorBlock.isWoodenDoor(state) && !state.getValue(DoorBlock.OPEN)
        is FenceGateBlock -> !state.getValue(FenceGateBlock.OPEN)
        else -> false
    }

    private companion object {
        const val OPEN_RANGE_SQR = 6.25
        const val LEAVE_RANGE_SQR = 9.0
        const val BREAK_TICKS = 240
        const val UPDATE_CLIENTS = 10
    }
}

/** Vanilla avoid-sunlight navigation flag gated on `SHELTER_SUNLIGHT`. */
class GlbRestrictSunGoal(private val npc: GlbNpc) : RestrictSunGoal(npc) {
    override fun canUse(): Boolean =
        !npc.controls.movementClaimed && npc.data.ai.ai.shelter == GlbNpcAi.SHELTER_SUNLIGHT && super.canUse()

    override fun canContinueToUse(): Boolean =
        !npc.controls.movementClaimed && npc.data.ai.ai.shelter == GlbNpcAi.SHELTER_SUNLIGHT && super.canContinueToUse()
}

/**
 * Shared base for roofed shelter seeking (deduplicates the random sampling & pathing between indoor and sun shelter).
 */
abstract class GlbShelterGoalBase(
    protected val npc: GlbNpc,
    private val expectedMode: Int,
) : Goal() {
    init {
        setFlags(EnumSet.of(Goal.Flag.MOVE))
    }

    private var shelter: BlockPos? = null

    protected abstract fun shouldSeekShelterNow(): Boolean

    override fun canUse(): Boolean {
        if (npc.controls.movementClaimed || npc.data.ai.ai.shelter != expectedMode) return false
        if (!shouldSeekShelterNow()) return false
        shelter = findRoofedSpot() ?: return false
        return true
    }

    override fun canContinueToUse(): Boolean = !npc.controls.movementClaimed && !npc.navigation.isDone

    override fun start() {
        val target = shelter ?: return
        npc.navigation.moveTo(target.x + 0.5, target.y.toDouble(), target.z + 0.5, 1.0)
    }

    override fun stop() {
        shelter = null
    }

    private fun findRoofedSpot(): BlockPos? {
        val level = npc.level()
        val origin = npc.blockPosition()
        val random = npc.random
        repeat(SAMPLE_COUNT) {
            val pos = origin.offset(
                random.nextInt(SAMPLE_RADIUS * 2 + 1) - SAMPLE_RADIUS,
                random.nextInt(7) - 3,
                random.nextInt(SAMPLE_RADIUS * 2 + 1) - SAMPLE_RADIUS,
            )
            if (!level.canSeeSkyFromBelowWater(pos) && !level.getBlockState(pos).isSolidRender(level, pos)) {
                return pos
            }
        }
        return null
    }

    private companion object {
        const val SAMPLE_COUNT = 10
        const val SAMPLE_RADIUS = 10
    }
}

/** Darkness shelter: at night or while raining, walk to a nearby roofed spot. */
class GlbIndoorShelterGoal(npc: GlbNpc) : GlbShelterGoalBase(npc, GlbNpcAi.SHELTER_DARKNESS) {
    override fun shouldSeekShelterNow(): Boolean {
        val level = npc.level()
        if (level.isDay && !level.isRaining) return false
        if (!level.dimensionType().hasSkyLight()) return false
        val pos = npc.blockPosition()
        return level.canSeeSkyFromBelowWater(pos) || level.getLightEmission(pos) <= 8
    }
}

/** Sunlight shelter: during daytime while exposed to the sky, walk to a nearby roofed spot. */
class GlbSunShelterGoal(npc: GlbNpc) : GlbShelterGoalBase(npc, GlbNpcAi.SHELTER_SUNLIGHT) {
    override fun shouldSeekShelterNow(): Boolean {
        val level = npc.level()
        return level.isDay && level.canSeeSkyFromBelowWater(npc.blockPosition())
    }
}
