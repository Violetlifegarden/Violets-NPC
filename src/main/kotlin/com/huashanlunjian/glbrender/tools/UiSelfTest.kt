package com.huashanlunjian.glbrender.tools

import com.huashanlunjian.glbrender.client.npc.editor.GlbEditorTab
import com.huashanlunjian.glbrender.client.npc.editor.session.NpcEditorRegistry
import com.huashanlunjian.glbrender.client.npc.editor.session.NpcEditorSession
import com.huashanlunjian.glbrender.client.ui.core.BuiltinEditorRoute
import com.huashanlunjian.glbrender.client.ui.core.EditorRoute
import com.huashanlunjian.glbrender.client.ui.core.EditorTabDescriptor
import com.huashanlunjian.glbrender.client.ui.core.EditorTabRegistry
import com.huashanlunjian.glbrender.client.ui.core.PagedListState
import com.huashanlunjian.glbrender.client.ui.core.SubScreenRegistry
import com.huashanlunjian.glbrender.client.ui.core.UiFormatters
import com.huashanlunjian.glbrender.client.ui.core.UiNavigationStack
import java.nio.file.Files
import java.nio.file.Path

/**
 * Headless self-test suite for Phase 5 (U0-U4) editor UI architecture.
 *
 * Verifies pure-JVM navigation, tab/sub-screen registries, paging state machine, color/number formatters, built-in
 * NPC editor registration & dynamic extension lifecycle, and static architectural boundaries without booting Minecraft.
 */
fun main(args: Array<String>) {
    val projectDir = Path.of(args.firstOrNull() ?: ".").toAbsolutePath().normalize()
    var passed = 0

    fun suite(name: String, block: () -> Unit) {
        block()
        passed++
        println("[uiSelfTest] PASS: $name")
    }

    suite("1. U0 UiNavigationStack & open EditorRoute") { testNavigationStack() }
    suite("2. U0 EditorTabRegistry ordering, visibility & conflict rollback") { testTabRegistry() }
    suite("3. U0 SubScreenRegistry typed routing, predicates & extensions") { testSubScreenRegistry() }
    suite("4. U0 PagedListState bounds, wrap-around & mutations") { testPagedListState() }
    suite("5. U0 UiFormatters color hex, tint & coordinate parsing") { testFormatters() }
    suite("6. U2 NpcEditorRegistry built-in tabs/routes & plugin extensibility") { testNpcEditorRegistry() }
    suite("7. Static UI architecture boundary audit") { testStaticUiBoundaries(projectDir) }

    println("uiSelfTest: ALL $passed/7 suites PASSED.")
}

private data class CustomStageRoute(val sceneId: String) : EditorRoute {
    override val routeId: String = "custom_stage:$sceneId"
}

// ---- Suite 1: UiNavigationStack ----

private fun testNavigationStack() {
    val nav = UiNavigationStack<EditorRoute>(BuiltinEditorRoute.Root, initialTabId = "display")
    val transitions = ArrayList<Pair<EditorRoute, EditorRoute>>()
    val unsub = nav.addListener { from, to -> transitions += from to to }

    check(nav.isAtRoot && nav.depth == 0 && nav.current == BuiltinEditorRoute.Root)
    check(nav.activeTabId == "display")
    check(nav.entries() == listOf(BuiltinEditorRoute.Root))
    check(nav.pop() == null)

    // Tab selection persists across sub-screen pushes and pops
    nav.selectTab("advanced")
    check(nav.activeTabId == "advanced")

    check(nav.push(BuiltinEditorRoute.AdvancedSection(2)))
    check(!nav.isAtRoot && nav.depth == 1 && nav.current == BuiltinEditorRoute.AdvancedSection(2))
    // Duplicate top push ignored by default
    check(!nav.push(BuiltinEditorRoute.AdvancedSection(2)))
    check(nav.depth == 1)
    // Duplicate top allowed explicitly
    check(nav.push(BuiltinEditorRoute.AdvancedSection(2), allowDuplicateTop = true))
    check(nav.depth == 2)
    check(nav.pop() == BuiltinEditorRoute.AdvancedSection(2))
    check(nav.depth == 1)

    // Open custom route nested inside built-in sub-route
    val custom = CustomStageRoute("act_1")
    check(nav.push(custom))
    check(nav.depth == 2 && nav.current == custom)
    check(nav.entries() == listOf(BuiltinEditorRoute.Root, BuiltinEditorRoute.AdvancedSection(2), custom))

    // replaceTop swaps only the top entry
    val custom2 = CustomStageRoute("act_2")
    check(nav.replaceTop(custom2))
    check(!nav.replaceTop(custom2)) // unchanged no-op
    check(nav.depth == 2 && nav.current == custom2)

    // Popping back step-by-step restores root and keeps activeTabId intact
    check(nav.pop() == BuiltinEditorRoute.AdvancedSection(2))
    check(nav.pop() == BuiltinEditorRoute.Root)
    check(nav.isAtRoot && nav.activeTabId == "advanced")

    // popToRoot clears multi-level stack
    nav.push(BuiltinEditorRoute.Movement)
    nav.push(BuiltinEditorRoute.Preview)
    check(nav.popToRoot() == BuiltinEditorRoute.Root)
    check(nav.isAtRoot)

    // Unsubscribe is idempotent and stops further notifications
    val recordedBeforeUnsub = transitions.size
    check(recordedBeforeUnsub >= 7)
    unsub()
    unsub()
    nav.push(BuiltinEditorRoute.Script)
    check(transitions.size == recordedBeforeUnsub)

    // Reset clears sub-stack and optionally switches active tab
    nav.reset(tabId = "global")
    check(nav.isAtRoot && nav.activeTabId == "global")
}

