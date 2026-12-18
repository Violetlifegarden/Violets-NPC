package com.huashanlunjian.glbrender.npc.builder

import net.minecraft.nbt.CompoundTag

/** Offsets use world axes, relative to the NPC's saved site marker. */
data class BuilderConfig(
    val enabled: Boolean = false,
    val blueprint: String = "glbrender:workshop",
    val flying: Boolean = false,
    val offsetX: Int = 2,
    val offsetY: Int = 0,
    val offsetZ: Int = 0,
    val siteRevision: Int = 0,
) {
    fun toTag() = CompoundTag().also {
        it.putBoolean("Enabled", enabled)
        it.putString("Blueprint", blueprint.trim().take(MAX_ID))
        it.putBoolean("Flying", flying)
        it.putInt("OffsetX", offsetX.coerceIn(-RANGE, RANGE))
        it.putInt("OffsetY", offsetY.coerceIn(-RANGE, RANGE))
        it.putInt("OffsetZ", offsetZ.coerceIn(-RANGE, RANGE))
        it.putInt("SiteRevision", siteRevision)
    }

    companion object {
        const val MAX_ID = 128
        const val RANGE = 32
        fun fromTag(tag: CompoundTag): BuilderConfig {
            val base = BuilderConfig()
            return BuilderConfig(
                enabled = tag.getBoolean("Enabled"),
                blueprint = if (tag.contains("Blueprint")) tag.getString("Blueprint").trim().take(MAX_ID) else base.blueprint,
                flying = tag.getBoolean("Flying"),
                offsetX = if (tag.contains("OffsetX")) tag.getInt("OffsetX").coerceIn(-RANGE, RANGE) else base.offsetX,
                offsetY = tag.getInt("OffsetY").coerceIn(-RANGE, RANGE),
                offsetZ = tag.getInt("OffsetZ").coerceIn(-RANGE, RANGE),
                siteRevision = tag.getInt("SiteRevision"),
            )
        }
    }
}
