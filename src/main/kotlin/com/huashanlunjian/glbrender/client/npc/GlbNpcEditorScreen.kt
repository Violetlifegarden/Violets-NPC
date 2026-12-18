package com.huashanlunjian.glbrender.client.npc

import com.huashanlunjian.glbrender.client.npc.editor.GlbCommitField
import com.huashanlunjian.glbrender.client.npc.editor.GlbEditorTab
import com.huashanlunjian.glbrender.client.npc.editor.GlbTabButton
import com.huashanlunjian.glbrender.client.npc.editor.session.NpcEditorRegistry
import com.huashanlunjian.glbrender.client.npc.editor.session.NpcEditorSession
import com.huashanlunjian.glbrender.client.ui.core.EditorTabDescriptor
import com.huashanlunjian.glbrender.client.ui.kit.UiTheme
import com.huashanlunjian.glbrender.npc.GlbNpcMenu
import net.minecraft.client.gui.Font
import net.minecraft.client.gui.GuiGraphics
import net.minecraft.client.gui.components.Button
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen
import net.minecraft.network.chat.Component
import net.minecraft.world.entity.player.Inventory

/**
 * Pure container shell for the NPC editor (420x200 CustomNPC-style panel with a pluggable top tab strip).
 *
 * All editable draft state, packet commit calls, and sub-screen navigation live in [session] ([NpcEditorSession]);
 * tabs are discovered dynamically from [NpcEditorRegistry]. Extending [AbstractContainerScreen] over [GlbNpcMenu]
 * keeps server-side `stillValid` reach checks, Inventory-tab item slots, and editing-session teardown intact.
 */
