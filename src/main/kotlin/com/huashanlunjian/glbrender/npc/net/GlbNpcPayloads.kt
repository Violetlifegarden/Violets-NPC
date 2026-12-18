package com.huashanlunjian.glbrender.npc.net

import com.huashanlunjian.glbrender.net.transport.GlbPayloadRegistry
import com.huashanlunjian.glbrender.net.transport.PayloadRegistry
import com.huashanlunjian.glbrender.net.transport.ServerPacketGuards
import com.huashanlunjian.glbrender.npc.GlbModels
import com.huashanlunjian.glbrender.npc.GlbNpc
import com.huashanlunjian.glbrender.npc.GlbNpcAdvanced
import com.huashanlunjian.glbrender.npc.GlbNpcAi
import com.huashanlunjian.glbrender.npc.GlbNpcStats
import com.huashanlunjian.glbrender.npc.data.NpcClipData
import com.huashanlunjian.glbrender.npc.data.NpcLootProfile
import com.huashanlunjian.glbrender.npc.data.NpcScriptData
import com.huashanlunjian.glbrender.npc.script.GlbNpcScripts
import com.huashanlunjian.glbrender.stage.service.StageWorld
import com.mojang.logging.LogUtils
import net.minecraft.nbt.CompoundTag
import net.minecraft.network.RegistryFriendlyByteBuf
import net.minecraft.network.chat.Component
import net.minecraft.network.codec.ByteBufCodecs
import net.minecraft.network.codec.StreamCodec
import net.minecraft.network.protocol.common.custom.CustomPacketPayload
import net.minecraft.resources.ResourceLocation
import net.neoforged.bus.api.IEventBus
import net.neoforged.neoforge.network.handling.IPayloadContext

/**
 * Client->server edit packets for the NPC editor. They deliberately carry only an entity id plus the new values; the
 * server re-resolves the entity, verifies the editing session via [ServerPacketGuards.withEditSession], revalidates
 * values through each N0 domain model, and applies them to [GlbNpc.data]. Because config fields are backed by
 * `SynchedEntityData`, applying them server-side auto-replicates to every tracking client.
 */

/** Sets which registered GLB model an NPC renders as. Empty [modelId] means "use the registry default". */
data class SetModelPacket(val entityId: Int, val modelId: String) : CustomPacketPayload {
    override fun type(): CustomPacketPayload.Type<out CustomPacketPayload> = TYPE

    companion object {
        val TYPE: CustomPacketPayload.Type<SetModelPacket> =
            CustomPacketPayload.Type(ResourceLocation.fromNamespaceAndPath("glbrender", "set_model"))

        val STREAM_CODEC: StreamCodec<RegistryFriendlyByteBuf, SetModelPacket> = StreamCodec.composite(
            ByteBufCodecs.VAR_INT, { it.entityId },
            ByteBufCodecs.STRING_UTF8, { it.modelId },
            { id, model -> SetModelPacket(id, model) },
        )

        fun handle(packet: SetModelPacket, context: IPayloadContext) {
            ServerPacketGuards.withEditSession(context, packet.entityId, "set_model") { _, npc ->
                // Never accept an unknown model id: it would leave the client renderer with no scene to draw.
                if (packet.modelId.isNotEmpty() && GlbModels.descriptor(packet.modelId) == null) {
                    LOGGER.warn("glbrender: rejected set_model unknown id {}", packet.modelId)
                    return@withEditSession
                }
                npc.data.updateAppearance { it.copy(modelId = packet.modelId) }
            }
        }
    }
}

/**
 * Sets an NPC's per-instance transform overrides and behavior flags in one shot (the editor's Transform/Behavior tabs
 * commit together). Transform values use the same [Float.NaN] = "inherit the model descriptor" convention as
 * [com.huashanlunjian.glbrender.npc.GlbNpcConfig]; NaN is a legal float on the wire, so it round-trips unchanged.
 */
