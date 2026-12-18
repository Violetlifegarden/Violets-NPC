package com.huashanlunjian.glbrender.npc.remote

import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.huashanlunjian.glbrender.npc.GlbNpc
import com.mojang.authlib.GameProfile
import net.minecraft.core.BlockPos
import net.minecraft.core.Direction
import net.minecraft.server.level.ServerLevel
import net.minecraft.world.InteractionHand
import net.minecraft.world.entity.EquipmentSlot
import net.minecraft.world.item.ItemStack
import net.minecraft.world.item.Items
import net.minecraft.world.level.GameType
import net.minecraft.world.level.block.Blocks
import net.minecraft.world.phys.BlockHitResult
import net.neoforged.neoforge.common.util.FakePlayer
import net.neoforged.neoforge.event.EventHooks
import java.util.UUID

/** A single survival hoe interaction, not a general remote right-click. */
internal object NpcTilling {
    fun till(npc: GlbNpc, args: JsonObject): JsonElement {
        val level = npc.level() as ServerLevel // NpcItems checks the logical server and thread.
        val pos = BlockPos.containing(args.vec("point"))
        val held = npc.mainHandItem.copy()
        check(!npc.isUsingItem && held.`is`(Items.WOODEN_HOE) && held.count == 1 &&
            held.isDamageableItem && held.damageValue < held.maxDamage) { "Hold a usable wooden hoe in the main hand" }
        check(level.isInWorldBounds(pos) && level.isInWorldBounds(pos.above()) && level.worldBorder.isWithinBounds(pos) &&
            level.isLoaded(pos) && NpcWorld.reachable(npc, pos, Direction.UP)) { "Grass block top unavailable or out of reach" }
        check(level.getBlockState(pos).`is`(Blocks.GRASS_BLOCK) && level.isEmptyBlock(pos.above())) {
            "Tilling requires a grass block with air above"
        }
        check(!level.captureBlockSnapshots && !level.restoringBlockSnapshots && level.capturedBlockSnapshots.isEmpty() &&
            level.hasChunksAt(pos.offset(-1, 0, -1), pos.offset(1, 0, 1)) && EventHooks.canEntityGrief(level, npc)) {
            "NPC tilling unavailable or denied"
        }

        val id = UUID.nameUUIDFromBytes("glbrender:npc:${npc.uuid}".toByteArray())
        val proxy = FakePlayer(level, GameProfile(id, "[VioletNPC]"))
        proxy.moveTo(npc.x, npc.y, npc.z, npc.yRot, npc.xRot)
        proxy.setOnGround(npc.onGround())
        val hand = InteractionHand.MAIN_HAND
        val tool = held.copy()
        proxy.setItemInHand(hand, tool)
        check(proxy.gameMode.gameModeForPlayer == GameType.SURVIVAL && level.mayInteract(proxy, pos)) { "Tilling denied" }

        // The server runs right-click, HoeItem.useOn (sound, game event and wear) and NeoForge
        // placement protection. Commit the copy's wear only after any veto/rollback has finished.
        val hit = BlockHitResult(pos.above().bottomCenter, Direction.UP, pos, false)
        val result = proxy.gameMode.useItemOn(proxy, level, tool, hand, hit)
        check(result.consumesAction() && level.getBlockState(pos).`is`(Blocks.FARMLAND)) { "Tilling failed or was denied" }
        check(npc.isAlive && !npc.isUsingItem && ItemStack.matches(npc.mainHandItem, held)) { "NPC tool changed while tilling" }
        if (tool.isEmpty) {
            npc.onEquippedItemBroken(Items.WOODEN_HOE, EquipmentSlot.MAINHAND)
            npc.setItemInHand(hand, ItemStack.EMPTY)
        } else {
            npc.mainHandItem.damageValue = tool.damageValue
        }
        npc.lookControl.setLookAt(hit.location.x, hit.location.y, hit.location.z)
        npc.swing(hand, true)
        return NpcWorld.call(npc, "blockAt", args)
    }
}
