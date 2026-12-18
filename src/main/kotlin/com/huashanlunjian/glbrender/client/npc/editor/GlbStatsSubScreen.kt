package com.huashanlunjian.glbrender.client.npc.editor

import com.huashanlunjian.glbrender.client.ui.kit.PanelScreen
import com.huashanlunjian.glbrender.client.ui.kit.UiTheme
import com.huashanlunjian.glbrender.npc.GlbNpcStats
import com.huashanlunjian.glbrender.npc.combat.DamageResistanceTable
import com.huashanlunjian.glbrender.npc.combat.HitboxSpec
import com.huashanlunjian.glbrender.npc.combat.LootModes
import com.huashanlunjian.glbrender.npc.combat.NpcPursuitPolicy
import com.huashanlunjian.glbrender.npc.combat.RestingCorpsePolicy
import com.huashanlunjian.glbrender.npc.combat.TacticalStrategyRegistry
import com.huashanlunjian.glbrender.npc.combat.TacticalTypes

/**
 * Detached editor for the Stats & Combat AI groups: Respawn, Melee, Ranged, Resistance, and Combat AI & Hitbox.
 * Edits the session's live [GlbNpcStats] draft and commits via [onCommit] on every change.
 */
class GlbStatsSubScreen(
    private val section: Int,
    private val stats: GlbNpcStats,
    private val onCommit: () -> Unit,
    onNavigateBack: () -> Unit,
) : PanelScreen(sectionTitle(section), UiTheme.SUB_PANEL_W, UiTheme.SUB_PANEL_H, onNavigateBack) {

    private val statsForm = form.withAutoCommit { onCommit() }
    private var selectedDamageTypeIndex = 0

    override fun buildContent() {
        when (section) {
            SECTION_RESPAWN -> buildRespawn()
            SECTION_MELEE -> buildMelee()
            SECTION_RANGED -> buildRanged()
            SECTION_RESISTANCE -> buildResistance()
            SECTION_COMBAT_AI -> buildCombatAiAndHitbox()
        }
    }

    private fun buildRespawn() {
        var y = 30
        label(20, y + 5, "Spawn cycle")
        statsForm.cycle(140, y, 130, GlbNpcStats.SPAWN_CYCLE_OPTIONS, stats.spawnCycle) { stats.spawnCycle = it }
        y += 24
        label(20, y + 5, "Respawn (s)")
        statsForm.intStepper(140, y, 100, stats.respawnTime, 5, 0, GlbNpcStats.MAX_RESPAWN_TIME) { stats.respawnTime = it }
        y += 24
        label(20, y + 5, "Hide body")
        statsForm.toggle(140, y, 60, stats.hideKilledBody) { stats.hideKilledBody = it }
        label(215, y + 5, "Hide delay (t)")
        statsForm.intStepper(325, y, 75, stats.corpseHideDelay, 5, 0, RestingCorpsePolicy.MAX_HIDE_DELAY_TICKS) {
            stats.corpseHideDelay = it
        }
        y += 24
        label(20, y + 5, "Corpse ghost")
        statsForm.toggle(140, y, 60, stats.corpseNoCollision) { stats.corpseNoCollision = it }
        label(215, y + 5, "Loot mode")
        statsForm.cycle(310, y, 90, LootModes.OPTIONS, stats.lootMode) { stats.lootMode = it }
        hint(20, y + 36, "Respawn uses per-dimension monotonic game-tick clock (survives chunk unload).")
        hint(20, y + 48, "Corpse ghost disables dead hitbox collision & projectile interception.")
    }

    private fun buildMelee() {
        var y = 30
        label(20, y + 5, "Strength")
        statsForm.intStepper(130, y, 90, stats.meleeStrength, 1, 0, GlbNpcStats.MAX_MELEE) { stats.meleeStrength = it }
        label(235, y + 5, "Speed (t)")
        statsForm.intStepper(340, y, 65, stats.meleeSpeed, 1, 1, GlbNpcStats.MAX_MELEE_SPEED) { stats.meleeSpeed = it }
        y += 24

        label(20, y + 5, "Range")
        statsForm.intStepper(130, y, 90, stats.meleeRange, 1, 1, GlbNpcStats.MAX_MELEE_RANGE) { stats.meleeRange = it }
        label(235, y + 5, "Knockback")
        statsForm.intStepper(
            340,
            y,
            65,
            stats.meleeKnockback,
            1,
            GlbNpcStats.MIN_MELEE_KNOCKBACK,
            GlbNpcStats.MAX_MELEE_KNOCKBACK,
        ) { stats.meleeKnockback = it }
        y += 24

        label(20, y + 5, "Effect")
        statsForm.cycle(130, y, 90, GlbNpcStats.MELEE_EFFECT_NAMES, stats.meleeEffect) { stats.meleeEffect = it }
        label(235, y + 5, "Time (s)")
        statsForm.intStepper(340, y, 65, stats.meleeEffectTime, 1, 1, GlbNpcStats.MAX_EFFECT_TIME) {
            stats.meleeEffectTime = it
        }
        y += 24

        label(20, y + 5, "Amplifier")
        statsForm.intStepper(130, y, 90, stats.meleeEffectAmplifier, 1, 0, GlbNpcStats.MAX_EFFECT_AMPLIFIER) {
            stats.meleeEffectAmplifier = it
        }
        hint(20, y + 36, "Knockback [-10..10]: negative pulls targets inward, positive pushes away.")
        hint(20, y + 48, "On-hit effects only trigger when damage actually reduces target HP/absorption.")
    }

    private fun buildRanged() {
        var y = 30
        label(20, y + 5, "Accuracy")
        statsForm.intStepper(125, y, 85, stats.rangedAccuracy, 1, 0, 100) { stats.rangedAccuracy = it }
        label(225, y + 5, "Shots")
        statsForm.intStepper(330, y, 70, stats.rangedShotCount, 1, 1, GlbNpcStats.MAX_RANGED_SHOTS) {
            stats.rangedShotCount = it
        }
        y += 24

        label(20, y + 5, "Range")
        statsForm.intStepper(125, y, 85, stats.rangedRange, 1, 1, GlbNpcStats.MAX_RANGED_RANGE) { stats.rangedRange = it }
        label(225, y + 5, "Melee dist")
        statsForm.intStepper(330, y, 70, stats.rangedMeleeDistance, 1, 0, GlbNpcStats.MAX_RANGED_RANGE) {
            stats.rangedMeleeDistance = it
        }
        y += 24

        label(20, y + 5, "Min delay")
        statsForm.intStepper(125, y, 85, stats.rangedMinDelay, 1, 1, GlbNpcStats.MAX_RANGED_DELAY) {
            stats.rangedMinDelay = it
        }
        label(225, y + 5, "Max delay")
        statsForm.intStepper(330, y, 70, stats.rangedMaxDelay, 1, 1, GlbNpcStats.MAX_RANGED_DELAY) {
            stats.rangedMaxDelay = it
        }
        y += 24

        label(20, y + 5, "Burst")
        statsForm.intStepper(125, y, 85, stats.rangedBurstCount, 1, 1, GlbNpcStats.MAX_RANGED_SHOTS) {
            stats.rangedBurstCount = it
        }
        label(225, y + 5, "Burst delay")
        statsForm.intStepper(330, y, 70, stats.rangedBurstDelay, 1, 1, GlbNpcStats.MAX_RANGED_DELAY) {
            stats.rangedBurstDelay = it
        }
        y += 24

        label(20, y + 5, "Damage")
        statsForm.intStepper(125, y, 85, stats.rangedDamage, 1, 0, GlbNpcStats.MAX_MELEE) { stats.rangedDamage = it }
        label(225, y + 5, "Speed")
        statsForm.intStepper(330, y, 70, stats.rangedSpeed, 1, 1, GlbNpcStats.MAX_RANGED_SPEED) { stats.rangedSpeed = it }
        y += 24

        label(20, y + 5, "Indirect")
        statsForm.cycle(125, y, 85, GlbNpcStats.RANGED_INDIRECT_OPTIONS, stats.rangedIndirect) { stats.rangedIndirect = it }
        label(225, y + 5, "Aim")
        statsForm.toggle(330, y, 60, stats.rangedAimWhileShooting) { stats.rangedAimWhileShooting = it }
    }

    private fun buildResistance() {
        var y = 30
        label(16, y + 5, "Knockback")
        statsForm.floatStepper(106, y, 90, stats.resistKnockback, RESIST_STEP, 0f, 2f, 2) { stats.resistKnockback = it }
        label(214, y + 5, "Arrow")
        statsForm.floatStepper(304, y, 96, stats.resistArrow, RESIST_STEP, 0f, 2f, 2) { stats.resistArrow = it }
        y += 24
        label(16, y + 5, "Melee")
        statsForm.floatStepper(106, y, 90, stats.resistMelee, RESIST_STEP, 0f, 2f, 2) { stats.resistMelee = it }
        label(214, y + 5, "Explosion")
        statsForm.floatStepper(304, y, 96, stats.resistExplosion, RESIST_STEP, 0f, 2f, 2) { stats.resistExplosion = it }
        y += 24
        label(16, y + 5, "Real armor")
        statsForm.toggle(106, y, 90, stats.realArmorEnabled) { stats.realArmorEnabled = it }
        hint(214, y + 5, "MC 1.21.1 armor + Breach")
        y += 30

        val quickTypes = DamageResistanceTable.EDITOR_QUICK_TYPES
        selectedDamageTypeIndex = selectedDamageTypeIndex.coerceIn(0, quickTypes.lastIndex)
        val activeType = quickTypes[selectedDamageTypeIndex]
        val activePct = stats.damageTypeOverride(activeType)

        label(16, y + 2, "Per-Type Override (47 MC 1.21.1 Types, ${stats.damageTypeOverrides.size} set)", UiTheme.COLOR_SECTION)
        y += 20
        label(16, y + 5, "Damage type")
        form.cycle(106, y, 128, quickTypes.toTypedArray(), selectedDamageTypeIndex) { idx ->
            selectedDamageTypeIndex = idx
            rebuildWidgets()
        }
        label(242, y + 5, "Resist %")
        statsForm.floatStepper(
            304,
            y,
            96,
            activePct,
            25f,
            DamageResistanceTable.MIN_PERCENT,
            DamageResistanceTable.MAX_PERCENT,
            0,
        ) { pct -> stats.setDamageTypeOverride(activeType, pct) }

        hint(16, y + 32, "Coarse: 2.0 = immune, 1.0 = normal, 0.0 = 2x damage.")
        hint(16, y + 44, "Override %: +100% = immune, 0% = inherit group, -100% = 2x damage.")
    }

    private fun buildCombatAiAndHitbox() {
        val tactics = TacticalStrategyRegistry.all()
        val tacticLabels = tactics.map { it.displayName }.toTypedArray()
        val tacticIndex = tactics.indexOfFirst { it.wireId == stats.tacticalType }.coerceAtLeast(0)

        // Left column: tactical strategy, pursuit limit, untargetable.
        var y = 30
        label(16, y + 2, "Combat AI", UiTheme.COLOR_SECTION)
        y += 18
        label(16, y + 5, "Tactic")
        statsForm.cycle(106, y, 98, tacticLabels, tacticIndex) { idx ->
            stats.tacticalType = tactics[idx].wireId
        }
        y += 24
        label(16, y + 5, "Tactic radius")
        statsForm.intStepper(106, y, 98, stats.tacticalRadius, 1, TacticalTypes.MIN_RADIUS, TacticalTypes.MAX_RADIUS) {
            stats.tacticalRadius = it
        }
        y += 24
        label(16, y + 5, "Pursuit limit")
        statsForm.toggle(106, y, 98, stats.pursuitLimited) { stats.pursuitLimited = it }
        y += 24
        label(16, y + 5, "Pursuit radius")
        statsForm.intStepper(
            106,
            y,
            98,
            stats.pursuitRadius,
            2,
            NpcPursuitPolicy.MIN_PURSUIT_RADIUS,
            NpcPursuitPolicy.MAX_PURSUIT_RADIUS,
        ) { stats.pursuitRadius = it }
        y += 24
        label(16, y + 5, "Untargetable")
        statsForm.toggle(106, y, 98, stats.untargetable) { stats.untargetable = it }

        // Right column: MC 1.21.1 custom rectangular hitbox (L x W x H).
        var ry = 30
        label(222, ry + 2, "Hitbox (MC 1.21.1)", UiTheme.COLOR_SECTION)
        ry += 18
        label(222, ry + 5, "Mode")
        statsForm.cycle(306, ry, 96, HitboxSpec.STATE_OPTIONS, stats.hitboxState) { stats.hitboxState = it }
        ry += 24
        label(222, ry + 5, "Width (X)")
        statsForm.floatStepper(306, ry, 96, stats.hitboxWidth, 0.2f, 0f, HITBOX_UI_MAX, 1) { stats.hitboxWidth = it }
        ry += 24
        label(222, ry + 5, "Length (Z)")
        statsForm.floatStepper(306, ry, 96, stats.hitboxLength, 0.2f, 0f, HITBOX_UI_MAX, 1) { stats.hitboxLength = it }
        ry += 24
        label(222, ry + 5, "Height (Y)")
        statsForm.floatStepper(306, ry, 96, stats.hitboxHeight, 0.2f, 0f, HITBOX_UI_MAX, 1) { stats.hitboxHeight = it }

        hint(16, 184, "Pursuit limit disengages & forces smooth return home when target leaves radius.")
        hint(16, 198, "Hitbox axes 0.0 = auto native size; Mode None disables collision & picking.")
    }

    companion object {
        const val SECTION_RESPAWN = 0
        const val SECTION_MELEE = 1
        const val SECTION_RANGED = 2
        const val SECTION_RESISTANCE = 3
        const val SECTION_COMBAT_AI = 4

        private const val RESIST_STEP = 0.1f
        private const val HITBOX_UI_MAX = 20.0f
        private val TITLES = arrayOf("Respawn", "Melee", "Ranged", "Resistance", "Combat AI & Hitbox")

        private fun sectionTitle(section: Int): String = TITLES[section.coerceIn(0, TITLES.lastIndex)]
    }
}