// ---- Suite 2: EditorTabRegistry ----

private fun testTabRegistry() {
    data class Ctx(val isAdmin: Boolean)

    val registry = EditorTabRegistry<Ctx, String>()
    check(
        registry.registerModule(
            "core",
            listOf(
                EditorTabDescriptor("b", "B", order = 200) { "tab-b" },
                EditorTabDescriptor("a", "A", order = 100) { "tab-a" },
                EditorTabDescriptor("c", "C", order = 200) { "tab-c" },
            ),
        ),
    )
    // Idempotent module re-registration
    check(!registry.registerModule("core", emptyList()))
    // Stable sort: order ascending, ties preserve registration order (b before c)
    check(registry.descriptorsFor(Ctx(false)).map { it.id } == listOf("a", "b", "c"))

    // Visibility filter
    check(
        registry.registerTab(
            "admin_ext",
            EditorTabDescriptor("admin", "Admin", order = 150, visibleWhen = { it.isAdmin }) { "tab-admin" },
        ),
    )
    check(registry.descriptorsFor(Ctx(false)).map { it.id } == listOf("a", "b", "c"))
    check(registry.descriptorsFor(Ctx(true)).map { it.id } == listOf("a", "admin", "b", "c"))

    // Atomic rollback on duplicate id conflict
    var failed = false
    try {
        registry.registerModule(
            "bad_mod",
            listOf(
                EditorTabDescriptor("good_new", "New", order = 50) { "new" },
                EditorTabDescriptor("a", "Conflict", order = 60) { "conflict" },
            ),
        )
    } catch (_: IllegalArgumentException) {
        failed = true
    }
    check(failed) { "Expected duplicate tab id conflict to throw" }
    check(!registry.hasTab("good_new")) { "Conflict rollback failed: leaked 'good_new'" }
    check("bad_mod" !in registry.moduleIds())

    // Unregister module cleanly removes only its own tabs
    check(registry.unregisterModule("admin_ext"))
    check(!registry.unregisterModule("admin_ext"))
    check(!registry.hasTab("admin"))
    check(registry.size() == 3)
}

// ---- Suite 3: SubScreenRegistry ----

