package com.huashanlunjian.glbrender.npc.ai

import com.huashanlunjian.glbrender.npc.GlbNpc
import com.huashanlunjian.glbrender.npc.GlbNpcStats
import com.huashanlunjian.glbrender.npc.data.NpcAiData
import net.minecraft.world.entity.LivingEntity
import net.minecraft.world.entity.ai.goal.AvoidEntityGoal
import net.minecraft.world.entity.ai.goal.Goal
import net.minecraft.world.entity.ai.goal.LeapAtTargetGoal
import net.minecraft.world.entity.ai.goal.MeleeAttackGoal
import net.minecraft.world.entity.ai.goal.target.NearestAttackableTargetGoal
import net.minecraft.world.entity.monster.Monster
import net.minecraft.world.entity.player.Player
import java.util.EnumSet
import kotlin.math.max

/** Continuously avoids nearby players while `onAttack == RESPONSE_FLEE`. */
class GlbFleeGoal(private val npc: GlbNpc) : AvoidEntityGoal<Player>(npc, Player::class.java, 8.0f, 1.6, 1.6) {
    override fun canUse(): Boolean =
        !npc.controls.movementClaimed && !npc.movement.isMovementPaused() &&
            npc.data.ai.onAttack == NpcAiData.RESPONSE_FLEE && super.canUse()

    override fun canContinueToUse(): Boolean =
        !npc.controls.movementClaimed && !npc.movement.isMovementPaused() && super.canContinueToUse()
}

/** Flees from the nearest player after taking damage while `onAttack == RESPONSE_PANIC`. */
class GlbPanicGoal(private val npc: GlbNpc) : AvoidEntityGoal<Player>(npc, Player::class.java, 16.0f, 2.0, 2.5) {
    override fun canUse(): Boolean =
        !npc.controls.movementClaimed && !npc.movement.isMovementPaused() &&
            npc.data.ai.onAttack == NpcAiData.RESPONSE_PANIC &&
            npc.hurtTime > 0 && super.canUse()

    override fun canContinueToUse(): Boolean =
        !npc.controls.movementClaimed && !npc.movement.isMovementPaused() && super.canContinueToUse()
}

/** Wolf-style small jumps at the current attack target while `leapAtTarget` is on. */
class GlbLeapGoal(private val npc: GlbNpc) : LeapAtTargetGoal(npc, 0.4f) {
    override fun canUse(): Boolean =
        !npc.controls.movementClaimed && !npc.movement.isMovementPaused() &&
            npc.data.ai.ai.leapAtTarget && super.canUse()

    override fun canContinueToUse(): Boolean =
        !npc.controls.movementClaimed && !npc.movement.isMovementPaused() &&
            npc.data.ai.ai.leapAtTarget && super.canContinueToUse()
}

/**
 * Proactively acquires the nearest hostile [Monster] while `profession == PROFESSION_GUARD`,
 * with CNPC-plus-Fix target-stuck recovery (`mob.target == null -> stop`) and pursuit/untargetable filtering.
 */
class GlbGuardTargetGoal(private val npc: GlbNpc) : NearestAttackableTargetGoal<Monster>(
    npc,
    Monster::class.java,
    10,
    true,
    false,
    { candidate -> npc.combat.canAcquireTarget(candidate) },
) {
    override fun canUse(): Boolean {
        if (npc.movement.isMovementPaused() || npc.data.ai.profession != NpcAiData.PROFESSION_GUARD) return false
        if (npc.data.combat.stats.aggroRange <= 0 || npc.combat.isDisengaging()) return false
        return super.canUse()
    }

    override fun canContinueToUse(): Boolean {
        if (npc.target == null) return false // Stuck-target recovery after threat/pursuit reset.
        if (npc.movement.isMovementPaused() || npc.data.ai.profession != NpcAiData.PROFESSION_GUARD) return false
        return super.canContinueToUse()
    }
}

/**
 * Chases and melee-hits the current target while combat engagement is allowed and `attackType == ATTACK_MELEE`.
 */
class GlbGuardAttackGoal(private val npc: GlbNpc) : MeleeAttackGoal(npc, 1.2, true) {
    private var cooldownTicks = 0

    override fun canUse(): Boolean =
        !npc.controls.movementClaimed &&
            !npc.movement.isMovementPaused() &&
            npc.combat.canEngageCombat() &&
            npc.data.combat.stats.attackType == GlbNpcStats.ATTACK_MELEE &&
            super.canUse()

    override fun canContinueToUse(): Boolean =
        !npc.controls.movementClaimed &&
            !npc.movement.isMovementPaused() &&
            npc.combat.canEngageCombat() &&
            npc.data.combat.stats.attackType == GlbNpcStats.ATTACK_MELEE &&
            super.canContinueToUse()

