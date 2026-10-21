package com.huashanlunjian.glbrender.npc.script

import com.huashanlunjian.glbrender.npc.GlbNpc
import net.minecraft.locale.Language
import net.minecraft.network.chat.Component
import net.minecraft.world.damagesource.DamageSource
import net.minecraft.world.entity.player.Player

/**
 * The view of an NPC that scripts receive. Everything is a method (not a Kotlin property) so scripts call it the same
 * way they would call any Java object: `event.getNpc().getDisplayName()`.
 *
 * Deliberately narrow: reads are getters, and every mutation is one of the action verbs below, which write into the
 * behavior seam ([com.huashanlunjian.glbrender.npc.GlbNpcBehavior]) or the script timer table. Scripts never get
 * direct field access, so the AI goals and the scripts obey the same ownership rules.
 */
class GlbScriptNpc(private val npc: GlbNpc) {
    fun getUuid(): String = npc.uuid.toString()

    fun getDisplayName(): String {
        npc.displayName?.let { return it.string }
        // Unnamed NPC: resolve the type's translation key (the name tag's "GLB NPC") instead of leaking the key.
        return Language.getInstance().getOrDefault(npc.type.descriptionId)
    }

    fun isAlive(): Boolean = npc.isAlive

    fun getHealth(): Float = npc.health

    fun getMaxHealth(): Float = npc.maxHealth

    fun getX(): Double = npc.x

    fun getY(): Double = npc.y

    fun getZ(): Double = npc.z

    /** Sends [text] to players within 16 blocks, the same range the dialog lines use. */
    fun say(text: String) {
        if (text.isBlank() || npc.level().isClientSide) return
        val message = Component.literal(text)
        for (player in npc.level().players()) {
            if (player.distanceToSqr(npc) <= SAY_RANGE_SQR) player.displayClientMessage(message, false)
        }
    }

    // ---- Actions (the behavior vocabulary: locomotion, follow, look, teleport, clip override) ----
    // All server-side. Each action writes an intent into the NPC's GlbNpcBehavior; a movement/look claim pauses the
    // AI's wander/follow/combat until `releaseMovement()`, so a staged scene is not interrupted. `walkTo` only needs
    // one call per leg; `followPlayer` keeps tracking until released or the player leaves.

    /** Walks to the point at [speed] (vanilla path speed, 1.0 ≈ walk), then stands there. AI movement pauses. */
    @JvmOverloads
    fun walkTo(x: Double, y: Double, z: Double, speed: Double = 1.0) {
        npc.behavior.moveTo(x, y, z, speed)
    }

    /** Walks to wherever [player] stands right now — the common scene case without plumbing coordinates by hand. */
    @JvmOverloads
    fun walkToPlayer(player: GlbScriptPlayer, speed: Double = 1.0) {
        val target = player.entity
        walkTo(target.x, target.y, target.z, speed)
    }

    /**
     * Keeps closing in on [player], standing once within a few blocks, until another movement action or
     * `releaseMovement()`. Unlike [walkToPlayer] it follows a moving target instead of one snapshot position.
     */
    @JvmOverloads
    fun followPlayer(player: GlbScriptPlayer, speed: Double = 1.0) {
        npc.behavior.follow(player.entity, speed)
    }

    /** Stops the current path and holds position; the NPC stays script-owned until `releaseMovement()`. */
    fun stopMoving() {
        npc.behavior.hold()
    }

    /** Hands locomotion and look back to the NPC's AI (wander/follow/combat resume). */
    fun releaseMovement() {
        npc.behavior.release()
    }

    /** True while the NPC still has a destination to walk/follow to; holding or an arrived leg reads false. */
    fun isMoving(): Boolean = npc.behavior.isMoving

    /** Keeps the head turned toward the point until another look action or `releaseMovement()`. */
    fun lookAt(x: Double, y: Double, z: Double) {
        npc.behavior.lookAt(x, y, z)
    }

    /** Keeps the head turned toward [player] until another look action or `releaseMovement()`. */
    fun lookAtPlayer(player: GlbScriptPlayer) {
        npc.behavior.lookAt(player.entity)
    }

