package com.huashanlunjian.glbrender.npc.combat

import net.minecraft.tags.DamageTypeTags
import net.minecraft.world.damagesource.CombatRules
import net.minecraft.world.damagesource.DamageSource
import net.minecraft.world.entity.EquipmentSlot
import net.minecraft.world.entity.LivingEntity
import net.minecraft.world.entity.ai.attributes.AttributeModifier
import net.minecraft.world.entity.ai.attributes.Attributes
import kotlin.math.max

/**
 * Minecraft 1.21.1 real armor absorption calculator for NPCs (`stats.realArmorEnabled`).
 *
 * Uses MC 1.21.1's `ItemStack.forEachModifier(EquipmentSlot, ...)` (automatically honoring enchantments and
 * component modifiers) + 5-argument `CombatRules.getDamageAfterAbsorb(entity, damage, source, armor, toughness)`
 * (honoring 1.21.1 Breach armor penetration), without damaging equipped NPC armor durability.
 */
object McArmorCalculator {
    private val ARMOR_SLOTS = arrayOf(
        EquipmentSlot.HEAD,
        EquipmentSlot.CHEST,
        EquipmentSlot.LEGS,
        EquipmentSlot.FEET,
    )

    fun applyRealArmor(entity: LivingEntity, source: DamageSource, damage: Float): Float {
        if (damage <= 0f || source.`is`(DamageTypeTags.BYPASSES_ARMOR)) return damage
        var totalArmor = 0.0
        var totalToughness = 0.0
        for (slot in ARMOR_SLOTS) {
            val stack = entity.getItemBySlot(slot)
            if (stack.isEmpty) continue
            var armorBase = 0.0
            var armorMulBase = 0.0
            var armorMulTotal = 1.0
            var toughBase = 0.0
            var toughMulBase = 0.0
            var toughMulTotal = 1.0
            stack.forEachModifier(slot) { attrHolder, modifier ->
                val amount = modifier.amount()
                if (!amount.isFinite()) return@forEachModifier
                if (attrHolder == Attributes.ARMOR) {
                    when (modifier.operation()) {
                        AttributeModifier.Operation.ADD_VALUE -> armorBase += amount
                        AttributeModifier.Operation.ADD_MULTIPLIED_BASE -> armorMulBase += amount
                        AttributeModifier.Operation.ADD_MULTIPLIED_TOTAL -> armorMulTotal *= (1.0 + amount)
                    }
                } else if (attrHolder == Attributes.ARMOR_TOUGHNESS) {
                    when (modifier.operation()) {
                        AttributeModifier.Operation.ADD_VALUE -> toughBase += amount
                        AttributeModifier.Operation.ADD_MULTIPLIED_BASE -> toughMulBase += amount
                        AttributeModifier.Operation.ADD_MULTIPLIED_TOTAL -> toughMulTotal *= (1.0 + amount)
                    }
                }
            }
            val slotArmor = armorBase * (1.0 + armorMulBase) * armorMulTotal
            val slotTough = toughBase * (1.0 + toughMulBase) * toughMulTotal
            if (slotArmor.isFinite() && slotArmor > 0.0) totalArmor += slotArmor
            if (slotTough.isFinite() && slotTough > 0.0) totalToughness += slotTough
        }
        val effectiveArmor = max(totalArmor, entity.armorValue.toDouble()).coerceIn(0.0, 100.0)
        val effectiveToughness = max(totalToughness, entity.getAttributeValue(Attributes.ARMOR_TOUGHNESS))
            .coerceIn(0.0, 100.0)
        return CombatRules.getDamageAfterAbsorb(
            entity,
            damage,
            source,
            effectiveArmor.toFloat(),
            effectiveToughness.toFloat(),
        )
    }
}