private fun testSubScreenRegistry() {
    val registry = SubScreenRegistry<EditorRoute, String, String>()
    check(
        registry.registerModule(
            "builtin",
            listOf(
                SubScreenRegistry.RouteBinding(
                    id = "adv:sounds",
                    routeType = BuiltinEditorRoute.AdvancedSection::class.java,
                    predicate = { it.section == 1 },
                    factory = { _, ctx -> "sounds:$ctx" },
                ),
                SubScreenRegistry.RouteBinding(
                    id = "adv:fallback",
                    routeType = BuiltinEditorRoute.AdvancedSection::class.java,
                    factory = { route, ctx -> "fallback:${route.section}:$ctx" },
                ),
            ),
        ),
    )
    check(registry.resolve(BuiltinEditorRoute.AdvancedSection(1), "npc7") == "sounds:npc7")
    check(registry.resolve(BuiltinEditorRoute.AdvancedSection(99), "npc7") == "fallback:99:npc7")
    check(registry.resolve(BuiltinEditorRoute.Movement, "npc7") == null)

    // Register open custom route
    check(
        registry.registerRoute(
            moduleId = "stage_ext",
            id = "stage:scene",
            routeType = CustomStageRoute::class.java,
            factory = { route, ctx -> "stage:${route.sceneId}:$ctx" },
        ),
    )
    check(registry.resolve(CustomStageRoute("finale"), "npc7") == "stage:finale:npc7")

    // Conflict rollback
    var conflictThrown = false
    try {
        registry.registerModule(
            "conflict_mod",
            listOf(
                SubScreenRegistry.RouteBinding(
                    id = "fresh_route",
                    routeType = BuiltinEditorRoute.Movement::class.java,
                    factory = { _, _ -> "move" },
                ),
                SubScreenRegistry.RouteBinding(
                    id = "adv:sounds",
                    routeType = BuiltinEditorRoute.Script::class.java,
                    factory = { _, _ -> "dup" },
                ),
            ),
        )
    } catch (_: IllegalArgumentException) {
        conflictThrown = true
    }
    check(conflictThrown)
    check(!registry.hasBinding("fresh_route"))

    // Unregister extension
    check(registry.unregisterModule("stage_ext"))
    check(registry.resolve(CustomStageRoute("finale"), "npc7") == null)
}

// ---- Suite 4: PagedListState ----

private fun testPagedListState() {
    val pager = PagedListState()
    check(pager.isEmpty && !pager.canPage && !pager.canRemove)
    check(pager.currentIndex == 0 && pager.indicatorText() == "1 / 1")
    check(!pager.step(1) && !pager.step(-1))

    // Single item
    check(pager.onItemAdded(1) == 0)
    check(!pager.isEmpty && !pager.canPage && pager.canRemove)
    check(pager.indicatorText() == "1 / 1")
    check(!pager.step(1))

    // Three items with wrap-around paging
    check(pager.onItemAdded(2) == 1)
    check(pager.onItemAdded(3) == 2)
    check(pager.canPage && pager.indicatorText() == "3 / 3")
    check(pager.step(1) && pager.currentIndex == 0 && pager.indicatorText() == "1 / 3")
    check(pager.step(-1) && pager.currentIndex == 2 && pager.indicatorText() == "3 / 3")
    check(pager.select(1) && pager.currentIndex == 1)
    check(!pager.select(1)) // unchanged
    check(pager.select(99) && pager.currentIndex == 2) // clamped

    // Removing last selected item clamps to new tail
    check(pager.onItemRemoved(2) == 1 && pager.indicatorText() == "2 / 2")
    // External cache shrink to 0 resets cleanly
    check(pager.syncCount(0) == 0 && pager.isEmpty && pager.indicatorText() == "1 / 1")
}

// ---- Suite 5: UiFormatters ----

private fun testFormatters() {
    check(UiFormatters.fixed(1.256f, 2) == "1.26")
    check(UiFormatters.fixed(20f, 0) == "20")
    check(UiFormatters.fixed(3.5f, -2) == "4")

    check(UiFormatters.coord(42.0) == "42")
    check(UiFormatters.coord(-12.5) == "-12.50")
    check(UiFormatters.coord(Double.NaN) == "0")
    check(UiFormatters.coord(Double.POSITIVE_INFINITY) == "0")

    check(UiFormatters.rgbToHex(0x00FFAA00) == "FFAA00")
    check(UiFormatters.rgbToHex(0xFF000A0B.toInt()) == "000A0B")
    check(UiFormatters.parseRgbHex("  #ffaa00 ") == 0xFFAA00)
    check(UiFormatters.parseRgbHex("abc") == 0x000ABC)
    check(UiFormatters.parseRgbHex("") == null)
    check(UiFormatters.parseRgbHex("-1") == null)
    check(UiFormatters.parseRgbHex("+FF") == null)
    check(UiFormatters.parseRgbHex("1234567") == null)
    check(UiFormatters.parseRgbHex("GGGGGG") == null)

    check(UiFormatters.tintToHex(UiFormatters.DEFAULT_NO_TINT) == "")
    check(UiFormatters.tintToHex(0xFF12AB34.toInt()) == "12AB34")
    check(UiFormatters.tintToHex(0x8012AB34.toInt()) == "8012AB34")

    check(UiFormatters.hexToTint("") == UiFormatters.DEFAULT_NO_TINT)
    check(UiFormatters.hexToTint("#12ab34") == 0xFF12AB34.toInt())
    check(UiFormatters.hexToTint("8012ab34") == 0x8012AB34.toInt())
    check(UiFormatters.hexToTint("12345") == UiFormatters.DEFAULT_NO_TINT)
    check(UiFormatters.hexToTint("-123456") == UiFormatters.DEFAULT_NO_TINT)
    check(UiFormatters.opaqueColor(0x00112233) == 0xFF112233.toInt())
}