class GlbNpcEditorScreen private constructor(
    val session: NpcEditorSession,
) : AbstractContainerScreen<GlbNpcMenu>(session.menu, session.playerInventory, session.title),
    NpcEditorSession.RootHost {

    constructor(
        menu: GlbNpcMenu,
        playerInventory: Inventory,
        title: Component,
    ) : this(NpcEditorSession(menu, playerInventory, title, rootScreenFactory = ::GlbNpcEditorScreen))

    private data class MountedTab(
        val descriptor: EditorTabDescriptor<NpcEditorSession, GlbEditorTab>,
        val tab: GlbEditorTab,
    )

    private var mountedTabs: List<MountedTab> = emptyList()
    private val stripButtons = ArrayList<GlbTabButton>()
    private var currentTabIndex: Int = 0

    /**
     * Set once when navigating into a sub-screen: `Minecraft.setScreen` calls [removed], whose super implementation
     * closes the container menu and ends the server-side editing session. Suspending it once preserves the session
     * while the sub-screen is open.
     */
    private var keepMenuOnClose: Boolean = false

    init {
        imageWidth = UiTheme.EDITOR_PANEL_W
        imageHeight = UiTheme.EDITOR_PANEL_H
    }

    override fun init() {
        super.init()
        session.attachHost(this)
        mountedTabs = NpcEditorRegistry.tabDescriptors(session).map { descriptor ->
            val tab = descriptor.factory(session)
            tab.rebuild(leftPos, topPos)
            tab.widgets.forEach { addRenderableWidget(it) }
            MountedTab(descriptor, tab)
        }
        currentTabIndex = resolveActiveTabIndex()
        mountedTabs.getOrNull(currentTabIndex)?.let { session.navigation.selectTab(it.descriptor.id) }
        buildTabStrip()
        applyTabVisibility()
    }

    private fun resolveActiveTabIndex(): Int {
        if (mountedTabs.isEmpty()) return 0
        val rememberedId = session.navigation.activeTabId
        val found = mountedTabs.indexOfFirst { it.descriptor.id == rememberedId }
        return if (found >= 0) found else 0
    }

    private fun buildTabStrip() {
        stripButtons.clear()
        val tabY = topPos - GlbTabButton.HEIGHT - 3
        var x = leftPos + 4
        mountedTabs.forEachIndexed { index, mounted ->
            val titleText = mounted.tab.title
            val width = font.width(titleText) + 12
            val button = GlbTabButton(x, tabY, width, Component.literal(titleText)) { selectTab(index) }
            button.selected = index == currentTabIndex
            stripButtons.add(addRenderableWidget(button))
            x += width
        }
        // Close "X" at the far right (guiLeft+width-22), Delete button just left of it (CNPC GuiNpcMenu chrome).
        val closeWidth = 20
        val closeX = leftPos + UiTheme.EDITOR_PANEL_W - closeWidth - 2
        addRenderableWidget(GlbTabButton(closeX, tabY, closeWidth, Component.literal("X")) { onClose() })
        val deleteWidth = font.width("Delete") + 12
        // Placeholder — CNPC's Delete opens a ConfirmScreen -> delete packet; we replicate the button only.
        addRenderableWidget(
            Button.builder(Component.literal("Delete")) {}.bounds(closeX - deleteWidth, tabY, deleteWidth, 20).build(),
        )
    }

    private fun selectTab(index: Int) {
        if (index !in mountedTabs.indices || index == currentTabIndex) return
        flushPendingEdits()
        setFocused(null)
        currentTabIndex = index
        session.navigation.selectTab(mountedTabs[index].descriptor.id)
        stripButtons.forEachIndexed { idx, button -> button.selected = idx == index }
        applyTabVisibility()
    }

    private fun applyTabVisibility() {
        mountedTabs.forEachIndexed { index, mounted -> mounted.tab.setVisible(index == currentTabIndex) }
        val activeDescriptor = mountedTabs.getOrNull(currentTabIndex)?.descriptor
        // Only inventory-enabled tabs expose container slots and their hit boxes.
        menu.inventoryTabActive = activeDescriptor?.activatesInventorySlots == true
    }

    // --- NpcEditorSession.RootHost ---

    override fun fontForSession(): Font = font

    override fun flushPendingEdits() {
        val currentFocus = focused
        if (currentFocus is GlbCommitField) {
            currentFocus.commitIfDirty()
        }
    }

    override fun suspendMenuCloseOnce() {
        keepMenuOnClose = true
    }

    // --- lifecycle & rendering ---

    override fun onClose() {
        // Commit any dirty text field BEFORE AbstractContainerScreen.onClose() sends ServerboundContainerClosePacket,
        // so the server receives the final SetConfigPacket while the edit session is still open.
        flushPendingEdits()
        super.onClose()
    }

    override fun removed() {
        flushPendingEdits()
        session.detachHost(this)
        if (keepMenuOnClose) {
            keepMenuOnClose = false
            return
        }
        super.removed()
    }

    override fun renderBg(g: GuiGraphics, partialTick: Float, mouseX: Int, mouseY: Int) {
        UiTheme.drawPanel(g, leftPos, topPos, UiTheme.EDITOR_PANEL_W, UiTheme.EDITOR_PANEL_H)
        if (menu.inventoryTabActive) {
            drawSlotCells(g)
        }
    }

    private fun drawSlotCells(g: GuiGraphics) {
        for (slot in menu.slots) {
            if (!slot.isActive()) continue
            UiTheme.drawSlotCell(g, leftPos + slot.x, topPos + slot.y)
        }
    }

    // The form owns the entire panel. Vanilla's container labels would overlap the name and item fields.
    override fun renderLabels(g: GuiGraphics, mouseX: Int, mouseY: Int) {
        val y = -GlbTabButton.HEIGHT - font.lineHeight - 7
        if (topPos + y >= 0) g.drawCenteredString(font, title, imageWidth / 2, y, UiTheme.COLOR_TITLE)
    }

    override fun render(g: GuiGraphics, mouseX: Int, mouseY: Int, partialTick: Float) {
        super.render(g, mouseX, mouseY, partialTick)
        val active = mountedTabs.getOrNull(currentTabIndex)
        if (active != null) {
            active.tab.labels.forEach { g.drawString(font, it.text, it.x, it.y, it.color, false) }
        }
    }
}
