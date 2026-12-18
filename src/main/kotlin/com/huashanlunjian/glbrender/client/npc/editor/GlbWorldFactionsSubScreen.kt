package com.huashanlunjian.glbrender.client.npc.editor

import com.huashanlunjian.glbrender.client.npc.world.GlbNpcWorldCache
import com.huashanlunjian.glbrender.client.ui.core.UiFormatters
import com.huashanlunjian.glbrender.client.ui.kit.UiTheme
import com.huashanlunjian.glbrender.npc.world.GlbFaction
import com.huashanlunjian.glbrender.npc.world.GlbNpcWorldData
import net.minecraft.client.gui.GuiGraphics

/**
 * Global -> Factions. Creates, renames and recolors the world factions an NPC can be assigned in Advanced -> Factions.
 */
class GlbWorldFactionsSubScreen(onNavigateBack: () -> Unit) :
    GlbWorldSubScreen("Factions", GlbNpcWorldData.SECTION_FACTIONS, onNavigateBack) {

    private val entries = GlbNpcWorldCache.factions().map { it.copyFaction() }.toMutableList()

    override fun count() = entries.size

    override fun buildFields() {
        if (entries.isEmpty()) return
        val faction = entries[index]
        hint(20, 62, "Id")
        label(90, 62, faction.id.toString())
        label(20, 86, "Name")
        text(90, 82, 300, faction.name, GlbFaction.MAX_NAME) { value ->
            if (value.isNotBlank()) faction.name = value.trim()
        }
        label(20, 110, "Color (hex)")
        text(90, 106, 80, UiFormatters.rgbToHex(faction.color), 6) { value ->
            UiFormatters.parseRgbHex(value)?.let { faction.color = it }
        }
        hint(20, 146, "Members are assigned in Advanced -> Factions.")
    }

    override fun addEntry() {
        val id = (entries.maxOfOrNull { it.id } ?: 0) + 1
        entries.add(GlbFaction(id, "Faction $id", GlbFaction.DEFAULT_COLOR))
        commit()
    }

    override fun removeEntry(index: Int) {
        if (index !in entries.indices) return
        entries.removeAt(index)
        commit()
    }

    override fun syncFromCache(data: GlbNpcWorldData): Boolean {
        val incoming = data.factions().map { it.copyFaction() }
        if (incoming == entries) return false
        entries.clear()
        entries.addAll(incoming)
        return true
    }

    override fun commit() = sendSection(GlbNpcWorldData.entriesTag(entries.map { it.toTag() }))

    override fun renderForeground(g: GuiGraphics, mouseX: Int, mouseY: Int, partialTick: Float) {
        super.renderForeground(g, mouseX, mouseY, partialTick)
        entries.getOrNull(index)?.let { faction ->
            UiTheme.drawColorSwatch(g, left + 180, top + 106, 24, 12, faction.color)
        }
    }
}