// ---- Suite 6: NpcEditorRegistry built-ins & extensibility ----

private fun testNpcEditorRegistry() {
    NpcEditorRegistry.registerBuiltins()
    NpcEditorRegistry.registerBuiltins() // idempotent

    val builtinTabs = NpcEditorRegistry.allTabDescriptors()
    check(
        builtinTabs.map { it.id } == listOf(
            NpcEditorRegistry.TAB_DISPLAY,
            NpcEditorRegistry.TAB_STATS,
            NpcEditorRegistry.TAB_AI,
            NpcEditorRegistry.TAB_INVENTORY,
            NpcEditorRegistry.TAB_ADVANCED,
            NpcEditorRegistry.TAB_GLOBAL,
        ),
    ) { "Unexpected built-in tab order: ${builtinTabs.map { it.id }}" }

    val inventoryTabs = builtinTabs.filter { it.activatesInventorySlots }
    check(inventoryTabs.map { it.id } == listOf(NpcEditorRegistry.TAB_INVENTORY)) {
        "Only inventory tab should activate container slots, found: ${inventoryTabs.map { it.id }}"
    }

    val expectedRoutes = listOf(
        "builtin:stats",
        "builtin:movement",
        "builtin:advanced:sounds",
        "builtin:advanced:marks",
        "builtin:advanced:faction",
        "builtin:advanced:dialogs",
        "builtin:advanced:linked",
        "builtin:advanced:role",
        "builtin:advanced:job",
        "builtin:advanced:lines",
        "builtin:script",
        "builtin:script_console",
        "builtin:world:dialogs",
        "builtin:world:linked",
        "builtin:world:transport",
        "builtin:world:factions",
        "builtin:preview",
    )
    check(NpcEditorRegistry.registeredRouteIds() == expectedRoutes) {
        "Unexpected built-in sub-screen bindings: ${NpcEditorRegistry.registeredRouteIds()}"
    }

    // Dynamic extension registration and clean teardown without disturbing built-ins
    val extModule = "test:ext_plugin"
    check(
        NpcEditorRegistry.registerTab(
            extModule,
            EditorTabDescriptor(
                id = "test_stage",
                title = "Stage",
                order = 550,
                factory = { session: NpcEditorSession ->
                    object : GlbEditorTab(session) {
                        override val title: String = "Stage"
                        override fun build() {}
                    }
                },
            ),
        ),
    )
    check(
        NpcEditorRegistry.registerSubScreen(
            moduleId = extModule,
            id = "test:custom_stage",
            routeType = CustomStageRoute::class.java,
            factory = { _, _ -> null },
        ),
    )
    try {
        val ids = NpcEditorRegistry.allTabDescriptors().map { it.id }
        check(ids.indexOf("test_stage") == 5 && ids[4] == NpcEditorRegistry.TAB_ADVANCED && ids[6] == NpcEditorRegistry.TAB_GLOBAL)
        check("test:custom_stage" in NpcEditorRegistry.registeredRouteIds())
    } finally {
        check(NpcEditorRegistry.unregisterTabModule(extModule))
        check(NpcEditorRegistry.unregisterSubScreenModule(extModule))
    }
    check(NpcEditorRegistry.allTabDescriptors().size == 6)
    check(NpcEditorRegistry.registeredRouteIds() == expectedRoutes)
}

// ---- Suite 7: Static architecture boundary enforcement ----

