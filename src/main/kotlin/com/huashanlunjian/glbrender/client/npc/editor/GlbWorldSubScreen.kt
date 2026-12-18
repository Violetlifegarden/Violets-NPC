package com.huashanlunjian.glbrender.client.npc.editor

import com.huashanlunjian.glbrender.client.npc.world.GlbNpcWorldCache
import com.huashanlunjian.glbrender.client.ui.core.PagedListState
import com.huashanlunjian.glbrender.client.ui.kit.PanelScreen
import com.huashanlunjian.glbrender.client.ui.kit.UiTheme
import com.huashanlunjian.glbrender.net.transport.GlbNetwork
import com.huashanlunjian.glbrender.npc.net.SetWorldSectionPacket
import com.huashanlunjian.glbrender.npc.world.GlbNpcWorldData
import net.minecraft.client.gui.GuiGraphics
import net.minecraft.nbt.CompoundTag
import net.minecraft.network.chat.Component

/**
 * Shared shell for the Global tab's world managers (Factions / Dialogs / Linked NPCs / Transport).
 *
 * Uses [PagedListState] for one-entry-per-page navigation and subscribes reactively to [GlbNpcWorldCache] via
 * [PanelScreen.track]: when an authoritative snapshot arrives that actually differs from the local entries (e.g., an
 * edit by another operator, server-side clamping, or rejection for non-operators), the view refreshes automatically
 * without disrupting active text focus on unchanged self-echoes.
 */
abstract class GlbWorldSubScreen(
    title: String,
    protected val section: Int,
    onNavigateBack: () -> Unit,
) : PanelScreen(title, UiTheme.SUB_PANEL_W, UiTheme.SUB_PANEL_H, onNavigateBack) {

    protected val pager: PagedListState = PagedListState()

    protected val index: Int
        get() = pager.currentIndex

    protected val worldForm = form.withAutoCommit { commit() }

    /** Number of entries in the local section copy. */
    protected abstract fun count(): Int

    /** Builds the field widgets for the entry at [index]; must tolerate an empty section. */
    protected abstract fun buildFields()

    protected abstract fun addEntry()

    protected abstract fun removeEntry(index: Int)

    /** Pushes the edited section to the server; called after every field change. */
    protected abstract fun commit()

    /**
     * Synchronizes local entries against an incoming authoritative [data] snapshot.
     * Returns true only when local contents actually changed and the screen should rebuild.
     */
    protected abstract fun syncFromCache(data: GlbNpcWorldData): Boolean

    /** Label on the add button; Transport overrides it with "Add here" (captures the player's position). */
    protected open val addLabel: String get() = "Add"

    protected open val emptyHint: String get() = "Nothing here yet - press $addLabel."

    protected open val canRemove: Boolean get() = pager.canRemove

    override fun buildContent() {
        pager.syncCount(count())
        track(
            GlbNpcWorldCache.subscribe { data, _ ->
                val mc = minecraft ?: return@subscribe
                mc.execute {
                    if (mc.screen === this && syncFromCache(data)) {
                        pager.syncCount(count())
                        rebuildWidgets()
                    }
                }
            },
        )

        form.button(20, 26, 20, "<", active = pager.canPage) {
            flushPendingEdits()
            setFocused(null)
            if (pager.step(-1)) rebuildWidgets()
        }
        form.button(144, 26, 20, ">", active = pager.canPage) {
            flushPendingEdits()
            setFocused(null)
            if (pager.step(1)) rebuildWidgets()
        }
        form.button(210, 26, 90, addLabel) {
            flushPendingEdits()
            setFocused(null)
            val before = count()
            addEntry()
            if (count() > before) pager.onItemAdded(count()) else pager.syncCount(count())
            rebuildWidgets()
        }
        form.button(310, 26, 90, "Remove", active = canRemove) {
            flushPendingEdits()
            setFocused(null)
            removeEntry(index)
            pager.onItemRemoved(count())
            rebuildWidgets()
        }
        buildFields()
    }

    /** A text field that commits on Enter and on focus loss (with dirty-value deduplication). */
    protected fun text(x: Int, y: Int, w: Int, initial: String, maxLength: Int, assign: (String) -> Unit) {
        worldForm.textField(x, y, w, initial, maxLength, commitOnBlur = true, assign = assign)
    }

    protected fun sendSection(tag: CompoundTag) {
        GlbNetwork.sendToServer(SetWorldSectionPacket(section, tag))
    }

    override fun renderForeground(g: GuiGraphics, mouseX: Int, mouseY: Int, partialTick: Float) {
        g.drawCenteredString(font, pager.indicatorText(), left + 92, top + 32, UiTheme.COLOR_TITLE)
        if (pager.isEmpty) {
            g.drawCenteredString(font, Component.literal(emptyHint), left + panelWidth / 2, top + 110, UiTheme.COLOR_DIM)
        }
        g.drawString(font, OP_HINT, left + 20, top + 196, UiTheme.COLOR_DIM, false)
    }

    companion object {
        const val PANEL_W = UiTheme.SUB_PANEL_W
        const val PANEL_H = UiTheme.SUB_PANEL_H
        const val COLOR_LABEL = UiTheme.COLOR_LABEL
        const val COLOR_DIM = UiTheme.COLOR_DIM
        private const val OP_HINT = "Global edits require operator permission (level 2)."
    }
}
