package com.huashanlunjian.glbrender.npc.script

import com.huashanlunjian.glbrender.npc.GlbNpc
import net.minecraft.locale.Language
import net.minecraft.network.chat.Component
import net.minecraft.world.entity.player.Player

/**
 * The read-only view of an NPC that scripts receive. Everything is a method (not a Kotlin property) so scripts call it
 * the same way they would call any Java object: `event.getNpc().getDisplayName()`.
 *
 * Deliberately narrow: the behaviour/render seams should own any mutation, so scripts never get direct field access.
 */
class GlbScriptNpc(private val npc: GlbNpc) {
    fun getUuid(): String = npc.uuid.toString()

    fun getDisplayName(): String {
        npc.displayName?.let { return it.string }
        // Unnamed NPC: resolve the type's translation key (the name tag's "GLB NPC") instead of leaking the key.
        return Language.getInstance().getOrDefault(npc.type.descriptionId)
    }

    fun isAlive(): Boolean = npc.isAlive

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

    // ---- Actions (layer 1: locomotion, look, teleport, clip override) ----
    // All server-side. Movement and look stay script-owned until `releaseMovement()`, so a staged scene is not
    // interrupted by wander/follow/combat; `walkTo` only needs to be called once per leg.

    /** Walks to the point at [speed] (vanilla path speed, 1.0 ≈ walk). AI movement goals pause until `releaseMovement()`. */
    @JvmOverloads
    fun walkTo(x: Double, y: Double, z: Double, speed: Double = 1.0) {
        if (!isFinite(x, y, z) || npc.level().isClientSide) return
        npc.scriptWalkTo(x, y, z, speed.coerceIn(MIN_MOVE_SPEED, MAX_MOVE_SPEED))
    }

    /** Walks to wherever [player] stands right now — the common scene case without plumbing coordinates by hand. */
    @JvmOverloads
    fun walkToPlayer(player: GlbScriptPlayer, speed: Double = 1.0) {
        val target = player.entity
        walkTo(target.x, target.y, target.z, speed)
    }

    /** Stops the current path and holds position; the NPC stays script-owned until `releaseMovement()`. */
    fun stopMoving() {
        if (!npc.level().isClientSide) npc.scriptStop()
    }

    /** Hands locomotion and look back to the NPC's AI (wander/follow/combat resume). */
    fun releaseMovement() {
        npc.releaseScriptControl()
    }

    /** Keeps the head turned toward the point until another look action or `releaseMovement()`. */
    fun lookAt(x: Double, y: Double, z: Double) {
        if (!isFinite(x, y, z) || npc.level().isClientSide) return
        npc.scriptLookAt(x, y, z)
    }

    /** Keeps the head turned toward [player] until another look action or `releaseMovement()`. */
    fun lookAtPlayer(player: GlbScriptPlayer) {
        if (!npc.level().isClientSide) npc.scriptLookAt(player.entity)
    }

    /** Moves the NPC immediately (server-side teleport, synced to clients). */
    fun teleport(x: Double, y: Double, z: Double) {
        if (!isFinite(x, y, z) || npc.level().isClientSide) return
        npc.navigation.stop()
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

    private fun isFinite(x: Double, y: Double, z: Double): Boolean = x.isFinite() && y.isFinite() && z.isFinite()

    private companion object {
        const val SAY_RANGE_SQR = 16.0 * 16.0
        const val MIN_MOVE_SPEED = 0.05
        /** Vanilla mobs path at ~1.0; anything above this is a scene shortcut, not a walk. */
        const val MAX_MOVE_SPEED = 5.0
    }
}

/** The player on the other side of an event (currently only [GlbScriptInteractEvent]). */
class GlbScriptPlayer(@get:JvmSynthetic internal val entity: Player) {
    fun getUuid(): String = entity.uuid.toString()

    fun getName(): String = entity.name.string

    fun getX(): Double = entity.x

    fun getY(): Double = entity.y

    fun getZ(): Double = entity.z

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
