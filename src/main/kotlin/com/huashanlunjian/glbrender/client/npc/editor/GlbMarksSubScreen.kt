package com.huashanlunjian.glbrender.client.npc.editor

import com.huashanlunjian.glbrender.client.ui.core.UiFormatters
import com.huashanlunjian.glbrender.client.ui.kit.UiTheme
import com.huashanlunjian.glbrender.npc.GlbNpcAdvanced
import com.huashanlunjian.glbrender.npc.GlbNpcMark
import net.minecraft.client.gui.GuiGraphics

/**
 * CustomNPC `GuiNPCMarks`: nine mark slots, each a type and 6-digit hex color with an inline preview swatch.
 */
class GlbMarksSubScreen(
    advanced: GlbNpcAdvanced,
    onCommit: () -> Unit,
    onNavigateBack: () -> Unit,
) : GlbAdvancedSubScreen("Marks", advanced, onCommit, onNavigateBack) {

    override fun build() {
        var y = 28
        label(20, y + 5, "Type")
        label(170, y + 5, "Color (hex)")
        y += 20
        for (slot in 0 until GlbNpcAdvanced.MAX_MARKS) {
            val mark = advanced.marks[slot]
            hint(20, y + 5, "${slot + 1}")
            cycle(40, y, 120, GlbNpcMark.TYPE_OPTIONS, mark.type) { index ->
                mark.type = index
            }
            text(170, y, 80, UiFormatters.rgbToHex(mark.color), 6) { value ->
                UiFormatters.parseRgbHex(value)?.let { mark.color = it }
            }
            y += 18
        }
        hint(20, 214, "Marks appear above the name tag; None hides the slot.")
    }

    override fun renderForeground(g: GuiGraphics, mouseX: Int, mouseY: Int, partialTick: Float) {
        for (slot in 0 until GlbNpcAdvanced.MAX_MARKS) {
            val y = 48 + slot * 18
            UiTheme.drawColorSwatch(g, left + 262, top + y + 3, 16, 12, advanced.marks[slot].color)
        }
    }
}
