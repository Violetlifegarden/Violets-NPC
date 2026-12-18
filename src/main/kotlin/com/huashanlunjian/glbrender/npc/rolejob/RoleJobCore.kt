package com.huashanlunjian.glbrender.npc.rolejob

import java.util.UUID

/**
 * Pure-JVM identifiers, configuration schemas, and behavioral decision rules for the pluggable
 * Role & Job framework (Wave B3), including the initial vertical slice (`Follower` role + `Healer` job).
 *
 * Kept strictly free of Minecraft/NeoForge imports so every hire, expiry, follow/teleport, and AoE target
 * filter rule is headless-testable.
 */

object RoleIds {
    const val NONE = "none"
    const val FOLLOWER = "follower"

    const val WIRE_NONE = 0
    const val WIRE_FOLLOWER = 1
}

object JobIds {
    const val NONE = "none"
    const val HEALER = "healer"
    const val BUILDER = "builder"

    const val WIRE_NONE = 0
    const val WIRE_HEALER = 1
    const val WIRE_BUILDER = 2
}

// ---- Follower Role Pure-JVM Model & Rules ----

data class FollowerConfig(
    val hireItemId: String = DEFAULT_HIRE_ITEM,
    val hireCost: Int = DEFAULT_HIRE_COST,
    val hireDurationMinutes: Int = DEFAULT_DURATION_MINUTES,
    val infiniteDuration: Boolean = false,
    val defendOwner: Boolean = true,
    val teleportRange: Int = DEFAULT_TELEPORT_RANGE,
    val maxFollowersPerPlayer: Int = DEFAULT_MAX_FOLLOWERS,
    val hireMessage: String = DEFAULT_HIRE_MESSAGE,
    val limitMessage: String = DEFAULT_LIMIT_MESSAGE,
    val farewellMessage: String = DEFAULT_FAREWELL_MESSAGE,
) {
    fun coerced(): FollowerConfig = FollowerConfig(
        hireItemId = hireItemId.trim().lowercase().take(MAX_ID_LEN),
        hireCost = hireCost.coerceIn(0, MAX_HIRE_COST),
        hireDurationMinutes = hireDurationMinutes.coerceIn(MIN_DURATION_MINUTES, MAX_DURATION_MINUTES),
        infiniteDuration = infiniteDuration,
        defendOwner = defendOwner,
        teleportRange = teleportRange.coerceIn(0, MAX_TELEPORT_RANGE),
        maxFollowersPerPlayer = maxFollowersPerPlayer.coerceIn(1, MAX_FOLLOWERS_CAP),
        hireMessage = hireMessage.trim().take(MAX_MSG_LEN),
        limitMessage = limitMessage.trim().take(MAX_MSG_LEN),
        farewellMessage = farewellMessage.trim().take(MAX_MSG_LEN),
    )

    val durationTicks: Long
        get() = hireDurationMinutes.coerceIn(MIN_DURATION_MINUTES, MAX_DURATION_MINUTES).toLong() * TICKS_PER_MINUTE

    val isFreeHire: Boolean
        get() = hireCost <= 0 || hireItemId.isBlank()

    companion object {
        const val DEFAULT_HIRE_ITEM = "minecraft:emerald"
        const val DEFAULT_HIRE_COST = 1
        const val DEFAULT_DURATION_MINUTES = 10
        const val DEFAULT_TELEPORT_RANGE = 12
        const val DEFAULT_MAX_FOLLOWERS = 30
        const val DEFAULT_HIRE_MESSAGE = "I will follow you."
        const val DEFAULT_LIMIT_MESSAGE = "You have too many followers."
        const val DEFAULT_FAREWELL_MESSAGE = "My time with you has ended."

        const val MAX_HIRE_COST = 64
        const val MIN_DURATION_MINUTES = 1
        const val MAX_DURATION_MINUTES = 1440
        const val MAX_TELEPORT_RANGE = 48
        const val MAX_FOLLOWERS_CAP = 100
        const val TICKS_PER_MINUTE = 20L * 60L
        const val MAX_ID_LEN = 96
        const val MAX_MSG_LEN = 160
    }
}

enum class FollowerHireDecision {
    ALLOW,
    DENY_ALREADY_OWNED,
    DENY_LIMIT_REACHED,
    DENY_INSUFFICIENT_PAYMENT,
}

enum class FollowerFollowAction {
    NONE,
    STOP_NEAR_OWNER,
    MOVE_TO_OWNER,
    TELEPORT_TO_OWNER,
}

/**
 * Pure-JVM runtime state machine for one [FollowerRole] instance.
 */
class FollowerRuntimeState {
    var ownerUuid: UUID? = null
    var following: Boolean = true
    var remainingTicks: Long = 0L

    val hasOwner: Boolean get() = ownerUuid != null

    fun hire(playerUuid: UUID, config: FollowerConfig) {
        ownerUuid = playerUuid
        following = true
        remainingTicks = if (config.infiniteDuration) 0L else config.durationTicks
    }

    fun extend(config: FollowerConfig) {
        if (!hasOwner || config.infiniteDuration) return
        remainingTicks = (remainingTicks + config.durationTicks).coerceAtMost(MAX_ACCUMULATED_TICKS)
    }

    fun dismiss() {
        ownerUuid = null
        following = true
        remainingTicks = 0L
    }

    fun toggleFollowing(): Boolean {
        following = !following
        return following
    }

    /** Advances hire countdown by 1 tick; returns `true` if hire expired on this tick. */
    fun tickCountdown(infiniteDuration: Boolean): Boolean {
        if (!hasOwner || infiniteDuration) return false
        if (remainingTicks > 0L) {
            remainingTicks--
        }
        if (remainingTicks <= 0L) {
            dismiss()
            return true
        }
        return false
    }

