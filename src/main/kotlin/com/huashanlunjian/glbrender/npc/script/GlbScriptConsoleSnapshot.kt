package com.huashanlunjian.glbrender.npc.script

/**
 * One script host's captured output as the in-game console shows it. [lines] are the last lines the host's
 * `print`/`console` calls wrote (the host keeps a small ring per lane); [errored] means the host latched itself off
 * after a throw and no longer runs.
 */
data class GlbScriptConsoleSection(val name: String, val errored: Boolean, val lines: List<String>)

/**
 * Everything the script console shows for one NPC at one instant: whether its own script is enabled, whether it has
 * latched an error, the per-NPC lane's output, and the world scripts that also ran for it. Built server-side by
 * [GlbNpcScripts.snapshot] and shipped to the editor in one packet; the size caps below are enforced both when the
 * snapshot is built and when it is written to the wire.
 */
data class GlbScriptConsoleSnapshot(
    val enabled: Boolean,
    val errored: Boolean,
    val ownName: String,
    val ownLines: List<String>,
    val world: List<GlbScriptConsoleSection>,
) {
    companion object {
        const val MAX_OWN_LINES = 40
        const val MAX_WORLD_SECTIONS = 8
        const val MAX_SECTION_LINES = 24
        const val MAX_LINE_CHARS = 300
        const val MAX_NAME_CHARS = 64
    }
}
