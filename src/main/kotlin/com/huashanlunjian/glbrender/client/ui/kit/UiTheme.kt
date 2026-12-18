package com.huashanlunjian.glbrender.client.ui.kit

import com.huashanlunjian.glbrender.client.ui.core.UiFormatters
import net.minecraft.client.gui.GuiGraphics

/**
 * Shared visual theme and 2D chrome primitives for all GLB NPC editor screens and sub-screens.
 *
 * Centralizes palette colors, panel dimensions, 1px bordered panel rendering, inventory slot cells, color swatches,
 * and vertical scrollbars so screens never duplicate magic hex values or border fill calls.
 */
object UiTheme {
    const val EDITOR_PANEL_W: Int = 420
    const val EDITOR_PANEL_H: Int = 200
    const val SUB_PANEL_W: Int = 420
    const val SUB_PANEL_H: Int = 236

    const val COLOR_TITLE: Int = 0xFFFFFF
    const val COLOR_LABEL: Int = 0xE0E0E0
    const val COLOR_DIM: Int = 0x909090
    const val COLOR_HEADER: Int = 0xFFD479
    const val COLOR_SECTION: Int = 0x9FC8FF
    const val COLOR_TEXT: Int = 0xD8D8D8
    const val COLOR_ERROR: Int = 0xFF6B6B

    val PANEL_BG: Int = 0xF01E1E1E.toInt()
    val PANEL_BORDER: Int = 0xFF5A5A5A.toInt()
    val SLOT_BORDER: Int = 0xFF8B8B8B.toInt()
    val SLOT_BG: Int = 0xFF373737.toInt()
    val SCROLL_TRACK: Int = 0x40FFFFFF
    val SCROLL_THUMB: Int = 0x90FFFFFF.toInt()

    /** Draws the flat dark CNPC-style panel rectangle with a 1px border. */
    fun drawPanel(g: GuiGraphics, left: Int, top: Int, width: Int, height: Int) {
        val right = left + width
        val bottom = top + height
        g.fill(left, top, right, bottom, PANEL_BG)
        g.fill(left, top, right, top + 1, PANEL_BORDER)
        g.fill(left, bottom - 1, right, bottom, PANEL_BORDER)
        g.fill(left, top, left + 1, bottom, PANEL_BORDER)
        g.fill(right - 1, top, right, bottom, PANEL_BORDER)
    }

    /** Draws one 18x18 inventory slot cell centered around an item slot origin `(x, y)`. */
    fun drawSlotCell(g: GuiGraphics, x: Int, y: Int) {
        g.fill(x - 1, y - 1, x + 17, y + 17, SLOT_BORDER)
        g.fill(x, y, x + 16, y + 16, SLOT_BG)
    }

    /** Draws an opaque RGB color preview swatch. */
    fun drawColorSwatch(g: GuiGraphics, x: Int, y: Int, width: Int, height: Int, rgb: Int) {
        g.fill(x, y, x + width, y + height, UiFormatters.opaqueColor(rgb))
    }

    /** Draws a minimal vertical scrollbar track + thumb when [totalRows] exceeds [visibleRows]. */
    fun drawScrollbar(
        g: GuiGraphics,
        x: Int,
        top: Int,
        trackHeight: Int,
        totalRows: Int,
        visibleRows: Int,
        scroll: Int,
        width: Int = 3,
        minThumb: Int = 10,
    ) {
        val maxScroll = (totalRows - visibleRows).coerceAtLeast(0)
        if (maxScroll <= 0 || trackHeight <= 0 || totalRows <= 0) return
        val thumbHeight = maxOf(minThumb, trackHeight * visibleRows / totalRows).coerceAtMost(trackHeight)
        val clampedScroll = scroll.coerceIn(0, maxScroll)
        val thumbY = top + (trackHeight - thumbHeight) * clampedScroll / maxScroll
        g.fill(x, top, x + width, top + trackHeight, SCROLL_TRACK)
        g.fill(x, thumbY, x + width, thumbY + thumbHeight, SCROLL_THUMB)
    }
}
