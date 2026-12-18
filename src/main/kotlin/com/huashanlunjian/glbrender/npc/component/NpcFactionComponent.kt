package com.huashanlunjian.glbrender.npc.component

import com.huashanlunjian.glbrender.npc.GlbNpc
import com.huashanlunjian.glbrender.npc.GlbNpcAdvanced
import com.huashanlunjian.glbrender.npc.ai.GlbFactionAttackGoal
import com.huashanlunjian.glbrender.npc.ai.GlbFactionTargetGoal
import com.huashanlunjian.glbrender.npc.ai.NpcGoalPriority
import com.huashanlunjian.glbrender.npc.ai.NpcGoalRegistrar
import net.minecraft.world.damagesource.DamageSource
import net.minecraft.world.entity.Entity
import net.minecraft.world.entity.LivingEntity

/**
 * Pure-JVM faction relationship rules (single source of truth for component & AI goals).
 */
object FactionRules {
    fun sharesFaction(mine: Int, theirs: Int): Boolean =
        mine != GlbNpcAdvanced.FACTION_NONE && mine == theirs

    fun isRivalFaction(mine: Int, theirs: Int): Boolean =
        mine != GlbNpcAdvanced.FACTION_NONE &&
            theirs != GlbNpcAdvanced.FACTION_NONE &&
            mine != theirs
}

/**
 * Owns faction friendly-fire protection, distress alert rallying on hurt, and faction combat goals.
 */
class NpcFactionComponent : NpcComponent {
    override val id: String = ID

    override fun registerGoals(npc: GlbNpc, registrar: NpcGoalRegistrar) {
        registrar.addGoal(NpcGoalPriority.ATTACK, GlbFactionAttackGoal(npc))
        registrar.addTargetGoal(NpcGoalPriority.TARGET_FACTION, GlbFactionTargetGoal(npc))
    }

    override fun canDamageTarget(npc: GlbNpc, target: Entity): Boolean {
        if (target !is GlbNpc) return true
        return !FactionRules.sharesFaction(
            npc.data.social.advanced.faction,
            target.data.social.advanced.faction,
        )
    }

    override fun onAfterHurt(npc: GlbNpc, source: DamageSource, amount: Float) {
        if (npc.level().isClientSide) return
        defendFaction(npc, source.entity)
    }

    private fun defendFaction(npc: GlbNpc, attacker: Entity?) {
        val advanced = npc.data.social.advanced
        if (!advanced.defendFaction || advanced.faction == GlbNpcAdvanced.FACTION_NONE) return
        val enemy = attacker as? LivingEntity ?: return
        if (enemy === npc || !enemy.isAlive) return
        if (npc.target == null && npc.canAttack(enemy)) npc.target = enemy
        val allies = npc.level().getEntitiesOfClass(GlbNpc::class.java, npc.boundingBox.inflate(FACTION_ALERT_RANGE))
        for (ally in allies) {
            if (ally === npc) continue
            if (!FactionRules.sharesFaction(advanced.faction, ally.data.social.advanced.faction)) continue
            if (ally.target == null && ally.canAttack(enemy)) ally.target = enemy
        }
    }

    companion object {
        const val ID = "faction"
        private const val FACTION_ALERT_RANGE = 16.0
    }
}
