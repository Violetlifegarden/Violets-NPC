package com.huashanlunjian.glbrender.client.npc.editor

import com.huashanlunjian.glbrender.client.npc.world.GlbNpcWorldCache
import com.huashanlunjian.glbrender.npc.GlbNpcAdvanced

/**
 * Advanced -> Linked NPC: picks one name from the world linked-NPC list.
 * Subscribes reactively to [GlbNpcWorldCache] so world list changes reflect immediately.
 */
class GlbLinkedNpcSubScreen(
    advanced: GlbNpcAdvanced,
    onCommit: () -> Unit,
    onNavigateBack: () -> Unit,
) : GlbAdvancedSubScreen("Linked NPC", advanced, onCommit, onNavigateBack) {

    override fun build() {
        track(GlbNpcWorldCache.subscribe { _, _ -> requestRefresh() })

        val names = GlbNpcWorldCache.linkedNames()
        val options = arrayOf(NONE_LABEL) + names.toTypedArray()
        val initial = names.indexOf(advanced.linkedName) + 1

        label(20, 34, "Linked NPC")
        form.cycle(150, 28, 240, options, initial.coerceAtLeast(0)) { index ->
            advanced.linkedName = names.getOrNull(index - 1) ?: ""
            commit()
            rebuildWidgets()
        }

        hint(20, 72, "Names are managed in Global -> Linked NPCs.")
        if (advanced.linkedName.isNotEmpty()) {
            label(20, 96, "Currently linked to: ${advanced.linkedName}")
        }
    }

    private companion object {
        const val NONE_LABEL = "None"
    }
}
