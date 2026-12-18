package com.huashanlunjian.glbrender.client.npc.editor

import com.huashanlunjian.glbrender.client.ui.core.BuiltinEditorRoute
import com.huashanlunjian.glbrender.client.ui.core.EditorRoute
import com.huashanlunjian.glbrender.npc.GlbNpcAdvanced
import com.huashanlunjian.glbrender.npc.GlbNpcAi
import com.huashanlunjian.glbrender.npc.GlbNpcStats
import net.minecraft.client.gui.Font

/**
 * The narrow surface a [GlbEditorTab] needs from its active editing session: the client [Font], the editing target
 * (entity id), the real-feature draft state + commit actions, declarative navigation via [navigate], and formatting.
 *
 * [com.huashanlunjian.glbrender.client.npc.editor.session.NpcEditorSession] implements this interface; keeping tabs
 * behind it isolates tab definitions from concrete screen classes and allows external tab modules to open both
 * built-in and custom [EditorRoute] destinations.
 */
interface GlbEditorContext {
    val npcId: Int?

    fun font(): Font

    /** The registered GLB model ids, in cycle order. */
    val modelIds: List<String>

    /** The model id the edited NPC currently uses (raw synced or optimistic draft value; may be empty = default). */
    fun currentModelId(): String

    /** Send a model change to the server. */
    fun applyModel(modelId: String)

    // Real transform/behavior values. Reading returns the seeded current value; writing stores it (the tab then calls
    // applyConfig() to commit the full packet). NaN "inherit" is resolved to a concrete number when the session starts.
    var scale: Float
    var yawOffset: Float
    var groundOffsetY: Float
    var wander: Boolean
    var followOwner: Boolean
    var sit: Boolean
    var lookPlayer: Boolean
    var profession: Int
    var onAttack: Int
    var maxHealth: Float

    /** Whether the NPC renders at full brightness (glow). */
    var glowing: Boolean

    /** The NPC's per-instance vertex tint as a packed `0xAARRGGBB` int (`NO_TINT` = opaque white = untinted). */
    var tint: Int

    /** The NPC's dialog lines as one `|`-separated string (empty = nothing to say). */
    var dialogs: String

    /** Shading model, one of `GlbNpcConfig.MATERIAL_PBR` / `MATERIAL_VANILLA` / `MATERIAL_UNLIT`. */
    var materialMode: Int

    /** Forced animation clip name for editor preview; empty = the normal locomotion state machine. */
    var clip: String

    /**
     * Per-loot-slot death-drop percentages as one `|`-separated string (CustomNPC `DataInventory.dropchance`).
     * The server canonicalizes it: one entry per loot slot, each clamped to `0..100`.
     */
    var dropChances: String

    /** Set one loot slot's drop percentage (index in `0 until GlbNpcInventory.LOOT_SLOTS`); call [applyConfig] next. */
    fun setDropChance(index: Int, value: Float)

    /** The clip names the NPC's current model carries, for the preview cycle (empty while the scene loads). */
    fun clipNames(): List<String>

    /** The NPC's display name (empty = none). Backed by vanilla `Entity.customName`, not the config struct. */
    var displayName: String

    /** Commit the current transform/behavior values to the server (one SetConfigPacket). */
    fun applyConfig()

    /** The NPC's Stats block (a local editable copy); call [applyStats] after changing a field. */
    val stats: GlbNpcStats

    /** Commit [stats] to the server (one SetStatsPacket). */
    fun applyStats()

    /** The NPC's AI block (door/shelter/water/return/leap/mount + movement); call [applyAi] after changing a field. */
    val ai: GlbNpcAi

    /** Commit [ai] to the server (one SetAiPacket). */
    fun applyAi()

    /** The NPC's Advanced block (lines/sounds/marks, a local editable copy); call [applyAdvanced] after changing it. */
    val advanced: GlbNpcAdvanced

    /** Commit [advanced] to the server (one SetAdvancedPacket). */
    fun applyAdvanced()

    /** The NPC's own script source (JavaScript; empty = none). Runs in addition to the world scripts. */
    var scriptSource: String

    /** Whether the NPC's own script runs. */
    var scriptEnabled: Boolean

    /** Commit [scriptSource] and [scriptEnabled] to the server (one SetScriptPacket). */
    fun applyScript()

    /** Navigates to any registered [EditorRoute] (built-in or extension) within the active editor session. */
    fun navigate(route: EditorRoute)

    /** Opens the standalone model/animation preview for the NPC's current model; returning restores the active tab. */
    fun openPreview() = navigate(BuiltinEditorRoute.Preview)

    /** Open a Stats sub-screen for [section] (`GlbStatsSubScreen.SECTION_*`); returning restores the active tab. */
    fun openStatsSub(section: Int) = navigate(BuiltinEditorRoute.StatsSection(section))

    /** Open the detached Movement sub-screen (moving type, range, speed); returning restores the active tab. */
    fun openMovementSub() = navigate(BuiltinEditorRoute.Movement)

    /** Open one Advanced sub-screen ([ADVANCED_*]); returning restores the active tab. */
    fun openAdvancedSub(section: Int) = navigate(BuiltinEditorRoute.AdvancedSection(section))

    /** Open the script page; returning restores the active tab. */
    fun openScriptSub() = navigate(BuiltinEditorRoute.Script)

    /** Open the read-only script console (captured output + error state); returning restores the active tab. */
    fun openScriptConsole() = navigate(BuiltinEditorRoute.ScriptConsole)

    /** Open one Global world-manager sub-screen ([GLOBAL_*]); returning restores the active tab. */
    fun openGlobalSub(section: Int) = navigate(BuiltinEditorRoute.WorldSection(section))

    fun fmt(value: Float, decimals: Int): String

    companion object {
        const val ADVANCED_LINES = 0
        const val ADVANCED_SOUNDS = 1
        const val ADVANCED_MARKS = 2
        const val ADVANCED_FACTION = 3
        const val ADVANCED_DIALOGS = 4
        const val ADVANCED_LINKED = 5
        const val ADVANCED_ROLE = 6
        const val ADVANCED_JOB = 7

        const val GLOBAL_FACTIONS = 0
        const val GLOBAL_DIALOGS = 1
        const val GLOBAL_LINKED = 2
        const val GLOBAL_TRANSPORT = 3
    }
}
