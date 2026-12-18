package com.huashanlunjian.glbrender.client.npc.editor

import com.huashanlunjian.glbrender.npc.GlbNpcAdvanced

/**
 * CustomNPC `SubGuiNpcLines`: pick one of the six line categories, then edit its eight slots — line text plus an
 * optional sound id played with it. [GlbNpcAdvanced.orderedLines] is the category-wide Random/Ordered toggle.
 */
class GlbLinesSubScreen(
    advanced: GlbNpcAdvanced,
    onCommit: () -> Unit,
    onNavigateBack: () -> Unit,
) : GlbAdvancedSubScreen("Lines", advanced, onCommit, onNavigateBack) {

    private var category = 0

    override fun build() {
        var y = 28
        label(20, y + 5, "Category")
        // Category switch is local view state only; use raw `form` so it does not send an unchanged packet.
        form.cycle(90, y, 130, GlbNpcAdvanced.LINE_CATEGORY_NAMES, category) { index ->
            flushPendingEdits()
            category = index
            rebuildWidgets()
        }
        hint(240, y + 5, "Order")
        cycle(290, y, 100, arrayOf("Random", "Ordered"), if (advanced.orderedLines) 1 else 0) { index ->
            advanced.orderedLines = index == 1
        }
        y += 23
        hint(20, y, "Text")
        hint(250, y, "Sound id")
        y += 10
        for (slot in 0 until GlbNpcAdvanced.LINES_PER_CATEGORY) {
            val line = advanced.line(category, slot)
            hint(20, y + 5, "${slot + 1}")
            text(40, y, 195, line.text, GlbNpcAdvanced.MAX_TEXT) { line.text = it }
            text(250, y, 150, line.sound, GlbNpcAdvanced.MAX_SOUND) { line.sound = it }
            y += 18
        }
        hint(20, 214, "@target = the other party's name")
    }
}
