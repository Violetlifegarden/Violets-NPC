package com.huashanlunjian.glbrender

import com.huashanlunjian.glbrender.net.transport.NpcEditSessions
import com.huashanlunjian.glbrender.npc.GlbModels
import com.huashanlunjian.glbrender.npc.GlbNpc
import com.huashanlunjian.glbrender.npc.GlbNpcMenu
import com.huashanlunjian.glbrender.npc.combat.NpcRespawnClock
import com.huashanlunjian.glbrender.npc.event.NpcEventBus
import com.huashanlunjian.glbrender.npc.net.GlbRenderNetwork
import com.huashanlunjian.glbrender.npc.remote.NpcRemoteServer
import com.huashanlunjian.glbrender.npc.script.GlbNpcScripts
import com.huashanlunjian.glbrender.npc.world.GlbNpcWorldEvents
import com.huashanlunjian.glbrender.stage.service.StageWorld
import net.minecraft.commands.Commands
import net.minecraft.core.registries.Registries
import net.minecraft.network.chat.Component
import net.minecraft.server.level.ServerLevel
import net.minecraft.server.level.ServerPlayer
import net.minecraft.world.entity.EntityType
import net.minecraft.world.entity.MobCategory
import net.minecraft.world.inventory.MenuType
import net.minecraft.world.item.Item
import kotlin.math.PI
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin
import net.neoforged.bus.api.EventPriority
import net.neoforged.bus.api.IEventBus
import net.neoforged.neoforge.common.DeferredSpawnEggItem
import net.neoforged.neoforge.common.NeoForge
import net.neoforged.neoforge.common.extensions.IMenuTypeExtension
import net.neoforged.neoforge.event.RegisterCommandsEvent
import net.neoforged.neoforge.event.entity.EntityAttributeCreationEvent
import net.neoforged.neoforge.event.entity.living.LivingChangeTargetEvent
import net.neoforged.neoforge.event.entity.player.PlayerEvent
import net.neoforged.neoforge.event.server.ServerStartedEvent
import net.neoforged.neoforge.event.server.ServerStoppingEvent
import net.neoforged.neoforge.event.tick.LevelTickEvent
import net.neoforged.neoforge.event.tick.ServerTickEvent
import net.neoforged.neoforge.registries.DeferredHolder
import net.neoforged.neoforge.registries.DeferredRegister
import java.util.function.Consumer
import java.util.function.Supplier

/**
 * Server-safe registrations: the [GlbNpc] entity type, its attribute supplier, and its spawn egg. These must run on
 * BOTH dists (a dedicated server needs the entity + item + attributes), so [register] is called unconditionally from
 * the mod constructor. The client-only renderer + creative-tab wiring lives in
 * [com.huashanlunjian.glbrender.client.npc.GlbNpcClient].
 */
object GlbRenderContent {
    private val ENTITY_TYPES = DeferredRegister.create(Registries.ENTITY_TYPE, GlbRenderMod.MOD_ID)
    private val ITEMS = DeferredRegister.create(Registries.ITEM, GlbRenderMod.MOD_ID)
    private val MENU_TYPES = DeferredRegister.create(Registries.MENU, GlbRenderMod.MOD_ID)

    val GLB_NPC: DeferredHolder<EntityType<*>, EntityType<GlbNpc>> =
        ENTITY_TYPES.register(
            "glb_npc",
            Supplier {
                EntityType.Builder.of({ type, level -> GlbNpc(type, level) }, MobCategory.CREATURE)
                    .sized(0.6f, 1.8f)
                    .build("glb_npc")
            },
        )

    val GLB_NPC_SPAWN_EGG: DeferredHolder<Item, DeferredSpawnEggItem> =
        ITEMS.register(
            "glb_npc_spawn_egg",
            Supplier { DeferredSpawnEggItem(GLB_NPC, 0x2B7F8F, 0xF0A0C0, Item.Properties()) },
        )

    /** The NPC editor menu type. The client factory reads the entity id from the open-screen extra data. */
    val GLB_NPC_MENU: DeferredHolder<MenuType<*>, MenuType<GlbNpcMenu>> =
        MENU_TYPES.register(
            "glb_npc_editor",
            Supplier {
                IMenuTypeExtension.create { windowId, inv, data -> GlbNpcMenu.client(windowId, inv, data.readInt()) }
            },
        )

