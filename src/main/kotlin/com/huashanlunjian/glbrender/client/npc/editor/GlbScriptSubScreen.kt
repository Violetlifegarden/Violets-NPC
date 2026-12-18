package com.huashanlunjian.glbrender.client.npc.editor

import com.huashanlunjian.glbrender.client.ui.kit.PanelScreen
import com.huashanlunjian.glbrender.client.ui.kit.UiTheme
import com.huashanlunjian.glbrender.npc.data.NpcScriptData
import net.minecraft.client.gui.GuiGraphics
import net.minecraft.client.gui.components.Tooltip
import net.minecraft.network.chat.Component

/** Edit one actor's assignments together. Only the live Python status is read from the entity every frame. */
class GlbScriptSubScreen(
    private var draft: NpcScriptData,
    private val uuid: String,
    private val controller: () -> String?,
    private val onCommit: (NpcScriptData) -> Unit,
    onNavigateBack: () -> Unit,
) : PanelScreen("Script assignments", UiTheme.SUB_PANEL_W, UiTheme.SUB_PANEL_H, onNavigateBack) {

    private lateinit var field: GlbScriptField

    override val doneButtonBottomMargin: Int = 24

    private fun idField(x: Int, y: Int, width: Int, initial: String, help: String, update: (String) -> Unit) {
        val box = form.textField(x, y, width, initial, NpcScriptData.MAX_ID_CHARS, assign = update)
        box.setFilter(NpcScriptData::validId)
        box.setResponder(update) // Keep even a focused field across a resize.
        box.tooltip = Tooltip.create(Component.literal("$help IDs: letters, numbers, _ . - (case-sensitive)."))
    }

    override fun buildContent() {
        if (::field.isInitialized) draft = draft.copy(source = field.value)
        label(10, 26, "Name ID")
        idField(58, 21, 116, draft.nameId, "Unique alias for this NPC. Blank: use UUID.") {
            draft = draft.copy(nameId = it)
        }
        hint(182, 26, uuid)
        label(10, 49, "World JS")
        idField(58, 44, 116, draft.worldScriptId, "Exact file (e.g. guide.js) or package name. Blank: all world scripts.") {
            draft = draft.copy(worldScriptId = it)
        }
        label(182, 49, "Python script ID")
        idField(270, 44, 140, draft.pythonScriptId, "Required script_id for Python bind. Blank: unrestricted. Does not start Python.") {
            draft = draft.copy(pythonScriptId = it)
        }
        label(10, 73, "Inline JS")
        form.toggle(58, 67, 50, draft.enabled) { draft = draft.copy(enabled = it) }
        field = form.widget(GlbScriptField(font, left + 10, top + 90, panelWidth - 20, 118, draft.source))
        setFocused(field)
        form.button(panelWidth - 134, panelHeight - 24, 62, "Clear JS") { field.setValue("") }
        hint(10, panelHeight - 18, "Saved on close. Blank World JS = all scripts.")
    }

    override fun renderForeground(g: GuiGraphics, mouseX: Int, mouseY: Int, partialTick: Float) {
        val active = controller()
        val status = when (active) {
            null -> "Python: disconnected"
            "" -> "Python: connected (no script ID)"
            else -> "Python connected: $active"
        }
        g.drawString(font, font.plainSubstrByWidth(status, panelWidth - 126), left + 116, top + 73,
            if (active == null) UiTheme.COLOR_DIM else UiTheme.COLOR_HEADER, false)
    }

    override fun onBeforeClose() {
        onCommit(draft.copy(source = field.value))
    }
}
