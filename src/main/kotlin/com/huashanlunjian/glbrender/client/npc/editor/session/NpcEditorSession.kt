package com.huashanlunjian.glbrender.client.npc.editor.session

import com.huashanlunjian.glbrender.client.npc.GlbModelRegistry
import com.huashanlunjian.glbrender.client.npc.editor.GlbEditorContext
import com.huashanlunjian.glbrender.client.ui.core.BuiltinEditorRoute
import com.huashanlunjian.glbrender.client.ui.core.EditorRoute
import com.huashanlunjian.glbrender.client.ui.core.UiFormatters
import com.huashanlunjian.glbrender.client.ui.core.UiNavigationStack
import com.huashanlunjian.glbrender.net.transport.GlbNetwork
import com.huashanlunjian.glbrender.npc.GlbModelDescriptor
import com.huashanlunjian.glbrender.npc.GlbModels
import com.huashanlunjian.glbrender.npc.GlbNpc
import com.huashanlunjian.glbrender.npc.GlbNpcAdvanced
import com.huashanlunjian.glbrender.npc.GlbNpcAi
import com.huashanlunjian.glbrender.npc.GlbNpcConfig
import com.huashanlunjian.glbrender.npc.GlbNpcMenu
import com.huashanlunjian.glbrender.npc.GlbNpcStats
import com.huashanlunjian.glbrender.npc.data.NpcScriptData
import com.huashanlunjian.glbrender.npc.net.SetAdvancedPacket
import com.huashanlunjian.glbrender.npc.net.SetAiPacket
import com.huashanlunjian.glbrender.npc.net.SetConfigPacket
import com.huashanlunjian.glbrender.npc.net.SetModelPacket
import com.huashanlunjian.glbrender.npc.net.SetScriptPacket
import com.huashanlunjian.glbrender.npc.net.SetStatsPacket
import net.minecraft.client.Minecraft
import net.minecraft.client.gui.Font
import net.minecraft.client.gui.screens.Screen
import net.minecraft.network.chat.Component
import net.minecraft.world.entity.player.Inventory

/**
 * Single source of truth for one live NPC editing session (lifetime bound to one opened [GlbNpcMenu]).
 *
 * Holds the complete editable draft state, navigation stack (including the remembered root tab id), packet commit
 * actions, and menu-lifetime coordination across sub-screens so returning from any sub-screen restores both the
 * active tab and every unsynced local draft without losing edits or leaking open container sessions.
 */