    fun register(bus: IEventBus) {
        // Install the demo and register local NPC models on both dists before either side queries them.
        GlbModels.load()

        ENTITY_TYPES.register(bus)
        ITEMS.register(bus)
        MENU_TYPES.register(bus)
        // Editor C2S payloads are common (a dedicated server receives them too), so register on the mod bus unconditionally.
        GlbRenderNetwork.register(bus)
        bus.addListener(
            EventPriority.NORMAL,
            EntityAttributeCreationEvent::class.java,
            Consumer { event -> event.put(GLB_NPC.get(), GlbNpc.attributes().build()) },
        )
        // The world-level tables (factions/dialogs/linked names/transport) live in no entity, so each player gets the
        // full snapshot on join; later edits are broadcast from the section-replacement handler.
        NeoForge.EVENT_BUS.addListener(
            EventPriority.NORMAL,
            PlayerEvent.PlayerLoggedInEvent::class.java,
            Consumer { event -> (event.entity as? ServerPlayer)?.let(GlbNpcWorldEvents::syncTo) },
        )
        // Reclaim server-side editing sessions automatically if a player disconnects or changes dimension.
        NeoForge.EVENT_BUS.addListener(
            EventPriority.NORMAL,
            PlayerEvent.PlayerLoggedOutEvent::class.java,
            Consumer { event -> NpcEditSessions.onPlayerLogout(event.entity) },
        )
        NeoForge.EVENT_BUS.addListener(
            EventPriority.NORMAL,
            PlayerEvent.PlayerChangedDimensionEvent::class.java,
            Consumer { event ->
                val player = event.entity as? ServerPlayer ?: return@Consumer
                NpcEditSessions.onPlayerChangeDimension(player, event.to.location().toString())
            },
        )
        // Wire the staging domain cast/timers first, then the scripting subsystem onto the NPC event bus.
        NpcEventBus.register(StageWorld.npcEventListener)
        NpcEventBus.register(GlbNpcScripts.listener)
        // Scripts live on the server only; the directory is read once the world exists, and the command re-reads it.
        NeoForge.EVENT_BUS.addListener(
            EventPriority.NORMAL,
            ServerStartedEvent::class.java,
            Consumer { event ->
                GlbNpcScripts.reload()
                NpcRemoteServer.start(event.server)
            },
        )
        NeoForge.EVENT_BUS.addListener(
            EventPriority.NORMAL,
            ServerStoppingEvent::class.java,
            Consumer { event -> NpcRemoteServer.stop(event.server) },
        )
        // Scene timelines tick once per server tick; a script's per-NPC tick events cannot serve as one shared clock.
        NeoForge.EVENT_BUS.addListener(
            EventPriority.NORMAL,
            ServerTickEvent.Post::class.java,
            Consumer { event ->
                GlbNpcScripts.serverTick()
                NpcRemoteServer.tick(event.server)
            },
        )
        // Per-dimension monotonic game-tick clock for NPC respawns (survives chunk unload & doDaylightCycle=false).
        NeoForge.EVENT_BUS.addListener(
            EventPriority.NORMAL,
            LevelTickEvent.Post::class.java,
            Consumer { event ->
                val serverLevel = event.level as? ServerLevel ?: return@Consumer
                NpcRespawnClock.onLevelTickPost(serverLevel)
            },
        )
        // Enforce Untargetable (against all mobs) and PursuitLimit / disengage lockout on GlbNpc attackers.
        NeoForge.EVENT_BUS.addListener(
            EventPriority.LOWEST,
            LivingChangeTargetEvent::class.java,
            Consumer { event ->
                val nextTarget = event.newAboutToBeSetTarget ?: return@Consumer
                if (nextTarget is GlbNpc && nextTarget.combat.isUntargetable()) {
                    event.isCanceled = true
                    return@Consumer
                }
                val attacker = event.entity as? GlbNpc ?: return@Consumer
                if (attacker.movement.isMovementPaused() || !attacker.combat.canAcquireTarget(nextTarget)) {
                    event.isCanceled = true
                }
            },
        )
        NeoForge.EVENT_BUS.addListener(
            EventPriority.NORMAL,
            RegisterCommandsEvent::class.java,
            Consumer { event ->
                event.dispatcher.register(
                    Commands.literal("glbrender")
                        .requires { source -> source.hasPermission(2) }
                        .then(
                            Commands.literal("script")
                                .then(
                                    Commands.literal("reload").executes { context ->
                                        val count = GlbNpcScripts.reload()
                                        context.source.sendSuccess(
                                            { Component.literal("glbrender: $count script(s) loaded") },
                                            true,
                                        )
                                        count
                                    },
                                ),
                        )
                        .then(
                            Commands.literal("stage")
                                .then(
                                    Commands.literal("spawn_ai_pack").executes { context ->
                                        val player = context.source.playerOrException
                                        val spawned = spawnAiPackStage(player)
                                        context.source.sendSuccess(
                                            { Component.literal("glbrender: spawned $spawned AI-pack stage actor(s). Right-click 克妹 or 小柴 to start ai_summit!") },
                                            true,
                                        )
                                        spawned
                                    },
                                )
                                .then(
                                    Commands.literal("clear_ai_pack").executes { context ->
                                        val removed = clearAiPackStage(context.source.level)
                                        context.source.sendSuccess(
                                            { Component.literal("glbrender: removed $removed AI-pack stage actor(s)") },
                                            true,
                                        )
                                        removed
                                    },
                                )
                                .then(
                                    Commands.literal("spawn_brawl").executes { context ->
                                        val player = context.source.playerOrException
                                        val spawned = spawnBrawlStage(player)
                                        context.source.sendSuccess(
                                            { Component.literal("glbrender: spawned $spawned brawl fighter(s). Right-click 千早爱音 or 丰川祥子 to start ai_brawl!") },
                                            true,
                                        )
                                        spawned
                                    },
                                )
                                .then(
                                    Commands.literal("clear_brawl").executes { context ->
                                        val removed = clearBrawlStage(context.source.level)
                                        context.source.sendSuccess(
                                            { Component.literal("glbrender: removed $removed brawl fighter(s)") },
                                            true,
                                        )
                                        removed
                                    },
                                ),
                        ),
                )
            },
        )
    }

