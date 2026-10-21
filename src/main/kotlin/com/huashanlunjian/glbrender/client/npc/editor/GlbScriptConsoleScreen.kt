package com.huashanlunjian.glbrender.client.npc.editor

import com.huashanlunjian.glbrender.npc.net.RequestScriptConsolePacket
import com.huashanlunjian.glbrender.npc.script.GlbScriptConsoleSnapshot
import net.minecraft.client.gui.GuiGraphics
import net.minecraft.client.gui.components.Button
import net.minecraft.client.gui.screens.Screen
import net.minecraft.network.chat.Component
import net.minecraft.util.FormattedCharSequence
import net.neoforged.neoforge.network.PacketDistributor

/**
 * Read-only script console: the last lines the NPC's own script and the world scripts printed (`print`/`console`),
 * plus each lane's error state. Scripts run on the server, so the screen pulls a snapshot on open and once a second
 * while it stays open; the server only answers while this player still holds the editor session for the NPC.
 *
 * It sits in the editor's sub-screen chain like the Script page: [returnTo] rebuilds the editor over the still-open
 * menu, so the editing session is never closed by peeking at logs.
 */
class GlbScriptConsoleScreen(
    val entityId: Int,
    private val returnTo: () -> Screen?,
) : Screen(Component.literal("Script Console")) {

    private var snapshot: GlbScriptConsoleSnapshot? = null
    private var scroll = 0
    private var refreshTicks = 0
    private var left = 0
    private var top = 0

    // Pre-wrapped visual line: `Font.split` yields FormattedCharSequence, so plain text is converted at build time and
    // both kinds draw through the same GuiGraphics overload.
    private data class Row(val text: FormattedCharSequence, val color: Int, val indent: Int)

    override fun init() {
        super.init()
        left = (width - PANEL_W) / 2
        top = (height - PANEL_H) / 2
        addRenderableWidget(
            Button.builder(Component.literal("Refresh")) { request() }
                .bounds(left + PANEL_W - 134, top + PANEL_H - 26, 62, 20)
                .build(),
        )
        addRenderableWidget(
            Button.builder(Component.literal("Done")) { onClose() }
                .bounds(left + PANEL_W - 68, top + PANEL_H - 26, 58, 20)
                .build(),
        )
        request()
    }

    override fun tick() {
        super.tick()
        if (++refreshTicks >= REFRESH_TICKS) {
            refreshTicks = 0
            request()
        }
    }

    /** Called from the common network hook; replies for another NPC are ignored. */
    fun show(newSnapshot: GlbScriptConsoleSnapshot) {
        val first = snapshot == null
        val wasAtEnd = scroll >= maxScroll()
        snapshot = newSnapshot
        // Follow the tail unless the reader scrolled up: a console that keeps jumping to the top is unusable live.
        scroll = if (first || wasAtEnd) maxScroll() else scroll.coerceIn(0, maxScroll())
    }

    private fun request() {
        PacketDistributor.sendToServer(RequestScriptConsolePacket(entityId))
    }

    private fun buildRows(): List<Row> {
        val snapshot = snapshot ?: return listOf(Row(Component.literal("Waiting for the server...").visualOrderText, COLOR_DIM, 0))
        val rows = ArrayList<Row>()
        val state = when {
            !snapshot.enabled -> "disabled"
            snapshot.errored -> "STOPPED after an error - see the server log"
            else -> "running"
        }
        addWrapped(rows, "Own script - ${snapshot.ownName} - $state", if (snapshot.errored) COLOR_ERROR else COLOR_HEADER, 0)
        when {
            !snapshot.enabled -> addWrapped(rows, "(enable it on Advanced - Script)", COLOR_DIM, INDENT)
            snapshot.ownLines.isEmpty() ->
                addWrapped(rows, "(no output yet - use print() in the script)", COLOR_DIM, INDENT)
            else -> snapshot.ownLines.forEach { addWrapped(rows, it, COLOR_TEXT, INDENT) }
        }
        rows += Row(Component.literal("").visualOrderText, COLOR_TEXT, 0)
        addWrapped(rows, "World scripts - shared by every NPC (${snapshot.world.size})", COLOR_HEADER, 0)
        if (snapshot.world.isEmpty()) {
            addWrapped(rows, "(none loaded from config/glbrender/scripts/)", COLOR_DIM, INDENT)
        } else {
            for (section in snapshot.world) {
                val heading = if (section.errored) "${section.name} - ERROR (stopped)" else section.name
                addWrapped(rows, heading, if (section.errored) COLOR_ERROR else COLOR_SECTION, INDENT)
                if (section.lines.isEmpty()) {
                    addWrapped(rows, "(no output)", COLOR_DIM, INDENT * 2)
                } else {
                    section.lines.forEach { addWrapped(rows, it, COLOR_TEXT, INDENT * 2) }
                }
            }
        }
        return rows
    }

    /**
     * Wraps one logical line to the content width. `Font.split` needs a width in pixels, so long `print` output and
     * long section names stay inside the panel instead of being clipped at its edge.
     */
    private fun addWrapped(rows: MutableList<Row>, text: String, color: Int, indent: Int) {
        if (text.isEmpty()) {
            rows += Row(Component.literal("").visualOrderText, color, indent)
            return
        }
        font.split(Component.literal(text), CONTENT_W - indent).forEach { rows += Row(it, color, indent) }
    }

    private fun visibleRows(): Int = CONTENT_H / font.lineHeight

    private fun maxScroll(): Int = (buildRows().size - visibleRows()).coerceAtLeast(0)

    override fun render(g: GuiGraphics, mouseX: Int, mouseY: Int, partialTick: Float) {
        renderBackground(g, mouseX, mouseY, partialTick)
        val right = left + PANEL_W
        val bottom = top + PANEL_H
        g.fill(left, top, right, bottom, PANEL_BG)
        g.fill(left, top, right, top + 1, PANEL_BORDER)
        g.fill(left, bottom - 1, right, bottom, PANEL_BORDER)
        g.fill(left, top, left + 1, bottom, PANEL_BORDER)
        g.fill(right - 1, top, right, bottom, PANEL_BORDER)
        g.drawCenteredString(font, title, left + PANEL_W / 2, top + 8, 0xFFFFFF)

        val rows = buildRows()
        val visible = visibleRows()
        val maxScroll = (rows.size - visible).coerceAtLeast(0)
        if (scroll > maxScroll) scroll = maxScroll
        val end = minOf(rows.size, scroll + visible)
        var y = top + CONTENT_TOP
        for (index in scroll until end) {
            val row = rows[index]
            g.drawString(font, row.text, left + PAD + row.indent, y, row.color, false)
            y += font.lineHeight
        }
        if (maxScroll > 0) {
            val trackTop = top + CONTENT_TOP
            val trackBottom = top + CONTENT_TOP + CONTENT_H
            val trackHeight = trackBottom - trackTop
            val thumbHeight = maxOf(MIN_THUMB, trackHeight * visible / rows.size)
            val thumbY = trackTop + (trackHeight - thumbHeight) * scroll / maxScroll
            g.fill(right - 7, trackTop, right - 4, trackBottom, 0x40FFFFFF)
            g.fill(right - 7, thumbY, right - 4, thumbY + thumbHeight, 0x90FFFFFF.toInt())
        }
        g.drawString(font, "auto-refresh 1s - wheel / PgUp / PgDn scroll", left + PAD, top + PANEL_H - 19, COLOR_DIM, false)
        renderables.forEach { it.render(g, mouseX, mouseY, partialTick) }
    }

    override fun mouseScrolled(mouseX: Double, mouseY: Double, scrollX: Double, scrollY: Double): Boolean {
        if (scrollY == 0.0) return super.mouseScrolled(mouseX, mouseY, scrollX, scrollY)
        scroll = (scroll + if (scrollY > 0) -WHEEL_STEP else WHEEL_STEP).coerceIn(0, maxScroll())
        return true
    }

    override fun keyPressed(keyCode: Int, scanCode: Int, modifiers: Int): Boolean = when (keyCode) {
        KEY_PAGE_UP -> {
            scroll = (scroll - PAGE_STEP).coerceAtLeast(0)
            true
        }
        KEY_PAGE_DOWN -> {
            scroll = (scroll + PAGE_STEP).coerceAtMost(maxScroll())
            true
        }
        KEY_HOME -> {
            scroll = 0
            true
        }
        KEY_END -> {
            scroll = maxScroll()
            true
        }
        else -> super.keyPressed(keyCode, scanCode, modifiers)
    }

    override fun isPauseScreen(): Boolean = false

    override fun onClose() {
        minecraft?.setScreen(returnTo())
    }

    private companion object {
        const val PANEL_W = 420
        const val PANEL_H = 236
        const val PAD = 12
        const val CONTENT_W = PANEL_W - PAD * 2
        const val INDENT = 8
        const val CONTENT_TOP = 28
        const val CONTENT_BOTTOM = 36
        const val CONTENT_H = PANEL_H - CONTENT_TOP - CONTENT_BOTTOM
        const val MIN_THUMB = 10
        const val REFRESH_TICKS = 20
        const val WHEEL_STEP = 3
        const val PAGE_STEP = 10

        const val KEY_PAGE_UP = 266
        const val KEY_PAGE_DOWN = 267
        const val KEY_HOME = 268
        const val KEY_END = 269

        const val COLOR_HEADER = 0xFFD479
        const val COLOR_SECTION = 0x9FC8FF
        const val COLOR_TEXT = 0xD8D8D8
        const val COLOR_DIM = 0x909090
        const val COLOR_ERROR = 0xFF6B6B
        val PANEL_BG = 0xF01E1E1E.toInt()
        val PANEL_BORDER = 0xFF5A5A5A.toInt()
    }
}
