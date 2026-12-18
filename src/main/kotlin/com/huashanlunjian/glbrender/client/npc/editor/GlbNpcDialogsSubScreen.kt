package com.huashanlunjian.glbrender.client.npc.editor

import com.huashanlunjian.glbrender.client.npc.world.GlbNpcWorldCache
import com.huashanlunjian.glbrender.npc.GlbNpcAdvanced

/**
 * Advanced -> Dialogs (CustomNPC's twelve option slots): binds world dialog ids across two 6-row pages.
 * Subscribes reactively to [GlbNpcWorldCache] so newly added or renamed world dialogs appear immediately.
 */
class GlbNpcDialogsSubScreen(
    advanced: GlbNpcAdvanced,
    onCommit: () -> Unit,
    onNavigateBack: () -> Unit,
) : GlbAdvancedSubScreen("Dialogs", advanced, onCommit, onNavigateBack) {

    private var page = 0

    override fun build() {
        track(GlbNpcWorldCache.subscribe { _, _ -> requestRefresh() })

        val dialogs = GlbNpcWorldCache.dialogs()
        val options = arrayOf(NONE_LABEL) + dialogs.map { it.title }.toTypedArray()

        // Page switch is local view state only; use raw `form` so it does not send an unchanged advanced packet.
        form.cycle(150, 8, 160, PAGE_LABELS, page) { index ->
            page = index
            rebuildWidgets()
        }

        val first = page * SLOTS_PER_PAGE
        for (row in 0 until SLOTS_PER_PAGE) {
            val slot = first + row
            val y = 40 + row * ROW_PITCH
            label(20, y + 6, "Slot ${slot + 1}")
            val initial = dialogs.indexOfFirst { it.id == advanced.dialogIds[slot] } + 1
            cycle(130, y, 250, options, initial.coerceAtLeast(0)) { index ->
                advanced.dialogIds[slot] = dialogs.getOrNull(index - 1)?.id ?: 0
            }
        }

        hint(20, 202, "Dialogs are defined in Global -> Dialogs.")
    }

    private companion object {
        const val NONE_LABEL = "None"
        const val SLOTS_PER_PAGE = 6
        const val ROW_PITCH = 26
        val PAGE_LABELS = arrayOf("Slots 1-6", "Slots 7-12")
    }
}
