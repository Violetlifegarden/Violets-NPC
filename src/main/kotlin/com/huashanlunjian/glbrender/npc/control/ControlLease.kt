package com.huashanlunjian.glbrender.npc.control

import java.util.EnumMap

/**
 * Orthogonal control channels on an NPC.
 * Each channel can be claimed independently so e.g. a scripted facing can coexist with walking or head-look.
 */
enum class ControlChannel {
    MOVEMENT,
    LOOK,
    FACING,
    ACTION,
}

/**
 * Layered control priorities for claiming channels.
 *
 * Higher rank overrides lower rank; releasing a lower or temporary claim (such as [ACTION_ROOT] or [DIALOG])
 * automatically restores whichever remaining claim has the highest rank — or [AI] if none remain.
 */
enum class ControlPriority(val rank: Int) {
    /** Autonomous AI goals (default baseline when no external owner holds a channel). */
    AI(0),

    /** Temporary pause/turn while engaging a player in dialog. */
    DIALOG(10),

    /** Temporary locomotion root held while a rooted one-shot action (e.g. dance) is playing. */
    ACTION_ROOT(20),

    /** A local external controller yields when a scene or rider takes over. */
    EXTERNAL(25),

    /** Scripted staging/director claims (`walkTo`, `hold`, `lookAt`, `face`, etc.). */
    SCRIPT(30),

    /** Player/passenger mount control taking over steering. */
    RIDE(40),
}

/**
 * Pure-JVM multi-channel priority arbitrator.
 *
 * Replaces the single boolean `movementClaimed` / `actionRooted` flags with explicit layered leases:
 * multiple priorities may hold a channel concurrently, and releasing one lease never accidentally drops
 * a higher-priority owner's hold.
 */
class ControlArbitrator {
    private val leases: EnumMap<ControlChannel, EnumMap<ControlPriority, String>> =
        EnumMap(ControlChannel::class.java)

    init {
        for (channel in ControlChannel.entries) {
            leases[channel] = EnumMap(ControlPriority::class.java)
        }
    }

    /** Highest active priority on [channel], or [ControlPriority.AI] when unclaimed. */
    fun ownerPriority(channel: ControlChannel): ControlPriority =
        leases[channel]?.keys?.maxByOrNull { it.rank } ?: ControlPriority.AI

    /** Reason tag of the highest active owner on [channel], or null if unclaimed. */
    fun ownerReason(channel: ControlChannel): String? {
        val map = leases[channel] ?: return null
        val top = map.keys.maxByOrNull { it.rank } ?: return null
        return map[top]
    }

    /** True when any priority above [ControlPriority.AI] holds [channel]. */
    fun isClaimed(channel: ControlChannel): Boolean =
        ownerPriority(channel) != ControlPriority.AI

    /** True when [priority] currently holds a lease on [channel] (even if outranked). */
    fun hasLease(channel: ControlChannel, priority: ControlPriority): Boolean =
        leases[channel]?.containsKey(priority) == true

    /** True when [priority] is allowed to drive [channel] right now (`priority.rank >= currentOwner.rank`). */
    fun canDrive(channel: ControlChannel, priority: ControlPriority): Boolean =
        priority.rank >= ownerPriority(channel).rank

    /** Convenience check used by idle look goals: true while either look or facing is claimed above AI. */
    val headClaimed: Boolean
        get() = isClaimed(ControlChannel.LOOK) || isClaimed(ControlChannel.FACING)

    /** Acquires or updates a lease for [priority] on [channel]. [ControlPriority.AI] is the implicit baseline. */
    fun acquire(channel: ControlChannel, priority: ControlPriority, reason: String = priority.name) {
        if (priority == ControlPriority.AI) return
        leases[channel]?.put(priority, reason)
    }

    /** Releases [priority]'s lease on [channel]. Returns true if a lease was removed. */
    fun release(channel: ControlChannel, priority: ControlPriority): Boolean =
        leases[channel]?.remove(priority) != null

    /** Releases all leases held by [priority] across every channel. */
    fun releaseAll(priority: ControlPriority) {
        for (map in leases.values) {
            map.remove(priority)
        }
    }

    /** Clears every non-AI lease on every channel. */
    fun clearAll() {
        for (map in leases.values) {
            map.clear()
        }
    }
}