data class SetConfigPacket(
    val entityId: Int,
    val scale: Float,
    val yawOffset: Float,
    val groundOffsetY: Float,
    val wander: Boolean,
    val followOwner: Boolean,
    val sit: Boolean,
    val lookPlayer: Boolean,
    val profession: Int,
    val onAttack: Int,
    val name: String,
    val maxHealth: Float,
    val glowing: Boolean,
    val tint: Int,
    val dialogs: String,
    val clip: String,
    val materialMode: Int,
    val dropChances: String,
) : CustomPacketPayload {
    override fun type(): CustomPacketPayload.Type<out CustomPacketPayload> = TYPE

    companion object {
        val TYPE: CustomPacketPayload.Type<SetConfigPacket> =
            CustomPacketPayload.Type(ResourceLocation.fromNamespaceAndPath("glbrender", "set_config"))

        // Hand-rolled (not composite) so the field list can grow past StreamCodec.composite's arity without nesting.
        val STREAM_CODEC: StreamCodec<RegistryFriendlyByteBuf, SetConfigPacket> = StreamCodec.of(
            { buf, packet ->
                buf.writeVarInt(packet.entityId)
                buf.writeFloat(packet.scale)
                buf.writeFloat(packet.yawOffset)
                buf.writeFloat(packet.groundOffsetY)
                buf.writeBoolean(packet.wander)
                buf.writeBoolean(packet.followOwner)
                buf.writeBoolean(packet.sit)
                buf.writeBoolean(packet.lookPlayer)
                buf.writeVarInt(packet.profession)
                buf.writeVarInt(packet.onAttack)
                buf.writeUtf(packet.name, MAX_NAME)
                buf.writeFloat(packet.maxHealth)
                buf.writeBoolean(packet.glowing)
                buf.writeInt(packet.tint)
                buf.writeUtf(packet.dialogs, MAX_DIALOG)
                buf.writeUtf(packet.clip, MAX_CLIP)
                buf.writeVarInt(packet.materialMode)
                buf.writeUtf(packet.dropChances, MAX_DROP_CHANCES)
            },
            { buf ->
                SetConfigPacket(
                    buf.readVarInt(),
                    buf.readFloat(),
                    buf.readFloat(),
                    buf.readFloat(),
                    buf.readBoolean(),
                    buf.readBoolean(),
                    buf.readBoolean(),
                    buf.readBoolean(),
                    buf.readVarInt(),
                    buf.readVarInt(),
                    buf.readUtf(MAX_NAME),
                    buf.readFloat(),
                    buf.readBoolean(),
                    buf.readInt(),
                    buf.readUtf(MAX_DIALOG),
                    buf.readUtf(MAX_CLIP),
                    buf.readVarInt(),
                    buf.readUtf(MAX_DROP_CHANCES),
                )
            },
        )

        fun handle(packet: SetConfigPacket, context: IPayloadContext) {
            ServerPacketGuards.withEditSession(context, packet.entityId, "set_config") { _, npc ->
                // Each domain's coerced() is the single source of truth for clamping; NpcDataStore short-circuits
                // unchanged domains and auto-syncs attributes/navigation on the server.
                npc.data.updateAppearance {
                    it.copy(
                        scale = packet.scale,
                        yawOffset = packet.yawOffset,
                        groundOffsetY = packet.groundOffsetY,
                        glowing = packet.glowing,
                        tint = packet.tint,
                        materialMode = packet.materialMode,
                    )
                }
                npc.data.updateAi {
                    it.copy(
                        wander = packet.wander,
                        followOwner = packet.followOwner,
                        sit = packet.sit,
                        lookPlayer = packet.lookPlayer,
                        profession = packet.profession,
                        onAttack = packet.onAttack,
                    )
                }
                // Name lives on vanilla Entity.customName (already synched + persisted), not in NpcDataStore.
                val name = packet.name.trim()
                npc.setCustomName(if (name.isEmpty()) null else Component.literal(name))
                npc.setCustomNameVisible(true)
                npc.data.updateCombat {
                    it.copy(
                        maxHealth = packet.maxHealth,
                        loot = NpcLootProfile.fromLegacyString(packet.dropChances),
                    )
                }
                npc.data.updateSocial { it.copy(dialogsRaw = packet.dialogs) }
                // The editor's clip picker is a looping preview; a "once" left behind by a script/scene must not leak.
                npc.data.updateClip { it.copy(clip = packet.clip.trim(), clipMode = NpcClipData.CLIP_LOOP) }
            }
        }

        private const val MAX_NAME = 64
        private const val MAX_DIALOG = 1024
        private const val MAX_CLIP = 128
        private const val MAX_DROP_CHANCES = 128
    }
}

