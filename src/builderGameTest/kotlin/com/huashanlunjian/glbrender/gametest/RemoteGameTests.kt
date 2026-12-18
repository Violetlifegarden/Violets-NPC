package com.huashanlunjian.glbrender.gametest

import com.google.gson.JsonObject
import com.huashanlunjian.glbrender.GlbRenderContent
import com.huashanlunjian.glbrender.npc.control.ControlChannel
import com.huashanlunjian.glbrender.npc.control.ControlPriority
import com.huashanlunjian.glbrender.npc.remote.NpcItems
import com.huashanlunjian.glbrender.npc.script.GlbNpcScripts
import com.huashanlunjian.glbrender.npc.script.GlbScriptCast
import net.minecraft.core.BlockPos
import net.minecraft.gametest.framework.GameTest
import net.minecraft.gametest.framework.GameTestHelper
import net.minecraft.network.chat.Component
import net.minecraft.world.item.ItemStack
import net.minecraft.world.item.Items
import net.minecraft.world.level.block.Blocks
import net.neoforged.neoforge.gametest.GameTestHolder
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate

@GameTestHolder("glbrender_builder_tests")
@PrefixGameTestTemplate(false)
class RemoteGameTests {
    @GameTest(template = "builder_arena", timeoutTicks = 1200)
    fun pythonControl(test: GameTestHelper) {
        val npc = test.spawn(GlbRenderContent.GLB_NPC.get(), BlockPos(4, 2, 5))
        npc.data.updateAi { it.copy(wander = false, ai = it.ai.copy(returnToStart = false)) }
        npc.storage.setItem(1, ItemStack(Items.DIRT, 3))
        val equip = JsonObject().apply { addProperty("slot", 7) }
        NpcItems.call(npc, "equip", equip)
        test.assertTrue(npc.mainHandItem.count == 3 && npc.storage.getItem(1).isEmpty, "Equip duplicated material")
        NpcItems.call(npc, "unequip", JsonObject())
        test.assertTrue(npc.mainHandItem.isEmpty && npc.storage.getItem(1).count == 3, "Unequip lost material")
        if (!java.lang.Boolean.getBoolean("glbrender.npc.test")) {
            test.succeed()
            return
        }
        npc.customName = Component.literal("Python control fixture")
        val selected = System.getProperty("glbrender.npc.test.selected")
        val excluded = System.getProperty("glbrender.npc.test.excluded")
        npc.data.updateScript { it.copy(
            nameId = "quarry_01", worldScriptId = selected, pythonScriptId = "miner", enabled = true,
            source = """
                var reported = false;
                function cue(e) { print('inline:' + e.getId()); }
                function tick(e) {
                    var actor = e.getNpc();
                    if (!reported && actor.getActivePythonScriptId() == 'miner') {
                        var found = cast.byNameId(actor.getNameId());
                        if (found.getUuid() != actor.getUuid() || found.getPythonScriptId() != 'miner'
                            || found.getWorldScriptId() != '$selected' || cast.byNameId('duplicate') != null)
                            throw new Error('Wrong script identity');
                        reported = true;
                        print('verified:' + actor.getNameId());
                    }
                }
            """.trimIndent(),
        ) }
        val other = test.spawn(GlbRenderContent.GLB_NPC.get(), BlockPos(9, 2, 5))
        other.customName = npc.customName
        other.data.updateScript { it.copy(nameId = "quarry_02") }
        other.data.updateAi { it.copy(wander = false, ai = it.ai.copy(returnToStart = false)) }
        val clones = listOf("miner", "guide").mapIndexed { index, profile ->
            test.spawn(GlbRenderContent.GLB_NPC.get(), BlockPos(8 + index, 2, 9)).also { clone ->
                clone.data.updateAi { it.copy(wander = false) }
                clone.data.updateScript { it.copy(nameId = "duplicate", pythonScriptId = profile, worldScriptId = excluded) }
            }
        }
        val target = BlockPos(6, 2, 5)
        test.setBlock(target.below(), Blocks.STONE)
        val grass = BlockPos(4, 1, 6)
        test.setBlock(grass, Blocks.GRASS_BLOCK)
        test.setBlock(BlockPos(4, 2, 3), Blocks.OAK_LOG)
        test.setBlock(BlockPos(2, 2, 5), Blocks.CRAFTING_TABLE)
        npc.storage.setItem(3, ItemStack(Items.WOODEN_AXE))
        npc.storage.setItem(4, ItemStack(Items.OAK_LOG))
        var sceneTookOver = false
        test.onEachTick {
            if (clones.first().isShiftKeyDown && clones.first().pythonScriptId == "miner") {
                clones.first().data.updateScript { it.copy(pythonScriptId = "retired", worldScriptId = selected) }
            }
            if (!sceneTookOver && other.isShiftKeyDown) {
                other.controls.locomotion.hold(ControlPriority.SCRIPT)
                sceneTookOver = true
            }
        }
        test.succeedWhen {
            test.assertBlockPresent(Blocks.DIRT, target)
            test.assertBlockPresent(Blocks.FARMLAND, grass)
            test.assertBlockPresent(Blocks.AIR, BlockPos(4, 2, 3))
            test.assertTrue(npc.storage.getItem(2).count == 2 && npc.mainHandItem.isEmpty, "Waiting for the Python inventory check")
            test.assertTrue(GlbScriptCast().byNameId("duplicate") == null, "JS must not choose an arbitrary clone")
            val snapshot = GlbNpcScripts.snapshot(npc)
            test.assertTrue(!snapshot.errored && "verified:quarry_01" in snapshot.ownLines, "Inline JS identity check failed")
            test.assertTrue(snapshot.world.map { it.name } == listOf(selected), "Wrong JS console selection")
            val world = GlbNpcScripts.snapshot(other).world.associateBy { it.name }
            val selectedLog = world.getValue(selected).lines
            val excludedLog = world.getValue(excluded).lines
            test.assertTrue(snapshot.ownLines.count { it == "inline:take_01" } == 1 &&
                selectedLog.count { it == "take_01:quarry_01" } == 1, "Missing or duplicated Python storyboard cue")
            test.assertTrue("init:quarry_01" in selectedLog && "tick:quarry_01" in selectedLog &&
                "init:duplicate" in selectedLog && "init:quarry_02" in selectedLog && "init:quarry_02" in excludedLog &&
                excludedLog.none { it.endsWith(":quarry_01") }, "World script routing or reinitialization failed")
            test.assertTrue((clones + npc + other).all { it.activePythonScriptId == null }, "Stale controller after release")
            val arb = other.controls.arbitrator
            test.assertTrue(!npc.controls.movementClaimed && !npc.controls.headClaimed && sceneTookOver &&
                arb.ownerPriority(ControlChannel.MOVEMENT) == ControlPriority.SCRIPT &&
                !arb.hasLease(ControlChannel.MOVEMENT, ControlPriority.EXTERNAL), "Python must release without clearing the scene")
        }
    }
}