class NpcEditorSession(
    val menu: GlbNpcMenu,
    val playerInventory: Inventory,
    val title: Component,
    private val rootScreenFactory: (NpcEditorSession) -> Screen,
    initialTabId: String = NpcEditorRegistry.TAB_DISPLAY,
) : GlbEditorContext {

    /** Host hook implemented by the active root container screen so navigation can suspend menu close once. */
    interface RootHost {
        fun fontForSession(): Font
        fun flushPendingEdits()
        fun suspendMenuCloseOnce()
    }

    val navigation: UiNavigationStack<EditorRoute> = UiNavigationStack(BuiltinEditorRoute.Root, initialTabId)

    val npc: GlbNpc? get() = menu.npc
    override val npcId: Int? = menu.npc?.id
    override val modelIds: List<String> = GlbModels.ids()

    private val startDescriptor: GlbModelDescriptor? = run {
        val id = menu.npc?.modelId?.takeIf { it.isNotEmpty() } ?: GlbModels.defaultId
        id?.let { GlbModels.descriptor(it) }
    }

    private var activeHost: RootHost? = null
    private var localModelId: String = menu.npc?.modelId ?: ""

    override var scale: Float = 1.0f
    override var yawOffset: Float = 0.0f
    override var groundOffsetY: Float = 0.0f
    override var wander: Boolean = true
    override var followOwner: Boolean = false
    override var sit: Boolean = false
    override var lookPlayer: Boolean = true
    override var profession: Int = GlbNpcConfig.PROFESSION_NONE
    override var onAttack: Int = GlbNpcConfig.RESPONSE_NOTHING
    override var maxHealth: Float = 20.0f
    override var glowing: Boolean = false
    override var tint: Int = GlbNpcConfig.NO_TINT
    override var materialMode: Int = GlbNpcConfig.MATERIAL_PBR
    override var dialogs: String = menu.npc?.config?.dialogs ?: ""
    override var clip: String = menu.npc?.config?.clip ?: ""
    override var dropChances: String = menu.npc?.config?.dropChances ?: GlbNpcConfig.DEFAULT_DROP_CHANCES
    var scriptDraft: NpcScriptData = menu.npc?.data?.script ?: NpcScriptData()
    override var scriptSource: String
        get() = scriptDraft.source
        set(value) { scriptDraft = scriptDraft.copy(source = value) }
    override var scriptEnabled: Boolean
        get() = scriptDraft.enabled
        set(value) { scriptDraft = scriptDraft.copy(enabled = value) }
    override var displayName: String = menu.npc?.customName?.string ?: ""

    override val stats: GlbNpcStats = menu.npc?.config?.stats?.copyStats() ?: GlbNpcStats()
    override val ai: GlbNpcAi = menu.npc?.config?.ai?.copyAi() ?: GlbNpcAi()
    override val advanced: GlbNpcAdvanced = menu.npc?.config?.advanced?.copyAdvanced() ?: GlbNpcAdvanced()

    init {
        seedFromConfig()
    }

    private fun seedFromConfig() {
        val config = menu.npc?.config
        val descriptor = startDescriptor
        scale = config?.scale?.takeUnless { it.isNaN() } ?: descriptor?.scale ?: 1.0f
        yawOffset = config?.yawOffset?.takeUnless { it.isNaN() } ?: descriptor?.yawOffset ?: 0.0f
        groundOffsetY = config?.groundOffsetY?.takeUnless { it.isNaN() } ?: descriptor?.groundOffsetY ?: 0.0f
        wander = config?.wander ?: true
        followOwner = config?.followOwner ?: false
        sit = config?.sit ?: false
        lookPlayer = config?.lookPlayer ?: true
        profession = config?.profession ?: GlbNpcConfig.PROFESSION_NONE
        onAttack = config?.onAttack ?: GlbNpcConfig.RESPONSE_NOTHING
        maxHealth = config?.effectiveMaxHealth() ?: 20.0f
        glowing = config?.glowing ?: false
        tint = config?.tint ?: GlbNpcConfig.NO_TINT
        materialMode = config?.materialMode ?: GlbNpcConfig.MATERIAL_PBR
        dialogs = config?.dialogs ?: ""
        clip = config?.clip ?: ""
        dropChances = config?.dropChances ?: GlbNpcConfig.DEFAULT_DROP_CHANCES
    }

    fun attachHost(host: RootHost) {
        activeHost = host
    }

    fun detachHost(host: RootHost) {
        if (activeHost === host) {
            activeHost = null
        }
    }

    fun isTargetValid(): Boolean = menu.npc?.isRemoved == false

    override fun font(): Font = activeHost?.fontForSession() ?: Minecraft.getInstance().font

    override fun currentModelId(): String = localModelId

    override fun clipNames(): List<String> {
        val id = currentModelId().ifEmpty { GlbModels.defaultId ?: return emptyList() }
        return GlbModelRegistry.clipsFor(id)?.mapNotNull { it.name } ?: emptyList()
    }

    override fun applyModel(modelId: String) {
        val id = npcId ?: return
        localModelId = modelId
        GlbNetwork.sendToServer(SetModelPacket(id, modelId))
    }

    override fun applyConfig() {
        val id = npcId ?: return
        GlbNetwork.sendToServer(
            SetConfigPacket(
                id, scale, yawOffset, groundOffsetY, wander, followOwner, sit, lookPlayer, profession, onAttack,
                displayName, maxHealth, glowing, tint, dialogs, clip, materialMode, dropChances,
            ),
        )
    }

    override fun applyStats() {
        val id = npcId ?: return
        GlbNetwork.sendToServer(SetStatsPacket(id, stats.copyStats()))
    }

    override fun applyAi() {
        val id = npcId ?: return
        GlbNetwork.sendToServer(SetAiPacket(id, ai.copyAi()))
    }

    override fun applyAdvanced() {
        val id = npcId ?: return
        GlbNetwork.sendToServer(SetAdvancedPacket(id, advanced.copyAdvanced()))
    }

    override fun applyScript() {
        val id = npcId ?: return
        GlbNetwork.sendToServer(SetScriptPacket(id, scriptDraft))
    }

    override fun setDropChance(index: Int, value: Float) {
        dropChances = GlbNpcConfig.withDropChance(dropChances, index, value)
    }

    override fun fmt(value: Float, decimals: Int): String = UiFormatters.fixed(value, decimals)

    override fun navigate(route: EditorRoute) {
        if (route == BuiltinEditorRoute.Root) {
            returnToRoot()
            return
        }
        if (menu.npc?.isRemoved == true) {
            closeSession()
            return
        }
        activeHost?.flushPendingEdits()
        val targetScreen = NpcEditorRegistry.createSubScreen(route, this) ?: return
        // Suspend the root container's removed() menu close once while switching to a sub-screen.
        if (navigation.isAtRoot) {
            activeHost?.suspendMenuCloseOnce()
        }
        navigation.push(route)
        Minecraft.getInstance().setScreen(targetScreen)
    }

    /** Returns to the previous route on the navigation stack, or cleanly closes the session if the NPC vanished. */
    fun pop() {
        val next = navigation.pop()
        if (!isTargetValid()) {
            closeSession()
            return
        }
        if (next == null || next == BuiltinEditorRoute.Root) {
            Minecraft.getInstance().setScreen(rootScreenFactory(this))
            return
        }
        val parentScreen = NpcEditorRegistry.createSubScreen(next, this)
        if (parentScreen != null) {
            Minecraft.getInstance().setScreen(parentScreen)
        } else {
            navigation.popToRoot()
            Minecraft.getInstance().setScreen(rootScreenFactory(this))
        }
    }

    /** Returns directly to the root editor screen while keeping the active tab and draft intact. */
    fun returnToRoot() {
        navigation.popToRoot()
        if (!isTargetValid()) {
            closeSession()
            return
        }
        Minecraft.getInstance().setScreen(rootScreenFactory(this))
    }

    /**
     * Ends the editing session cleanly on both client and server (sending container-close when the menu is still open
     * after a sub-screen suspended the root container's `removed()` call).
     */
    fun closeSession() {
        navigation.popToRoot()
        val mc = Minecraft.getInstance()
        val player = mc.player
        if (player != null && player.containerMenu === menu) {
            player.closeContainer()
        }
        if (mc.screen != null) {
            mc.setScreen(null)
        }
    }
}
