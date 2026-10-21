package com.huashanlunjian.glbrender.npc.script

import com.huashanlunjian.glbrender.npc.GlbNpc
import net.minecraft.locale.Language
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
}

/** The player on the other side of an event (currently only [GlbScriptInteractEvent]). */
class GlbScriptPlayer(private val player: Player) {
    fun getUuid(): String = player.uuid.toString()

    fun getName(): String = player.name.string
}

open class GlbScriptEvent(private val npc: GlbScriptNpc) {
    fun getNpc(): GlbScriptNpc = npc
}

class GlbScriptInteractEvent(npc: GlbScriptNpc, private val player: GlbScriptPlayer) : GlbScriptEvent(npc) {
    fun getPlayer(): GlbScriptPlayer = player
}
