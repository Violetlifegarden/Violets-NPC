package com.huashanlunjian.glbrender.npc.data

import com.huashanlunjian.glbrender.npc.GlbNpcAdvanced
import net.minecraft.nbt.CompoundTag

/**
 * Social, dialogue, voice, overhead marks, and faction configuration domain.
 */
data class NpcSocialData(
    val dialogsRaw: String = "",
    val advanced: GlbNpcAdvanced = GlbNpcAdvanced(),
) {
    /** Non-empty inline dialog lines in talk order (split on `|`). */
    val dialogLines: List<String>
        get() = dialogsRaw.split('|').map { it.trim() }.filter { it.isNotEmpty() }

    fun withDialogLines(lines: List<String>): NpcSocialData =
        copy(dialogsRaw = lines.joinToString("|"))

    fun coerced(): NpcSocialData = NpcSocialData(
        dialogsRaw = dialogsRaw.take(MAX_DIALOG_CHARS),
        advanced = advanced.coerced(),
    )

    fun toTag(): CompoundTag = CompoundTag().also { tag ->
        tag.putString(KEY_DIALOGS, dialogsRaw)
        tag.put(KEY_ADVANCED, advanced.toTag())
    }

    companion object {
        const val MAX_DIALOG_CHARS = 1024

        private const val KEY_DIALOGS = "Dialogs"
        private const val KEY_ADVANCED = "Advanced"

        // Legacy entity-root NBT keys (v1 saves).
        private const val LEGACY_DIALOGS = "GlbDialogs"
        private const val LEGACY_ADVANCED = "GlbAdvanced"

        fun fromTag(tag: CompoundTag): NpcSocialData = NpcSocialData(
            dialogsRaw = if (tag.contains(KEY_DIALOGS)) tag.getString(KEY_DIALOGS) else "",
            advanced = if (tag.contains(KEY_ADVANCED)) {
                GlbNpcAdvanced.fromTag(tag.getCompound(KEY_ADVANCED))
            } else {
                GlbNpcAdvanced()
            },
        )

        fun fromLegacyEntityTag(tag: CompoundTag): NpcSocialData = NpcSocialData(
            dialogsRaw = if (tag.contains(LEGACY_DIALOGS)) tag.getString(LEGACY_DIALOGS) else "",
            advanced = if (tag.contains(LEGACY_ADVANCED)) {
                GlbNpcAdvanced.fromTag(tag.getCompound(LEGACY_ADVANCED))
            } else {
                GlbNpcAdvanced()
            },
        ).coerced()
    }
}
