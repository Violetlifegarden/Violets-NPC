package com.huashanlunjian.glbrender.npc.rolejob

import com.huashanlunjian.glbrender.npc.GlbNpc
import net.minecraft.core.HolderLookup
import net.minecraft.core.registries.BuiltInRegistries
import net.minecraft.nbt.CompoundTag
import net.minecraft.network.chat.Component
import net.minecraft.resources.ResourceLocation
import net.minecraft.server.level.ServerLevel
import net.minecraft.server.level.ServerPlayer
import net.minecraft.world.InteractionHand
import net.minecraft.world.InteractionResult
import net.minecraft.world.entity.Entity
import net.minecraft.world.entity.LivingEntity
import net.minecraft.world.entity.player.Player
import net.minecraft.world.item.Item
import net.minecraft.world.item.Items
import java.util.UUID

/**
 * Concrete Wave B3 Role vertical slice: hireable Follower NPC.
 *
 * Exercises every piece of the B3 Role contract plus B1 movement & B2 combat integration:
 * - Item-currency hiring with atomic check-before-consume & global per-player hire limit across all levels.
 * - Follow / Wait toggle on owner interaction + duration renewal when interacting with hire currency.
 * - Autonomous following via B1's [com.huashanlunjian.glbrender.npc.movement.NpcMovementService], forced
 *   distance teleport on same dimension, owner-defense targeting respecting B2 pursuit/untargetable rules,
 *   friendly-fire protection, and LOS-free owner chat notifications.
 */
class FollowerRole : NpcRole {
    override val id: String = RoleIds.FOLLOWER

    private var config = FollowerConfig()
    private val runtime = FollowerRuntimeState()
    private var followRepathCooldown = 0

    override fun ownerUuid(): UUID? = runtime.ownerUuid

    override fun ownsLocomotion(): Boolean = runtime.hasOwner && runtime.following

    override fun applyConfig(npc: GlbNpc, config: CompoundTag) {
        this.config = readConfig(config)
    }

    override fun onDetach(npc: GlbNpc) {
        runtime.dismiss()
        followRepathCooldown = 0
    }

    override fun canDamageTarget(npc: GlbNpc, target: Entity): Boolean {
        val owner = runtime.ownerUuid ?: return true
        return target.uuid != owner
    }

    override fun onServerTick(npc: GlbNpc) {
        val serverLevel = npc.level() as? ServerLevel ?: return
        val ownerId = runtime.ownerUuid ?: return
        val owner = serverLevel.server.playerList.getPlayer(ownerId)

        // 1. Duration countdown & LOS-free farewell on expiry.
        if (runtime.tickCountdown(config.infiniteDuration)) {
            npc.target = null
            npc.movement.stopActiveMovement()
            if (owner != null && config.farewellMessage.isNotBlank()) {
                sendLine(npc, owner, config.farewellMessage)
            }
            return
        }

        if (owner == null || !owner.isAlive || owner.level() !== serverLevel) return

        // 2. Defend owner (respecting B2 combat & pursuit rules).
        if (config.defendOwner && npc.target == null && !npc.combat.isDisengaging()) {
            val threat = selectOwnerThreat(npc, owner)
            if (threat != null) {
                npc.combat.threatTracker.markCombatActivity(serverLevel.gameTime)
                npc.target = threat
            }
        }

        // 3. Follow owner via B1 universal movement interface (yields cleanly to active combat or script leases).
        if (npc.controls.movementClaimed || npc.movement.isMovementPaused() || npc.target != null) return
        val distSq = npc.distanceToSqr(owner)
        when (FollowerRuntimeState.evaluateFollowAction(runtime.following, distSq, config.teleportRange)) {
            FollowerFollowAction.NONE -> Unit
            FollowerFollowAction.STOP_NEAR_OWNER -> {
                if (!npc.navigation.isDone) npc.navigation.stop()
            }
            FollowerFollowAction.MOVE_TO_OWNER -> {
                if (followRepathCooldown-- <= 0) {
                    followRepathCooldown = FOLLOW_REPATH_TICKS
                    npc.movement.navigateTo(owner.x, owner.y, owner.z, FOLLOW_SPEED_SCALE)
                }
            }
            FollowerFollowAction.TELEPORT_TO_OWNER -> {
                npc.navigation.stop()
                npc.setPos(owner.x, owner.y, owner.z)
                followRepathCooldown = FOLLOW_REPATH_TICKS
            }
        }
    }

