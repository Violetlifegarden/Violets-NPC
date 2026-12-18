package com.huashanlunjian.glbrender.npc.component

import com.huashanlunjian.glbrender.npc.GlbNpc
import com.huashanlunjian.glbrender.npc.data.NpcDataDomain
import com.huashanlunjian.glbrender.npc.rolejob.JobIds
import com.huashanlunjian.glbrender.npc.rolejob.NoneJob
import com.huashanlunjian.glbrender.npc.rolejob.NoneRole
import com.huashanlunjian.glbrender.npc.rolejob.NpcJob
import com.huashanlunjian.glbrender.npc.rolejob.NpcJobRegistry
import com.huashanlunjian.glbrender.npc.rolejob.NpcRole
import com.huashanlunjian.glbrender.npc.rolejob.NpcRoleRegistry
import com.huashanlunjian.glbrender.npc.rolejob.RoleIds
import net.minecraft.core.HolderLookup
import net.minecraft.nbt.CompoundTag
import net.minecraft.nbt.Tag
import net.minecraft.world.InteractionHand
import net.minecraft.world.InteractionResult
import net.minecraft.world.damagesource.DamageSource
import net.minecraft.world.entity.Entity
import net.minecraft.world.entity.player.Player
import com.huashanlunjian.glbrender.npc.ai.NpcGoalPriority
import com.huashanlunjian.glbrender.npc.ai.NpcGoalRegistrar
import com.huashanlunjian.glbrender.npc.rolejob.NpcWorkJob
import net.minecraft.network.chat.Component
import net.minecraft.server.level.ServerPlayer
import net.minecraft.world.entity.ai.goal.Goal
import java.util.EnumSet
import java.util.UUID

/**
 * Owns the active [NpcRole] and [NpcJob] plugin instances mounted on one [GlbNpc].
 *
 * Hot-swaps Role/Job instances cleanly whenever `GlbNpcAdvanced.roleId` / `jobId` changes, forwards
 * server ticks, damage checks, death callbacks, player interaction, and persists runtime Role/Job state
 * separately from static editor configuration.
 */
class NpcRoleJobComponent(private val npc: GlbNpc) : NpcComponent {
    override val id: String = ID

    private var activeRole: NpcRole = NoneRole
    private var activeJob: NpcJob = NoneJob
    private var pendingRoleState: CompoundTag? = null
    private var pendingJobState: CompoundTag? = null

    fun activeRoleId(): String = activeRole.id

    fun activeJobId(): String = activeJob.id

    fun ownerUuid(): UUID? = activeRole.ownerUuid()

    override fun onSyncConfig(npc: GlbNpc, domain: NpcDataDomain?) {
        if (domain != null && domain != NpcDataDomain.SOCIAL) return
        if (npc.level().isClientSide) return
        val adv = npc.data.social.advanced
        syncRole(npc, adv.roleId, adv.roleConfig)
        syncJob(npc, adv.jobId, adv.jobConfig)
    }

    /** One delegating goal survives job hot-swaps and releases the old job's route on interruption. */
    override fun registerGoals(npc: GlbNpc, registrar: NpcGoalRegistrar) {
        registrar.addGoal(NpcGoalPriority.JOB, object : Goal() {
            private var running: NpcWorkJob? = null
            init { setFlags(EnumSet.of(Flag.MOVE, Flag.LOOK)) }

            override fun canUse(): Boolean {
                val job = activeJob as? NpcWorkJob ?: return false
                return !npc.isDeadOrDying && !npc.isPassenger && !npc.isVehicle && npc.target == null &&
                    !npc.data.ai.sit && !npc.controls.movementClaimed && !npc.movement.isMovementPaused() &&
                    !npc.movement.hasForcedReturnRequest() && !activeRole.ownsLocomotion() && job.wantsWork(npc)
            }
            override fun canContinueToUse() = running === activeJob && canUse()
            override fun requiresUpdateEveryTick() = true
            override fun start() { running = activeJob as? NpcWorkJob }
            override fun tick() { if (canContinueToUse()) running?.workTick(npc) }
            override fun stop() { running?.interruptWork(); running = null }
        })
    }

