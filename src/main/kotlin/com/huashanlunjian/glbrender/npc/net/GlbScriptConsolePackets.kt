package com.huashanlunjian.glbrender.npc.net

import com.huashanlunjian.glbrender.npc.GlbNpc
import com.huashanlunjian.glbrender.npc.GlbNpcClientHooks
import com.huashanlunjian.glbrender.npc.script.GlbNpcScripts
import com.huashanlunjian.glbrender.npc.script.GlbScriptConsoleSection
import com.huashanlunjian.glbrender.npc.script.GlbScriptConsoleSnapshot
import com.mojang.logging.LogUtils
import net.minecraft.network.RegistryFriendlyByteBuf
import net.minecraft.network.codec.StreamCodec
import net.minecraft.network.protocol.common.custom.CustomPacketPayload
import net.minecraft.resources.ResourceLocation
import net.minecraft.server.level.ServerPlayer
import net.neoforged.neoforge.network.PacketDistributor
import net.neoforged.neoforge.network.handling.IPayloadContext

/**
 * Request/reply pair behind the editor's script console. Scripts run on the server and their captured output only
 * exists there, so the client pulls a snapshot on demand (on open and once a second while the screen is up) instead of
 * the server pushing logs to every client tracking the NPC.
 *
 * The request is authorized exactly like the edit packets ([GlbNpcEditing.canEdit]), so console access follows the
 * editor session: closing the editor (or walking away) ends it. The reply carries only the size-capped snapshot built
 * by [GlbNpcScripts.snapshot].
 */
data class RequestScriptConsolePacket(val entityId: Int) : CustomPacketPayload {
    override fun type(): CustomPacketPayload.Type<out CustomPacketPayload> = TYPE

    companion object {
        val TYPE: CustomPacketPayload.Type<RequestScriptConsolePacket> =
            CustomPacketPayload.Type(ResourceLocation.fromNamespaceAndPath("glbrender", "request_script_console"))

        val STREAM_CODEC: StreamCodec<RegistryFriendlyByteBuf, RequestScriptConsolePacket> = StreamCodec.of(
            { buf, packet -> buf.writeVarInt(packet.entityId) },
            { buf -> RequestScriptConsolePacket(buf.readVarInt()) },
        )

        fun handle(packet: RequestScriptConsolePacket, context: IPayloadContext) {
            context.enqueueWork {
                val player = context.player() as? ServerPlayer ?: return@enqueueWork
                val npc = player.level().getEntity(packet.entityId) as? GlbNpc ?: return@enqueueWork
                // The screen polls once a second, so a session that ended while it stayed open (NPC removed, player
                // walked away) is expected rather than suspicious: debug, not warn, to keep the log usable.
                if (!GlbNpcEditing.canEdit(player, npc)) {
                    LOGGER.debug(
                        "glbrender: script console request for {} from {} has no editing session",
                        packet.entityId,
                        player.name,
                    )
                    return@enqueueWork
                }
                PacketDistributor.sendToPlayer(player, SyncScriptConsolePacket(npc.id, GlbNpcScripts.snapshot(npc)))
            }
        }
    }
}

/** Server->client reply: the NPC's script console snapshot. [entityId] lets the screen drop replies for another NPC. */
data class SyncScriptConsolePacket(val entityId: Int, val snapshot: GlbScriptConsoleSnapshot) : CustomPacketPayload {
    override fun type(): CustomPacketPayload.Type<out CustomPacketPayload> = TYPE

    companion object {
        val TYPE: CustomPacketPayload.Type<SyncScriptConsolePacket> =
            CustomPacketPayload.Type(ResourceLocation.fromNamespaceAndPath("glbrender", "sync_script_console"))

        // Hand-rolled: the payload is a list of sections of line lists, which the composite codec cannot express.
        // Every read count is clamped to the snapshot's own cap so a bad packet cannot allocate unbounded lists.
        val STREAM_CODEC: StreamCodec<RegistryFriendlyByteBuf, SyncScriptConsolePacket> = StreamCodec.of(
            { buf, packet ->
                val snapshot = packet.snapshot
                buf.writeVarInt(packet.entityId)
                buf.writeBoolean(snapshot.enabled)
                buf.writeBoolean(snapshot.errored)
                buf.writeUtf(snapshot.ownName.take(GlbScriptConsoleSnapshot.MAX_NAME_CHARS))
                writeLines(buf, snapshot.ownLines.take(GlbScriptConsoleSnapshot.MAX_OWN_LINES))
                val world = snapshot.world.take(GlbScriptConsoleSnapshot.MAX_WORLD_SECTIONS)
                buf.writeVarInt(world.size)
                for (section in world) {
                    buf.writeUtf(section.name.take(GlbScriptConsoleSnapshot.MAX_NAME_CHARS))
                    buf.writeBoolean(section.errored)
                    writeLines(buf, section.lines.take(GlbScriptConsoleSnapshot.MAX_SECTION_LINES))
                }
            },
            { buf ->
                val entityId = buf.readVarInt()
                val enabled = buf.readBoolean()
                val errored = buf.readBoolean()
                val ownName = buf.readUtf(GlbScriptConsoleSnapshot.MAX_NAME_CHARS)
                val ownLines = readLines(buf, GlbScriptConsoleSnapshot.MAX_OWN_LINES)
                val world = List(buf.readVarInt().coerceIn(0, GlbScriptConsoleSnapshot.MAX_WORLD_SECTIONS)) {
                    val name = buf.readUtf(GlbScriptConsoleSnapshot.MAX_NAME_CHARS)
                    val sectionErrored = buf.readBoolean()
                    GlbScriptConsoleSection(name, sectionErrored, readLines(buf, GlbScriptConsoleSnapshot.MAX_SECTION_LINES))
                }
                SyncScriptConsolePacket(
                    entityId,
                    GlbScriptConsoleSnapshot(enabled, errored, ownName, ownLines, world),
                )
            },
        )

        fun handleClient(packet: SyncScriptConsolePacket, context: IPayloadContext) {
            context.enqueueWork { GlbNpcClientHooks.applyScriptConsole?.invoke(packet) }
        }

        private fun writeLines(buf: RegistryFriendlyByteBuf, lines: List<String>) {
            buf.writeVarInt(lines.size)
            lines.forEach { buf.writeUtf(it.take(GlbScriptConsoleSnapshot.MAX_LINE_CHARS)) }
        }

        private fun readLines(buf: RegistryFriendlyByteBuf, limit: Int): List<String> {
            val count = buf.readVarInt().coerceIn(0, limit)
            return List(count) { buf.readUtf(GlbScriptConsoleSnapshot.MAX_LINE_CHARS) }
        }
    }
}

private val LOGGER = LogUtils.getLogger()
