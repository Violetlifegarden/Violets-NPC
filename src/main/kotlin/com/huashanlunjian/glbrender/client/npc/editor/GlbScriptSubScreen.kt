package com.huashanlunjian.glbrender.client.npc.editor

import net.minecraft.client.gui.GuiGraphics
import net.minecraft.client.gui.components.Button
import net.minecraft.client.gui.screens.Screen
import net.minecraft.network.chat.Component

/**
 * CustomNPC `GuiNpcScript` analogue: the per-NPC script page. It edits a local copy of the NPC's script text and its
 * enable flag, and hands both back through [onCommit] when the screen closes (Done or Esc) — one SetScriptPacket, not
 * one per keystroke. The server evaluates the new source on the NPC's next event; a syntax error is latched and logged
 * once by [com.huashanlunjian.glbrender.npc.script.GlbScriptHost], same as the world scripts.
 *
 * World scripts in `config/glbrender/scripts/` keep running for every NPC; this page only controls the NPC's own
 * script, which runs in addition to them.
 */
class GlbScriptSubScreen(
    private var source: String,
    private var enabled: Boolean,
    private val onCommit: (String, Boolean) -> Unit,
    private val returnTo: () -> Screen?,
) : Screen(Component.literal("Script")) {

    private var left = 0
    private var top = 0
    private val labels = ArrayList<Label>()
    private lateinit var field: GlbScriptField

    private data class Label(val x: Int, val y: Int, val text: String, val color: Int = COLOR_LABEL)

    override fun init() {
        super.init()
        left = (width - PANEL_W) / 2
        top = (height - PANEL_H) / 2
        labels.clear()
        label(10, 24, "Enabled")
        label(140, 24, "init / tick / interact · say / walkTo / lookAt / playClip", COLOR_DIM)
        addRenderableWidget(
            GlbToggleYesNo(left + 70, top + 20, 60, enabled) { value -> enabled = value },
        )
        field = GlbScriptField(font, left + 10, top + 44, PANEL_W - 20, 166, source)
        addRenderableWidget(field)
        setFocused(field)
        addRenderableWidget(
            Button.builder(Component.literal("Clear")) { field.setValue("") }
                .bounds(left + PANEL_W - 128, top + PANEL_H - 24, 56, 20)
                .build(),
        )
        addRenderableWidget(
            Button.builder(Component.literal("Done")) { onClose() }
                .bounds(left + PANEL_W - 66, top + PANEL_H - 24, 56, 20)
                .build(),
        )
        label(10, PANEL_H - 19, "Saved on close. Runs on the server; world scripts still apply.", COLOR_DIM)
    }

    private fun label(x: Int, y: Int, text: String, color: Int = COLOR_LABEL) {
        labels.add(Label(x, y, text, color))
    }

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
        labels.forEach { g.drawString(font, it.text, left + it.x, top + it.y, it.color, false) }
        renderables.forEach { it.render(g, mouseX, mouseY, partialTick) }
    }

    override fun isPauseScreen(): Boolean = false

    override fun onClose() {
        onCommit(field.value, enabled)
        minecraft?.setScreen(returnTo())
    }

    private companion object {
        const val PANEL_W = 420
        const val PANEL_H = 236
        const val COLOR_LABEL = 0xE0E0E0
        const val COLOR_DIM = 0x909090
        val PANEL_BG = 0xF01E1E1E.toInt()
        val PANEL_BORDER = 0xFF5A5A5A.toInt()
    }
}
