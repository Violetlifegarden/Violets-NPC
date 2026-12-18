package com.huashanlunjian.glbrender.gametest

import com.huashanlunjian.glbrender.GlbRenderContent
import com.huashanlunjian.glbrender.npc.GlbNpc
import com.huashanlunjian.glbrender.npc.builder.BuilderConfig
import com.huashanlunjian.glbrender.npc.builder.BuilderJob
import net.minecraft.core.BlockPos
import net.minecraft.core.Direction
import net.minecraft.nbt.CompoundTag
import net.minecraft.gametest.framework.GameTest
import net.minecraft.gametest.framework.GameTestHelper
import net.minecraft.world.level.GameRules
import net.minecraft.world.level.block.Block
import net.minecraft.world.level.block.Blocks
import net.neoforged.fml.common.Mod
import net.neoforged.neoforge.common.NeoForge
import net.neoforged.neoforge.event.level.BlockEvent
import net.neoforged.neoforge.gametest.GameTestHolder
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate

private const val MOD_ID = "glbrender_builder_tests"
private const val ARENA = "builder_arena"
private const val BLUEPRINT = "$MOD_ID:one_block"
private const val TARGET = "$MOD_ID.target"
private const val ATTEMPTS = "$MOD_ID.attempts"
private const val ACTOR_POS = "$MOD_ID.actor_pos"
private const val GROUNDED = "$MOD_ID.grounded"
private const val REACH_SQUARED = "$MOD_ID.reach_squared"
private const val VETO = "$MOD_ID.veto"
// GameTestHelper's origin is the structure block below the template's first layer.
private const val FLOOR_Y = 1
private val SPAWN = BlockPos(2, FLOOR_Y + 1, 5)
private val GROUND = BlockPos(10, FLOOR_Y + 1, 5)
private val ELEVATED = GROUND.above(7)

@Mod(MOD_ID)
class BuilderTestMod {
    init {
        NeoForge.EVENT_BUS.addListener(net.neoforged.bus.api.EventPriority.NORMAL, BlockEvent.EntityPlaceEvent::class.java, ::onPlace)
    }

    private fun onPlace(event: BlockEvent.EntityPlaceEvent) {
        val npc = event.entity as? GlbNpc ?: return
        val data = npc.persistentData
        if (!data.contains(TARGET) || data.getLong(TARGET) != event.pos.asLong()) return
        data.putInt(ATTEMPTS, data.getInt(ATTEMPTS) + 1)
        data.putLong(ACTOR_POS, npc.blockPosition().asLong())
        data.putBoolean(GROUNDED, npc.onGround())
        data.putDouble(REACH_SQUARED, npc.eyePosition.distanceToSqr(event.pos.bottomCenter))
        if (data.getBoolean(VETO) && event.placedBlock.`is`(Blocks.STONE_BRICKS)) event.isCanceled = true
    }
}

@GameTestHolder(MOD_ID)
@PrefixGameTestTemplate(false)
class BuilderGameTests {
    @GameTest(template = ARENA, timeoutTicks = 360)
    fun walkPlacesAfterRoutingAroundWall(test: GameTestHelper) {
        for (height in 1..3) for (z in 3..7) test.setBlock(6, FLOOR_Y + height, z, Blocks.STONE)
        val npc = builder(test, GROUND, flying = false)
        val spawn = test.absolutePos(SPAWN)
        var detoured = false
        test.onEachTick {
            if (kotlin.math.abs(npc.blockZ - spawn.z) >= 3) detoured = true
        }
        test.succeedWhen {
            test.assertBlockPresent(Blocks.STONE_BRICKS, GROUND)
            val actor = atPlacement(test, npc)
            test.assertTrue(actor.distSqr(spawn) > 9.0 && detoured, "Walking builder must go around the wall from $spawn to $actor")
            test.assertTrue(npc.persistentData.getBoolean(GROUNDED), "Walking builder must stand on the ground to place")
            test.assertTrue(npc.persistentData.getDouble(REACH_SQUARED) <= 4.5 * 4.5, "Placement exceeded reach of the support face")
        }
    }

