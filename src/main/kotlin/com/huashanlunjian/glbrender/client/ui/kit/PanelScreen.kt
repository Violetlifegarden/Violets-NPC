package com.huashanlunjian.glbrender.client.ui.kit

import com.huashanlunjian.glbrender.client.npc.editor.GlbCommitField
import com.huashanlunjian.glbrender.client.npc.editor.GlbLabel
import com.huashanlunjian.glbrender.net.core.Subscription
import net.minecraft.client.gui.GuiGraphics
import net.minecraft.client.gui.components.Button
import net.minecraft.client.gui.screens.Screen
import net.minecraft.network.chat.Component

/**
 * Shared base screen for all non-container editor sub-screens.
 *
 * Centralizes panel centering, dark-panel chrome ([UiTheme.drawPanel]), title & label painting, [FormBuilder]
 * plumbing, dirty [GlbCommitField] flushing before close, the standard "Done" button, and lifecycle-tracked
 * reactive [Subscription] teardown on rebuild/removal.
 */
abstract class PanelScreen(
    title: String,
    protected val panelWidth: Int = UiTheme.SUB_PANEL_W,
    protected val panelHeight: Int = UiTheme.SUB_PANEL_H,
    private val onNavigateBack: () -> Unit,
) : Screen(Component.literal(title)) {

    protected var left: Int = 0
        private set
    protected var top: Int = 0
        private set

    private val labels = ArrayList<GlbLabel>()
    private val subscriptions = ArrayList<Subscription>()

    /** Relative-coordinate form builder bound to this panel's origin and widget list. */
    protected val form: FormBuilder = FormBuilder(
        fontProvider = { font },
        originX = { left },
        originY = { top },
        addWidget = { addRenderableWidget(it) },
        addLabel = { labels.add(it) },
    )

    protected open val showDoneButton: Boolean = true
    protected open val doneButtonWidth: Int = 56
    protected open val doneButtonRightMargin: Int = 10
    protected open val doneButtonBottomMargin: Int = 26

    /** Populates panel controls via [form] and registers any reactive subscriptions via [track]. */
    protected abstract fun buildContent()

    /** Hook for extra foreground visuals (e.g. color swatches, scrollbars, footers) drawn before widgets. */
    protected open fun renderForeground(g: GuiGraphics, mouseX: Int, mouseY: Int, partialTick: Float) {}

    /** Hook invoked after flushing dirty fields and immediately before returning to the parent route. */
    protected open fun onBeforeClose() {}

    /** Tracks a reactive [Subscription] so it is automatically unsubscribed on rebuild or screen removal. */
    protected fun track(subscription: Subscription): Subscription {
        subscriptions.add(subscription)
        return subscription
    }

    /** Convenience helper adding a static label at coordinates relative to `(left, top)`. */
    protected fun label(x: Int, y: Int, text: String, color: Int = UiTheme.COLOR_LABEL) {
        form.label(x, y, text, color)
    }

    /** Convenience helper adding a dimmed hint label at coordinates relative to `(left, top)`. */
    protected fun hint(x: Int, y: Int, text: String) {
        form.hint(x, y, text)
    }

    /** Flushes any focused [GlbCommitField] so pending text edits are committed before rebuilding or closing. */
    protected fun flushPendingEdits() {
        val currentFocus = focused
        if (currentFocus is GlbCommitField) {
            currentFocus.commitIfDirty()
        }
    }

    /** Rebuilds the panel widgets on the Minecraft client thread, ignoring stale callbacks after removal. */
    protected fun requestRefresh() {
        val mc = minecraft ?: return
        mc.execute {
            if (mc.screen === this) {
                rebuildWidgets()
            }
        }
    }

    override fun init() {
        super.init()
        clearSubscriptions()
        left = (width - panelWidth) / 2
        top = (height - panelHeight) / 2
        labels.clear()
        buildContent()
        if (showDoneButton) {
            addRenderableWidget(
                Button.builder(Component.literal("Done")) { onClose() }
                    .bounds(
                        left + panelWidth - doneButtonWidth - doneButtonRightMargin,
                        top + panelHeight - doneButtonBottomMargin,
                        doneButtonWidth,
                        20,
                    )
                    .build(),
            )
        }
    }

    override fun render(g: GuiGraphics, mouseX: Int, mouseY: Int, partialTick: Float) {
        renderBackground(g, mouseX, mouseY, partialTick)
        UiTheme.drawPanel(g, left, top, panelWidth, panelHeight)
        g.drawCenteredString(font, title, left + panelWidth / 2, top + 8, UiTheme.COLOR_TITLE)
        labels.forEach { g.drawString(font, it.text, it.x, it.y, it.color, false) }
        renderForeground(g, mouseX, mouseY, partialTick)
        renderables.forEach { it.render(g, mouseX, mouseY, partialTick) }
    }

    override fun isPauseScreen(): Boolean = false

    override fun removed() {
        clearSubscriptions()
        super.removed()
    }

    override fun onClose() {
        flushPendingEdits()
        onBeforeClose()
        onNavigateBack()
    }

    private fun clearSubscriptions() {
        if (subscriptions.isEmpty()) return
        subscriptions.forEach { it.unsubscribe() }
        subscriptions.clear()
    }
}
