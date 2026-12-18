package com.huashanlunjian.glbrender.npc.component

import com.huashanlunjian.glbrender.npc.GlbNpc
import com.huashanlunjian.glbrender.npc.GlbNpcStats
import com.huashanlunjian.glbrender.npc.ai.GlbFleeGoal
import com.huashanlunjian.glbrender.npc.ai.GlbGuardAttackGoal
import com.huashanlunjian.glbrender.npc.ai.GlbGuardTargetGoal
import com.huashanlunjian.glbrender.npc.ai.GlbLeapGoal
import com.huashanlunjian.glbrender.npc.ai.GlbPanicGoal
import com.huashanlunjian.glbrender.npc.ai.GlbRangedAttackGoal
import com.huashanlunjian.glbrender.npc.ai.NpcGoalPriority
import com.huashanlunjian.glbrender.npc.ai.NpcGoalRegistrar
import com.huashanlunjian.glbrender.npc.combat.McArmorCalculator
import com.huashanlunjian.glbrender.npc.combat.NpcPursuitPolicy
import com.huashanlunjian.glbrender.npc.combat.NpcThreatTracker
import com.huashanlunjian.glbrender.npc.combat.SignedKnockbackMath
import com.huashanlunjian.glbrender.npc.combat.TacticalStrategyRegistry
import com.huashanlunjian.glbrender.npc.data.NpcAiData
import com.huashanlunjian.glbrender.npc.data.NpcDataDomain
import net.minecraft.server.level.ServerLevel
import net.minecraft.sounds.SoundEvents
import net.minecraft.world.damagesource.DamageSource
import net.minecraft.world.effect.MobEffectInstance
import net.minecraft.world.effect.MobEffects
import net.minecraft.world.entity.LivingEntity
import net.minecraft.world.entity.ai.attributes.Attributes
import net.minecraft.world.entity.projectile.AbstractArrow
import net.minecraft.world.entity.projectile.Arrow
import net.minecraft.world.item.ItemStack
import net.minecraft.world.item.Items
import net.minecraft.world.level.block.Blocks
import net.minecraft.world.level.block.state.BlockState
import kotlin.math.sqrt

/**
 * Owns combat attributes, tactical strategy goals ([TacticalStrategyRegistry]), threat tracking ([NpcThreatTracker]),
 * pursuit radius enforcement ([NpcPursuitPolicy]), untargetable guards, 47-type MC 1.21.1 resistances,
 * optional 5-arg real armor absorption, verified-hit on-hit effects & signed knockback `[-10, 10]`,
 * passive immunities, ranged arrow firing, daylight burning, and regeneration.
 */
class NpcCombatComponent(private val npc: GlbNpc) : NpcComponent {
    override val id: String = ID

    val threatTracker = NpcThreatTracker()
    val pursuitPolicy = NpcPursuitPolicy()

    private var regenTicks = 0

    override fun registerGoals(npc: GlbNpc, registrar: NpcGoalRegistrar) {
        for (descriptor in TacticalStrategyRegistry.all()) {
            for ((priority, goal) in descriptor.adapter.createGoals(npc)) {
                registrar.addGoal(priority, goal)
            }
        }
        registrar.addGoal(NpcGoalPriority.ATTACK, GlbGuardAttackGoal(npc))
        registrar.addGoal(NpcGoalPriority.ATTACK, GlbRangedAttackGoal(npc))
        registrar.addGoal(NpcGoalPriority.LEAP, GlbLeapGoal(npc))
        registrar.addGoal(NpcGoalPriority.PANIC, GlbPanicGoal(npc))
        registrar.addGoal(NpcGoalPriority.FLEE, GlbFleeGoal(npc))
        registrar.addTargetGoal(NpcGoalPriority.TARGET_GUARD, GlbGuardTargetGoal(npc))
    }

    override fun onSyncConfig(npc: GlbNpc, domain: NpcDataDomain?) {
        if (domain != null && domain != NpcDataDomain.COMBAT && domain != NpcDataDomain.APPEARANCE) return
        if (!npc.level().isClientSide) {
            applyMaxHealth(npc)
            applyCombatStats(npc)
        }
        npc.syncHitboxGeometry()
    }

    fun applyMaxHealth(npc: GlbNpc = this.npc) {
        if (npc.level().isClientSide) return
        val target = npc.data.combat.effectiveMaxHealth().toDouble()
        val attribute = npc.getAttribute(Attributes.MAX_HEALTH) ?: return
        attribute.baseValue = target
        if (npc.health > target) npc.health = target.toFloat()
    }

