package com.huashanlunjian.glbrender.npc.data

import net.minecraft.nbt.CompoundTag

/**
 * Persistent forced-clip override synced to the client renderer.
 *
 * Separate from runtime-only one-shot actions (`actionId`/`actionEpoch`) and the staging clock
 * (`animPaused`/`animSpeed`) which are intentionally never persisted to NBT.
 */
data class NpcClipData(
    val clip: String = "",
    val clipMode: Int = CLIP_LOOP,
    val clipSpeed: Float = 1f,
    val clipPhase: Float = 0f,
    val clipEpoch: Int = 0,
) {
    /** Forces [name] from the beginning (`phase = 0`, `epoch++`) in [mode]. */
    fun forceClip(name: String, mode: Int): NpcClipData = copy(
        clip = name.trim().take(MAX_CLIP_LENGTH),
        clipMode = mode.coerceIn(CLIP_LOOP, CLIP_ONCE),
        clipPhase = 0f,
        clipEpoch = clipEpoch + 1,
    )

    /** Seeks the active forced clip to normalized [phase] (`0..1`) on all tracking clients. */
    fun syncPhase(phase: Float): NpcClipData = copy(
        clipPhase = normalizePhase(phase),
        clipEpoch = clipEpoch + 1,
    )

    /** Returns to automatic locomotion clip selection. */
    fun cleared(): NpcClipData = copy(clip = "")

    fun coerced(): NpcClipData = copy(
        clip = clip.trim().take(MAX_CLIP_LENGTH),
        clipMode = clipMode.coerceIn(CLIP_LOOP, CLIP_ONCE),
        clipSpeed = coerceSpeed(clipSpeed),
        clipPhase = normalizePhase(clipPhase),
    )

    fun toTag(): CompoundTag = CompoundTag().also { tag ->
        tag.putString(KEY_CLIP, clip)
        tag.putInt(KEY_CLIP_MODE, clipMode)
        tag.putFloat(KEY_CLIP_SPEED, clipSpeed)
        tag.putFloat(KEY_CLIP_PHASE, clipPhase)
        tag.putInt(KEY_CLIP_EPOCH, clipEpoch)
    }

    companion object {
        const val CLIP_LOOP = 0
        const val CLIP_ONCE = 1
        const val CLIP_SPEED_MIN = 0.05f
        const val CLIP_SPEED_MAX = 8.0f
        const val MAX_CLIP_LENGTH = 128

        private const val KEY_CLIP = "Clip"
        private const val KEY_CLIP_MODE = "ClipMode"
        private const val KEY_CLIP_SPEED = "ClipSpeed"
        private const val KEY_CLIP_PHASE = "ClipPhase"
        private const val KEY_CLIP_EPOCH = "ClipEpoch"

        // Legacy entity-root NBT keys (v1 saves).
        private const val LEGACY_CLIP = "GlbClip"
        private const val LEGACY_CLIP_MODE = "GlbClipMode"
        private const val LEGACY_CLIP_SPEED = "GlbClipSpeed"
        private const val LEGACY_CLIP_PHASE = "GlbClipPhase"
        private const val LEGACY_CLIP_EPOCH = "GlbClipEpoch"

        fun coerceSpeed(value: Float): Float =
            if (value.isFinite()) value.coerceIn(CLIP_SPEED_MIN, CLIP_SPEED_MAX) else 1f

        fun normalizePhase(value: Float): Float =
            if (value.isFinite()) ((value % 1f) + 1f) % 1f else 0f

        fun fromTag(tag: CompoundTag): NpcClipData = NpcClipData(
            clip = if (tag.contains(KEY_CLIP)) tag.getString(KEY_CLIP) else "",
            clipMode = if (tag.contains(KEY_CLIP_MODE)) tag.getInt(KEY_CLIP_MODE) else CLIP_LOOP,
            clipSpeed = if (tag.contains(KEY_CLIP_SPEED)) tag.getFloat(KEY_CLIP_SPEED) else 1f,
            clipPhase = if (tag.contains(KEY_CLIP_PHASE)) tag.getFloat(KEY_CLIP_PHASE) else 0f,
            clipEpoch = if (tag.contains(KEY_CLIP_EPOCH)) tag.getInt(KEY_CLIP_EPOCH) else 0,
        )

        fun fromLegacyEntityTag(tag: CompoundTag): NpcClipData = NpcClipData(
            clip = if (tag.contains(LEGACY_CLIP)) tag.getString(LEGACY_CLIP) else "",
            clipMode = if (tag.contains(LEGACY_CLIP_MODE)) tag.getInt(LEGACY_CLIP_MODE) else CLIP_LOOP,
            clipSpeed = if (tag.contains(LEGACY_CLIP_SPEED)) tag.getFloat(LEGACY_CLIP_SPEED) else 1f,
            clipPhase = if (tag.contains(LEGACY_CLIP_PHASE)) tag.getFloat(LEGACY_CLIP_PHASE) else 0f,
            clipEpoch = if (tag.contains(LEGACY_CLIP_EPOCH)) tag.getInt(LEGACY_CLIP_EPOCH) else 0,
        ).coerced()
    }
}