    override fun onServerTick(npc: GlbNpc) {
        activeRole.onServerTick(npc)
        activeJob.onServerTick(npc)
    }

    override fun canDamageTarget(npc: GlbNpc, target: Entity): Boolean =
        activeRole.canDamageTarget(npc, target)

    override fun onDie(npc: GlbNpc, source: DamageSource) {
        activeRole.onDie(npc, source)
        activeJob.onDie(npc, source)
    }

    /** Called by [NpcInteractionComponent] on plain main-hand right-click (after sneak-edit & item-priority). */
    fun onPlayerInteract(player: Player, hand: InteractionHand): InteractionResult? {
        // Report progress even when an interactive role consumes the click (e.g. Follower/Wait).
        if (player is ServerPlayer && hand == InteractionHand.MAIN_HAND) {
            (activeJob as? NpcWorkJob)?.let { player.displayClientMessage(Component.literal(it.workStatus()), false) }
        }
        return activeRole.onInteract(npc, player, hand)
    }

    override fun save(npc: GlbNpc, tag: CompoundTag, registries: HolderLookup.Provider) {
        if (activeRole.id != RoleIds.NONE) {
            val roleState = CompoundTag()
            activeRole.saveState(roleState, registries)
            if (!roleState.isEmpty) {
                roleState.putString(KEY_STATE_ID, activeRole.id)
                tag.put(KEY_ROLE_STATE, roleState)
            }
        }
        // A freshly loaded entity can be saved again before its first config sync. Carry the site marker forward.
        val pending = pendingJobState
        if (pending != null) {
            tag.put(KEY_JOB_STATE, pending.copy())
        } else if (activeJob.id != JobIds.NONE) {
            val jobState = CompoundTag()
            activeJob.saveState(jobState, registries)
            if (!jobState.isEmpty) {
                jobState.putString(KEY_STATE_ID, activeJob.id)
                tag.put(KEY_JOB_STATE, jobState)
            }
        }
    }

    override fun load(npc: GlbNpc, tag: CompoundTag, registries: HolderLookup.Provider) {
        pendingRoleState = if (tag.contains(KEY_ROLE_STATE, Tag.TAG_COMPOUND.toInt())) {
            tag.getCompound(KEY_ROLE_STATE).copy()
        } else {
            null
        }
        pendingJobState = if (tag.contains(KEY_JOB_STATE, Tag.TAG_COMPOUND.toInt())) {
            tag.getCompound(KEY_JOB_STATE).copy()
        } else {
            null
        }
    }

    private fun syncRole(npc: GlbNpc, roleId: String, config: CompoundTag) {
        val desc = NpcRoleRegistry.resolve(roleId)
        if (activeRole.id != desc.id) {
            activeRole.onDetach(npc)
            activeRole = desc.factory()
            activeRole.onAttach(npc)
        }
        activeRole.applyConfig(npc, desc.sanitizeConfig(config))
        val state = pendingRoleState
        if (state != null) {
            pendingRoleState = null
            if (state.getString(KEY_STATE_ID) == activeRole.id) {
                activeRole.loadState(state, npc.registryAccess())
            }
        }
    }

    private fun syncJob(npc: GlbNpc, jobId: String, config: CompoundTag) {
        val desc = NpcJobRegistry.resolve(jobId)
        if (activeJob.id != desc.id) {
            activeJob.onDetach(npc)
            activeJob = desc.factory()
            activeJob.onAttach(npc)
        }
        activeJob.applyConfig(npc, desc.sanitizeConfig(config))
        val state = pendingJobState
        if (state != null) {
            pendingJobState = null
            if (state.getString(KEY_STATE_ID) == activeJob.id) {
                activeJob.loadState(state, npc.registryAccess())
            }
        }
    }

    companion object {
        const val ID = "role_job"
        private const val KEY_ROLE_STATE = "GlbRoleState"
        private const val KEY_JOB_STATE = "GlbJobState"
        private const val KEY_STATE_ID = "Id"
    }
}
