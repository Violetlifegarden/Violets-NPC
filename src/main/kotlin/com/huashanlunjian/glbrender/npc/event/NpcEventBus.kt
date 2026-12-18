package com.huashanlunjian.glbrender.npc.event

import com.huashanlunjian.glbrender.npc.GlbNpc
import com.huashanlunjian.glbrender.npc.data.NpcDataDomain
import net.minecraft.world.damagesource.DamageSource
import net.minecraft.world.entity.player.Player
import java.util.concurrent.CopyOnWriteArrayList

/**
 * External observer contract for [GlbNpc] lifecycle & configuration events.
 *
 * Subsystems such as the scripting host (`GlbNpcScripts`) register as listeners during mod bootstrap,
 * eliminating reverse compile-time dependencies from the entity package into scripting or UI layers.
 */
interface NpcEventListener {
    fun onServerTick(npc: GlbNpc) {}
    fun onCue(npc: GlbNpc, id: String) {}
    fun onInteract(npc: GlbNpc, player: Player) {}
    fun onDamaged(npc: GlbNpc, source: DamageSource, amount: Float) {}
    fun onDeath(npc: GlbNpc, source: DamageSource) {}
    fun onConfigChanged(npc: GlbNpc, domain: NpcDataDomain) {}
}

/**
 * Lightweight domain event bus for [GlbNpc] lifecycle hooks.
 *
 * Registration is idempotent by listener identity so bootstrap or test harnesses can safely call [register]
 * without duplicating dispatches.
 */
object NpcEventBus {
    private val listeners = CopyOnWriteArrayList<NpcEventListener>()

    fun register(listener: NpcEventListener) {
        if (listeners.none { it === listener }) {
            listeners.add(listener)
        }
    }

    fun unregister(listener: NpcEventListener) {
        listeners.removeIf { it === listener }
    }

    fun clear() {
        listeners.clear()
    }

    fun fireServerTick(npc: GlbNpc) {
        for (listener in listeners) listener.onServerTick(npc)
    }

    /** Named synchronization marker, not code or a command. */
    fun fireCue(npc: GlbNpc, id: String) {
        for (listener in listeners) listener.onCue(npc, id)
    }

    fun fireInteract(npc: GlbNpc, player: Player) {
        for (listener in listeners) listener.onInteract(npc, player)
    }

    fun fireDamaged(npc: GlbNpc, source: DamageSource, amount: Float) {
        for (listener in listeners) listener.onDamaged(npc, source, amount)
    }

    fun fireDeath(npc: GlbNpc, source: DamageSource) {
        for (listener in listeners) listener.onDeath(npc, source)
    }

    fun fireConfigChanged(npc: GlbNpc, domain: NpcDataDomain) {
        for (listener in listeners) listener.onConfigChanged(npc, domain)
    }
}