/**
 * Replaces an NPC's whole Stats block ([GlbNpcStats]). The block travels as one compound rather than ~40 packet fields
 * (the same shape it is synced and saved as), and the server clamps every range via [GlbNpcStats.coerced] before
 * applying, so a bad client cannot write out-of-range values.
 */
data class SetStatsPacket(val entityId: Int, val stats: GlbNpcStats) : CustomPacketPayload {
    override fun type(): CustomPacketPayload.Type<out CustomPacketPayload> = TYPE

    companion object {
        val TYPE: CustomPacketPayload.Type<SetStatsPacket> =
            CustomPacketPayload.Type(ResourceLocation.fromNamespaceAndPath("glbrender", "set_stats"))

        val STREAM_CODEC: StreamCodec<RegistryFriendlyByteBuf, SetStatsPacket> = StreamCodec.of(
            { buf, packet ->
                buf.writeVarInt(packet.entityId)
                buf.writeNbt(packet.stats.toTag())
            },
            { buf ->
                SetStatsPacket(buf.readVarInt(), GlbNpcStats.fromTag(buf.readNbt() ?: CompoundTag()))
            },
        )

        fun handle(packet: SetStatsPacket, context: IPayloadContext) {
            ServerPacketGuards.withEditSession(context, packet.entityId, "set_stats") { _, npc ->
                npc.data.updateCombat { it.copy(stats = packet.stats) }
            }
        }
    }
}

/**
 * Replaces an NPC's whole AI block ([GlbNpcAi]). Like [SetStatsPacket] it travels as one compound and is clamped via
 * [GlbNpcAi.coerced] before being stored and pushed onto navigation/attributes by [GlbNpc.applyAi].
 */
data class SetAiPacket(val entityId: Int, val ai: GlbNpcAi) : CustomPacketPayload {
    override fun type(): CustomPacketPayload.Type<out CustomPacketPayload> = TYPE

    companion object {
        val TYPE: CustomPacketPayload.Type<SetAiPacket> =
            CustomPacketPayload.Type(ResourceLocation.fromNamespaceAndPath("glbrender", "set_ai"))

        val STREAM_CODEC: StreamCodec<RegistryFriendlyByteBuf, SetAiPacket> = StreamCodec.of(
            { buf, packet ->
                buf.writeVarInt(packet.entityId)
                buf.writeNbt(packet.ai.toTag())
            },
            { buf ->
                SetAiPacket(buf.readVarInt(), GlbNpcAi.fromTag(buf.readNbt() ?: CompoundTag()))
            },
        )

        fun handle(packet: SetAiPacket, context: IPayloadContext) {
            ServerPacketGuards.withEditSession(context, packet.entityId, "set_ai") { _, npc ->
                npc.data.updateAi { it.copy(ai = packet.ai) }
            }
        }
    }
}

/**
 * Replaces an NPC's whole Advanced block ([GlbNpcAdvanced]: lines, voice sounds, marks). Travels as one compound and is
 * clamped via [GlbNpcAdvanced.coerced] before being stored; the block is read live by gameplay and the renderer, so no
 * separate apply step exists (unlike Stats/AI, which push onto attributes/navigation).
 */
