package com.huashanlunjian.glbrender.gametest

import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.huashanlunjian.glbrender.GlbRenderContent
import com.huashanlunjian.glbrender.npc.GlbNpc
import com.huashanlunjian.glbrender.npc.remote.NpcItems
import net.minecraft.core.BlockPos
import net.minecraft.gametest.framework.GameTest
import net.minecraft.gametest.framework.GameTestHelper
import net.minecraft.world.InteractionHand
import net.minecraft.world.item.ItemStack
import net.minecraft.world.item.Items
import net.minecraft.world.level.GameRules
import net.minecraft.world.level.block.Blocks
import net.neoforged.neoforge.common.NeoForge
import net.neoforged.neoforge.event.level.BlockEvent
import net.neoforged.neoforge.gametest.GameTestHolder
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate
import java.util.function.Consumer

@GameTestHolder("glbrender_builder_tests")
@PrefixGameTestTemplate(false)
class TillingGameTests {
    private val spawn = BlockPos(4, 2, 5)
    private val target = spawn.east().below()

    @GameTest(template = "builder_arena")
    fun tillReturnsFarmlandAndWearsHoeOnce(test: GameTestHelper) {
        val npc = farmer(test)
        val result = till(test, npc, target)
        test.assertBlockPresent(Blocks.FARMLAND, target)
        test.assertTrue(result["name"].asString == "farmland" && result["registryName"].asString == "minecraft:farmland",
            "Expected the updated block snapshot")
        test.assertTrue(npc.swinging && npc.swingingArm == InteractionHand.MAIN_HAND, "The NPC must swing the hoe")
        test.assertTrue(npc.mainHandItem.damageValue == 1, "Expected exactly one use of the hoe")
        refused(test, npc, target)

        val next = spawn.west().below()
        test.setBlock(next, Blocks.GRASS_BLOCK)
        npc.mainHandItem.damageValue = npc.mainHandItem.maxDamage - 1
        till(test, npc, next)
        test.assertBlockPresent(Blocks.FARMLAND, next)
        test.assertTrue(npc.mainHandItem.isEmpty, "The last use must break the hoe")
        test.succeed()
    }

    @GameTest(template = "builder_arena")
    fun tillRequiresWoodenHoeExposedGrassAndReach(test: GameTestHelper) {
        val npc = farmer(test)
        npc.setItemInHand(InteractionHand.MAIN_HAND, ItemStack(Items.STONE_HOE))
        refused(test, npc, target)
        npc.setItemInHand(InteractionHand.MAIN_HAND, ItemStack(Items.WOODEN_HOE))
        test.setBlock(target, Blocks.DIRT)
        refused(test, npc, target)
        test.setBlock(target, Blocks.GRASS_BLOCK)
        test.setBlock(target.above(), Blocks.WATER)
        refused(test, npc, target)
        test.setBlock(target.above(), Blocks.AIR)
        val far = spawn.east(7).below()
        test.setBlock(far, Blocks.GRASS_BLOCK)
        refused(test, npc, far)
        val hidden = spawn.east(3).below()
        test.setBlock(hidden, Blocks.GRASS_BLOCK)
        for (y in 0..2) test.setBlock(spawn.east().above(y), Blocks.GLASS)
        refused(test, npc, hidden)
        test.assertTrue(!npc.swinging, "Rejected requests must not swing")
        test.succeed()
    }

    @GameTest(template = "builder_arena")
    fun tillHonorsMobGriefingAndPlacementVeto(test: GameTestHelper) {
        val npc = farmer(test)
        val rule = test.level.gameRules.getRule(GameRules.RULE_MOBGRIEFING)
        val original = rule.get()
        try {
            rule.set(false, test.level.server)
            refused(test, npc, target)
        } finally {
            rule.set(original, test.level.server)
        }

        var vetoed = false
        val veto = Consumer<BlockEvent.EntityPlaceEvent> { event ->
            if (event.pos == test.absolutePos(target) && event.placedBlock.`is`(Blocks.FARMLAND)) {
                vetoed = true
                event.isCanceled = true
            }
        }
        NeoForge.EVENT_BUS.addListener(BlockEvent.EntityPlaceEvent::class.java, veto)
        try {
            refused(test, npc, target)
        } finally {
            NeoForge.EVENT_BUS.unregister(veto)
        }
        test.assertTrue(vetoed && !npc.swinging, "The placement event must be cancellable before NPC swing and wear")
        till(test, npc, target)
        test.assertBlockPresent(Blocks.FARMLAND, target)
        test.succeed()
    }

    private fun farmer(test: GameTestHelper): GlbNpc {
        test.setBlock(target, Blocks.GRASS_BLOCK)
        val npc = test.spawn(GlbRenderContent.GLB_NPC.get(), spawn)
        npc.setItemInHand(InteractionHand.MAIN_HAND, ItemStack(Items.WOODEN_HOE))
        return npc
    }

    private fun till(test: GameTestHelper, npc: GlbNpc, pos: BlockPos): JsonObject {
        val p = test.absolutePos(pos)
        val args = JsonObject().apply { add("point", JsonArray().apply { add(p.x); add(p.y); add(p.z) }) }
        return NpcItems.call(npc, "till", args).asJsonObject
    }

    private fun refused(test: GameTestHelper, npc: GlbNpc, pos: BlockPos) {
        val held = npc.mainHandItem.copy()
        val before = test.getBlockState(pos)
        val error = runCatching { till(test, npc, pos) }.exceptionOrNull()
        test.assertTrue(error is IllegalStateException, "Expected till to refuse $pos; got $error")
        test.assertTrue(test.getBlockState(pos) == before && ItemStack.matches(held, npc.mainHandItem),
            "Rejected till changed the target or charged durability at $pos")
    }
}
