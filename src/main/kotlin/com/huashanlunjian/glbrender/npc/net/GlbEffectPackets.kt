package com.huashanlunjian.glbrender.npc.net

import com.huashanlunjian.glbrender.net.bridge.ClientNetEvent
import com.huashanlunjian.glbrender.net.transport.ServerPacketGuards
import net.minecraft.network.RegistryFriendlyByteBuf
import net.minecraft.network.codec.StreamCodec
import net.minecraft.network.protocol.common.custom.CustomPacketPayload
import net.minecraft.resources.ResourceLocation
import net.neoforged.neoforge.network.handling.IPayloadContext

/**
 * One transient visual on one NPC, sent to the players tracking it: a colour flash over the model or a speech bubble
 * above its head. Effects are client-local and time-based, so they never enter the synced config or the save — a
 * flash that was running when the world was closed simply does not come back.
 *
 * Both kinds share a packet because they are the same idea (see it for [ticks]) and would otherwise each need a
 * codec; [color] is unused for a bubble and [text] for a flash.
 */
data class ScriptEffectPacket(
    val entityId: Int,
    val kind: Int,
    val color: Int,
    val text: String,
    val ticks: Int,
) : CustomPacketPayload {
    override fun type(): CustomPacketPayload.Type<out CustomPacketPayload> = TYPE

    companion object {
        /** Tints the model toward [color] and fades back to normal. */
        const val KIND_FLASH = 0

        /** Shows [text] above the NPC. */
        const val KIND_BUBBLE = 1

        /** Longest effect (10 s); a scene can always send another one. */
        const val MAX_TICKS = 200

        /** A bubble longer than this would wrap across the whole screen. */
        const val MAX_TEXT = 120

        val TYPE: CustomPacketPayload.Type<ScriptEffectPacket> =
            CustomPacketPayload.Type(ResourceLocation.fromNamespaceAndPath("glbrender", "script_effect"))

        val STREAM_CODEC: StreamCodec<RegistryFriendlyByteBuf, ScriptEffectPacket> = StreamCodec.of(
            { buf, packet ->
                buf.writeVarInt(packet.entityId)
                buf.writeByte(packet.kind)
                buf.writeInt(packet.color and 0xFFFFFF)
                buf.writeUtf(packet.text, MAX_TEXT)
                buf.writeVarInt(packet.ticks.coerceIn(1, MAX_TICKS))
            },
            { buf ->
                ScriptEffectPacket(
                    buf.readVarInt(),
                    buf.readByte().toInt(),
                    buf.readInt() and 0xFFFFFF,
                    buf.readUtf(MAX_TEXT),
                    buf.readVarInt().coerceIn(1, MAX_TICKS),
                )
            },
        )

        fun handleClient(packet: ScriptEffectPacket, context: IPayloadContext) {
            if (packet.kind !in KIND_FLASH..KIND_BUBBLE) return
            if (packet.kind == KIND_BUBBLE && packet.text.isBlank()) return
            ServerPacketGuards.dispatchClient(context, ClientNetEvent.StageEffectReceived(packet))
        }
    }
}