data class SetAdvancedPacket(val entityId: Int, val advanced: GlbNpcAdvanced) : CustomPacketPayload {
    override fun type(): CustomPacketPayload.Type<out CustomPacketPayload> = TYPE

    companion object {
        val TYPE: CustomPacketPayload.Type<SetAdvancedPacket> =
            CustomPacketPayload.Type(ResourceLocation.fromNamespaceAndPath("glbrender", "set_advanced"))

        val STREAM_CODEC: StreamCodec<RegistryFriendlyByteBuf, SetAdvancedPacket> = StreamCodec.of(
            { buf, packet ->
                buf.writeVarInt(packet.entityId)
                buf.writeNbt(packet.advanced.toTag())
            },
            { buf ->
                SetAdvancedPacket(buf.readVarInt(), GlbNpcAdvanced.fromTag(buf.readNbt() ?: CompoundTag()))
            },
        )

        fun handle(packet: SetAdvancedPacket, context: IPayloadContext) {
            ServerPacketGuards.withEditSession(context, packet.entityId, "set_advanced") { _, npc ->
                npc.data.updateSocial { it.copy(advanced = packet.advanced) }
            }
        }
    }
}

/**
 * Replaces an NPC's own script ([NpcScriptData]). The server stores it and asks [GlbNpcScripts] to drop the NPC's
 * cached host, so the new text is evaluated on the next event instead of carrying the old engine state.
 */
data class SetScriptPacket(val entityId: Int, val script: NpcScriptData) : CustomPacketPayload {
    override fun type(): CustomPacketPayload.Type<out CustomPacketPayload> = TYPE

    companion object {
        val TYPE: CustomPacketPayload.Type<SetScriptPacket> =
            CustomPacketPayload.Type(ResourceLocation.fromNamespaceAndPath("glbrender", "set_script"))

        val STREAM_CODEC: StreamCodec<RegistryFriendlyByteBuf, SetScriptPacket> = StreamCodec.of(
            { buf, packet ->
                buf.writeVarInt(packet.entityId)
                buf.writeUtf(packet.script.source, NpcScriptData.MAX_SCRIPT_CHARS)
                buf.writeBoolean(packet.script.enabled)
                buf.writeUtf(packet.script.nameId, NpcScriptData.MAX_ID_CHARS)
                buf.writeUtf(packet.script.worldScriptId, NpcScriptData.MAX_ID_CHARS)
                buf.writeUtf(packet.script.pythonScriptId, NpcScriptData.MAX_ID_CHARS)
            },
            { buf ->
                SetScriptPacket(buf.readVarInt(), NpcScriptData(
                    source = buf.readUtf(NpcScriptData.MAX_SCRIPT_CHARS),
                    enabled = buf.readBoolean(),
                    nameId = buf.readUtf(NpcScriptData.MAX_ID_CHARS),
                    worldScriptId = buf.readUtf(NpcScriptData.MAX_ID_CHARS),
                    pythonScriptId = buf.readUtf(NpcScriptData.MAX_ID_CHARS),
                ))
            },
        )

        fun handle(packet: SetScriptPacket, context: IPayloadContext) {
            ServerPacketGuards.withEditSession(context, packet.entityId, "set_script") { player, npc ->
                val script = packet.script
                if (script != script.coerced()) {
                    player.displayClientMessage(Component.literal("Not saved: use letters, numbers, _ . or - in IDs."), false)
                    return@withEditSession
                }
                // A changed script already triggers the config event. Explicit re-save restarts a latched host.
                if (npc.data.script == script) GlbNpcScripts.retryIfFailed(npc) else npc.data.script = script
                val state = if (script.isActive) "on" else "off"
                player.displayClientMessage(Component.literal(
                    "Saved ${script.nameId.ifEmpty { npc.stringUUID }}: inline JS $state, " +
                        "world JS ${script.worldScriptId.ifEmpty { "all" }}, Python ${script.pythonScriptId.ifEmpty { "unassigned" }}",
                ), false)
                val duplicate = script.nameId.isNotEmpty() && StageWorld.cast.activeActors().any {
                    it !== npc && it.isAlive && it.server === player.server && it.nameId == script.nameId
                }
                if (duplicate) {
                    player.displayClientMessage(Component.literal("Duplicate Name ID: rename one NPC or bind by UUID."), false)
                }
                if (script.worldScriptId.isNotEmpty() && !GlbNpcScripts.hasWorldScript(script.worldScriptId)) {
                    player.displayClientMessage(Component.literal("World JS not loaded: ${script.worldScriptId}. Check spelling or reload scripts."), false)
                }
            }
        }
    }
}

