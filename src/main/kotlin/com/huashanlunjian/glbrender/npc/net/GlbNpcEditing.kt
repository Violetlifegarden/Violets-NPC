package com.huashanlunjian.glbrender.npc.net

import com.huashanlunjian.glbrender.net.transport.NpcEditSessions
import com.huashanlunjian.glbrender.npc.GlbNpc
import net.minecraft.server.level.ServerPlayer
import net.minecraft.world.entity.player.Player

/**
 * Legacy compatibility facade over [NpcEditSessions].
 *
 * New code should call [NpcEditSessions] or [com.huashanlunjian.glbrender.net.transport.ServerPacketGuards] directly.
 */
@Deprecated("Use com.huashanlunjian.glbrender.net.transport.NpcEditSessions directly")
object GlbNpcEditing {
    fun open(player: ServerPlayer, npc: GlbNpc) = NpcEditSessions.open(player, npc)

    fun close(player: Player) = NpcEditSessions.close(player)

    fun canEdit(player: ServerPlayer, npc: GlbNpc): Boolean = NpcEditSessions.canEdit(player, npc)
}
