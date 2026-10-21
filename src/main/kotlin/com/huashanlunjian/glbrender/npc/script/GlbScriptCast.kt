package com.huashanlunjian.glbrender.npc.script

import com.huashanlunjian.glbrender.npc.GlbNpc
import java.util.Collections
import java.util.UUID
import java.util.WeakHashMap

/**
 * The actors a scene can address by name, bound into every script engine as the global `cast`.
 *
 * A world script has no single place where a scene starts: `init` and `tick` fire once per NPC, and by the time one
 * of those runs the script cannot reach the *other* NPCs. The cast fills that gap. [GlbNpcScripts] registers every
 * NPC it ticks (and every NPC of an event), so a beat can drive actors directly instead of waiting for their events:
 *
 *     var alice = cast.named("Alice");
 *     if (alice != null) alice.walkTo(10, 64, 3);
 *
 * Names are the Display·Name set in the editor, matched case-insensitively after trimming; [byUuid] is the exact
 * handle for actors that must not be renamed. Give every actor a unique name: when two loaded NPCs share one, the
 * first match wins. The cast is server-wide, so the same name in two dimensions is also ambiguous.
 *
 * NPCs are held weakly, so an unloaded one drops out on its own; [named]/[byUuid] skip entities that are already
 * removed. Server thread only, like all script state.
 */
class GlbScriptCast {
    private val actors = Collections.newSetFromMap(WeakHashMap<GlbNpc, Boolean>())

    /** Makes [npc] addressable; called by [GlbNpcScripts] on each script event, not by scripts. */
    internal fun register(npc: GlbNpc) {
        actors += npc
    }

    /** Forgets every actor (world-script reload); the survivors re-register on their next event. */
    internal fun clear() {
        actors.clear()
    }

    /**
     * The actor whose Display·Name equals [name], or null when no such NPC is loaded. Null is the normal answer for a
     * missing actor, so a scene should check it before the first beat.
     */
    fun named(name: String): GlbScriptNpc? {
        val wanted = name.trim()
        if (wanted.isEmpty()) return null
        for (npc in actors) {
            if (npc.isRemoved) continue
            if (npc.customName?.string?.trim().equals(wanted, ignoreCase = true)) return GlbScriptNpc(npc)
        }
        return null
    }

    /** The actor behind `getUuid()`, or null when it is not loaded or [uuid] is not a uuid. */
    fun byUuid(uuid: String): GlbScriptNpc? {
        val id = runCatching { UUID.fromString(uuid.trim()) }.getOrNull() ?: return null
        for (npc in actors) {
            if (!npc.isRemoved && npc.uuid == id) return GlbScriptNpc(npc)
        }
        return null
    }

    /** How many actors the cast can see right now; handy in a `print` while wiring a scene. */
    fun size(): Int = actors.count { !it.isRemoved }
}