    override fun onInteract(npc: GlbNpc, player: Player, hand: InteractionHand): InteractionResult? {
        if (hand != InteractionHand.MAIN_HAND) return null
        if (npc.level().isClientSide) return InteractionResult.SUCCESS
        val serverPlayer = player as? ServerPlayer ?: return InteractionResult.PASS
        val currentOwner = runtime.ownerUuid

        // Unowned -> attempt hire.
        if (currentOwner == null) {
            val hiredCount = countOwnedFollowers(serverPlayer)
            val hireItem = resolveHireItem(config.hireItemId)
            val hasPayment = config.isFreeHire || countItemInInventory(serverPlayer, hireItem) >= config.hireCost
            when (FollowerRuntimeState.evaluateHire(false, hiredCount, config, hasPayment)) {
                FollowerHireDecision.ALLOW -> {
                    if (!config.isFreeHire && !consumeItem(serverPlayer, hireItem, config.hireCost)) {
                        sendLine(npc, serverPlayer, "Needs ${config.hireCost}x ${config.hireItemId} to hire.")
                        return InteractionResult.CONSUME
                    }
                    runtime.hire(serverPlayer.uuid, config)
                    if (config.hireMessage.isNotBlank()) {
                        sendLine(npc, serverPlayer, config.hireMessage)
                    }
                }
                FollowerHireDecision.DENY_LIMIT_REACHED -> {
                    if (config.limitMessage.isNotBlank()) {
                        sendLine(npc, serverPlayer, config.limitMessage)
                    }
                }
                FollowerHireDecision.DENY_INSUFFICIENT_PAYMENT -> {
                    sendLine(npc, serverPlayer, "Requires ${config.hireCost}x ${config.hireItemId} to hire.")
                }
                FollowerHireDecision.DENY_ALREADY_OWNED -> Unit
            }
            return InteractionResult.CONSUME
        }

        // Owned by someone else -> let default dialog handle politely.
        if (currentOwner != serverPlayer.uuid) return null

        // Owned by this player: holding hire currency extends timed contract; otherwise toggles Follow / Wait.
        val held = serverPlayer.getItemInHand(hand)
        val hireItem = resolveHireItem(config.hireItemId)
        if (!config.isFreeHire && !config.infiniteDuration && hireItem != null && held.`is`(hireItem) &&
            countItemInInventory(serverPlayer, hireItem) >= config.hireCost
        ) {
            if (consumeItem(serverPlayer, hireItem, config.hireCost)) {
                runtime.extend(config)
                val minsLeft = ((runtime.remainingTicks + FollowerConfig.TICKS_PER_MINUTE - 1) / FollowerConfig.TICKS_PER_MINUTE)
                sendLine(npc, serverPlayer, "Extended contract ($minsLeft min remaining).")
            }
            return InteractionResult.CONSUME
        }

        val nowFollowing = runtime.toggleFollowing()
        if (!nowFollowing) {
            npc.movement.stopActiveMovement()
        }
        sendLine(npc, serverPlayer, if (nowFollowing) "Following you." else "Waiting here.")
        return InteractionResult.CONSUME
    }

    override fun saveState(tag: CompoundTag, registries: HolderLookup.Provider) {
        runtime.ownerUuid?.let { tag.putUUID(KEY_STATE_OWNER, it) }
        tag.putBoolean(KEY_STATE_FOLLOWING, runtime.following)
        tag.putLong(KEY_STATE_REMAINING, runtime.remainingTicks)
    }

    override fun loadState(tag: CompoundTag, registries: HolderLookup.Provider) {
        runtime.ownerUuid = if (tag.hasUUID(KEY_STATE_OWNER)) tag.getUUID(KEY_STATE_OWNER) else null
        runtime.following = if (tag.contains(KEY_STATE_FOLLOWING)) tag.getBoolean(KEY_STATE_FOLLOWING) else true
        runtime.remainingTicks = tag.getLong(KEY_STATE_REMAINING).coerceAtLeast(0L)
    }

    private fun selectOwnerThreat(npc: GlbNpc, owner: ServerPlayer): LivingEntity? {
        val attacker = owner.lastHurtByMob
        if (attacker != null && attacker !== npc && attacker !== owner &&
            npc.combat.canAcquireTarget(attacker) && npc.components.canDamageTarget(attacker)
        ) {
            return attacker
        }
        val victim = owner.lastHurtMob
        if (victim != null && victim !== npc && victim !== owner &&
            npc.combat.canAcquireTarget(victim) && npc.components.canDamageTarget(victim)
        ) {
            return victim
        }
        return null
    }

    private fun countOwnedFollowers(player: ServerPlayer): Int {
        var count = 0
        val playerId = player.uuid
        for (level in player.server.allLevels) {
            for (entity in level.allEntities) {
                if (entity is GlbNpc && entity.roleJob.activeRoleId() == RoleIds.FOLLOWER &&
                    entity.roleJob.ownerUuid() == playerId
                ) {
                    count++
                }
            }
        }
        return count
    }

    private fun resolveHireItem(itemId: String): Item? {
        if (itemId.isBlank()) return null
        val rl = ResourceLocation.tryParse(itemId) ?: return null
        val item = BuiltInRegistries.ITEM.get(rl)
        return if (item === Items.AIR) null else item
    }

    private fun countItemInInventory(player: ServerPlayer, item: Item?): Int {
        if (item == null) return 0
        var total = 0
        for (stack in player.inventory.items) {
            if (stack.`is`(item)) total += stack.count
        }
        return total
    }