    fun applyCombatStats(npc: GlbNpc = this.npc) {
        if (npc.level().isClientSide) return
        val stats = npc.data.combat.stats
        npc.getAttribute(Attributes.FOLLOW_RANGE)?.baseValue = stats.aggroRange.toDouble()
        npc.getAttribute(Attributes.ATTACK_DAMAGE)?.baseValue = stats.meleeStrength.toDouble()
        // Signed melee knockback [-10, 10] is applied directly in onAttackHit so negative values can pull inward.
        npc.getAttribute(Attributes.ATTACK_KNOCKBACK)?.baseValue = 0.0
    }

    fun isDisengaging(): Boolean = pursuitPolicy.isDisengaging(npc.level().gameTime)

    fun isUntargetable(): Boolean = npc.data.combat.stats.untargetable

    fun canEngageCombat(): Boolean {
        val ai = npc.data.ai
        if (ai.profession == NpcAiData.PROFESSION_GUARD) return true
        if (ai.onAttack == NpcAiData.RESPONSE_RETALIATE && (npc.target != null || threatTracker.inCombat)) return true
        return npc.target != null && threatTracker.inCombat
    }

    fun canAcquireTarget(candidate: LivingEntity?): Boolean {
        if (candidate == null || !candidate.isAlive || candidate === npc) return false
        if (candidate is GlbNpc && candidate.combat.isUntargetable()) return false
        if (isDisengaging()) return false
        if (isOutsidePursuitLimit(candidate)) return false
        return true
    }

    fun isOutsidePursuitLimit(target: LivingEntity): Boolean {
        val stats = npc.data.combat.stats
        if (!stats.pursuitLimited) return false
        val home = npc.movement.homeAnchor() ?: return false
        return NpcPursuitPolicy.isOutsideRadius(
            limited = true,
            radius = stats.pursuitRadius,
            homeX = home.x + 0.5,
            homeY = home.y.toDouble(),
            homeZ = home.z + 0.5,
            targetX = target.x,
            targetY = target.y,
            targetZ = target.z,
        )
    }

    /** Clears target & threat, arms the 60-tick anti-reaggro lockout, and initiates forced return home. */
    fun disengageAndReturnHome() {
        val gameTime = npc.level().gameTime
        threatTracker.reset()
        pursuitPolicy.triggerDisengage(gameTime)
        npc.target = null
        npc.navigation.stop()
        npc.movement.requestReturnHome(forced = true)
    }

    fun resetCombatState() {
        threatTracker.reset()
        pursuitPolicy.clearDisengage()
    }

    override fun onServerTick(npc: GlbNpc) {
        val currentTarget = npc.target
        if (currentTarget != null) {
            val invalid = !currentTarget.isAlive ||
                (currentTarget is GlbNpc && currentTarget.combat.isUntargetable()) ||
                isDisengaging()
            if (invalid) {
                npc.target = null
            } else if (isOutsidePursuitLimit(currentTarget)) {
                disengageAndReturnHome()
            }
        }

        val serverLevel = npc.level() as? ServerLevel
        val shouldReeval = threatTracker.tick(npc.level().gameTime, npc.target != null)
        if (shouldReeval && serverLevel != null && !isDisengaging() && allowsRetaliationOrCombat()) {
            val bestUuid = threatTracker.highestThreat { uuid ->
                val ent = serverLevel.getEntity(uuid) as? LivingEntity
                ent != null && canAcquireTarget(ent) && npc.components.canDamageTarget(ent)
            }
            if (bestUuid != null) {
                val best = serverLevel.getEntity(bestUuid) as? LivingEntity
                if (best != null && best !== npc.target) {
                    npc.target = best
                }
            }
        }
        tickRegen(npc)
    }

    override fun onAiStep(npc: GlbNpc) {
        if (npc.level().isClientSide) return
        val stats = npc.data.combat.stats
        if (!stats.burnInSun || !npc.level().isDay) return
        val light = npc.lightLevelDependentMagicValue
        if (light > 0.5f && npc.random.nextFloat() * 30f < (light - 0.4f) * 2f &&
            npc.level().canSeeSkyFromBelowWater(npc.blockPosition())
        ) {
            npc.remainingFireTicks = SUN_BURN_TICKS
        }
    }

    override fun onBeforeHurt(npc: GlbNpc, source: DamageSource, amount: Float): Float =
        if (!npc.level().isClientSide) amount * npc.data.combat.stats.resistanceMultiplier(source) else amount

    override fun onAfterHurt(npc: GlbNpc, source: DamageSource, amount: Float) {
        if (npc.level().isClientSide || amount <= 0f) return
        val attacker = source.entity as? LivingEntity ?: return
        if (attacker === npc || !npc.components.canDamageTarget(attacker)) return
        threatTracker.recordDamage(attacker.uuid, amount, npc.level().gameTime)
        if (npc.data.ai.onAttack == NpcAiData.RESPONSE_RETALIATE && npc.target == null && canAcquireTarget(attacker)) {
            npc.target = attacker
        }
    }

