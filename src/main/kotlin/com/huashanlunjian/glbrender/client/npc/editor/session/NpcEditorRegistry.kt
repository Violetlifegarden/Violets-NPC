package com.huashanlunjian.glbrender.client.npc.editor.session

import com.huashanlunjian.glbrender.client.npc.editor.GlbAdvancedTab
import com.huashanlunjian.glbrender.client.npc.editor.GlbAiTab
import com.huashanlunjian.glbrender.client.npc.editor.GlbDisplayTab
import com.huashanlunjian.glbrender.client.npc.editor.GlbEditorContext
import com.huashanlunjian.glbrender.client.npc.editor.GlbEditorTab
import com.huashanlunjian.glbrender.client.npc.editor.GlbFactionSubScreen
import com.huashanlunjian.glbrender.client.npc.editor.GlbGlobalTab
import com.huashanlunjian.glbrender.client.npc.editor.GlbInventoryTab
import com.huashanlunjian.glbrender.client.npc.editor.GlbLinesSubScreen
import com.huashanlunjian.glbrender.client.npc.editor.GlbLinkedNpcSubScreen
import com.huashanlunjian.glbrender.client.npc.editor.GlbMarksSubScreen
import com.huashanlunjian.glbrender.client.npc.editor.GlbMovementSubScreen
import com.huashanlunjian.glbrender.client.npc.editor.GlbNpcDialogsSubScreen
import com.huashanlunjian.glbrender.client.npc.editor.GlbRoleJobSubScreen
import com.huashanlunjian.glbrender.client.npc.editor.GlbScriptConsoleScreen
import com.huashanlunjian.glbrender.client.npc.editor.GlbScriptSubScreen
import com.huashanlunjian.glbrender.client.npc.editor.GlbSoundsSubScreen
import com.huashanlunjian.glbrender.client.npc.editor.GlbStatsSubScreen
import com.huashanlunjian.glbrender.client.npc.editor.GlbStatsTab
import com.huashanlunjian.glbrender.client.npc.editor.GlbWorldDialogsSubScreen
import com.huashanlunjian.glbrender.client.npc.editor.GlbWorldFactionsSubScreen
import com.huashanlunjian.glbrender.client.npc.editor.GlbWorldLinkedNamesSubScreen
import com.huashanlunjian.glbrender.client.npc.editor.GlbWorldTransportSubScreen
import com.huashanlunjian.glbrender.client.npc.preview.GlbPreviewScreen
import com.huashanlunjian.glbrender.client.ui.core.BuiltinEditorRoute
import com.huashanlunjian.glbrender.client.ui.core.EditorRoute
import com.huashanlunjian.glbrender.client.ui.core.EditorTabDescriptor
import com.huashanlunjian.glbrender.client.ui.core.EditorTabRegistry
import com.huashanlunjian.glbrender.client.ui.core.SubScreenRegistry
import com.huashanlunjian.glbrender.npc.GlbModels
import com.huashanlunjian.glbrender.npc.control.Waypoint
import net.minecraft.client.gui.screens.Screen

/**
 * Global extensible registry for the NPC editor's tabs and sub-screen routes.
 *
 * Built-in tabs (Display / Stats / AI / Inventory / Advanced / Global) and all built-in sub-screens are registered
 * idempotently under [BUILTIN_MODULE_ID]. Additional modules may register extra tabs or custom [EditorRoute] screens
 * without touching `GlbNpcEditorScreen` or any built-in tab class.
 */
object NpcEditorRegistry {
    const val BUILTIN_MODULE_ID = "glbrender:builtin"

    const val TAB_DISPLAY = "display"
    const val TAB_STATS = "stats"
    const val TAB_AI = "ai"
    const val TAB_INVENTORY = "inventory"
    const val TAB_ADVANCED = "advanced"
    const val TAB_GLOBAL = "global"

    private val tabRegistry = EditorTabRegistry<NpcEditorSession, GlbEditorTab>()
    private val subScreenRegistry = SubScreenRegistry<EditorRoute, NpcEditorSession, Screen>()