    @GameTest(template = ARENA, timeoutTicks = 360)
    fun walkCannotReachElevatedSupport(test: GameTestHelper) {
        test.setBlock(ELEVATED.below(), Blocks.STONE)
        val npc = builder(test, ELEVATED, flying = false)
        expectUnchanged(test, npc, ELEVATED, Blocks.AIR)
    }

    @GameTest(template = ARENA, timeoutTicks = 360)
    fun flyClimbsToElevatedSupport(test: GameTestHelper) {
        test.setBlock(ELEVATED.below(), Blocks.STONE)
        val npc = builder(test, ELEVATED, flying = true)
        test.succeedWhen {
            test.assertBlockPresent(Blocks.STONE_BRICKS, ELEVATED)
            val actor = atPlacement(test, npc)
            test.assertTrue(actor.y > test.absolutePos(SPAWN).y + 2, "Flying builder must gain height before placing, got $actor")
        }
    }

    @GameTest(template = ARENA, timeoutTicks = 360)
    fun flyCannotLeaveSealedEnclosure(test: GameTestHelper) {
        // Air inside the cage is two blocks tall. The elevated target outside still has a supporting face.
        for (dx in -1..1) for (dz in -1..1) for (dy in 0..2) {
            if (dx != 0 || dz != 0 || dy == 2) test.setBlock(SPAWN.offset(dx, dy, dz), Blocks.GLASS)
        }
        test.setBlock(ELEVATED.below(), Blocks.STONE)
        val npc = builder(test, ELEVATED, flying = true)
        expectUnchanged(test, npc, ELEVATED, Blocks.AIR)
    }

    @GameTest(template = ARENA, timeoutTicks = 360)
    fun protectionVetoRollsBackPlacement(test: GameTestHelper) {
        val npc = builder(test, GROUND, flying = false)
        npc.persistentData.putBoolean(VETO, true)
        expectUnchanged(test, npc, GROUND, Blocks.AIR, expectVeto = true)
    }

    @GameTest(template = ARENA, timeoutTicks = 360)
    fun occupiedTargetIsPreserved(test: GameTestHelper) {
        test.setBlock(GROUND, Blocks.OBSIDIAN)
        val npc = builder(test, GROUND, flying = false)
        expectUnchanged(test, npc, GROUND, Blocks.OBSIDIAN)
    }

    @GameTest(template = ARENA, timeoutTicks = 360)
    fun missingBlueprintLeavesTargetUntouched(test: GameTestHelper) {
        val npc = builder(test, GROUND, flying = false, blueprint = "$MOD_ID:missing")
        expectUnchanged(test, npc, GROUND, Blocks.AIR)
    }

    @GameTest(template = ARENA, timeoutTicks = 650)
    fun walkRetriesWhenSupportAppears(test: GameTestHelper) {
        val target = GROUND.above()
        val npc = builder(test, target, flying = false)
        test.runAtTickTime(180) {
            test.assertBlockPresent(Blocks.AIR, target)
            test.assertTrue(npc.persistentData.getInt(ATTEMPTS) == 0, "Cannot place in midair")
            test.setBlock(target.below(), Blocks.STONE)
            test.succeedWhen {
                test.assertBlockPresent(Blocks.STONE_BRICKS, target)
                atPlacement(test, npc)
            }
        }
    }

    @GameTest(template = ARENA, timeoutTicks = 3600)
    fun walkBuildsBundledWorkshopOnGrass(test: GameTestHelper) {
        val origin = BlockPos(5, FLOOR_Y + 1, 3)
        for (x in 0..14) for (z in 0..10) test.setBlock(x, FLOOR_Y, z, Blocks.GRASS_BLOCK)
        builder(test, origin, flying = false, blueprint = "glbrender:workshop")
        // Independent oracle for all 60 positions, including the 33 intentional gaps.
        val layers = listOf(
            listOf("AAAAA", "APPPA", "APPPA", "AAAAA"),
            listOf(".....", ".....", ".....", "LCSTL"),
            listOf(".....", ".....", ".....", "L...L"),
        )
        val palette = mapOf('.' to Blocks.AIR, 'A' to Blocks.POLISHED_ANDESITE, 'P' to Blocks.OAK_PLANKS,
            'L' to Blocks.STRIPPED_OAK_LOG, 'C' to Blocks.CRAFTING_TABLE, 'S' to Blocks.STONECUTTER,
            'T' to Blocks.SMITHING_TABLE)
        test.succeedWhen {
            for ((y, rows) in layers.withIndex()) for ((z, row) in rows.withIndex()) for ((x, key) in row.withIndex()) {
                val pos = origin.offset(x, y, z)
                test.assertBlockPresent(palette.getValue(key), pos)
                if (key == 'L') test.assertBlockProperty(pos, net.minecraft.world.level.block.RotatedPillarBlock.AXIS,
                    Direction.Axis.Y)
            }
        }
    }