    /** Moves the NPC immediately (server-side teleport, synced to clients) and drops any path it was walking. */
    fun teleport(x: Double, y: Double, z: Double) {
        if (!isFinite(x, y, z) || npc.level().isClientSide) return
        npc.behavior.hold()
        npc.teleportTo(x, y, z)
    }

    /** Forces a clip by name (case-insensitive). Unknown names fall back to the automatic state machine. */
    fun playClip(name: String) {
        if (npc.level().isClientSide) return
        npc.config.clip = name.trim()
    }

    /** Returns to the automatic locomotion clip selection. */
    fun clearClip() {
        if (npc.level().isClientSide) return
        npc.config.clip = ""
    }

    // ---- Timers (layer 2) ----
    // Per-NPC and runtime-only; they stop when the NPC dies, when its script is edited or disabled, or when the world
    // scripts reload. Starting an id that is already running restarts it, so a one-shot leg can be repeated by id.

    /** Fires the `timer` event after [ticks] ticks; with [repeat] it keeps firing every [ticks] ticks until stopped. */
    @JvmOverloads
    fun startTimer(id: String, ticks: Int, repeat: Boolean = false) {
        if (npc.level().isClientSide) return
        val key = id.trim()
        if (key.isEmpty()) return
        GlbNpcScripts.startTimer(npc, key.take(MAX_TIMER_ID), ticks, repeat)
    }

    /** Cancels [id]; safe to call for an id that is not running. */
    fun stopTimer(id: String) {
        GlbNpcScripts.stopTimer(npc, id.trim())
    }

    fun isTimerRunning(id: String): Boolean = GlbNpcScripts.hasTimer(npc, id.trim())

    private fun isFinite(x: Double, y: Double, z: Double): Boolean = x.isFinite() && y.isFinite() && z.isFinite()

    private companion object {
        const val SAY_RANGE_SQR = 16.0 * 16.0
        const val MAX_TIMER_ID = 64
    }
}

/** The player on the other side of an event (currently only [GlbScriptInteractEvent]). */
class GlbScriptPlayer(@get:JvmSynthetic internal val entity: Player) {
    fun getUuid(): String = entity.uuid.toString()

    fun getName(): String = entity.name.string

    fun getX(): Double = entity.x

    fun getY(): Double = entity.y

    fun getZ(): Double = entity.z

    fun getHealth(): Float = entity.health

    fun sendMessage(text: String) {
        if (text.isNotBlank()) entity.displayClientMessage(Component.literal(text), false)
    }
}

open class GlbScriptEvent(private val npc: GlbScriptNpc) {
    fun getNpc(): GlbScriptNpc = npc
}

class GlbScriptInteractEvent(npc: GlbScriptNpc, private val player: GlbScriptPlayer) : GlbScriptEvent(npc) {
    fun getPlayer(): GlbScriptPlayer = player
}

/**
 * Shared surface of the damage-driven events (`damaged` and `death`). Damage is not cancellable: these events run
 * before the hit is applied, so a script can react but cannot veto it.
 */
open class GlbScriptHurtEvent(npc: GlbScriptNpc, private val source: DamageSource) : GlbScriptEvent(npc) {
    /** Damage type id, e.g. `mob_attack`, `fall`, `lava`. */
    fun getSource(): String = source.msgId

    /** Name of the entity credited for the damage, or null for environmental damage. */
    fun getAttackerName(): String? = source.entity?.name?.string

    /** The attacking player when a player dealt the damage; otherwise null. */
    fun getAttacker(): GlbScriptPlayer? = (source.entity as? Player)?.let { GlbScriptPlayer(it) }
}

class GlbScriptDamagedEvent(npc: GlbScriptNpc, source: DamageSource, private val amount: Float) :
    GlbScriptHurtEvent(npc, source) {
    /** Requested damage before armor/absorption; the NPC's resistance multiplier is already applied. */
    fun getAmount(): Float = amount
}

class GlbScriptDeathEvent(npc: GlbScriptNpc, source: DamageSource) : GlbScriptHurtEvent(npc, source)

/** Fired once per elapsed timer; [getId] is the id passed to `startTimer`. */
class GlbScriptTimerEvent(npc: GlbScriptNpc, private val timerId: String) : GlbScriptEvent(npc) {
    fun getId(): String = timerId
}
