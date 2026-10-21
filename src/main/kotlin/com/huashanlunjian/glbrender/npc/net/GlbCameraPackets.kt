package com.huashanlunjian.glbrender.npc.net

import com.huashanlunjian.glbrender.npc.GlbNpcClientHooks
import net.minecraft.network.RegistryFriendlyByteBuf
import net.minecraft.network.codec.StreamCodec
import net.minecraft.network.protocol.common.custom.CustomPacketPayload
import net.minecraft.resources.ResourceLocation
import net.neoforged.neoforge.network.handling.IPayloadContext

/**
 * One camera intent for one player: where the eye goes and what it looks at.
 *
 * Not a per-frame stream. The script states a shot once; the client glides there over [ticks] and then holds it, so a
 * full scene costs a handful of packets instead of one per frame. [MODE_TRACK] re-reads the follow entity's eye every
 * frame on the client, which is how a shot stays on a moving actor without server traffic.
 *
 * The look target is a *point*, not yaw/pitch: the client interpolates points, which stays on target across the ±180°
 * yaw seam where interpolating angles would swing the long way around.
 */
data class ScriptCameraPacket(
    val mode: Int,
    val x: Double,
    val y: Double,
    val z: Double,
    val lookX: Double,
    val lookY: Double,
    val lookZ: Double,
    val entityId: Int,
    val ticks: Int,
) : CustomPacketPayload {
    override fun type(): CustomPacketPayload.Type<out CustomPacketPayload> = TYPE

    companion object {
        /** Fixed shot: eye at (x,y,z), looking at (lookX,lookY,lookZ). */
        const val MODE_SET = 0

        /** Follows the entity [entityId] with its eye: the camera's look point tracks it every client frame. */
        const val MODE_TRACK = 1

        /** Glides back to the vanilla third/first-person camera and hands control back. */
        const val MODE_RESET = 2

        const val NO_ENTITY = -1

        /** Upper bound on a single glide (10 s). Scripts can chain shots for a longer move. */
        const val MAX_TICKS = 200

        val TYPE: CustomPacketPayload.Type<ScriptCameraPacket> =
            CustomPacketPayload.Type(ResourceLocation.fromNamespaceAndPath("glbrender", "script_camera"))

        val STREAM_CODEC: StreamCodec<RegistryFriendlyByteBuf, ScriptCameraPacket> = StreamCodec.of(
            { buf, packet ->
                buf.writeByte(packet.mode)
                buf.writeDouble(packet.x)
                buf.writeDouble(packet.y)
                buf.writeDouble(packet.z)
                buf.writeDouble(packet.lookX)
                buf.writeDouble(packet.lookY)
                buf.writeDouble(packet.lookZ)
                buf.writeVarInt(packet.entityId)
                buf.writeVarInt(packet.ticks.coerceIn(0, MAX_TICKS))
            },
            { buf ->
                val mode = buf.readByte().toInt()
                val x = buf.readDouble()
                val y = buf.readDouble()
                val z = buf.readDouble()
                val lookX = buf.readDouble()
                val lookY = buf.readDouble()
                val lookZ = buf.readDouble()
                val entityId = buf.readVarInt()
                val ticks = buf.readVarInt().coerceIn(0, MAX_TICKS)
                ScriptCameraPacket(mode, x, y, z, lookX, lookY, lookZ, entityId, ticks)
            },
        )

        fun handleClient(packet: ScriptCameraPacket, context: IPayloadContext) {
            // Reject nonsense before it reaches the camera: a non-finite eye would poison every later interpolation.
            if (packet.mode !in MODE_SET..MODE_RESET) return
            if (packet.mode != MODE_RESET && !packet.hasFiniteTarget()) return
            context.enqueueWork { GlbNpcClientHooks.applyCamera?.invoke(packet) }
        }

        private fun ScriptCameraPacket.hasFiniteTarget(): Boolean =
            x.isFinite() && y.isFinite() && z.isFinite() && lookX.isFinite() && lookY.isFinite() && lookZ.isFinite()
    }
}
