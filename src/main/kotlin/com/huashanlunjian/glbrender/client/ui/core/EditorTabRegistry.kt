package com.huashanlunjian.glbrender.client.ui.core

/**
 * Declarative descriptor for one pluggable editor tab.
 *
 * Tabs are sorted by [order] (ascending, preserving registration order for ties) and dynamically filtered by
 * [visibleWhen] so optional feature tabs can hide cleanly when inapplicable.
 */
data class EditorTabDescriptor<C, T>(
    val id: String,
    val title: String,
    val order: Int,
    val activatesInventorySlots: Boolean = false,
    val visibleWhen: (C) -> Boolean = { true },
    val factory: (C) -> T,
) {
    init {
        require(id.isNotBlank()) { "Editor tab id must not be blank" }
        require(title.isNotBlank()) { "Editor tab title must not be blank" }
    }
}

/**
 * Pure-JVM module-scoped registry for pluggable editor tabs.
 *
 * Registration is idempotent per module id and atomic on validation failure (duplicate tab ids are rejected without
 * leaving partial module entries behind).
 */
class EditorTabRegistry<C, T> {
    private data class Record<C, T>(
        val moduleId: String,
        val sequence: Int,
        val descriptor: EditorTabDescriptor<C, T>,
    )

    private val lock = Any()
    private val modules = LinkedHashSet<String>()
    private val records = ArrayList<Record<C, T>>()
    private val recordsById = LinkedHashMap<String, Record<C, T>>()
    private var nextSequence = 0

    fun registerModule(moduleId: String, descriptors: List<EditorTabDescriptor<C, T>>): Boolean {
        require(moduleId.isNotBlank()) { "moduleId must not be blank" }
        synchronized(lock) {
            if (moduleId in modules) return false
            val batchIds = HashSet<String>(descriptors.size)
            for (descriptor in descriptors) {
                if (!batchIds.add(descriptor.id)) {
                    throw IllegalArgumentException(
                        "Duplicate editor tab id '${descriptor.id}' inside module '$moduleId'",
                    )
                }
                val existing = recordsById[descriptor.id]
                if (existing != null) {
                    throw IllegalArgumentException(
                        "Editor tab id '${descriptor.id}' in module '$moduleId' conflicts with module '${existing.moduleId}'",
                    )
                }
            }
            modules.add(moduleId)
            for (descriptor in descriptors) {
                val record = Record(moduleId, nextSequence++, descriptor)
                records.add(record)
                recordsById[descriptor.id] = record
            }
            return true
        }
    }

    fun registerTab(moduleId: String, descriptor: EditorTabDescriptor<C, T>): Boolean =
        registerModule(moduleId, listOf(descriptor))

    fun unregisterModule(moduleId: String): Boolean {
        synchronized(lock) {
            if (!modules.remove(moduleId)) return false
            records.removeAll { it.moduleId == moduleId }
            recordsById.entries.removeIf { it.value.moduleId == moduleId }
            return true
        }
    }

    fun allDescriptors(): List<EditorTabDescriptor<C, T>> = synchronized(lock) {
        records
            .sortedWith(compareBy<Record<C, T>> { it.descriptor.order }.thenBy { it.sequence })
            .map { it.descriptor }
    }

    fun descriptorsFor(context: C): List<EditorTabDescriptor<C, T>> =
        allDescriptors().filter { it.visibleWhen(context) }

    fun descriptor(id: String): EditorTabDescriptor<C, T>? = synchronized(lock) {
        recordsById[id]?.descriptor
    }

    fun hasTab(id: String): Boolean = synchronized(lock) { id in recordsById }

    fun moduleIds(): Set<String> = synchronized(lock) { LinkedHashSet(modules) }

    fun size(): Int = synchronized(lock) { records.size }

    fun clear() {
        synchronized(lock) {
            modules.clear()
            records.clear()
            recordsById.clear()
            nextSequence = 0
        }
    }
}
