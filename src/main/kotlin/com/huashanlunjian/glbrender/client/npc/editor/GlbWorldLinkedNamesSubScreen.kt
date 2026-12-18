package com.huashanlunjian.glbrender.client.npc.editor

import com.huashanlunjian.glbrender.client.npc.world.GlbNpcWorldCache
import com.huashanlunjian.glbrender.npc.world.GlbNpcWorldData

/**
 * Global -> Linked NPCs. A flat list of names referenced from Advanced -> Linked NPC.
 */
class GlbWorldLinkedNamesSubScreen(onNavigateBack: () -> Unit) :
    GlbWorldSubScreen("Linked NPCs", GlbNpcWorldData.SECTION_LINKED, onNavigateBack) {

    private val entries = GlbNpcWorldCache.linkedNames().toMutableList()

    override fun count() = entries.size

    override val emptyHint = "No linked names yet - press Add."

    override fun buildFields() {
        if (entries.isEmpty()) return
        label(20, 62, "Name")
        text(90, 58, 300, entries[index], GlbNpcWorldData.MAX_LINKED_NAME) { value ->
            if (value.isNotBlank()) entries[index] = value.trim()
        }
        hint(20, 90, "NPCs pick one of these in Advanced -> Linked NPC.")
    }

    override fun addEntry() {
        entries.add("NPC ${entries.size + 1}")
        commit()
    }

    override fun removeEntry(index: Int) {
        if (index !in entries.indices) return
        entries.removeAt(index)
        commit()
    }

    override fun syncFromCache(data: GlbNpcWorldData): Boolean {
        val incoming = data.linkedNames()
        if (incoming == entries) return false
        entries.clear()
        entries.addAll(incoming)
        return true
    }

    override fun commit() = sendSection(GlbNpcWorldData.stringsTag(entries))
}