    private fun consumeItem(player: ServerPlayer, item: Item?, needed: Int): Boolean {
        if (needed <= 0) return true
        if (item == null || countItemInInventory(player, item) < needed) return false
        var remaining = needed
        for (stack in player.inventory.items) {
            if (remaining <= 0) break
            if (!stack.`is`(item)) continue
            val take = minOf(remaining, stack.count)
            stack.shrink(take)
            remaining -= take
        }
        player.inventory.setChanged()
        return remaining == 0
    }

    private fun sendLine(npc: GlbNpc, player: ServerPlayer, message: String) {
        val speaker = npc.displayName?.string ?: "NPC"
        player.sendSystemMessage(Component.literal("<$speaker> $message"))
    }

    companion object {
        private const val FOLLOW_REPATH_TICKS = 10
        private const val FOLLOW_SPEED_SCALE = 1.1

        const val KEY_HIRE_ITEM = "HireItem"
        const val KEY_HIRE_COST = "HireCost"
        const val KEY_DURATION_MIN = "DurationMin"
        const val KEY_INFINITE = "Infinite"
        const val KEY_DEFEND_OWNER = "DefendOwner"
        const val KEY_TELEPORT_RANGE = "TeleportRange"
        const val KEY_MAX_FOLLOWERS = "MaxFollowers"
        const val KEY_HIRE_MSG = "HireMessage"
        const val KEY_LIMIT_MSG = "LimitMessage"
        const val KEY_FAREWELL_MSG = "FarewellMessage"

        private const val KEY_STATE_OWNER = "Owner"
        private const val KEY_STATE_FOLLOWING = "Following"
        private const val KEY_STATE_REMAINING = "RemainingTicks"

        fun writeConfig(cfg: FollowerConfig): CompoundTag = CompoundTag().also { tag ->
            val clean = cfg.coerced()
            tag.putString(KEY_HIRE_ITEM, clean.hireItemId)
            tag.putInt(KEY_HIRE_COST, clean.hireCost)
            tag.putInt(KEY_DURATION_MIN, clean.hireDurationMinutes)
            tag.putBoolean(KEY_INFINITE, clean.infiniteDuration)
            tag.putBoolean(KEY_DEFEND_OWNER, clean.defendOwner)
            tag.putInt(KEY_TELEPORT_RANGE, clean.teleportRange)
            tag.putInt(KEY_MAX_FOLLOWERS, clean.maxFollowersPerPlayer)
            tag.putString(KEY_HIRE_MSG, clean.hireMessage)
            tag.putString(KEY_LIMIT_MSG, clean.limitMessage)
            tag.putString(KEY_FAREWELL_MSG, clean.farewellMessage)
        }

        fun readConfig(tag: CompoundTag): FollowerConfig {
            val defaults = FollowerConfig()
            return FollowerConfig(
                hireItemId = if (tag.contains(KEY_HIRE_ITEM)) tag.getString(KEY_HIRE_ITEM) else defaults.hireItemId,
                hireCost = if (tag.contains(KEY_HIRE_COST)) tag.getInt(KEY_HIRE_COST) else defaults.hireCost,
                hireDurationMinutes = if (tag.contains(KEY_DURATION_MIN)) tag.getInt(KEY_DURATION_MIN) else defaults.hireDurationMinutes,
                infiniteDuration = if (tag.contains(KEY_INFINITE)) tag.getBoolean(KEY_INFINITE) else defaults.infiniteDuration,
                defendOwner = if (tag.contains(KEY_DEFEND_OWNER)) tag.getBoolean(KEY_DEFEND_OWNER) else defaults.defendOwner,
                teleportRange = if (tag.contains(KEY_TELEPORT_RANGE)) tag.getInt(KEY_TELEPORT_RANGE) else defaults.teleportRange,
                maxFollowersPerPlayer = if (tag.contains(KEY_MAX_FOLLOWERS)) tag.getInt(KEY_MAX_FOLLOWERS) else defaults.maxFollowersPerPlayer,
                hireMessage = if (tag.contains(KEY_HIRE_MSG)) tag.getString(KEY_HIRE_MSG) else defaults.hireMessage,
                limitMessage = if (tag.contains(KEY_LIMIT_MSG)) tag.getString(KEY_LIMIT_MSG) else defaults.limitMessage,
                farewellMessage = if (tag.contains(KEY_FAREWELL_MSG)) tag.getString(KEY_FAREWELL_MSG) else defaults.farewellMessage,
            ).coerced()
        }

        val DESCRIPTOR = NpcRoleDescriptor(
            id = RoleIds.FOLLOWER,
            wireId = RoleIds.WIRE_FOLLOWER,
            displayName = "Follower",
            order = 100,
            hasEditor = true,
            defaultConfig = { writeConfig(FollowerConfig()) },
            sanitizeConfig = { writeConfig(readConfig(it)) },
            factory = { FollowerRole() },
        )
    }
}
