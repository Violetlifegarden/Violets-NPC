package com.huashanlunjian.glbrender.npc.behavior

/**
 * Common metadata contract for any pluggable NPC behavior descriptor (movement media, movement patterns,
 * combat tactics, roles, jobs, etc.).
 */
interface BehaviorDescriptor {
    /** Stable namespaced or slug identifier (e.g. `"ground"`, `"patrol_path"`, `"follower"`). */
    val id: String

    /** Compact integer wire/NBT id for backward-compatible numeric slots (`-1` if string-only). */
    val wireId: Int get() = -1

    /** User-facing short label displayed in the Phase 5 editor UI. */
    val displayName: String

    /** Sort order in editor selectors and deterministic iteration (lower comes first). */
    val order: Int get() = 100
}

/**
 * Pure-JVM, thread-safe, module-scoped registry for extensible NPC behaviors.
 *
 * Shared foundation for Wave B1 (movement media & patterns), Wave B2 (combat tactical strategies),
 * and Wave B3 (NPC roles & jobs). Supports idempotent built-in registration, dynamic addon modules,
 * deterministic ordering, lookup by string id or numeric wireId, and clean module teardown.
 */
class BehaviorRegistry<D : BehaviorDescriptor>(
    private val defaultId: String,
) {
    private val lock = Any()
    private val modules = LinkedHashMap<String, MutableList<D>>()
    private val byId = LinkedHashMap<String, D>()
    private val byWireId = LinkedHashMap<Int, D>()

    /** Registers all descriptors belonging to [moduleId] atomically; returns false on duplicate ids. */
    fun registerModule(moduleId: String, descriptors: List<D>): Boolean = synchronized(lock) {
        if (moduleId.isBlank()) return false
        if (modules.containsKey(moduleId)) return true
        val seenIds = HashSet<String>()
        val seenWires = HashSet<Int>()
        for (descriptor in descriptors) {
            if (descriptor.id.isBlank() || !seenIds.add(descriptor.id) || byId.containsKey(descriptor.id)) {
                return false
            }
            if (descriptor.wireId >= 0) {
                if (!seenWires.add(descriptor.wireId) || byWireId.containsKey(descriptor.wireId)) {
                    return false
                }
            }
        }
        val bucket = ArrayList(descriptors)
        modules[moduleId] = bucket
        for (descriptor in bucket) {
            byId[descriptor.id] = descriptor
            if (descriptor.wireId >= 0) {
                byWireId[descriptor.wireId] = descriptor
            }
        }
        true
    }

    /** Registers a single descriptor under [moduleId]; returns false on id/wireId collision. */
    fun register(moduleId: String, descriptor: D): Boolean = synchronized(lock) {
        if (moduleId.isBlank() || descriptor.id.isBlank()) return false
        if (byId.containsKey(descriptor.id)) return false
        if (descriptor.wireId >= 0 && byWireId.containsKey(descriptor.wireId)) return false
        modules.computeIfAbsent(moduleId) { ArrayList() }.add(descriptor)
        byId[descriptor.id] = descriptor
        if (descriptor.wireId >= 0) {
            byWireId[descriptor.wireId] = descriptor
        }
        true
    }

    /** Removes every descriptor registered by [moduleId]; returns true if the module existed. */
    fun unregisterModule(moduleId: String): Boolean = synchronized(lock) {
        val removed = modules.remove(moduleId) ?: return false
        for (descriptor in removed) {
            byId.remove(descriptor.id)
            if (descriptor.wireId >= 0) {
                byWireId.remove(descriptor.wireId)
            }
        }
        true
    }

    fun get(id: String): D? = synchronized(lock) { byId[id] }

    fun getByWireId(wireId: Int): D? = synchronized(lock) { byWireId[wireId] }

    /** Resolves [id], falling back to [defaultId] or the first registered entry if available. */
    fun resolve(id: String): D? = synchronized(lock) {
        byId[id] ?: byId[defaultId] ?: allUnlocked().firstOrNull()
    }

    /** Resolves [wireId], falling back to [defaultId] or the first registered entry if available. */
    fun resolveByWireId(wireId: Int): D? = synchronized(lock) {
        byWireId[wireId] ?: byId[defaultId] ?: allUnlocked().firstOrNull()
    }

    /** Deterministically sorted snapshot of every registered descriptor. */
    fun all(): List<D> = synchronized(lock) { allUnlocked() }

    /** Editor-ready display labels in sorted order. */
    fun displayNames(): Array<String> = all().map { it.displayName }.toTypedArray()

    /** Index of [id] in [all], or 0 when absent. */
    fun indexOf(id: String): Int = all().indexOfFirst { it.id == id }.coerceAtLeast(0)

    /** Index of [wireId] in [all], or 0 when absent. */
    fun indexOfWireId(wireId: Int): Int = all().indexOfFirst { it.wireId == wireId }.coerceAtLeast(0)

    private fun allUnlocked(): List<D> =
        byId.values.sortedWith(compareBy<D> { it.order }.thenBy { it.id })
}
