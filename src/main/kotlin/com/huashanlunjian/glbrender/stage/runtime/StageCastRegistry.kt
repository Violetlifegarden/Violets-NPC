package com.huashanlunjian.glbrender.stage.runtime

import java.util.Collections
import java.util.UUID
import java.util.WeakHashMap

/**
 * Weakly-held registry of live stage actors addressable by display name or UUID.
 *
 * Actors are held via a [WeakHashMap] set so unloaded entities are never pinned in memory, and removed entities
 * are filtered lazily on lookup. Pure JVM, zero Minecraft dependency.
 */
class StageCastRegistry<T : Any>(
    private val nameOf: (T) -> String?,
    private val uuidOf: (T) -> UUID,
    private val isRemoved: (T) -> Boolean,
) {
    private val actors = Collections.newSetFromMap(WeakHashMap<T, Boolean>())

    fun register(actor: T) {
        actors += actor
    }

    fun unregister(actor: T) {
        actors.remove(actor)
    }

    fun clear() {
        actors.clear()
    }

    /** Finds the first non-removed actor whose trimmed name matches [name] case-insensitively. */
    fun findByName(name: String): T? {
        val wanted = name.trim()
        if (wanted.isEmpty()) return null
        for (actor in actors) {
            if (isRemoved(actor)) continue
            if (nameOf(actor)?.trim().equals(wanted, ignoreCase = true)) return actor
        }
        return null
    }

    /** Finds the non-removed actor matching [uuidText], or null if malformed or not loaded. */
    fun findByUuid(uuidText: String): T? {
        val id = runCatching { UUID.fromString(uuidText.trim()) }.getOrNull() ?: return null
        return findByUuid(id)
    }

    fun findByUuid(uuid: UUID): T? {
        for (actor in actors) {
            if (!isRemoved(actor) && uuidOf(actor) == uuid) return actor
        }
        return null
    }

    fun activeActors(): List<T> = actors.filter { !isRemoved(it) }

    fun size(): Int = actors.count { !isRemoved(it) }
}