    companion object {
        const val FOLLOW_STOP_DISTANCE = 3.0
        private const val MAX_ACCUMULATED_TICKS = 20L * 60L * 60L * 24L * 7L // 7 real days

        fun evaluateHire(
            alreadyOwned: Boolean,
            currentHiredCount: Int,
            config: FollowerConfig,
            hasPayment: Boolean,
        ): FollowerHireDecision = when {
            alreadyOwned -> FollowerHireDecision.DENY_ALREADY_OWNED
            currentHiredCount >= config.maxFollowersPerPlayer -> FollowerHireDecision.DENY_LIMIT_REACHED
            !config.isFreeHire && !hasPayment -> FollowerHireDecision.DENY_INSUFFICIENT_PAYMENT
            else -> FollowerHireDecision.ALLOW
        }

        fun evaluateFollowAction(
            following: Boolean,
            ownerDistanceSq: Double,
            teleportRange: Int,
            stopDistance: Double = FOLLOW_STOP_DISTANCE,
        ): FollowerFollowAction {
            if (!following || !ownerDistanceSq.isFinite()) return FollowerFollowAction.NONE
            if (teleportRange > 0 && ownerDistanceSq > teleportRange.toDouble() * teleportRange) {
                return FollowerFollowAction.TELEPORT_TO_OWNER
            }
            return if (ownerDistanceSq > stopDistance * stopDistance) {
                FollowerFollowAction.MOVE_TO_OWNER
            } else {
                FollowerFollowAction.STOP_NEAR_OWNER
            }
        }
    }
}

// ---- Healer Job Pure-JVM Model & Rules ----

enum class HealerTargetMode(val wireId: Int, val displayName: String) {
    ALLIES(0, "Allies"),
    ENEMIES(1, "Enemies"),
    ALL(2, "All"),
    ;

    companion object {
        val DISPLAY_NAMES: Array<String> = entries.map { it.displayName }.toTypedArray()

        fun fromWireId(id: Int): HealerTargetMode =
            entries.firstOrNull { it.wireId == id } ?: ALLIES
    }
}

data class HealerConfig(
    val range: Int = DEFAULT_RANGE,
    val intervalTicks: Int = DEFAULT_INTERVAL_TICKS,
    val targetMode: Int = HealerTargetMode.ALLIES.wireId,
    val effectId: String = DEFAULT_EFFECT_ID,
    val durationSeconds: Int = DEFAULT_DURATION_SECONDS,
    val amplifier: Int = 0,
    val healAmount: Float = DEFAULT_HEAL_AMOUNT,
) {
    fun coerced(): HealerConfig = HealerConfig(
        range = range.coerceIn(MIN_RANGE, MAX_RANGE),
        intervalTicks = intervalTicks.coerceIn(MIN_INTERVAL_TICKS, MAX_INTERVAL_TICKS),
        targetMode = HealerTargetMode.fromWireId(targetMode).wireId,
        effectId = effectId.trim().lowercase().take(MAX_ID_LEN),
        durationSeconds = durationSeconds.coerceIn(MIN_DURATION_SECONDS, MAX_DURATION_SECONDS),
        amplifier = amplifier.coerceIn(0, MAX_AMPLIFIER),
        healAmount = if (!healAmount.isFinite()) 0f else healAmount.coerceIn(0f, MAX_HEAL_AMOUNT),
    )

    fun resolvedTargetMode(): HealerTargetMode = HealerTargetMode.fromWireId(targetMode)

    companion object {
        const val DEFAULT_RANGE = 8
        const val MIN_RANGE = 1
        const val MAX_RANGE = 32
        const val DEFAULT_INTERVAL_TICKS = 60
        const val MIN_INTERVAL_TICKS = 20
        const val MAX_INTERVAL_TICKS = 1200
        const val DEFAULT_EFFECT_ID = "minecraft:regeneration"
        const val DEFAULT_DURATION_SECONDS = 5
        const val MIN_DURATION_SECONDS = 1
        const val MAX_DURATION_SECONDS = 600
        const val MAX_AMPLIFIER = 5
        const val DEFAULT_HEAL_AMOUNT = 2.0f
        const val MAX_HEAL_AMOUNT = 20.0f
        const val MAX_ID_LEN = 96

        /** Editor quick-pick list of common MC 1.21.1 potion effect ids. */
        val EDITOR_EFFECT_OPTIONS: Array<String> = arrayOf(
            "minecraft:regeneration",
            "minecraft:speed",
            "minecraft:strength",
            "minecraft:resistance",
            "minecraft:fire_resistance",
            "minecraft:absorption",
            "minecraft:poison",
            "minecraft:slowness",
            "minecraft:weakness",
            "minecraft:wither",
            "",
        )
    }
}

object HealerJobRules {
    /**
     * Determines whether a candidate living entity in range should receive the healer's aura.
     */
    fun shouldAffect(
        mode: HealerTargetMode,
        isSelf: Boolean,
        isOwner: Boolean,
        isSameFaction: Boolean,
        isRivalFaction: Boolean,
        isPlayer: Boolean,
        isHostileMob: Boolean,
    ): Boolean {
        if (isSelf) return false
        return when (mode) {
            HealerTargetMode.ALL -> true
            HealerTargetMode.ALLIES -> isOwner || isSameFaction || (isPlayer && !isRivalFaction)
            HealerTargetMode.ENEMIES -> isRivalFaction || isHostileMob
        }
    }
}