    private const val AI_PACK_STAGE_TAG = "glbrender_ai_pack_stage"
    private const val BRAWL_STAGE_TAG = "glbrender_brawl_stage"

    private data class StageMember(val modelId: String, val displayName: String)

    private val AI_PACK_BACK_ROW = listOf(
        StageMember("ai_deepseek_v7", "DeepSeek V7"),
        StageMember("ai_claude_v3", "Claude V3"),
        StageMember("ai_gpt_v2", "GPT V2"),
        StageMember("ai_gemini_v2", "Gemini V2"),
        StageMember("ai_glm_v1", "GLM V1"),
        StageMember("ai_grok_v1", "Grok V1"),
        StageMember("ai_qwen_v1", "Qwen V1"),
        StageMember("ai_kimi_v1", "Kimi V1"),
    )

    private val AI_PACK_MID_ROW = listOf(
        StageMember("ai_minimax_v2", "MiniMax V2"),
        StageMember("ai_doubao_v2", "豆包 V2"),
        StageMember("ai_chatgpt_adult", "ChatGPT成年"),
        StageMember("ai_claude_adult", "Claude成年"),
        StageMember("ai_deepseek_4k", "DeepSeek 4K"),
        StageMember("ai_dafeiyu", "大肥鱼"),
    )

    private val AI_PACK_LEADS = listOf(
        StageMember("ai_kemei", "克妹"),
        StageMember("ai_xiaochai", "小柴"),
    )

    /**
     * The seven rigged models that bind the shared 25-clip combat library (`arms.glb`): all of them carry
     * `attack / block / dodge / stagger / death / fight_stance`, which is exactly what `ai_brawl` needs.
     * `ai_kemei` and `ai_xiaochai` are deliberately absent — their `OwnOrLibrary` policy keeps their own 12
     * social clips, so they have no combat vocabulary and would log a missing-clip warning in a brawl.
     */
    private val BRAWL_FIGHTERS = listOf(
        StageMember("anon1", "千早爱音"),
        StageMember("saki", "丰川祥子"),
        StageMember("soyo", "长崎素世"),
        StageMember("mutsumi", "若叶睦"),
        StageMember("ai_deepseek_v7", "DeepSeek V7"),
        StageMember("ai_deepseek_4k", "DeepSeek 4K"),
        StageMember("ai_dafeiyu", "大肥鱼"),
    )

    /** Ring centre offset from the stage origin (the origin itself is 8 blocks ahead of the player). */
    private const val BRAWL_CENTER_FORWARD = -3.5
    private const val BRAWL_RING_RADIUS = 2.0

