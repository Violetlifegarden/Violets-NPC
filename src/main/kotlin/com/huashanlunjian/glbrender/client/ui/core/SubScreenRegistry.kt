package com.huashanlunjian.glbrender.client.ui.core

/**
 * Pure-JVM declarative registry mapping [EditorRoute] destinations to screen factories.
 *
 * Modules register typed route bindings with optional predicates. Resolution checks registered bindings in order and
 * invokes the first matching factory. Registration is module-idempotent and rejects conflicting binding ids atomically.
 */
class SubScreenRegistry<R : EditorRoute, C, S> {
    class RouteBinding<R : EditorRoute, T : R, C, S>(
        val id: String,
        val routeType: Class<T>,
        val predicate: (T) -> Boolean = { true },
        val factory: (T, C) -> S?,
    ) {
        init {
            require(id.isNotBlank()) { "Route binding id must not be blank" }
        }

        fun matches(route: R): Boolean = routeType.isInstance(route) && predicate(routeType.cast(route))

        fun create(route: R, context: C): S? = factory(routeType.cast(route), context)
    }

    private data class Record<R : EditorRoute, C, S>(
        val moduleId: String,
        val binding: RouteBinding<R, out R, C, S>,
    )

    private val lock = Any()
    private val modules = LinkedHashSet<String>()
    private val records = ArrayList<Record<R, C, S>>()
    private val recordsById = LinkedHashMap<String, Record<R, C, S>>()

    fun registerModule(moduleId: String, bindings: List<RouteBinding<R, out R, C, S>>): Boolean {
        require(moduleId.isNotBlank()) { "moduleId must not be blank" }
        synchronized(lock) {
            if (moduleId in modules) return false
            val batchIds = HashSet<String>(bindings.size)
            for (binding in bindings) {
                if (!batchIds.add(binding.id)) {
                    throw IllegalArgumentException(
                        "Duplicate sub-screen binding id '${binding.id}' inside module '$moduleId'",
                    )
                }
                val existing = recordsById[binding.id]
                if (existing != null) {
                    throw IllegalArgumentException(
                        "Sub-screen binding id '${binding.id}' in module '$moduleId' conflicts with module '${existing.moduleId}'",
                    )
                }
            }
            modules.add(moduleId)
            for (binding in bindings) {
                val record = Record(moduleId, binding)
                records.add(record)
                recordsById[binding.id] = record
            }
            return true
        }
    }

    fun <T : R> registerRoute(
        moduleId: String,
        id: String,
        routeType: Class<T>,
        predicate: (T) -> Boolean = { true },
        factory: (T, C) -> S?,
    ): Boolean = registerModule(moduleId, listOf(RouteBinding(id, routeType, predicate, factory)))

    fun unregisterModule(moduleId: String): Boolean {
        synchronized(lock) {
            if (!modules.remove(moduleId)) return false
            records.removeAll { it.moduleId == moduleId }
            recordsById.entries.removeIf { it.value.moduleId == moduleId }
            return true
        }
    }

    fun resolve(route: R, context: C): S? {
        val snapshot = synchronized(lock) { records.toList() }
        for (record in snapshot) {
            if (record.binding.matches(route)) {
                return record.binding.create(route, context)
            }
        }
        return null
    }

    fun hasBinding(id: String): Boolean = synchronized(lock) { id in recordsById }

    fun bindingIds(): List<String> = synchronized(lock) { records.map { it.binding.id } }

    fun moduleIds(): Set<String> = synchronized(lock) { LinkedHashSet(modules) }

    fun size(): Int = synchronized(lock) { records.size }

    fun clear() {
        synchronized(lock) {
            modules.clear()
            records.clear()
            recordsById.clear()
        }
    }
}
