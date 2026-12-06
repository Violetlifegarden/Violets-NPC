package com.huashanlunjian.glbrender.npc.combat

import net.minecraft.world.entity.LivingEntity
import net.minecraft.world.entity.TamableAnimal
import net.minecraft.world.entity.monster.Enemy
import net.minecraft.world.entity.npc.Npc

/**
 * The default classification + hostility rules, ported from TouhouLittleMaid's MIT `DefaultMonsterType`.
 *
 * [getMonsterType] buckets an entity the same way TLM does: anything implementing the vanilla [Enemy] marker is
 * HOSTILE, tamables and [Npc]s are FRIENDLY, everything else is NEUTRAL. The per-NPC whitelist in
 * [com.huashanlunjian.glbrender.npc.GlbNpcConfig.attackGroups] overrides this default when it has an entry.
 *
 * [canAttack] is the outcome: FRIENDLY never, HOSTILE always, NEUTRAL only in retaliation. TLM's retaliation check
 * also considers the maid's *owner*; the GLB NPC has no ownership model yet, so this is trimmed to self-retaliation
 * (`attacker.lastHurtByMob == target`) — the same rule, minus a branch that has no data to feed it. An owner-based
 * branch can be added later without changing the call sites.
 */
object GlbDefaultMonsterType {

    fun getMonsterType(target: LivingEntity): GlbMonsterType = when {
        target is Enemy -> GlbMonsterType.HOSTILE
        target is TamableAnimal || target is Npc -> GlbMonsterType.FRIENDLY
        else -> GlbMonsterType.NEUTRAL
    }

    fun canAttack(attacker: LivingEntity, target: LivingEntity, monsterType: GlbMonsterType): Boolean = when (monsterType) {
        GlbMonsterType.FRIENDLY -> false
        GlbMonsterType.NEUTRAL -> checkNeutral(attacker, target)
        GlbMonsterType.HOSTILE -> true
    }

    private fun checkNeutral(attacker: LivingEntity, target: LivingEntity): Boolean =
        target === attacker.lastHurtByMob
}
