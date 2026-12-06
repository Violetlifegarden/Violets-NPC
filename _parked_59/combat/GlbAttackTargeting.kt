package com.huashanlunjian.glbrender.npc.combat

import com.huashanlunjian.glbrender.npc.GlbNpc
import net.minecraft.core.registries.BuiltInRegistries
import net.minecraft.resources.ResourceLocation
import net.minecraft.world.entity.LivingEntity
import net.minecraft.world.entity.TamableAnimal
import net.minecraft.world.entity.decoration.ArmorStand
import net.minecraft.world.entity.player.Player

/**
 * The NPC's full "may I attack this?" predicate, ported from TouhouLittleMaid's MIT `IAttackTask.canAttack` and
 * adapted to the GLB NPC (the maid-only bits — extra-attack items, the global ignore config, the brain memory
 * lookup — are dropped; those belong to subsystems we have not ported).
 *
 * Order mirrors TLM exactly: hard-exclude (armor stands, players, other GLB NPCs, tamed pets) -> name-tag opt-out ->
 * per-NPC whitelist override -> default bucket -> [GlbDefaultMonsterType.canAttack]. The whitelist lives in
 * [GlbNpc.config.attackGroups]; when it has no entry for the target's type, the vanilla [GlbDefaultMonsterType]
 * classification applies, so an unconfigured guard still fights hostiles and ignores friendlies out of the box.
 */
object GlbAttackTargeting {

    /** Custom-name prefix that makes an entity permanently un-attackable (TLM's `MaidNoAttack` analogue). */
    const val NO_ATTACK_TAG = "GlbNoAttack"

    fun canAttack(npc: GlbNpc, target: LivingEntity): Boolean {
        val id: ResourceLocation = BuiltInRegistries.ENTITY_TYPE.getKey(target.type)

        if (target is ArmorStand || target is Player || target is GlbNpc) return false
        if (target is TamableAnimal && target.ownerUUID != null) return false
        if (target.customName?.string?.startsWith(NO_ATTACK_TAG) == true) return false

        val monsterType = npc.config.attackGroups[id.toString()]
            ?: GlbDefaultMonsterType.getMonsterType(target)
        return GlbDefaultMonsterType.canAttack(npc, target, monsterType)
    }
}
