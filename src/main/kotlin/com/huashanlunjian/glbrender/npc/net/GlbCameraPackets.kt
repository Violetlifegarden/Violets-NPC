package com.huashanlunjian.glbrender.npc.net

import com.huashanlunjian.glbrender.net.bridge.ClientNetEvent
import com.huashanlunjian.glbrender.net.transport.ServerPacketGuards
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
    /** MODE_FRAME's actors: the look point is their eye centroid, re-read on the client every frame. */
    val focusIds: List<Int> = emptyList(),
) : CustomPacketPayload {
    override fun type(): CustomPacketPayload.Type<out CustomPacketPayload> = TYPE

    companion object {
        /** Fixed shot: eye at (x,y,z), looking at (lookX,lookY,lookZ). */
        const val MODE_SET = 0

        /** Follows the entity [entityId] with its eye: the camera's look point tracks it every client frame. */
        const val MODE_TRACK = 1

        /** Glides back to the vanilla third/first-person camera and hands control back. */
        const val MODE_RESET = 2

        /**
         * Possesses the entity [entityId]: the eye and the aim follow its head every frame, so the shot is a true
         * first-person view that keeps moving with the actor. The coordinates are unused.
         */
        const val MODE_ATTACH = 3

        /**
         * Fixed eye at (x,y,z) with the aim on the eye centroid of [focusIds], re-read every client frame. A fixed
         * camera that still keeps every actor it was told to frame inside the shot — the answer to a wide shot that
         * loses one of them when they walk apart.
         */
        const val MODE_FRAME = 4

        /** Upper bound on actors in one framing shot; the centroid of more is pointless and the packet is small. */
        const val MAX_FOCUS = 16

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
                val focus = packet.focusIds.take(MAX_FOCUS)
                buf.writeVarInt(focus.size)
                for (id in focus) buf.writeVarInt(id)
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
                val count = buf.readVarInt().coerceIn(0, MAX_FOCUS)
                val focusIds = List(count) { buf.readVarInt() }
                ScriptCameraPacket(mode, x, y, z, lookX, lookY, lookZ, entityId, ticks, focusIds)
            },
        )

        fun handleClient(packet: ScriptCameraPacket, context: IPayloadContext) {
            // Reject nonsense before it reaches the camera: a non-finite eye would poison every later interpolation.
            if (packet.mode !in MODE_SET..MODE_FRAME) return
            if (packet.mode == MODE_ATTACH && packet.entityId == NO_ENTITY) return
            if (packet.mode == MODE_FRAME && packet.focusIds.isEmpty()) return
            if (packet.mode !in setOf(MODE_RESET, MODE_ATTACH) && !packet.hasFiniteTarget()) return
            ServerPacketGuards.dispatchClient(context, ClientNetEvent.CameraShotReceived(packet))
        }

        private fun ScriptCameraPacket.hasFiniteTarget(): Boolean =
            x.isFinite() && y.isFinite() && z.isFinite() && lookX.isFinite() && lookY.isFinite() && lookZ.isFinite()
    }
}

/**
 * Lens state for one player: FOV, roll and obstacle avoidance. Separate from [ScriptCameraPacket] because a lens
 * setting outlives a shot — a scene zooms in on one shot and keeps the zoom on the next — and because each field is
 * optional: a verb sends only what it changes, with the sentinels below for "leave as is".
 *
 * Roll is a lens property rather than a look target: like a Dutch angle on a real camera, it does not change where the
 * camera points, only how the view is rolled around the view axis.
 */
data class ScriptCameraLensPacket(
    val fov: Float,
    val roll: Float,
    val obstacle: Int,
    val ticks: Int,
) : CustomPacketPayload {
    override fun type(): CustomPacketPayload.Type<out CustomPacketPayload> = TYPE

    companion object {
        /** NaN = keep the current FOV / roll. Finite floats survive the codec round trip. */
        const val FOV_UNCHANGED = Float.NaN
        const val ROLL_UNCHANGED = Float.NaN

        const val OBSTACLE_UNCHANGED = -1
        const val OBSTACLE_OFF = 0
        const val OBSTACLE_ON = 1

        /** Below ~10° the view is unusable; above ~170° it inverts. */
        const val MIN_FOV = 10f
        const val MAX_FOV = 170f
        const val MAX_ROLL = 180f

        val TYPE: CustomPacketPayload.Type<ScriptCameraLensPacket> =
            CustomPacketPayload.Type(ResourceLocation.fromNamespaceAndPath("glbrender", "script_camera_lens"))

        val STREAM_CODEC: StreamCodec<RegistryFriendlyByteBuf, ScriptCameraLensPacket> = StreamCodec.of(
            { buf, packet ->
                buf.writeFloat(packet.fov)
                buf.writeFloat(packet.roll)
                buf.writeByte(packet.obstacle)
                buf.writeVarInt(packet.ticks.coerceIn(0, ScriptCameraPacket.MAX_TICKS))
            },
            { buf ->
                val fov = buf.readFloat().let { if (it.isFinite()) it.coerceIn(MIN_FOV, MAX_FOV) else it }
                val roll = buf.readFloat().let { if (it.isFinite()) it.coerceIn(-MAX_ROLL, MAX_ROLL) else it }
                val obstacle = buf.readByte().toInt().coerceIn(OBSTACLE_UNCHANGED, OBSTACLE_ON)
                val ticks = buf.readVarInt().coerceIn(0, ScriptCameraPacket.MAX_TICKS)
                ScriptCameraLensPacket(fov, roll, obstacle, ticks)
            },
        )

        fun handleClient(packet: ScriptCameraLensPacket, context: IPayloadContext) {
            if (packet.fov.isInfinite() || packet.roll.isInfinite()) return
            ServerPacketGuards.dispatchClient(context, ClientNetEvent.CameraLensReceived(packet))
        }
    }
}
