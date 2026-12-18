package com.huashanlunjian.glbrender.net.core

import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/** Structured authorization result for an NPC editing packet. */
enum class EditAuthResult {
    ALLOWED,
    NO_SESSION,
    WRONG_DIMENSION,
    WRONG_ENTITY,
    ENTITY_REMOVED,
    OUT_OF_REACH,
    ;

    val isAllowed: Boolean
        get() = this == ALLOWED
}

/** Snapshot of one player's active editing session. */
data class ActiveEditSession(
    val playerId: UUID,
    val entityId: Int,
    val dimensionId: String,
    val openedAtMillis: Long,
)

/**
 * Pure-JVM server-side editing session state machine.
 *
 * Tracks which entity in which dimension each player is authorized to edit, and automatically invalidates sessions
 * on disconnect, dimension transfer, or entity removal. Keeps authorization logic decoupled from Minecraft classes
 * so every security invariant is directly testable without booting the game.
 */
class EditSessionRegistry(
    private val clockMillis: () -> Long = System::currentTimeMillis,
) {
    private val sessions = ConcurrentHashMap<UUID, ActiveEditSession>()

    /** Opens (or replaces) the player's editing session for [entityId] in [dimensionId]. */
    fun open(playerId: UUID, entityId: Int, dimensionId: String): ActiveEditSession {
        val session = ActiveEditSession(
            playerId = playerId,
            entityId = entityId,
            dimensionId = dimensionId,
            openedAtMillis = clockMillis(),
        )
        sessions[playerId] = session
        return session
    }

    /** Closes any active session held by [playerId]. */
    fun close(playerId: UUID): ActiveEditSession? = sessions.remove(playerId)

    /** Closes the player's session only if it currently targets [entityId]. */
    fun closeIfMatching(playerId: UUID, entityId: Int): Boolean =
        sessions.entries.removeIf { it.key == playerId && it.value.entityId == entityId }

    /** Clears the player's session when disconnecting from the server. */
    fun onPlayerDisconnect(playerId: UUID): ActiveEditSession? = sessions.remove(playerId)

    /** Clears the player's session if they moved to a different dimension than the edited entity. */
    fun onPlayerChangeDimension(playerId: UUID, newDimensionId: String): ActiveEditSession? {
        val current = sessions[playerId] ?: return null
        if (current.dimensionId == newDimensionId) return null
        return if (sessions.remove(playerId, current)) current else null
    }

    /**
     * Clears every session targeting [entityId] (optionally scoped to [dimensionId]).
     * Returns the number of sessions invalidated.
     */
    fun onEntityRemoved(entityId: Int, dimensionId: String? = null): Int {
        var removed = 0
        val iterator = sessions.entries.iterator()
        while (iterator.hasNext()) {
            val entry = iterator.next()
            val session = entry.value
            if (session.entityId == entityId && (dimensionId == null || session.dimensionId == dimensionId)) {
                if (sessions.remove(entry.key, session)) {
                    removed++
                }
            }
        }
        return removed
    }

    /** Verifies whether [playerId] is currently permitted to mutate [entityId] in [dimensionId]. */
    fun authorize(
        playerId: UUID,
        entityId: Int,
        dimensionId: String,
        entityAlive: Boolean,
        withinReach: Boolean,
    ): EditAuthResult {
        val session = sessions[playerId] ?: return EditAuthResult.NO_SESSION
        if (session.dimensionId != dimensionId) return EditAuthResult.WRONG_DIMENSION
        if (session.entityId != entityId) return EditAuthResult.WRONG_ENTITY
        if (!entityAlive) return EditAuthResult.ENTITY_REMOVED
        if (!withinReach) return EditAuthResult.OUT_OF_REACH
        return EditAuthResult.ALLOWED
    }

    fun activeSession(playerId: UUID): ActiveEditSession? = sessions[playerId]

    fun activeCount(): Int = sessions.size

    fun clear() {
        sessions.clear()
    }
}
