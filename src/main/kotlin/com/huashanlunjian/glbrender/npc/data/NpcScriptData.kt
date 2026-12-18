package com.huashanlunjian.glbrender.npc.data

import net.minecraft.nbt.CompoundTag

/**
 * Persistent script routing. Empty IDs preserve the behavior of older saves: UUID lookup,
 * all world JavaScript hosts, and no required Python profile. Nothing here launches Python.
 * Kept in its own synced slot so editing other domains never retransmits up to ~24 KB of script text.
 */
data class NpcScriptData(
    val source: String = "",
    val enabled: Boolean = false,
    val nameId: String = "",
    val worldScriptId: String = "",
    val pythonScriptId: String = "",
) {
    val isActive: Boolean get() = enabled && source.isNotBlank()

    fun acceptsWorldScript(hostName: String): Boolean = worldScriptId.isEmpty() || worldScriptId == hostName

    fun coerced(): NpcScriptData = copy(
        source = source.take(MAX_SCRIPT_CHARS),
        nameId = nameId.trim().takeIf(::validId).orEmpty(),
        worldScriptId = worldScriptId.trim().takeIf(::validId).orEmpty(),
        pythonScriptId = pythonScriptId.trim().takeIf(::validId).orEmpty(),
    )

    fun toTag(): CompoundTag = CompoundTag().also { tag ->
        tag.putString(KEY_SOURCE, source)
        tag.putBoolean(KEY_ENABLED, enabled)
        tag.putString("NameId", nameId)
        tag.putString("WorldScriptId", worldScriptId)
        tag.putString("PythonScriptId", pythonScriptId)
    }

    companion object {
        /** Leaves headroom under SynchedEntityData's 32 KiB wire cap for 3-byte CJK chars (8000 × 3 = 24 KB). */
        const val MAX_SCRIPT_CHARS = 8000
        const val MAX_ID_CHARS = 64

        /** Exact, case-sensitive labels, not paths. Never silently truncate one ID into another. */
        fun validId(id: String): Boolean = id.length <= MAX_ID_CHARS &&
            id.all { it.isLetterOrDigit() || it == '_' || it == '-' || it == '.' }

        private const val KEY_SOURCE = "Source"
        private const val KEY_ENABLED = "Enabled"

        // Legacy entity-root NBT keys (v1 saves).
        private const val LEGACY_SOURCE = "GlbScriptSource"
        private const val LEGACY_ENABLED = "GlbScriptEnabled"

        fun fromTag(tag: CompoundTag): NpcScriptData = NpcScriptData(
            source = if (tag.contains(KEY_SOURCE)) tag.getString(KEY_SOURCE) else "",
            enabled = if (tag.contains(KEY_ENABLED)) tag.getBoolean(KEY_ENABLED) else false,
            nameId = tag.getString("NameId"),
            worldScriptId = tag.getString("WorldScriptId"),
            pythonScriptId = tag.getString("PythonScriptId"),
        ).coerced()

        fun fromLegacyEntityTag(tag: CompoundTag): NpcScriptData = NpcScriptData(
            source = if (tag.contains(LEGACY_SOURCE)) tag.getString(LEGACY_SOURCE) else "",
            enabled = if (tag.contains(LEGACY_ENABLED)) tag.getBoolean(LEGACY_ENABLED) else false,
        ).coerced()
    }
}
