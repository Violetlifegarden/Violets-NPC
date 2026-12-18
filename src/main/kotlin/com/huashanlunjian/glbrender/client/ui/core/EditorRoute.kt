package com.huashanlunjian.glbrender.client.ui.core

/**
 * Open routing token for editor navigation.
 *
 * Built-in editor destinations live under [BuiltinEditorRoute]; external modules or future subsystems may implement
 * [EditorRoute] directly and bind a screen factory in [SubScreenRegistry] without modifying any core editor class.
 */
interface EditorRoute {
    val routeId: String
}

/**
 * Built-in routes for the NPC editor hierarchy.
 */
sealed interface BuiltinEditorRoute : EditorRoute {
    data object Root : BuiltinEditorRoute {
        override val routeId: String = "root"
    }

    data class StatsSection(val section: Int) : BuiltinEditorRoute {
        override val routeId: String = "stats:$section"
    }

    data object Movement : BuiltinEditorRoute {
        override val routeId: String = "movement"
    }

    data class AdvancedSection(val section: Int) : BuiltinEditorRoute {
        override val routeId: String = "advanced:$section"
    }

    data object Script : BuiltinEditorRoute {
        override val routeId: String = "script"
    }

    data object ScriptConsole : BuiltinEditorRoute {
        override val routeId: String = "script_console"
    }

    data class WorldSection(val section: Int) : BuiltinEditorRoute {
        override val routeId: String = "world:$section"
    }

    data object Preview : BuiltinEditorRoute {
        override val routeId: String = "preview"
    }
}
