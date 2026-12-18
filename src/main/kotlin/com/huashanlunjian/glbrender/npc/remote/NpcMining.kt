package com.huashanlunjian.glbrender.npc.remote

import com.google.gson.JsonNull
import com.google.gson.JsonObject
import com.google.gson.JsonPrimitive
import com.huashanlunjian.glbrender.npc.GlbNpc
import com.mojang.authlib.GameProfile
import net.minecraft.core.BlockPos
import net.minecraft.core.Direction
import net.minecraft.server.level.ServerLevel
import net.minecraft.world.InteractionHand
import net.minecraft.world.item.ItemStack
import net.minecraft.world.level.GameType
import net.minecraft.world.level.block.GameMasterBlock
import net.minecraft.world.level.block.state.BlockState
import net.neoforged.neoforge.common.util.FakePlayer
import net.neoforged.neoforge.event.EventHooks
import java.util.UUID
import java.util.concurrent.CancellationException
import java.util.concurrent.TimeoutException
import kotlin.math.ceil

/** The proxy only supplies Player-required survival checks and the final NeoForge break event. */
internal class NpcMining(private val npc: GlbNpc) {
    private val level = npc.level() as ServerLevel
    private val proxy by lazy {
        val id = UUID.nameUUIDFromBytes("glbrender:npc:${npc.uuid}".toByteArray())
        FakePlayer(level, GameProfile(id, "[VioletNPC]"))
    }
    private class Dig(val pos: BlockPos, val state: BlockState, val tool: ItemStack)
    private var task: Dig? = null
    val target get() = task?.pos

    fun stop() {
        val previous = task ?: return
        task = null
        level.destroyBlockProgress(npc.id, previous.pos, -1)
    }

    private fun progress(pos: BlockPos, face: Direction?): Float {
        if (!level.isInWorldBounds(pos) || !level.worldBorder.isWithinBounds(pos) || !level.isLoaded(pos) ||
            npc.isUsingItem || !npc.onGround() || npc.isInWater || !NpcWorld.reachable(npc, pos, face)) return 0f
        val state = level.getBlockState(pos)
        if (state.isAir || state.hasBlockEntity() || !state.fluidState.isEmpty || state.block is GameMasterBlock ||
            state.getDestroySpeed(level, pos) < 0f || !EventHooks.canEntityGrief(level, npc)) return 0f
        proxy.moveTo(npc.x, npc.y, npc.z, npc.yRot, npc.xRot)
        proxy.setOnGround(true)
        proxy.setItemInHand(InteractionHand.MAIN_HAND, npc.mainHandItem.copy())
        if (proxy.gameMode.gameModeForPlayer != GameType.SURVIVAL || !level.mayInteract(proxy, pos) ||
            !proxy.mainHandItem.item.canAttackBlock(state, level, pos, proxy) || !state.canHarvestBlock(level, pos, proxy)) return 0f
        return state.getDestroyProgress(proxy, level, pos).coerceIn(0f, 1f)
    }

    fun call(method: String, args: JsonObject): BotResult {
        if (method == "stopDigging") { stop(); return BotResult.Now() }
        val pos = BlockPos.containing(args.vec("block"))
        val face = if (args.has("digFace")) NpcItems.face(args, "digFace") else null
        val rate = progress(pos, face)
        val duration = if (rate > 0f) ceil(1f / rate).toInt() else 0
        if (method == "canDigBlock") return BotResult.Now(JsonPrimitive(duration > 0))
        if (method == "digTime") return BotResult.Now(if (duration == 0) JsonNull.INSTANCE else JsonPrimitive(duration * 50L))
        check(duration > 0) { "Block unavailable, protected, out of reach or unsuitable for the held tool" }
        val limit = args.int("timeoutTicks", minOf(duration, 71900) + 100)
        require(limit in 1..72000) { "timeoutTicks must be 1..72000" }
        stop()
        val job = Dig(pos, level.getBlockState(pos), npc.mainHandItem.copy())
        task = job
        var ticks = 0
        return BotResult.Later(limit) {
            if (task !== job) throw CancellationException("Dig stopped")
            try {
                check(ItemStack.matches(job.tool, npc.mainHandItem) && progress(pos, face) > 0f && level.getBlockState(pos) == job.state) {
                    "Tool, reach, permission or block changed during digging"
                }
                if (ticks++ % 5 == 0) npc.swing(InteractionHand.MAIN_HAND, true)
                if (ticks < duration) {
                    if (ticks >= limit) throw TimeoutException("Dig timed out")
                    level.destroyBlockProgress(npc.id, pos, (10L * ticks / duration).toInt())
                    null
                } else {
                    stop()
                    // Use the actual stack while committing so durability, breakage and enchantments apply once.
                    proxy.setItemInHand(InteractionHand.MAIN_HAND, npc.mainHandItem)
                    try {
                        check(proxy.gameMode.destroyBlock(pos) && level.getBlockState(pos) != job.state) { "Block break denied" }
                    } finally {
                        proxy.setItemInHand(InteractionHand.MAIN_HAND, ItemStack.EMPTY)
                    }
                    JsonNull.INSTANCE
                }
            } catch (e: Exception) {
                stop()
                throw e
            }
        }
    }

    companion object {
        val methods = setOf("dig", "canDigBlock", "digTime", "stopDigging")
    }
}