    /**
     * Invoked by [GlbNpc.doHurtTarget] only after verifying actual health/absorption decrease (`didDamage == true`),
     * preventing invulnerable/cancelled hits from applying buffs or knockback impulses.
     */
    override fun onAttackHit(npc: GlbNpc, target: LivingEntity) {
        val stats = npc.data.combat.stats
        threatTracker.markCombatActivity(npc.level().gameTime)
        stats.meleeEffectHolder()?.let { effect ->
            target.addEffect(
                MobEffectInstance(effect, stats.meleeEffectTime * TICKS_PER_SECOND, stats.meleeEffectAmplifier),
                npc,
            )
        }
        val targetKbResist = target.getAttributeValue(Attributes.KNOCKBACK_RESISTANCE)
        val impulse = SignedKnockbackMath.computeImpulse(
            knockback = stats.meleeKnockback,
            attackerX = npc.x,
            attackerZ = npc.z,
            targetX = target.x,
            targetZ = target.z,
            targetKnockbackResistance = targetKbResist,
        )
        if (impulse != null) {
            target.push(impulse.vx, impulse.vy, impulse.vz)
            target.hurtMarked = true
        }
    }

    fun applyArmorAbsorb(source: DamageSource, amount: Float, fallback: (DamageSource, Float) -> Float): Float {
        if (!npc.data.combat.stats.realArmorEnabled) {
            return fallback(source, amount)
        }
        return McArmorCalculator.applyRealArmor(npc, source, amount)
    }

    // ---- Passive hooks queried by GlbNpc ----

    fun isFireImmune(): Boolean = npc.data.combat.stats.immuneToFire

    fun isInvertedHealAndHarm(): Boolean =
        npc.data.combat.stats.creatureType == GlbNpcStats.CREATURE_UNDEAD

    fun blocksEffect(effect: MobEffectInstance): Boolean {
        val stats = npc.data.combat.stats
        if (stats.potionImmune) return true
        return stats.creatureType == GlbNpcStats.CREATURE_ARTHROPOD && effect.effect == MobEffects.POISON
    }

    fun preventsDrowning(): Boolean = !npc.data.combat.stats.canDrown

    fun preventsFallDamage(): Boolean = npc.data.combat.stats.noFallDamage

    fun ignoresStuckBlock(state: BlockState): Boolean =
        npc.data.combat.stats.ignoreCobweb && state.`is`(Blocks.COBWEB)

    fun knockbackScale(): Double = (2.0 - npc.data.combat.stats.resistKnockback).coerceAtLeast(0.0)

    fun performRangedAttack(target: LivingEntity, velocity: Float) {
        val stats = npc.data.combat.stats
        val arrow = Arrow(npc.level(), npc, ItemStack(Items.ARROW), ItemStack(Items.ARROW))
        arrow.pickup = AbstractArrow.Pickup.DISALLOWED
        arrow.baseDamage = stats.rangedDamage.toDouble()
        val dx = target.x - npc.x
        val dz = target.z - npc.z
        val horizontal = sqrt(dx * dx + dz * dz)
        val dy = target.y + target.bbHeight * 0.3333333333333333 - arrow.y
        val inaccuracy = (100 - stats.rangedAccuracy).coerceAtLeast(0) * INACCURACY_PER_PERCENT
        arrow.shoot(dx, dy + horizontal * 0.2, dz, velocity, inaccuracy)
        npc.level().addFreshEntity(arrow)
        npc.playSound(SoundEvents.SKELETON_SHOOT, 1.0f, 1.0f / (npc.random.nextFloat() * 0.4f + 0.8f))
    }

    private fun allowsRetaliationOrCombat(): Boolean {
        val ai = npc.data.ai
        return ai.onAttack == NpcAiData.RESPONSE_RETALIATE || ai.profession == NpcAiData.PROFESSION_GUARD
    }

    private fun tickRegen(npc: GlbNpc) {
        if (npc.health <= 0f || ++regenTicks < REGEN_INTERVAL) return
        regenTicks = 0
        if (npc.health >= npc.maxHealth) return
        val stats = npc.data.combat.stats
        if (npc.target != null || threatTracker.inCombat) {
            if (stats.combatRegen > 0) npc.heal(stats.combatRegen.toFloat())
        } else if (stats.healthRegen > 0) {
            npc.heal(stats.healthRegen.toFloat())
        }
    }

    companion object {
        const val ID = "combat"
        private const val TICKS_PER_SECOND = 20
        private const val REGEN_INTERVAL = 20
        private const val SUN_BURN_TICKS = 160
        private const val INACCURACY_PER_PERCENT = 0.25f
    }
}
