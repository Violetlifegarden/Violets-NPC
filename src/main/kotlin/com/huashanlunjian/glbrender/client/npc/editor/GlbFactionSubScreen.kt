package com.huashanlunjian.glbrender.client.npc.editor

import com.huashanlunjian.glbrender.client.npc.world.GlbNpcWorldCache
import com.huashanlunjian.glbrender.client.ui.core.UiFormatters
import com.huashanlunjian.glbrender.npc.GlbNpcAdvanced

/**
 * Advanced -> Factions (CustomNPC `GuiNpcFactions`): assigns one world faction and flips behavior switches.
 * Subscribes reactively to [GlbNpcWorldCache] so renames or deletions from Global -> Factions update immediately.
 */
class GlbFactionSubScreen(
    advanced: GlbNpcAdvanced,
    onCommit: () -> Unit,
    onNavigateBack: () -> Unit,
) : GlbAdvancedSubScreen("Factions", advanced, onCommit, onNavigateBack) {

    override fun build() {
        track(GlbNpcWorldCache.subscribe { _, _ -> requestRefresh() })

        val factions = GlbNpcWorldCache.factions()
        val options = arrayOf(NONE_LABEL) + factions.map { it.name }.toTypedArray()
        val initial = factions.indexOfFirst { it.id == advanced.faction } + 1

        label(20, 34, "Faction")
        form.cycle(150, 28, 240, options, initial.coerceAtLeast(0)) { index ->
            advanced.faction = factions.getOrNull(index - 1)?.id ?: GlbNpcAdvanced.FACTION_NONE
            commit()
            rebuildWidgets()
        }

        label(20, 62, "Attack other factions")
        toggle(150, 56, 80, advanced.attackOtherFactions) { advanced.attackOtherFactions = it }

        label(20, 90, "Defending faction")
        toggle(150, 84, 80, advanced.defendFaction) { advanced.defendFaction = it }

        val current = factions.firstOrNull { it.id == advanced.faction }
        if (current != null) {
            hint(20, 124, "Color")
            label(150, 124, "#${UiFormatters.rgbToHex(current.color)}")
        } else {
            hint(20, 124, "None = neutral: no allies, never attacks over faction.")
        }
        hint(20, 160, "Create and recolor factions in Global -> Factions.")
    }

    private companion object {
        const val NONE_LABEL = "None"
    }
}
