package com.huashanlunjian.glbrender.client.npc.editor

import com.huashanlunjian.glbrender.client.npc.world.GlbNpcWorldCache
import com.huashanlunjian.glbrender.client.ui.core.UiFormatters
import com.huashanlunjian.glbrender.npc.world.GlbNpcWorldData
import com.huashanlunjian.glbrender.npc.world.GlbTransportLocation
import net.minecraft.client.Minecraft

/**
 * Global -> Transport Locations. Named waypoints with an "Add here" shortcut capturing the player's current position.
 */
class GlbWorldTransportSubScreen(onNavigateBack: () -> Unit) :
    GlbWorldSubScreen("Transport", GlbNpcWorldData.SECTION_TRANSPORT, onNavigateBack) {

    private val entries = GlbNpcWorldCache.transport().map { it.copyLocation() }.toMutableList()

    override fun count() = entries.size

    override val addLabel = "Add here"

    override val emptyHint = "No locations yet - press Add here."

    override fun buildFields() {
        if (entries.isEmpty()) return
        val location = entries[index]
        hint(20, 62, "Id")
        label(90, 62, location.id.toString())
        label(20, 86, "Name")
        text(90, 82, 300, location.name, GlbTransportLocation.MAX_NAME) { value ->
            if (value.isNotBlank()) location.name = value.trim()
        }
        label(20, 110, "Dimension")
        text(90, 106, 300, location.dimension, MAX_DIMENSION_FIELD) { location.dimension = it.trim() }
        label(90, 128, "X")
        label(190, 128, "Y")
        label(290, 128, "Z")
        text(90, 138, 90, UiFormatters.coord(location.x), MAX_COORD_FIELD) { value ->
            value.trim().toDoubleOrNull()?.let { location.x = it }
        }
        text(190, 138, 90, UiFormatters.coord(location.y), MAX_COORD_FIELD) { value ->
            value.trim().toDoubleOrNull()?.let { location.y = it }
        }
        text(290, 138, 90, UiFormatters.coord(location.z), MAX_COORD_FIELD) { value ->
            value.trim().toDoubleOrNull()?.let { location.z = it }
        }
        hint(20, 164, "Add here stores your current position and dimension.")
    }

    override fun addEntry() {
        val player = Minecraft.getInstance().player ?: return
        val id = (entries.maxOfOrNull { it.id } ?: 0) + 1
        entries.add(
            GlbTransportLocation(
                id = id,
                name = "Location $id",
                dimension = player.level().dimension().location().toString(),
                x = player.x,
                y = player.y,
                z = player.z,
            ),
        )
        commit()
    }

    override fun removeEntry(index: Int) {
        if (index !in entries.indices) return
        entries.removeAt(index)
        commit()
    }

    override fun syncFromCache(data: GlbNpcWorldData): Boolean {
        val incoming = data.transport().map { it.copyLocation() }
        if (incoming == entries) return false
        entries.clear()
        entries.addAll(incoming)
        return true
    }

    override fun commit() = sendSection(GlbNpcWorldData.entriesTag(entries.map { it.toTag() }))

    private companion object {
        const val MAX_DIMENSION_FIELD = 64
        const val MAX_COORD_FIELD = 16
    }
}
