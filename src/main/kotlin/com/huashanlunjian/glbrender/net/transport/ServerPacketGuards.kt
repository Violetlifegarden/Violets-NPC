package com.huashanlunjian.glbrender.net.transport

import com.huashanlunjian.glbrender.net.bridge.ClientBridgeEvent
import com.huashanlunjian.glbrender.net.bridge.ClientEventDispatcher
import com.huashanlunjian.glbrender.net.core.EditAuthResult
import com.huashanlunjian.glbrender.net.core.EditSessionRegistry
import com.huashanlunjian.glbrender.npc.GlbNpc
import com.mojang.logging.LogUtils
import net.minecraft.server.level.ServerPlayer
import net.minecraft.world.entity.player.Player
import net.neoforged.neoforge.network.handling.IPayloadContext

/** Controls how rejected C2S packets are logged by [ServerPacketGuards]. */
enum class RejectionLogLevel {
    WARN,
    DEBUG,
}

/**
 * Minecraft server adapter over the pure-JVM [EditSessionRegistry].
 *
 * Manages per-player editing sessions opened by sneak-right-clicking an NPC, and clears stale sessions on
 * menu close, player logout, dimension transfer, or explicit entity removal.
 */
object NpcEditSessions {
    const val REACH = 6.0

    val registry = EditSessionRegistry()

    fun open(player: ServerPlayer, npc: GlbNpc) {
        registry.open(player.uuid, npc.id, dimensionIdOf(npc))
    }

    fun close(player: Player) {
        registry.close(player.uuid)
    }

    fun closeIfMatching(player: Player, npc: GlbNpc): Boolean =
        registry.closeIfMatching(player.uuid, npc.id)

    fun onPlayerLogout(player: Player) {
        registry.onPlayerDisconnect(player.uuid)
    }

    fun onPlayerChangeDimension(player: ServerPlayer, targetDimensionId: String) {
        registry.onPlayerChangeDimension(player.uuid, targetDimensionId)
    }

    fun onNpcRemoved(npc: GlbNpc): Int =
        registry.onEntityRemoved(npc.id, dimensionIdOf(npc))

    fun authorize(player: ServerPlayer, npc: GlbNpc): EditAuthResult =
        registry.authorize(
            playerId = player.uuid,
            entityId = npc.id,
            dimensionId = dimensionIdOf(npc),
            entityAlive = !npc.isRemoved,
            withinReach = player.canInteractWithEntity(npc, REACH),
        )

    fun canEdit(player: ServerPlayer, npc: GlbNpc): Boolean = authorize(player, npc).isAllowed

    private fun dimensionIdOf(npc: GlbNpc): String = npc.level().dimension().location().toString()
}

/**
 * Shared C2S authorization middleware and S2C main-thread client dispatch helper.
 *
 * Eliminates repeated `enqueueWork` / player-cast / entity-lookup / session-check boilerplate across packet handlers.
 */
object ServerPacketGuards {
    private val LOGGER = LogUtils.getLogger()

    /**
     * Enqueues server-thread execution after verifying that the sender is a [ServerPlayer], [entityId] resolves to
     * a live [GlbNpc] in the player's level, and [NpcEditSessions.authorize] permits editing.
     */
    fun withEditSession(
        context: IPayloadContext,
        entityId: Int,
        actionName: String,
        rejectionLogLevel: RejectionLogLevel = RejectionLogLevel.WARN,
        block: (ServerPlayer, GlbNpc) -> Unit,
    ) {
        context.enqueueWork {
            val player = context.player() as? ServerPlayer ?: return@enqueueWork
            val npc = player.level().getEntity(entityId) as? GlbNpc ?: return@enqueueWork
            val result = NpcEditSessions.authorize(player, npc)
            if (!result.isAllowed) {
                when (rejectionLogLevel) {
                    RejectionLogLevel.WARN -> LOGGER.warn(
                        "glbrender: rejected {} for {} from {} ({})",
                        actionName,
                        entityId,
                        player.name,
                        result,
                    )
                    RejectionLogLevel.DEBUG -> LOGGER.debug(
                        "glbrender: rejected {} for {} from {} ({})",
                        actionName,
                        entityId,
                        player.name,
                        result,
                    )
                }
                return@enqueueWork
            }
            block(player, npc)
        }
    }

    /**
     * Enqueues server-thread execution after verifying that the sender is a [ServerPlayer] with at least [minLevel]
     * operator permissions.
     */
    fun withOpPermission(
        context: IPayloadContext,
        minLevel: Int,
        actionName: String,
        block: (ServerPlayer) -> Unit,
    ) {
        context.enqueueWork {
            val player = context.player() as? ServerPlayer ?: return@enqueueWork
            if (!player.hasPermissions(minLevel)) {
                LOGGER.warn("glbrender: rejected {} from {} (requires op level {})", actionName, player.name, minLevel)
                return@enqueueWork
            }
            block(player)
        }
    }

    /** Enqueues client-thread dispatch of a [ClientBridgeEvent] onto [ClientEventDispatcher]. */
    fun dispatchClient(context: IPayloadContext, event: ClientBridgeEvent) {
        context.enqueueWork {
            ClientEventDispatcher.publish(event)
        }
    }
}