    /** Registers the 6 built-in tabs and all built-in sub-screens; safe to invoke multiple times. */
    fun registerBuiltins() {
        tabRegistry.registerModule(
            BUILTIN_MODULE_ID,
            listOf(
                EditorTabDescriptor(TAB_DISPLAY, "Display", order = 100) { GlbDisplayTab(it) },
                EditorTabDescriptor(TAB_STATS, "Stats", order = 200) { GlbStatsTab(it) },
                EditorTabDescriptor(TAB_AI, "AI", order = 300) { GlbAiTab(it) },
                EditorTabDescriptor(
                    TAB_INVENTORY,
                    "Inventory",
                    order = 400,
                    activatesInventorySlots = true,
                ) { GlbInventoryTab(it) },
                EditorTabDescriptor(TAB_ADVANCED, "Advanced", order = 500) { GlbAdvancedTab(it) },
                EditorTabDescriptor(TAB_GLOBAL, "Global", order = 600) { GlbGlobalTab(it) },
            ),
        )

        subScreenRegistry.registerModule(
            BUILTIN_MODULE_ID,
            listOf(
                SubScreenRegistry.RouteBinding(
                    id = "builtin:stats",
                    routeType = BuiltinEditorRoute.StatsSection::class.java,
                    factory = { route, session ->
                        GlbStatsSubScreen(route.section, session.stats, session::applyStats, session::pop)
                    },
                ),
                SubScreenRegistry.RouteBinding(
                    id = "builtin:movement",
                    routeType = BuiltinEditorRoute.Movement::class.java,
                    factory = { _, session ->
                        GlbMovementSubScreen(
                            ai = session.ai,
                            wander = session.wander,
                            onAiCommit = session::applyAi,
                            onWanderCommit = { value ->
                                session.wander = value
                                session.applyConfig()
                            },
                            npcPositionSupplier = {
                                session.npc?.let { Waypoint(it.x, it.y, it.z) }
                            },
                            playerPositionSupplier = {
                                val p = session.playerInventory.player
                                Waypoint(p.x, p.y, p.z)
                            },
                            onNavigateBack = session::pop,
                        )
                    },
                ),
                SubScreenRegistry.RouteBinding(
                    id = "builtin:advanced:sounds",
                    routeType = BuiltinEditorRoute.AdvancedSection::class.java,
                    predicate = { it.section == GlbEditorContext.ADVANCED_SOUNDS },
                    factory = { _, session ->
                        GlbSoundsSubScreen(session.advanced, session::applyAdvanced, session::pop)
                    },
                ),
                SubScreenRegistry.RouteBinding(
                    id = "builtin:advanced:marks",
                    routeType = BuiltinEditorRoute.AdvancedSection::class.java,
                    predicate = { it.section == GlbEditorContext.ADVANCED_MARKS },
                    factory = { _, session ->
                        GlbMarksSubScreen(session.advanced, session::applyAdvanced, session::pop)
                    },
                ),
                SubScreenRegistry.RouteBinding(
                    id = "builtin:advanced:faction",
                    routeType = BuiltinEditorRoute.AdvancedSection::class.java,
                    predicate = { it.section == GlbEditorContext.ADVANCED_FACTION },
                    factory = { _, session ->
                        GlbFactionSubScreen(session.advanced, session::applyAdvanced, session::pop)
                    },
                ),
                SubScreenRegistry.RouteBinding(
                    id = "builtin:advanced:dialogs",
                    routeType = BuiltinEditorRoute.AdvancedSection::class.java,
                    predicate = { it.section == GlbEditorContext.ADVANCED_DIALOGS },
                    factory = { _, session ->
                        GlbNpcDialogsSubScreen(session.advanced, session::applyAdvanced, session::pop)
                    },
                ),
                SubScreenRegistry.RouteBinding(
                    id = "builtin:advanced:linked",
                    routeType = BuiltinEditorRoute.AdvancedSection::class.java,
                    predicate = { it.section == GlbEditorContext.ADVANCED_LINKED },
                    factory = { _, session ->
                        GlbLinkedNpcSubScreen(session.advanced, session::applyAdvanced, session::pop)
                    },
                ),
                SubScreenRegistry.RouteBinding(
                    id = "builtin:advanced:role",
                    routeType = BuiltinEditorRoute.AdvancedSection::class.java,
                    predicate = { it.section == GlbEditorContext.ADVANCED_ROLE },
                    factory = { _, session ->
                        GlbRoleJobSubScreen(true, session.advanced, session::applyAdvanced, session::pop)
                    },
                ),
                SubScreenRegistry.RouteBinding(
                    id = "builtin:advanced:job",
                    routeType = BuiltinEditorRoute.AdvancedSection::class.java,
                    predicate = { it.section == GlbEditorContext.ADVANCED_JOB },
                    factory = { _, session ->
                        GlbRoleJobSubScreen(false, session.advanced, session::applyAdvanced, session::pop)
                    },
                ),
                SubScreenRegistry.RouteBinding(
                    id = "builtin:advanced:lines",
                    routeType = BuiltinEditorRoute.AdvancedSection::class.java,
                    factory = { _, session ->
                        GlbLinesSubScreen(session.advanced, session::applyAdvanced, session::pop)
                    },
                ),
                SubScreenRegistry.RouteBinding(
                    id = "builtin:script",
                    routeType = BuiltinEditorRoute.Script::class.java,
                    factory = { _, session ->
                        GlbScriptSubScreen(
                            draft = session.scriptDraft,
                            uuid = session.npc?.stringUUID.orEmpty(),
                            controller = { session.npc?.activePythonScriptId },
                            onCommit = { script ->
                                session.scriptDraft = script
                                session.applyScript()
                            },
                            onNavigateBack = session::pop,
                        )
                    },
                ),
                SubScreenRegistry.RouteBinding(
                    id = "builtin:script_console",
                    routeType = BuiltinEditorRoute.ScriptConsole::class.java,
                    factory = { _, session ->
                        val entityId = session.npcId ?: return@RouteBinding null
                        GlbScriptConsoleScreen(entityId, session::pop)
                    },
                ),
                SubScreenRegistry.RouteBinding(
                    id = "builtin:world:dialogs",
                    routeType = BuiltinEditorRoute.WorldSection::class.java,
                    predicate = { it.section == GlbEditorContext.GLOBAL_DIALOGS },
                    factory = { _, session -> GlbWorldDialogsSubScreen(session::pop) },
                ),
                SubScreenRegistry.RouteBinding(
                    id = "builtin:world:linked",
                    routeType = BuiltinEditorRoute.WorldSection::class.java,
                    predicate = { it.section == GlbEditorContext.GLOBAL_LINKED },
                    factory = { _, session -> GlbWorldLinkedNamesSubScreen(session::pop) },
                ),
                SubScreenRegistry.RouteBinding(
                    id = "builtin:world:transport",
                    routeType = BuiltinEditorRoute.WorldSection::class.java,
                    predicate = { it.section == GlbEditorContext.GLOBAL_TRANSPORT },
                    factory = { _, session -> GlbWorldTransportSubScreen(session::pop) },
                ),
                SubScreenRegistry.RouteBinding(
                    id = "builtin:world:factions",
                    routeType = BuiltinEditorRoute.WorldSection::class.java,
                    factory = { _, session -> GlbWorldFactionsSubScreen(session::pop) },
                ),
                SubScreenRegistry.RouteBinding(
                    id = "builtin:preview",
                    routeType = BuiltinEditorRoute.Preview::class.java,
                    factory = { _, session ->
                        val modelId = session.currentModelId().ifEmpty { GlbModels.defaultId ?: return@RouteBinding null }
                        GlbPreviewScreen(
                            npc = session.npc,
                            modelId = modelId,
                            initialClip = session.clip,
                            modelHeight = session.npc?.bbHeight ?: 1.8f,
                            onNavigateBack = session::pop,
                        )
                    },
                ),
            ),
        )
    }

