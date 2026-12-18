package com.huashanlunjian.glbrender.npc.world

import com.huashanlunjian.glbrender.net.transport.GlbNetwork
import com.huashanlunjian.glbrender.npc.net.SyncWorldDataPacket
import net.minecraft.server.level.ServerPlayer

/**
 * Sends the world-data snapshot: once to a player on login (so the client cache exists before any editor or dialog
 * chooser opens) and to everyone after an edit (the editor's own client applies the server's clamped result).
 */
object GlbNpcWorldEvents {
    fun syncTo(player: ServerPlayer) {
        val data = GlbNpcWorldData.get(player.server)
        GlbNetwork.sendToPlayer(player, SyncWorldDataPacket(data.snapshot()))
    }

    fun broadcast(data: GlbNpcWorldData) {
        GlbNetwork.sendToAllPlayers(SyncWorldDataPacket(data.snapshot()))
    }
}
