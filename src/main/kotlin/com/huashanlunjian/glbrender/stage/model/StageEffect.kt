package com.huashanlunjian.glbrender.stage.model

/**
 * Strongly-typed transient stage effect commands emitted for an actor (never persisted to world saves).
 * Pure JVM, zero Minecraft dependency.
 */
sealed interface StageEffectCommand {
    /** Multiplies the actor's model tint toward [rgb] (`0xRRGGBB`) for [ticks], fading linearly back to normal. */
    data class Flash(val rgb: Int, val ticks: Int) : StageEffectCommand

    /** Shows [text] in a speech bubble above the actor for [ticks], fading out over its tail. */
    data class Bubble(val text: String, val ticks: Int) : StageEffectCommand

    /** Emits [count] parameterless vanilla particles around the actor. */
    data class Particles(
        val particleId: String,
        val rawName: String,
        val count: Int,
        val spread: Double,
        val speed: Double,
    ) : StageEffectCommand
}

/**
 * Single source of truth for transient stage effect bounds and command construction.
 */
object StageEffectSpec {
    const val DEFAULT_FLASH_TICKS = 8
    const val DEFAULT_BUBBLE_TICKS = 60
    const val MAX_TICKS = 200
    const val MAX_BUBBLE_TEXT = 120

    const val DEFAULT_PARTICLE_COUNT = 8
    const val DEFAULT_PARTICLE_SPREAD = 0.5
    const val MAX_PARTICLES = 256
    const val MAX_PARTICLE_SPREAD = 8.0
    const val MAX_PARTICLE_SPEED = 4.0

    fun clampTicks(ticks: Int): Int = ticks.coerceIn(1, MAX_TICKS)

    fun flash(rgb: Int, ticks: Int = DEFAULT_FLASH_TICKS): StageEffectCommand.Flash =
        StageEffectCommand.Flash(rgb and 0xFFFFFF, clampTicks(ticks))

    fun bubble(text: String, ticks: Int = DEFAULT_BUBBLE_TICKS): StageEffectCommand.Bubble? {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return null
        return StageEffectCommand.Bubble(trimmed.take(MAX_BUBBLE_TEXT), clampTicks(ticks))
    }

    fun particles(
        name: String,
        count: Int = DEFAULT_PARTICLE_COUNT,
        spread: Double = DEFAULT_PARTICLE_SPREAD,
        speed: Double = 0.0,
    ): StageEffectCommand.Particles? {
        val raw = name.trim()
        val normalized = raw.lowercase()
        if (normalized.isEmpty()) return null
        val id = if (normalized.contains(':')) normalized else "minecraft:$normalized"
        val radius = if (spread.isFinite()) spread.coerceIn(0.0, MAX_PARTICLE_SPREAD) else DEFAULT_PARTICLE_SPREAD
        val velocity = if (speed.isFinite()) speed.coerceIn(0.0, MAX_PARTICLE_SPEED) else 0.0
        return StageEffectCommand.Particles(
            particleId = id,
            rawName = raw,
            count = count.coerceIn(1, MAX_PARTICLES),
            spread = radius,
            speed = velocity,
        )
    }
}