    @GameTest(template = ARENA, timeoutTicks = 450)
    fun reloadedBuilderKeepsOriginalSite(test: GameTestHelper) {
        test.setBlock(GROUND, Blocks.OBSIDIAN)
        val first = builder(test, GROUND, flying = false)
        lateinit var saved: CompoundTag
        test.runAtTickTime(20) {
            test.assertTrue(first.roleJob.activeJobId() == "builder", "Builder must activate before saving")
            saved = first.saveWithoutId(CompoundTag())
            first.discard()
        }
        // Let the server finish removing the first entity before restoring its UUID.
        test.runAtTickTime(25) {
            val restored = GlbRenderContent.GLB_NPC.get().create(test.level)!!
            restored.load(saved)
            val newSpawn = test.absolutePos(SPAWN.south(3)).bottomCenter
            restored.moveTo(newSpawn.x, newSpawn.y, newSpawn.z, 0f, 0f)
            test.assertTrue(test.level.addFreshEntity(restored), "Could not restore saved builder")
            test.setBlock(GROUND, Blocks.AIR)
            test.succeedWhen {
                test.assertBlockPresent(Blocks.STONE_BRICKS, GROUND)
                test.assertBlockPresent(Blocks.AIR, GROUND.south(3))
                atPlacement(test, restored)
            }
        }
    }

    private fun builder(test: GameTestHelper, target: BlockPos, flying: Boolean, blueprint: String = BLUEPRINT): GlbNpc {
        test.assertTrue(test.level.gameRules.getBoolean(GameRules.RULE_MOBGRIEFING), "Fixture requires mobGriefing")
        val npc = test.spawn(GlbRenderContent.GLB_NPC.get(), SPAWN)
        npc.data.updateAi { it.copy(wander = false, ai = it.ai.copy(returnToStart = false)) }
        val goal = test.absolutePos(target)
        val offset = goal.subtract(npc.blockPosition())
        npc.persistentData.putLong(TARGET, goal.asLong())
        val config = BuilderConfig(enabled = true, blueprint = blueprint, flying = flying,
            offsetX = offset.x, offsetY = offset.y, offsetZ = offset.z)
        npc.data.updateSocial { social -> social.copy(advanced = social.advanced.copyAdvanced().apply {
            jobId = "builder"
            jobConfig = BuilderJob.writeConfig(config)
        }) }
        return npc
    }

    private fun atPlacement(test: GameTestHelper, npc: GlbNpc): BlockPos {
        test.assertTrue(npc.persistentData.getInt(ATTEMPTS) == 1, "Expected one placement event for this NPC and target")
        return BlockPos.of(npc.persistentData.getLong(ACTOR_POS))
    }

    private fun expectUnchanged(test: GameTestHelper, npc: GlbNpc, target: BlockPos, original: Block, expectVeto: Boolean = false) {
        // Observe the whole window as a transient successful placement would also be a failure.
        test.onEachTick { test.assertBlockPresent(original, target) }
        test.runAtTickTime(320) {
            test.assertTrue(npc.isAlive && npc.tickCount >= 250 && npc.roleJob.activeJobId() == "builder",
                "Expected an active, ticking builder throughout the observation window")
            val attempts = npc.persistentData.getInt(ATTEMPTS)
            if (expectVeto) test.assertTrue(attempts > 0, "Expected at least one vetoed placement event at $target")
            else test.assertTrue(attempts == 0, "Expected no placement event at $target, saw $attempts")
            test.succeed()
        }
    }
}
