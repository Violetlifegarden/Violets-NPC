package com.huashanlunjian.glbrender.client.npc.editor

import com.huashanlunjian.glbrender.npc.GlbNpcAdvanced

/**
 * CustomNPC `SubGuiNpcSound`: edits the NPC's registered sound ids (idle/angry/hurt/death/step) and pitch lock.
 */
class GlbSoundsSubScreen(
    advanced: GlbNpcAdvanced,
    onCommit: () -> Unit,
    onNavigateBack: () -> Unit,
) : GlbAdvancedSubScreen("Sounds", advanced, onCommit, onNavigateBack) {

    override fun build() {
        var y = 30
        soundRow(y, "Idle", advanced.idleSound) { advanced.idleSound = it }
        y += 24
        soundRow(y, "Angry", advanced.angrySound) { advanced.angrySound = it }
        y += 24
        soundRow(y, "Hurt", advanced.hurtSound) { advanced.hurtSound = it }
        y += 24
        soundRow(y, "Death", advanced.deathSound) { advanced.deathSound = it }
        y += 24
        soundRow(y, "Step", advanced.stepSound) { advanced.stepSound = it }
        y += 30
        label(20, y + 5, "Disable pitch")
        toggle(150, y, 60, advanced.disablePitch) { advanced.disablePitch = it }
        hint(220, y + 5, "Play every sound at pitch 1.0")
        hint(20, 190, "Blank = vanilla. Ids must exist in the sound registry.")
    }

    private fun soundRow(y: Int, name: String, value: String, assign: (String) -> Unit) {
        label(20, y + 5, name)
        text(150, y, 240, value, GlbNpcAdvanced.MAX_SOUND, assign)
    }
}
