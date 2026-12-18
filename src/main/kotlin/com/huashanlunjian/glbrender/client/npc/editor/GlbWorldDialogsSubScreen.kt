package com.huashanlunjian.glbrender.client.npc.editor

import com.huashanlunjian.glbrender.client.npc.world.GlbNpcWorldCache
import com.huashanlunjian.glbrender.npc.world.GlbDialogDef
import com.huashanlunjian.glbrender.npc.world.GlbNpcWorldData

/**
 * Global -> Dialogs. A dialog is a title plus the `|`-separated lines walked by the talk screen.
 */
class GlbWorldDialogsSubScreen(onNavigateBack: () -> Unit) :
    GlbWorldSubScreen("Dialogs", GlbNpcWorldData.SECTION_DIALOGS, onNavigateBack) {

    private val entries = GlbNpcWorldCache.dialogs().map { it.copyDialog() }.toMutableList()

    override fun count() = entries.size

    override fun buildFields() {
        if (entries.isEmpty()) return
        val dialog = entries[index]
        hint(20, 62, "Id")
        label(90, 62, dialog.id.toString())
        label(20, 86, "Title")
        text(90, 82, 300, dialog.title, GlbDialogDef.MAX_TITLE) { value ->
            if (value.isNotBlank()) dialog.title = value.trim()
        }
        label(20, 110, "Lines")
        text(90, 106, 300, dialog.lines.joinToString(LINE_SEPARATOR), MAX_LINES_FIELD) { value ->
            dialog.lines = value.split(LINE_SEPARATOR)
                .map { it.trim() }
                .filter { it.isNotEmpty() }
                .take(GlbDialogDef.MAX_LINES)
                .toMutableList()
        }
        hint(20, 134, "${dialog.lines.size} line(s), separated by '$LINE_SEPARATOR'.")
        hint(20, 160, "NPCs offer dialogs in Advanced -> Dialogs.")
    }

    override fun addEntry() {
        val id = (entries.maxOfOrNull { it.id } ?: 0) + 1
        entries.add(GlbDialogDef(id, "Dialog $id", mutableListOf()))
        commit()
    }

    override fun removeEntry(index: Int) {
        if (index !in entries.indices) return
        entries.removeAt(index)
        commit()
    }

    override fun syncFromCache(data: GlbNpcWorldData): Boolean {
        val incoming = data.dialogs().map { it.copyDialog() }
        if (incoming == entries) return false
        entries.clear()
        entries.addAll(incoming)
        return true
    }

    override fun commit() = sendSection(GlbNpcWorldData.entriesTag(entries.map { it.toTag() }))

    private companion object {
        const val LINE_SEPARATOR = "|"
        const val MAX_LINES_FIELD = 2048
    }
}