/**
 * Installs built-in payload modules into [GlbPayloadRegistry] and binds it onto NeoForge's mod event bus.
 * Called from [com.huashanlunjian.glbrender.GlbRenderContent.register] (both dists).
 */
object GlbRenderNetwork {
    const val MODULE_NPC_EDITOR = "npc_editor"
    const val MODULE_SCRIPT_CONSOLE = "script_console"
    const val MODULE_WORLD_DATA = "world_data"
    const val MODULE_STAGE = "stage"

    fun registerBuiltinPayloads(registry: PayloadRegistry = GlbPayloadRegistry) {
        registry.registerModule(MODULE_NPC_EDITOR) { reg ->
            reg.registerServerbound(SetModelPacket.TYPE, SetModelPacket.STREAM_CODEC, SetModelPacket::handle)
            reg.registerServerbound(SetConfigPacket.TYPE, SetConfigPacket.STREAM_CODEC, SetConfigPacket::handle)
            reg.registerServerbound(SetStatsPacket.TYPE, SetStatsPacket.STREAM_CODEC, SetStatsPacket::handle)
            reg.registerServerbound(SetAiPacket.TYPE, SetAiPacket.STREAM_CODEC, SetAiPacket::handle)
            reg.registerServerbound(SetAdvancedPacket.TYPE, SetAdvancedPacket.STREAM_CODEC, SetAdvancedPacket::handle)
            reg.registerServerbound(SetScriptPacket.TYPE, SetScriptPacket.STREAM_CODEC, SetScriptPacket::handle)
        }
        registry.registerModule(MODULE_SCRIPT_CONSOLE) { reg ->
            reg.registerServerbound(
                RequestScriptConsolePacket.TYPE,
                RequestScriptConsolePacket.STREAM_CODEC,
                RequestScriptConsolePacket::handle,
            )
            reg.registerClientbound(
                SyncScriptConsolePacket.TYPE,
                SyncScriptConsolePacket.STREAM_CODEC,
                SyncScriptConsolePacket::handleClient,
            )
        }
        registry.registerModule(MODULE_WORLD_DATA) { reg ->
            reg.registerClientbound(
                SyncWorldDataPacket.TYPE,
                SyncWorldDataPacket.STREAM_CODEC,
                SyncWorldDataPacket::handleClient,
            )
            reg.registerServerbound(
                SetWorldSectionPacket.TYPE,
                SetWorldSectionPacket.STREAM_CODEC,
                SetWorldSectionPacket::handle,
            )
        }
        registry.registerModule(MODULE_STAGE) { reg ->
            reg.registerClientbound(
                ScriptCameraPacket.TYPE,
                ScriptCameraPacket.STREAM_CODEC,
                ScriptCameraPacket::handleClient,
            )
            reg.registerClientbound(
                ScriptCameraLensPacket.TYPE,
                ScriptCameraLensPacket.STREAM_CODEC,
                ScriptCameraLensPacket::handleClient,
            )
            reg.registerClientbound(
                ScriptEffectPacket.TYPE,
                ScriptEffectPacket.STREAM_CODEC,
                ScriptEffectPacket::handleClient,
            )
        }
    }

    fun register(bus: IEventBus) {
        registerBuiltinPayloads(GlbPayloadRegistry)
        GlbPayloadRegistry.bind(bus)
    }
}

private val LOGGER = LogUtils.getLogger()
