package com.huashanlunjian.glbrender.client.npc.editor

import com.huashanlunjian.glbrender.client.ui.kit.PanelScreen
import com.huashanlunjian.glbrender.client.ui.kit.UiTheme
import com.huashanlunjian.glbrender.net.bridge.ClientEventDispatcher
import com.huashanlunjian.glbrender.net.bridge.ClientNetEvent
import com.huashanlunjian.glbrender.net.transport.GlbNetwork
import com.huashanlunjian.glbrender.npc.net.RequestScriptConsolePacket
import com.huashanlunjian.glbrender.npc.script.GlbScriptConsoleSnapshot
import net.minecraft.client.gui.GuiGraphics
import net.minecraft.network.chat.Component
import net.minecraft.util.FormattedCharSequence

/**
 * Read-only script console: displays the last lines printed by the NPC's own script and world scripts plus each lane's
 * error state. Subscribes directly to [ClientNetEvent.ScriptConsoleSynced] via [PanelScreen.track] so `GlbClientBridge`
 * does not need to know about concrete editor screen classes.
 */
class GlbScriptConsoleScreen(
    val entityId: Int,
    onNavigateBack: () -> Unit,
) : PanelScreen("Script Console", UiTheme.SUB_PANEL_W, UiTheme.SUB_PANEL_H, onNavigateBack) {

    private var snapshot: GlbScriptConsoleSnapshot? = null
    private var scroll = 0
    private var refreshTicks = 0

    override val doneButtonWidth: Int = 58

    private data class Row(val text: FormattedCharSequence, val color: Int, val indent: Int)

    override fun buildContent() {
        track(
            ClientEventDispatcher.subscribe<ClientNetEvent.ScriptConsoleSynced> { event ->
                if (event.entityId == entityId) {
                    show(event.snapshot)
                }
            },
        )
        form.button(panelWidth - 134, panelHeight - 26, 62, "Refresh") { request() }
        request()
    }

    override fun tick() {
        super.tick()
        if (++refreshTicks >= REFRESH_TICKS) {
            refreshTicks = 0
            request()
        }
    }

    /** Updates the displayed console snapshot, preserving tail-follow unless the reader scrolled up. */
    fun show(newSnapshot: GlbScriptConsoleSnapshot) {
        val first = snapshot == null
        val wasAtEnd = scroll >= maxScroll()
        snapshot = newSnapshot
        scroll = if (first || wasAtEnd) maxScroll() else scroll.coerceIn(0, maxScroll())
    }

    private fun request() {
        GlbNetwork.sendToServer(RequestScriptConsolePacket(entityId))
    }

    private fun buildRows(): List<Row> {
        val snap = snapshot
            ?: return listOf(Row(Component.literal("Waiting for the server...").visualOrderText, UiTheme.COLOR_DIM, 0))
        val rows = ArrayList<Row>()
        val state = when {
            !snap.enabled -> "disabled"
            snap.errored -> "STOPPED after an error - see the server log"
            else -> "running"
        }
        addWrapped(
            rows,
            "Own script - ${snap.ownName} - $state",
            if (snap.errored) UiTheme.COLOR_ERROR else UiTheme.COLOR_HEADER,
            0,
        )
        when {
            !snap.enabled -> addWrapped(rows, "(enable it on Advanced - Script)", UiTheme.COLOR_DIM, INDENT)
            snap.ownLines.isEmpty() ->
                addWrapped(rows, "(no output yet - use print() in the script)", UiTheme.COLOR_DIM, INDENT)
            else -> snap.ownLines.forEach { addWrapped(rows, it, UiTheme.COLOR_TEXT, INDENT) }
        }
        rows += Row(Component.literal("").visualOrderText, UiTheme.COLOR_TEXT, 0)
        addWrapped(rows, "World scripts for this NPC - shared logs (${snap.world.size})", UiTheme.COLOR_HEADER, 0)
        if (snap.world.isEmpty()) {
            addWrapped(rows, "(no matching script loaded from config/glbrender/scripts/)", UiTheme.COLOR_DIM, INDENT)
        } else {
            for (section in snap.world) {
                val heading = if (section.errored) "${section.name} - ERROR (stopped)" else section.name
                addWrapped(
                    rows,
                    heading,
                    if (section.errored) UiTheme.COLOR_ERROR else UiTheme.COLOR_SECTION,
                    INDENT,
                )
                if (section.lines.isEmpty()) {
                    addWrapped(rows, "(no output)", UiTheme.COLOR_DIM, INDENT * 2)
                } else {
                    section.lines.forEach { addWrapped(rows, it, UiTheme.COLOR_TEXT, INDENT * 2) }
                }
            }
        }
        return rows
    }

    private fun addWrapped(rows: MutableList<Row>, text: String, color: Int, indent: Int) {
        if (text.isEmpty()) {
            rows += Row(Component.literal("").visualOrderText, color, indent)
            return
        }
        font.split(Component.literal(text), CONTENT_W - indent).forEach { rows += Row(it, color, indent) }
    }

    private fun visibleRows(): Int = CONTENT_H / font.lineHeight

    private fun maxScroll(): Int = (buildRows().size - visibleRows()).coerceAtLeast(0)

    override fun renderForeground(g: GuiGraphics, mouseX: Int, mouseY: Int, partialTick: Float) {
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
        UiTheme.drawScrollbar(
            g = g,
            x = left + panelWidth - 7,
            top = top + CONTENT_TOP,
            trackHeight = CONTENT_H,
            totalRows = rows.size,
            visibleRows = visible,
            scroll = scroll,
            minThumb = MIN_THUMB,
        )
        g.drawString(
            font,
            "auto-refresh 1s - wheel / PgUp / PgDn scroll",
            left + PAD,
            top + panelHeight - 19,
            UiTheme.COLOR_DIM,
            false,
        )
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

    private companion object {
        const val PAD = 12
        const val CONTENT_W = UiTheme.SUB_PANEL_W - PAD * 2
        const val INDENT = 8
        const val CONTENT_TOP = 28
        const val CONTENT_BOTTOM = 36
        const val CONTENT_H = UiTheme.SUB_PANEL_H - CONTENT_TOP - CONTENT_BOTTOM
        const val MIN_THUMB = 10
        const val REFRESH_TICKS = 20
        const val WHEEL_STEP = 3
        const val PAGE_STEP = 10

        const val KEY_PAGE_UP = 266
        const val KEY_PAGE_DOWN = 267
        const val KEY_HOME = 268
        const val KEY_END = 269
    }
}
