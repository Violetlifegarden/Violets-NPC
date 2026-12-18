package com.huashanlunjian.glbrender.stage.runtime

import com.huashanlunjian.glbrender.stage.model.StageEffectCommand
import com.huashanlunjian.glbrender.stage.model.StageEffectSpec
import com.huashanlunjian.glbrender.stage.model.StageMath
import java.util.UUID

/** Pure-JVM speech bubble snapshot for the current frame. */
data class ActiveBubble(val text: String, val alpha: Float)

/**
 * Pure-JVM store for transient per-actor stage effects (color flash + speech bubble), keyed by entity UUID.
 *
 * Uses an injectable monotonic nanosecond clock so expiration and fade-out curves can be verified deterministically
 * without a Minecraft client.
 */
class StageEffectState(private val nanoClock: () -> Long = System::nanoTime) {
    private class Flash(val rgb: Int, val startNanos: Long, val endNanos: Long)

    private class Bubble(val text: String, val startNanos: Long, val endNanos: Long)

    private val flashes = HashMap<UUID, Flash>()
    private val bubbles = HashMap<UUID, Bubble>()

    val activeFlashCount: Int get() = flashes.size
    val activeBubbleCount: Int get() = bubbles.size

    fun applyFlash(uuid: UUID, rgb: Int, ticks: Int) {
        val now = nanoClock()
        val duration = StageEffectSpec.clampTicks(ticks) * NANOS_PER_TICK
        flashes[uuid] = Flash(rgb and 0xFFFFFF, now, now + duration)
    }

    fun applyBubble(uuid: UUID, text: String, ticks: Int) {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return
        val now = nanoClock()
        val duration = StageEffectSpec.clampTicks(ticks) * NANOS_PER_TICK
        bubbles[uuid] = Bubble(trimmed.take(StageEffectSpec.MAX_BUBBLE_TEXT), now, now + duration)
    }

    fun apply(uuid: UUID, command: StageEffectCommand) {
        when (command) {
            is StageEffectCommand.Flash -> applyFlash(uuid, command.rgb, command.ticks)
            is StageEffectCommand.Bubble -> applyBubble(uuid, command.text, command.ticks)
            is StageEffectCommand.Particles -> Unit
        }
    }

    /**
     * Blends [baseArgb] toward the active flash color and returns the result.
     * Identity with zero allocation when no flash is active for [uuid].
     */
    fun resolveTint(uuid: UUID, baseArgb: Int): Int {
        val flash = flashes[uuid] ?: return baseArgb
        val now = nanoClock()
        if (now >= flash.endNanos) {
            flashes.remove(uuid)
            return baseArgb
        }
        val span = (flash.endNanos - flash.startNanos).coerceAtLeast(1L)
        val strength = 1.0 - (now - flash.startNanos).toDouble() / span
        return StageMath.blendRgb(baseArgb, flash.rgb, strength)
    }

    /** Returns the active speech bubble for [uuid] with tail fade alpha, or null if none / expired. */
    fun resolveBubble(uuid: UUID): ActiveBubble? {
        val bubble = bubbles[uuid] ?: return null
        val now = nanoClock()
        val remainingTicks = (bubble.endNanos - now).toDouble() / NANOS_PER_TICK
        if (remainingTicks <= 0.0) {
            bubbles.remove(uuid)
            return null
        }
        val alpha = (remainingTicks / FADE_TICKS).coerceIn(0.0, 1.0).toFloat()
        return ActiveBubble(bubble.text, alpha)
    }

    fun clear() {
        flashes.clear()
        bubbles.clear()
    }

    companion object {
        const val NANOS_PER_TICK = 50_000_000L
        const val FADE_TICKS = 10.0
    }
}