    fun registerTabModule(
        moduleId: String,
        descriptors: List<EditorTabDescriptor<NpcEditorSession, GlbEditorTab>>,
    ): Boolean = tabRegistry.registerModule(moduleId, descriptors)

    fun registerTab(
        moduleId: String,
        descriptor: EditorTabDescriptor<NpcEditorSession, GlbEditorTab>,
    ): Boolean = tabRegistry.registerTab(moduleId, descriptor)

    fun unregisterTabModule(moduleId: String): Boolean = tabRegistry.unregisterModule(moduleId)

    fun registerSubScreenModule(
        moduleId: String,
        bindings: List<SubScreenRegistry.RouteBinding<EditorRoute, out EditorRoute, NpcEditorSession, Screen>>,
    ): Boolean = subScreenRegistry.registerModule(moduleId, bindings)

    fun <R : EditorRoute> registerSubScreen(
        moduleId: String,
        id: String,
        routeType: Class<R>,
        predicate: (R) -> Boolean = { true },
        factory: (R, NpcEditorSession) -> Screen?,
    ): Boolean = subScreenRegistry.registerRoute(moduleId, id, routeType, predicate, factory)

    fun unregisterSubScreenModule(moduleId: String): Boolean = subScreenRegistry.unregisterModule(moduleId)

    fun tabDescriptors(session: NpcEditorSession): List<EditorTabDescriptor<NpcEditorSession, GlbEditorTab>> {
        ensureBuiltins()
        return tabRegistry.descriptorsFor(session)
    }

    fun allTabDescriptors(): List<EditorTabDescriptor<NpcEditorSession, GlbEditorTab>> {
        ensureBuiltins()
        return tabRegistry.allDescriptors()
    }

    fun createSubScreen(route: EditorRoute, session: NpcEditorSession): Screen? {
        ensureBuiltins()
        return subScreenRegistry.resolve(route, session)
    }

    fun registeredRouteIds(): List<String> {
        ensureBuiltins()
        return subScreenRegistry.bindingIds()
    }

    private fun ensureBuiltins() {
        if (BUILTIN_MODULE_ID !in tabRegistry.moduleIds() || BUILTIN_MODULE_ID !in subScreenRegistry.moduleIds()) {
            registerBuiltins()
        }
    }
}
