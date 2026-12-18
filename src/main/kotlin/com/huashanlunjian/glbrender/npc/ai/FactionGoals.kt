package com.huashanlunjian.glbrender.npc.ai

import com.huashanlunjian.glbrender.npc.GlbNpc
import com.huashanlunjian.glbrender.npc.GlbNpcAdvanced
import com.huashanlunjian.glbrender.npc.component.FactionRules
import net.minecraft.world.entity.ai.goal.MeleeAttackGoal
import net.minecraft.world.entity.ai.goal.target.NearestAttackableTargetGoal
import java.util.function.Predicate

/**
 * Acquires another [GlbNpc] of a different positive faction while `attackOtherFactions` is enabled.
 */
class GlbFactionTargetGoal(private val npc: GlbNpc) :
    NearestAttackableTargetGoal<GlbNpc>(
        npc,
        GlbNpc::class.java,
        true,
        Predicate { candidate ->
            candidate is GlbNpc && candidate !== npc &&
                FactionRules.isRivalFaction(
                    npc.data.social.advanced.faction,
                    candidate.data.social.advanced.faction,
                )
        },
    ) {

    override fun canUse(): Boolean {
        val advanced = npc.data.social.advanced
        return advanced.attackOtherFactions &&
            advanced.faction != GlbNpcAdvanced.FACTION_NONE &&
            super.canUse()
    }

    override fun canContinueToUse(): Boolean {
        val advanced = npc.data.social.advanced
        val current = npc.target as? GlbNpc ?: return false
        return advanced.attackOtherFactions &&
            FactionRules.isRivalFaction(advanced.faction, current.data.social.advanced.faction) &&
            super.canContinueToUse()
    }
}

/**
 * Executes a faction melee fight against either a rival NPC or a defender-alert attacker.
 */
class GlbFactionAttackGoal(private val npc: GlbNpc) : MeleeAttackGoal(npc, 1.2, true) {
    override fun canUse(): Boolean = !npc.controls.movementClaimed && attacksFactionTarget() && super.canUse()

    override fun canContinueToUse(): Boolean =
        !npc.controls.movementClaimed && attacksFactionTarget() && super.canContinueToUse()

    private fun attacksFactionTarget(): Boolean {
        val advanced = npc.data.social.advanced
        if (advanced.defendFaction && npc.target != null) return true
        if (!advanced.attackOtherFactions) return false
        val target = npc.target as? GlbNpc ?: return false
        return FactionRules.isRivalFaction(advanced.faction, target.data.social.advanced.faction)
    }
}
