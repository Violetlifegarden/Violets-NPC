package com.huashanlunjian.glbrender.npc.remote

import com.huashanlunjian.glbrender.npc.GlbNpc
import com.huashanlunjian.glbrender.npc.event.NpcEventBus
import com.huashanlunjian.glbrender.npc.event.NpcEventListener
import com.mojang.logging.LogUtils
import net.minecraft.server.MinecraftServer
import net.minecraft.world.damagesource.DamageSource
import net.minecraft.world.entity.player.Player
import java.util.UUID

/** All mutable game state belongs to one logical server and is touched on its thread only. */
internal object NpcRemoteServer : NpcEventListener {
    private val log = LogUtils.getLogger()
    private var current: MinecraftServer? = null
    private var socket: LocalNpcSocket? = null
    private val sessions = mutableMapOf<LocalNpcSocket.Peer, NpcSession>()
    private val owners = mutableMapOf<UUID, NpcSession>()

    fun start(server: MinecraftServer) {
        val setting = System.getProperty("glbrender.npc.port") ?: return
        val port = setting.toIntOrNull()
        if (port == null || port !in 1..65535) {
            log.warn("NPC control disabled, invalid glbrender.npc.port")
            return
        }
        try {
            socket = LocalNpcSocket(port)
            current = server
            NpcEventBus.register(this)
            log.info("NPC control enabled on ws://127.0.0.1:{} for trusted local scripts", port)
        } catch (e: Exception) {
            log.error("Unable to start local NPC control on port $port", e)
        }
    }

    fun tick(server: MinecraftServer) {
        if (current !== server) return
        socket?.poll { peer ->
            try {
                if (peer.closed) {
                    sessions.remove(peer)?.release("Disconnected")
                } else {
                    val session = sessions.getOrPut(peer) { NpcSession(server, owners, peer::send) }
                    session.tick()
                    // Limit work per peer even when Python pipelines a large batch.
                    for (i in 0 until 4) {
                        if (peer.closed) break
                        val request = peer.requests.poll() ?: break
                        session.receive(request)
                    }
                }
            } catch (e: Exception) {
                log.warn("Closing failed NPC controller", e)
                peer.close()
            }
        }
    }

    override fun onInteract(npc: GlbNpc, player: Player) {
        owners[npc.uuid]?.event(npc, "interact") { NpcWorld.describe(player) }
    }

    override fun onDamaged(npc: GlbNpc, source: DamageSource, amount: Float) {
        owners[npc.uuid]?.event(npc, "damaged") { obj("amount" to amount, "source" to source.msgId) }
    }

    override fun onDeath(npc: GlbNpc, source: DamageSource) {
        val owner = owners[npc.uuid] ?: return
        if (owner.npc === npc) {
            owner.event(npc, "death") { obj("source" to source.msgId) }
            owner.release("NPC died")
        }
    }

    fun stop(server: MinecraftServer) {
        if (current !== server) return
        current = null
        NpcEventBus.unregister(this)
        socket?.close()
        socket = null
        sessions.values.forEach { it.release("Server stopped") }
        sessions.clear()
        owners.clear()
    }
}
