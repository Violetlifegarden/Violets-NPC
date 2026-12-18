package com.huashanlunjian.glbrender.client.npc.editor

import com.huashanlunjian.glbrender.client.ui.kit.PanelScreen
import com.huashanlunjian.glbrender.client.ui.kit.UiTheme
import com.huashanlunjian.glbrender.npc.GlbNpcAdvanced

/**
 * Shared shell for the Advanced sub-screens (Lines / Sounds / Marks / Factions / Dialogs / Linked NPC).
 *
 * Inherits the 420x236 panel chrome, label painting, reactive subscription tracking, and dirty-field flushing from
 * [PanelScreen], binding mutating helpers to [onCommit] (one SetAdvancedPacket per edit).
 */
abstract class GlbAdvancedSubScreen(
    title: String,
    protected val advanced: GlbNpcAdvanced,
    private val onCommit: () -> Unit,
    onNavigateBack: () -> Unit,
) : PanelScreen(title, UiTheme.SUB_PANEL_W, UiTheme.SUB_PANEL_H, onNavigateBack) {

    protected val advancedForm = form.withAutoCommit { commit() }

    protected abstract fun build()

    override fun buildContent() {
        build()
    }

    /** Pushes the edited block to the server; called after every control change. */
    protected fun commit() = onCommit()

    /** A text field that commits on Enter and on focus loss (with dirty-value deduplication). */
    protected fun text(x: Int, y: Int, w: Int, initial: String, maxLength: Int, assign: (String) -> Unit) {
        advancedForm.textField(x, y, w, initial, maxLength, commitOnBlur = true, assign = assign)
    }

    protected fun cycle(x: Int, y: Int, w: Int, options: Array<String>, initial: Int, assign: (Int) -> Unit) {
        advancedForm.cycle(x, y, w, options, initial, assign)
    }

    protected fun toggle(x: Int, y: Int, w: Int, initial: Boolean, assign: (Boolean) -> Unit) {
        advancedForm.toggle(x, y, w, initial, assign)
    }

    companion object {
        const val PANEL_W = UiTheme.SUB_PANEL_W
        const val PANEL_H = UiTheme.SUB_PANEL_H
        const val COLOR_LABEL = UiTheme.COLOR_LABEL
        const val COLOR_DIM = UiTheme.COLOR_DIM
    }
}
