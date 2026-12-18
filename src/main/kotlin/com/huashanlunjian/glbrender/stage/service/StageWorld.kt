package com.huashanlunjian.glbrender.stage.service

import com.huashanlunjian.glbrender.npc.GlbNpc
import com.huashanlunjian.glbrender.npc.data.NpcDataDomain
import com.huashanlunjian.glbrender.npc.event.NpcEventListener
import com.huashanlunjian.glbrender.stage.model.StageTimerSpec
import com.huashanlunjian.glbrender.stage.runtime.ActorTimerTable
import com.huashanlunjian.glbrender.stage.runtime.StageCastRegistry
import net.minecraft.world.damagesource.DamageSource
import net.minecraft.world.entity.player.Player
import java.util.WeakHashMap

/**
 * Server-side entry point for the staging domain layer.
 *
 * Owns the live world actor cast ([cast]), per-actor runtime timers, diagnostic deduplication, and the
 * [StageTransport] seam. Registered directly on [com.huashanlunjian.glbrender.npc.event.NpcEventBus] before
 * scripting so the cast stays authoritative across script reloads and is available to any non-script caller.
 */
object StageWorld {
    @Volatile
    var transport: StageTransport = MinecraftStageTransport

    /** World-wide registry of loaded [GlbNpc] actors, decoupled from script reloads. */
    val cast: StageCastRegistry<GlbNpc> = StageCastRegistry(
        nameOf = { it.customName?.string },
        uuidOf = { it.uuid },
        isRemoved = { it.isRemoved },
    )

    internal val particleWarnings = StageDiagnosticGate<GlbNpc>()

    private val timers = WeakHashMap<GlbNpc, ActorTimerTable>()

    /**
     * Listener registered on [com.huashanlunjian.glbrender.npc.event.NpcEventBus] during mod bootstrap
     * (ahead of `GlbNpcScripts.listener`) so every active NPC is addressable in [cast] before script hooks run.
     */
    val npcEventListener: NpcEventListener = object : NpcEventListener {
        override fun onServerTick(npc: GlbNpc) {
            cast.register(npc)
        }

        override fun onInteract(npc: GlbNpc, player: Player) {
            cast.register(npc)
        }

        override fun onDamaged(npc: GlbNpc, source: DamageSource, amount: Float) {
            cast.register(npc)
        }

        override fun onDeath(npc: GlbNpc, source: DamageSource) {
            cast.register(npc)
        }

        override fun onConfigChanged(npc: GlbNpc, domain: NpcDataDomain) {
            if (domain == NpcDataDomain.SCRIPT) clearTimers(npc)
        }
    }

    fun actor(npc: GlbNpc): StageActor = StageActor(npc) { transport }

    fun audience(player: Player): StageAudience = StageAudience(player) { transport }

    fun actorNamed(name: String): StageActor? = cast.findByName(name)?.let(::actor)

    fun actorByUuid(uuid: String): StageActor? = cast.findByUuid(uuid)?.let(::actor)

    // ---- Per-actor runtime timers ----

    fun startTimer(npc: GlbNpc, rawId: String, ticks: Int, repeat: Boolean): Boolean {
        if (npc.level().isClientSide) return false
        val key = StageTimerSpec.normalizeId(rawId) ?: return false
        return timers.getOrPut(npc) { ActorTimerTable() }.start(key, ticks, repeat)
    }

    fun stopTimer(npc: GlbNpc, rawId: String) {
        val key = rawId.trim()
        if (key.isEmpty()) return
        timers[npc]?.stop(key)
    }

    fun hasTimer(npc: GlbNpc, rawId: String): Boolean = timers[npc]?.running(rawId.trim()) == true

    fun advanceTimers(npc: GlbNpc): List<String> = timers[npc]?.advance() ?: emptyList()

    fun clearTimers(npc: GlbNpc) {
        timers.remove(npc)
    }

    fun clearAllTimers() {
        timers.clear()
    }
}
