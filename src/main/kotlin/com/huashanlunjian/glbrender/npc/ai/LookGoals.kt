package com.huashanlunjian.glbrender.npc.ai

import com.huashanlunjian.glbrender.npc.GlbNpc
import com.huashanlunjian.glbrender.npc.movement.StandingPolicy
import net.minecraft.world.entity.ai.goal.Goal
import net.minecraft.world.entity.ai.goal.LookAtPlayerGoal
import net.minecraft.world.entity.ai.goal.RandomLookAroundGoal
import net.minecraft.world.entity.player.Player
import java.util.EnumSet

/**
 * Looks at nearby players while permitted by [StandingPolicy] and `lookPlayer`,
 * respecting script head leases, movement pause, and extended range for [StandingPolicy.STALKING].
 */
class GlbLookPlayerGoal(private val npc: GlbNpc) : LookAtPlayerGoal(npc, Player::class.java, StandingPolicy.STALKING_LOOK_RANGE) {
    override fun canUse(): Boolean {
        if (npc.controls.headClaimed || npc.movement.isMovementPaused()) return false
        val policy = npc.data.ai.ai.standingPolicy()
        if (!policy.allowsLookPlayer(npc.data.ai.lookPlayer)) return false
        if (npc.movement.returnHomeMachine.shouldDeferStandingLook(policy)) return false
        if (!super.canUse()) return false
        val maxRange = policy.lookRange().toDouble()
        val target = lookAt ?: return false
        return npc.distanceToSqr(target) <= maxRange * maxRange
    }

    override fun canContinueToUse(): Boolean {
        if (npc.controls.headClaimed || npc.movement.isMovementPaused()) return false
        val policy = npc.data.ai.ai.standingPolicy()
        if (!policy.allowsLookPlayer(npc.data.ai.lookPlayer)) return false
        val maxRange = policy.lookRange().toDouble()
        val target = lookAt ?: return false
        return npc.distanceToSqr(target) <= maxRange * maxRange && super.canContinueToUse()
    }
}

/** Idle look-around goal gated on `headClaimed` and [StandingPolicy.allowsRandomLook]. */
class GlbRandomLookGoal(private val npc: GlbNpc) : RandomLookAroundGoal(npc) {
    override fun canUse(): Boolean =
        !npc.controls.headClaimed &&
            !npc.movement.isMovementPaused() &&
            npc.data.ai.ai.standingPolicy().allowsRandomLook() &&
            super.canUse()

    override fun canContinueToUse(): Boolean =
        !npc.controls.headClaimed &&
            !npc.movement.isMovementPaused() &&
            npc.data.ai.ai.standingPolicy().allowsRandomLook() &&
            super.canContinueToUse()
}

/**
 * Enforces [StandingPolicy.FIXED_FACING] and [StandingPolicy.HEAD_ONLY] idle orientation yaw,
 * deferring cleanly while the NPC is walking, attacking, or returning home.
 */
class GlbStandingOrientationGoal(private val npc: GlbNpc) : Goal() {
    init {
        setFlags(EnumSet.noneOf(Goal.Flag::class.java))
    }

    override fun canUse(): Boolean {
        if (npc.controls.headClaimed || npc.movement.isMovementPaused()) return false
        if (npc.target != null || npc.isVehicle || !npc.navigation.isDone) return false
        val policy = npc.data.ai.ai.standingPolicy()
        if (!policy.locksBodyYaw()) return false
        if (npc.movement.returnHomeMachine.shouldDeferStandingLook(policy)) return false
        return true
    }

    override fun canContinueToUse(): Boolean = canUse()

    override fun tick() {
        val ai = npc.data.ai.ai
        val policy = ai.standingPolicy()
        val yaw = ai.orientation
        npc.yBodyRot = yaw
        if (policy.locksHeadYaw()) {
            npc.setYRot(yaw)
            npc.yHeadRot = yaw
        }
    }
}