    override fun start() {
        super.start()
        cooldownTicks = 0
    }

    override fun stop() {
        super.stop()
        cooldownTicks = 0
    }

    override fun tick() {
        if (cooldownTicks > 0) cooldownTicks--
        super.tick()
    }

    override fun isTimeToAttack(): Boolean = cooldownTicks <= 0

    override fun resetAttackCooldown() {
        super.resetAttackCooldown()
        cooldownTicks = npc.data.combat.stats.meleeSpeed
    }

    override fun canPerformAttack(target: LivingEntity): Boolean {
        if (!isTimeToAttack()) return false
        val range = npc.data.combat.stats.meleeRange.toDouble()
        return npc.distanceToSqr(target) <= range * range && npc.sensing.hasLineOfSight(target)
    }
}

/**
 * Chases the target into firing range and shoots vanilla arrows while `attackType == ATTACK_RANGED`.
 * Honors `max(aggroRange, rangedRange)` engagement range (fixing CNPC's short-aggro sniper cutoff).
 */
class GlbRangedAttackGoal(private val npc: GlbNpc) : Goal() {
    init {
        setFlags(EnumSet.of(Goal.Flag.MOVE, Goal.Flag.LOOK))
    }

    private var cooldown = 0
    private var burstLeft = 1
    private var repathCooldown = 0

    override fun canUse(): Boolean {
        if (npc.controls.movementClaimed || npc.movement.isMovementPaused() || !rangedCombatAllowed()) return false
        val target = npc.target ?: return false
        return target.isAlive && npc.distanceToSqr(target) <= effectiveEngageRangeSq()
    }

    override fun canContinueToUse(): Boolean {
        if (npc.controls.movementClaimed || npc.movement.isMovementPaused() || !rangedCombatAllowed()) return false
        val target = npc.target ?: return false
        return target.isAlive && npc.distanceToSqr(target) <= effectiveEngageRangeSq()
    }

    override fun start() {
        burstLeft = npc.data.combat.stats.rangedBurstCount
        cooldown = randomDelay()
        repathCooldown = 0
    }

    override fun stop() {
        npc.navigation.stop()
    }

    override fun requiresUpdateEveryTick(): Boolean = true

    override fun tick() {
        val target = npc.target ?: return
        val stats = npc.data.combat.stats
        npc.lookControl.setLookAt(target, 30f, 30f)

        val distanceSq = npc.distanceToSqr(target)
        val range = stats.rangedRange.toDouble()
        val inRange = distanceSq <= range * range
        val outsideDeadzone = stats.rangedMeleeDistance <= 0 ||
            distanceSq > stats.rangedMeleeDistance.toDouble() * stats.rangedMeleeDistance

        if (!inRange) {
            chase(target)
            return
        }
        npc.navigation.stop()
        if (!outsideDeadzone || !hasFiringWindow(target, stats, distanceSq)) return
        if (cooldown > 0) {
            cooldown--
            return
        }
        fireVolley(target, stats)
        if (burstLeft > 1) {
            burstLeft--
            cooldown = stats.rangedBurstDelay
        } else {
            burstLeft = stats.rangedBurstCount
            cooldown = randomDelay()
        }
    }

    private fun rangedCombatAllowed(): Boolean =
        npc.combat.canEngageCombat() &&
            npc.data.combat.stats.attackType == GlbNpcStats.ATTACK_RANGED

    private fun effectiveEngageRangeSq(): Double {
        val stats = npc.data.combat.stats
        val range = max(stats.aggroRange, stats.rangedRange).toDouble()
        return range * range
    }

    private fun chase(target: LivingEntity) {
        if (repathCooldown-- > 0) return
        repathCooldown = REPATH_INTERVAL
        npc.navigation.moveTo(target, SPEED)
    }

    private fun hasFiringWindow(target: LivingEntity, stats: GlbNpcStats, distanceSq: Double): Boolean {
        if (npc.sensing.hasLineOfSight(target)) return true
        return when (stats.rangedIndirect) {
            GlbNpcStats.RANGED_INDIRECT_HIDDEN -> true
            GlbNpcStats.RANGED_INDIRECT_DISTANT -> {
                val half = stats.rangedRange / 2.0
                distanceSq > half * half
            }
            else -> false
        }
    }

    private fun fireVolley(target: LivingEntity, stats: GlbNpcStats) {
        repeat(stats.rangedShotCount) { npc.performRangedAttack(target, stats.rangedSpeed / 10f) }
    }

    private fun randomDelay(): Int {
        val stats = npc.data.combat.stats
        return stats.rangedMinDelay + npc.random.nextInt(stats.rangedMaxDelay - stats.rangedMinDelay + 1)
    }

    companion object {
        private const val SPEED = 1.0
        private const val REPATH_INTERVAL = 10
    }
}