    private fun spawnBrawlStage(player: ServerPlayer): Int {
        val level = player.serverLevel()
        clearBrawlStage(level)

        val yawRad = player.yRot * PI / 180.0
        val fx = -sin(yawRad)
        val fz = cos(yawRad)
        val sx = -cos(yawRad)
        val sz = -sin(yawRad)
        // Same stage origin as examples/scripts/shared/scene.js so ai_brawl's ring maths line up.
        val originX = player.x + fx * 8.0
        val originZ = player.z + fz * 8.0
        val groundY = player.y

        var count = 0
        BRAWL_FIGHTERS.forEachIndexed { idx, member ->
            val angle = 2.0 * PI * idx / BRAWL_FIGHTERS.size
            // Ring centre sits 4.5 blocks in front of the player (origin is 8), radius 2 — matches
            // RING_CENTER_FORWARD / RING_RADIUS in examples/scripts/ai_brawl.js so they start in melee range.
            val forward = BRAWL_CENTER_FORWARD + cos(angle) * BRAWL_RING_RADIUS
            val side = sin(angle) * BRAWL_RING_RADIUS
            val px = originX + fx * forward + sx * side
            val pz = originZ + fz * forward + sz * side
            val centreX = originX + fx * BRAWL_CENTER_FORWARD
            val centreZ = originZ + fz * BRAWL_CENTER_FORWARD
            // Face the ring centre: same atan2 convention as StageActor.facePoint.
            val yaw = (atan2(-(centreX - px), centreZ - pz) * 180.0 / PI).toFloat()
            val npc = GLB_NPC.get().create(level) ?: return@forEachIndexed
            npc.moveTo(px, groundY, pz, yaw, 0f)
            npc.yBodyRot = yaw
            npc.yHeadRot = yaw
            npc.modelId = member.modelId
            npc.customName = Component.literal(member.displayName)
            npc.isCustomNameVisible = true
            npc.data.updateAi { it.copy(wander = false) }
            npc.applyAi()
            npc.addTag(BRAWL_STAGE_TAG)
            if (!level.addFreshEntity(npc)) return@forEachIndexed
            StageWorld.cast.register(npc)
            count++
        }
        return count
    }

    private fun clearBrawlStage(level: ServerLevel): Int {
        val targets = level.getEntities(GLB_NPC.get()) { it.tags.contains(BRAWL_STAGE_TAG) }
        for (npc in targets) {
            StageWorld.cast.unregister(npc)
            npc.discard()
        }
        return targets.size
    }

    private fun spawnAiPackStage(player: ServerPlayer): Int {
        val level = player.serverLevel()
        clearAiPackStage(level)

        val yawRad = player.yRot * PI / 180.0
        val fx = -sin(yawRad)
        val fz = cos(yawRad)
        val sx = -cos(yawRad)
        val sz = -sin(yawRad)
        // Aligns with examples/scripts/shared/scene.js stage origin so the 14 guests form the backdrop behind the leads.
        val originX = player.x + fx * 8.0
        val originZ = player.z + fz * 8.0
        val groundY = player.y
        val focalX = originX + sx * 2.5
        val focalZ = originZ + sz * 2.5

        fun place(member: StageMember, forward: Double, side: Double, lookX: Double, lookZ: Double): Boolean {
            val npc = GLB_NPC.get().create(level) ?: return false
            val px = originX + fx * forward + sx * side
            val pz = originZ + fz * forward + sz * side
            val yaw = (atan2(-(lookX - px), lookZ - pz) * 180.0 / PI).toFloat()
            npc.moveTo(px, groundY, pz, yaw, 0f)
            npc.yBodyRot = yaw
            npc.yHeadRot = yaw
            npc.modelId = member.modelId
            npc.customName = Component.literal(member.displayName)
            npc.isCustomNameVisible = true
            npc.data.updateAi { it.copy(wander = false) }
            npc.applyAi()
            npc.addTag(AI_PACK_STAGE_TAG)
            if (!level.addFreshEntity(npc)) return false
            StageWorld.cast.register(npc)
            return true
        }

        var count = 0
        AI_PACK_BACK_ROW.forEachIndexed { idx, member ->
            val t = idx.toDouble() / (AI_PACK_BACK_ROW.size - 1)
            val angle = -0.38 * PI + t * 0.76 * PI
            val forward = sin(angle) * 6.8
            val side = -cos(angle) * 4.2 - 3.6
            if (place(member, forward, side, focalX, focalZ)) count++
        }
        AI_PACK_MID_ROW.forEachIndexed { idx, member ->
            val t = idx.toDouble() / (AI_PACK_MID_ROW.size - 1)
            val angle = -0.32 * PI + t * 0.64 * PI
            val forward = sin(angle) * 5.0
            val side = -cos(angle) * 2.6 - 2.2
            if (place(member, forward, side, focalX, focalZ)) count++
        }
        val leadAX = originX - fx * 1.2
        val leadAZ = originZ - fz * 1.2
        val leadBX = originX + fx * 1.2
        val leadBZ = originZ + fz * 1.2
        if (place(AI_PACK_LEADS[0], -1.2, 0.0, leadBX, leadBZ)) count++
        if (place(AI_PACK_LEADS[1], 1.2, 0.0, leadAX, leadAZ)) count++
        return count
    }

    private fun clearAiPackStage(level: ServerLevel): Int {
        val targets = level.getEntities(GLB_NPC.get()) { it.tags.contains(AI_PACK_STAGE_TAG) }
        for (npc in targets) {
            StageWorld.cast.unregister(npc)
            npc.discard()
        }
        return targets.size
    }
}
