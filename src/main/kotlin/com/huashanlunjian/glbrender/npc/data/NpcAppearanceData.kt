package com.huashanlunjian.glbrender.npc.data

import com.huashanlunjian.glbrender.npc.GlbModelDescriptor
import net.minecraft.nbt.CompoundTag

/**
 * Per-instance visual & placement overrides for an NPC.
 *
 * Transform fields use [Float.NaN] as "inherit from [GlbModelDescriptor]" so per-instance overrides
 * stay minimal and track model descriptor updates automatically.
 */
data class NpcAppearanceData(
    val modelId: String = "",
    val scale: Float = Float.NaN,
    val yawOffset: Float = Float.NaN,
    val groundOffsetY: Float = Float.NaN,
    val visible: Boolean = true,
    val glowing: Boolean = false,
    val tint: Int = NO_TINT,
    val materialMode: Int = MATERIAL_PBR,
) {
    fun effectiveScale(descriptor: GlbModelDescriptor): Float =
        scale.takeUnless { it.isNaN() } ?: descriptor.scale

    fun effectiveYawOffset(descriptor: GlbModelDescriptor): Float =
        yawOffset.takeUnless { it.isNaN() } ?: descriptor.yawOffset

    fun effectiveGroundOffsetY(descriptor: GlbModelDescriptor): Float =
        groundOffsetY.takeUnless { it.isNaN() } ?: descriptor.groundOffsetY

    /** Single source of truth for clamping appearance values coming from packets, scripts, or NBT. */
    fun coerced(): NpcAppearanceData = copy(
        modelId = modelId.trim(),
        scale = if (scale.isFinite()) scale.coerceIn(SCALE_MIN, SCALE_MAX) else Float.NaN,
        yawOffset = if (yawOffset.isFinite()) yawOffset.coerceIn(-MAX_YAW_OFFSET, MAX_YAW_OFFSET) + 0.0f else Float.NaN,
        groundOffsetY = if (groundOffsetY.isFinite()) {
            groundOffsetY.coerceIn(-MAX_GROUND_OFFSET, MAX_GROUND_OFFSET) + 0.0f
        } else {
            Float.NaN
        },
        materialMode = materialMode.coerceIn(MATERIAL_PBR, MATERIAL_UNLIT),
    )

    fun toTag(): CompoundTag = CompoundTag().also { tag ->
        tag.putString(KEY_MODEL_ID, modelId)
        if (!scale.isNaN()) tag.putFloat(KEY_SCALE, scale)
        if (!yawOffset.isNaN()) tag.putFloat(KEY_YAW_OFFSET, yawOffset)
        if (!groundOffsetY.isNaN()) tag.putFloat(KEY_GROUND_OFFSET_Y, groundOffsetY)
        tag.putBoolean(KEY_VISIBLE, visible)
        tag.putBoolean(KEY_GLOWING, glowing)
        tag.putInt(KEY_TINT, tint)
        tag.putInt(KEY_MATERIAL_MODE, materialMode)
    }

    companion object {
        /** Opaque white packed `0xAARRGGBB`: identity for vertex-tint multiply (no tint). */
        const val NO_TINT = -1

        const val MATERIAL_PBR = 0
        const val MATERIAL_VANILLA = 1
        const val MATERIAL_UNLIT = 2

        const val SCALE_MIN = 0.01f
        const val SCALE_MAX = 16.0f
        const val MAX_YAW_OFFSET = 360f
        const val MAX_GROUND_OFFSET = 16f

        private const val KEY_MODEL_ID = "ModelId"
        private const val KEY_SCALE = "Scale"
        private const val KEY_YAW_OFFSET = "YawOffset"
        private const val KEY_GROUND_OFFSET_Y = "GroundOffsetY"
        private const val KEY_VISIBLE = "Visible"
        private const val KEY_GLOWING = "Glowing"
        private const val KEY_TINT = "Tint"
        private const val KEY_MATERIAL_MODE = "MaterialMode"

        // Legacy entity-root NBT keys (v1 saves).
        private const val LEGACY_MODEL_ID = "GlbModelId"
        private const val LEGACY_SCALE = "GlbScale"
        private const val LEGACY_YAW_OFFSET = "GlbYawOffset"
        private const val LEGACY_GROUND_OFFSET_Y = "GlbGroundOffsetY"
        private const val LEGACY_VISIBLE = "GlbVisible"
        private const val LEGACY_GLOWING = "GlbGlowing"
        private const val LEGACY_TINT = "GlbTint"
        private const val LEGACY_MATERIAL_MODE = "GlbMaterialMode"
        private const val LEGACY_PBR = "GlbPbr"

        fun fromTag(tag: CompoundTag): NpcAppearanceData = NpcAppearanceData(
            modelId = if (tag.contains(KEY_MODEL_ID)) tag.getString(KEY_MODEL_ID) else "",
            scale = if (tag.contains(KEY_SCALE)) tag.getFloat(KEY_SCALE) else Float.NaN,
            yawOffset = if (tag.contains(KEY_YAW_OFFSET)) tag.getFloat(KEY_YAW_OFFSET) else Float.NaN,
            groundOffsetY = if (tag.contains(KEY_GROUND_OFFSET_Y)) tag.getFloat(KEY_GROUND_OFFSET_Y) else Float.NaN,
            visible = if (tag.contains(KEY_VISIBLE)) tag.getBoolean(KEY_VISIBLE) else true,
            glowing = if (tag.contains(KEY_GLOWING)) tag.getBoolean(KEY_GLOWING) else false,
            tint = if (tag.contains(KEY_TINT)) tag.getInt(KEY_TINT) else NO_TINT,
            materialMode = if (tag.contains(KEY_MATERIAL_MODE)) tag.getInt(KEY_MATERIAL_MODE) else MATERIAL_PBR,
        )

        /** Migrates v1 top-level `Glb*` entity NBT keys into [NpcAppearanceData]. */
        fun fromLegacyEntityTag(tag: CompoundTag): NpcAppearanceData {
            val materialMode = when {
                tag.contains(LEGACY_MATERIAL_MODE) -> tag.getInt(LEGACY_MATERIAL_MODE)
                tag.contains(LEGACY_PBR) -> if (tag.getBoolean(LEGACY_PBR)) MATERIAL_PBR else MATERIAL_VANILLA
                else -> MATERIAL_PBR
            }
            return NpcAppearanceData(
                modelId = if (tag.contains(LEGACY_MODEL_ID)) tag.getString(LEGACY_MODEL_ID) else "",
                scale = if (tag.contains(LEGACY_SCALE)) tag.getFloat(LEGACY_SCALE) else Float.NaN,
                yawOffset = if (tag.contains(LEGACY_YAW_OFFSET)) tag.getFloat(LEGACY_YAW_OFFSET) else Float.NaN,
                groundOffsetY = if (tag.contains(LEGACY_GROUND_OFFSET_Y)) {
                    tag.getFloat(LEGACY_GROUND_OFFSET_Y)
                } else {
                    Float.NaN
                },
                visible = if (tag.contains(LEGACY_VISIBLE)) tag.getBoolean(LEGACY_VISIBLE) else true,
                glowing = if (tag.contains(LEGACY_GLOWING)) tag.getBoolean(LEGACY_GLOWING) else false,
                tint = if (tag.contains(LEGACY_TINT)) tag.getInt(LEGACY_TINT) else NO_TINT,
                materialMode = materialMode,
            ).coerced()
        }
    }
}
