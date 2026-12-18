package com.huashanlunjian.glbrender.npc.net

import com.huashanlunjian.glbrender.net.bridge.ClientNetEvent
import com.huashanlunjian.glbrender.net.transport.ServerPacketGuards
import com.huashanlunjian.glbrender.npc.world.GlbNpcWorldData
import com.huashanlunjian.glbrender.npc.world.GlbNpcWorldEvents
import net.minecraft.nbt.CompoundTag
import net.minecraft.network.RegistryFriendlyByteBuf
import net.minecraft.network.codec.StreamCodec
import net.minecraft.network.protocol.common.custom.CustomPacketPayload
import net.minecraft.resources.ResourceLocation
import net.neoforged.neoforge.network.handling.IPayloadContext

/**
 * World-level data sync:
 *  - [SyncWorldDataPacket] is the full S2C snapshot sent at login and after every edit;
 *  - [SetWorldSectionPacket] replaces one section wholesale (op-gated at permission level 2).
 */
data class SyncWorldDataPacket(val tag: CompoundTag) : CustomPacketPayload {
    override fun type(): CustomPacketPayload.Type<out CustomPacketPayload> = TYPE

    companion object {
        val TYPE: CustomPacketPayload.Type<SyncWorldDataPacket> =
            CustomPacketPayload.Type(ResourceLocation.fromNamespaceAndPath("glbrender", "sync_world_data"))

        val STREAM_CODEC: StreamCodec<RegistryFriendlyByteBuf, SyncWorldDataPacket> = StreamCodec.of(
            { buf, packet -> buf.writeNbt(packet.tag) },
            { buf -> SyncWorldDataPacket(buf.readNbt() ?: CompoundTag()) },
        )

        fun handleClient(packet: SyncWorldDataPacket, context: IPayloadContext) {
            ServerPacketGuards.dispatchClient(context, ClientNetEvent.WorldDataSynced(packet.tag))
        }
    }
}

/** Replaces world section [section] (`GlbNpcWorldData.SECTION_*`) with [tag]'s `Entries` list. */
data class SetWorldSectionPacket(val section: Int, val tag: CompoundTag) : CustomPacketPayload {
    override fun type(): CustomPacketPayload.Type<out CustomPacketPayload> = TYPE

    companion object {
        val TYPE: CustomPacketPayload.Type<SetWorldSectionPacket> =
            CustomPacketPayload.Type(ResourceLocation.fromNamespaceAndPath("glbrender", "set_world_section"))

        /** Game-master level: the same gate vanilla uses for command blocks. */
        const val EDIT_PERMISSION_LEVEL = 2

        val STREAM_CODEC: StreamCodec<RegistryFriendlyByteBuf, SetWorldSectionPacket> = StreamCodec.of(
            { buf, packet ->
                buf.writeVarInt(packet.section)
                buf.writeNbt(packet.tag)
            },
            { buf -> SetWorldSectionPacket(buf.readVarInt(), buf.readNbt() ?: CompoundTag()) },
        )

        fun handle(packet: SetWorldSectionPacket, context: IPayloadContext) {
            ServerPacketGuards.withOpPermission(
                context = context,
                minLevel = EDIT_PERMISSION_LEVEL,
                actionName = "set_world_section(${packet.section})",
            ) { player ->
                if (packet.section !in 0 until GlbNpcWorldData.SECTION_COUNT) return@withOpPermission
                val data = GlbNpcWorldData.get(player.server)
                data.replaceSection(packet.section, packet.tag)
                // Broadcast the clamped result so every client (including the editor's) converges on the same ids.
                GlbNpcWorldEvents.broadcast(data)
            }
        }
    }
}