private fun testStaticUiBoundaries(projectDir: Path) {
    val root = projectDir.resolve("src/main/kotlin/com/huashanlunjian/glbrender")
    check(Files.isDirectory(root)) { "Source root missing: $root" }

    fun ktFilesUnder(subpath: String): List<Path> {
        val dir = root.resolve(subpath)
        check(Files.isDirectory(dir)) { "Expected package directory missing: $dir" }
        return Files.walk(dir).use { stream ->
            stream.filter { Files.isRegularFile(it) && it.toString().endsWith(".kt") }.toList()
        }
    }

    fun importsOf(file: Path): List<String> = Files.readAllLines(file)
        .map { it.trim() }
        .filter { it.startsWith("import ") }
        .map { it.removePrefix("import ").trim() }

    // 1. U0 client/ui/core must be pure JVM (zero MC / NeoForge / Mojang / LWJGL / npc / stage)
    val u0Forbidden = listOf(
        "net.minecraft.",
        "net.neoforged.",
        "com.mojang.",
        "org.lwjgl.",
        "com.huashanlunjian.glbrender.npc.",
        "com.huashanlunjian.glbrender.stage.",
        "com.huashanlunjian.glbrender.client.npc.",
    )
    val u0Files = ktFilesUnder("client/ui/core")
    check(u0Files.size >= 6) { "Expected at least 6 U0 files, got ${u0Files.size}" }
    for (file in u0Files) {
        for (imp in importsOf(file)) {
            check(u0Forbidden.none { imp.startsWith(it) }) {
                "U0 boundary violation in ${root.relativize(file)}: forbidden import $imp"
            }
        }
    }

    // 2. U1 client/ui/kit must not depend on concrete NPC tabs, sub-screens, session, or editor shell
    val u1Forbidden = listOf(
        "com.huashanlunjian.glbrender.client.npc.GlbNpcEditorScreen",
        "com.huashanlunjian.glbrender.client.npc.editor.session.",
        "com.huashanlunjian.glbrender.client.npc.preview.",
        "com.huashanlunjian.glbrender.npc.",
    )
    for (file in ktFilesUnder("client/ui/kit")) {
        for (imp in importsOf(file)) {
            check(u1Forbidden.none { imp.startsWith(it) }) {
                "U1 boundary violation in ${root.relativize(file)}: forbidden import $imp"
            }
            if (imp.startsWith("com.huashanlunjian.glbrender.client.npc.editor.")) {
                val simple = imp.substringAfterLast('.')
                check(!simple.endsWith("Tab") && !simple.endsWith("SubScreen") && !simple.endsWith("Screen")) {
                    "U1 must not depend on concrete editor tabs/screens: ${root.relativize(file)} imports $imp"
                }
            }
        }
    }

    // 3. GlbClientBridge must not import any concrete editor screen
    val bridgeFile = root.resolve("client/npc/GlbClientBridge.kt")
    for (imp in importsOf(bridgeFile)) {
        check(!imp.startsWith("com.huashanlunjian.glbrender.client.npc.editor.")) {
            "GlbClientBridge must not couple to editor screens, found import: $imp"
        }
    }

    // 4. GlbNpcEditorScreen must stay a pure container shell (zero concrete tabs, sub-screens, preview, or packets)
    val shellFile = root.resolve("client/npc/GlbNpcEditorScreen.kt")
    val shellForbiddenPrefixes = listOf(
        "com.huashanlunjian.glbrender.client.npc.preview.",
        "com.huashanlunjian.glbrender.npc.net.",
        "com.huashanlunjian.glbrender.net.transport.",
    )
    for (imp in importsOf(shellFile)) {
        check(shellForbiddenPrefixes.none { imp.startsWith(it) }) {
            "GlbNpcEditorScreen shell violation: forbidden import $imp"
        }
        if (imp.startsWith("com.huashanlunjian.glbrender.client.npc.editor.") && !imp.contains(".session.")) {
            val simple = imp.substringAfterLast('.')
            val allowedInShell = setOf("GlbEditorTab", "GlbTabButton", "GlbCommitField")
            check(simple in allowedInShell) {
                "GlbNpcEditorScreen must not hardcode concrete tab/sub-screen '$simple'"
            }
        }
    }

    // 5. No duplicated local PANEL_BG / PANEL_BORDER constants in editor sub-screens or shell
    val checkedScreens = ktFilesUnder("client/npc/editor")
        .filter { it.fileName.toString().endsWith("Screen.kt") } + listOf(shellFile)
    for (file in checkedScreens) {
        val text = Files.readString(file)
        check("PANEL_BG" !in text && "PANEL_BORDER" !in text) {
            "Duplicated panel chrome constant found in ${root.relativize(file)}; use UiTheme/PanelScreen"
        }
    }
}
