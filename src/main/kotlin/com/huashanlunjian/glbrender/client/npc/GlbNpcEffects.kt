package com.huashanlunjian.glbrender.client.npc

import com.huashanlunjian.glbrender.npc.net.ScriptEffectPacket
import net.minecraft.client.Minecraft
import net.minecraft.network.chat.Component
import java.util.UUID

/**
 * Client-side store for the scripted stage effects ([ScriptEffectPacket]): a colour flash on the model and a speech
 * bubble above it.
 *
 * Keyed by entity UUID, not network id: entity ids are only unique per world, and an effect outlives the frame it
 * was sent in, so a leftover entry keyed by id could land on an unrelated entity after a world change. Entries are
 * pruned lazily on lookup, which is enough because both kinds expire within [ScriptEffectPacket.MAX_TICKS].
 */
object GlbNpcEffects {
    private class Flash(val color: Int, val startNanos: Long, val endNanos: Long)

    private class Bubble(val text: Component, val startNanos: Long, val endNanos: Long)

    /** A bubble as the renderer needs it this frame: text plus the fade applied to text and backdrop. */
    class BubbleView(val text: Component, val alpha: Float)

    private val flashes = HashMap<UUID, Flash>()
    private val bubbles = HashMap<UUID, Bubble>()

    fun apply(packet: ScriptEffectPacket) {
        val uuid = Minecraft.getInstance().level?.getEntity(packet.entityId)?.uuid ?: return
        val now = System.nanoTime()
        val duration = packet.ticks.coerceIn(1, ScriptEffectPacket.MAX_TICKS) * NANOS_PER_TICK
        when (packet.kind) {
            ScriptEffectPacket.KIND_FLASH -> flashes[uuid] = Flash(packet.color, now, now + duration)
            ScriptEffectPacket.KIND_BUBBLE -> {
                val text = packet.text.trim()
                if (text.isNotEmpty()) bubbles[uuid] = Bubble(Component.literal(text), now, now + duration)
            }
        }
    }

    /**
     * Multiplies [base] (the NPC's configured tint, 0xAARRGGBB) by the active flash colour and returns the result.
     * Identity when nothing is flashing, so the common path costs one map miss.
     */
    fun tint(uuid: UUID, base: Int): Int {
        val flash = flashes[uuid] ?: return base
        val now = System.nanoTime()
        if (now >= flash.endNanos) {
            flashes.remove(uuid)
            return base
        }
        // Full strength on arrival, linear fade out: a hit flash rather than a slow pulse.
        val strength = 1.0 - (now - flash.startNanos).toDouble() / (flash.endNanos - flash.startNanos)
        return blend(base, flash.color, strength)
    }

    /** The bubble to draw this frame, or null. Fades out over its last [FADE_TICKS] ticks so it does not blink off. */
    fun bubble(uuid: UUID): BubbleView? {
        val bubble = bubbles[uuid] ?: return null
        val now = System.nanoTime()
        val remainingTicks = (bubble.endNanos - now).toDouble() / NANOS_PER_TICK
        if (remainingTicks <= 0.0) {
            bubbles.remove(uuid)
            return null
        }
        val alpha = (remainingTicks / FADE_TICKS).coerceIn(0.0, 1.0).toFloat()
        return BubbleView(bubble.text, alpha)
    }

    private fun blend(base: Int, color: Int, strength: Double): Int {
        val alpha = (base ushr 24) and 0xFF
        fun channel(shift: Int): Int {
            val from = (base ushr shift) and 0xFF
            val to = (color ushr shift) and 0xFF
            return (from + (to - from) * strength).toInt().coerceIn(0, 255)
        }
        return (alpha shl 24) or (channel(16) shl 16) or (channel(8) shl 8) or channel(0)
    }

    private const val NANOS_PER_TICK = 50_000_000L
    private const val FADE_TICKS = 10.0
}
