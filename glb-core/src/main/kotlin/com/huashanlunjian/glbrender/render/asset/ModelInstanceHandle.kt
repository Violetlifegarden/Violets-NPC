package com.huashanlunjian.glbrender.render.asset

import top.fifthlight.blazerod.render.api.resource.ModelInstance

/**
 * RefCount-safe handle owning one [ModelInstance] tied to a [ModelAssetManager].
 *
 * Automatically rebuilds and swaps the underlying [ModelInstance] whenever the requested `modelId`
 * changes or the backing [ModelAsset.generation] advances (hot reload), eliminating manual
 * `increaseReferenceCount()` / `decreaseReferenceCount()` bookkeeping in upper layers.
 */
class ModelInstanceHandle(
    private val assetManager: ModelAssetManager,
) : AutoCloseable {
    var currentModelId: String? = null
        private set

    var asset: ModelAsset? = null
        private set

    var instance: ModelInstance? = null
        private set

    var generation: Long = 0L
        private set

    private var closed = false

    /**
     * Resolves and returns the current `(ModelAsset, ModelInstance)` for [modelId], or null while
     * the asset is unavailable/loading. Rebuilds the instance automatically on model change or reload.
     */
    fun acquire(
        modelId: String,
        onRebuilt: ((ModelAsset, ModelInstance) -> Unit)? = null,
    ): Pair<ModelAsset, ModelInstance>? {
        check(!closed) { "ModelInstanceHandle is closed" }
        val resolved = assetManager.get(modelId) ?: return null
        val currentInst = instance
        if (currentInst != null && asset === resolved && generation == resolved.generation && !currentInst.closed) {
            return resolved to currentInst
        }
        releaseCurrent()
        val created = ModelInstance.Factory.of(resolved.scene)
        created.increaseReferenceCount()
        currentModelId = modelId
        asset = resolved
        instance = created
        generation = resolved.generation
        onRebuilt?.invoke(resolved, created)
        return resolved to created
    }

    /** Releases the held [ModelInstance] while keeping this handle usable for a future [acquire]. */
    fun release() {
        releaseCurrent()
    }

    override fun close() {
        if (closed) return
        closed = true
        releaseCurrent()
    }

    private fun releaseCurrent() {
        instance?.let { inst ->
            if (!inst.closed) inst.decreaseReferenceCount()
        }
        instance = null
        asset = null
        currentModelId = null
        generation = 0L
    }
}

/**
 * Generic per-host instance + runtime-state pool (keyed by entity UUID, player UUID, preview id, etc.).
 * Guarantees every removed or pruned entry closes its [ModelInstanceHandle] without leaking GPU refs.
 */
class ModelInstancePool<K : Any, S>(
    private val assetManager: ModelAssetManager,
    private val stateFactory: () -> S,
) : AutoCloseable {
    class Entry<S>(
        val handle: ModelInstanceHandle,
        val state: S,
    )

    private val entries = HashMap<K, Entry<S>>()

    val size: Int
        get() = entries.size

    fun get(key: K): Entry<S>? = entries[key]

    fun getOrCreate(key: K): Entry<S> =
        entries.getOrPut(key) { Entry(ModelInstanceHandle(assetManager), stateFactory()) }

    fun remove(key: K) {
        entries.remove(key)?.handle?.close()
    }

    fun pruneIf(predicate: (K, Entry<S>) -> Boolean) {
        if (entries.isEmpty()) return
        val iterator = entries.entries.iterator()
        while (iterator.hasNext()) {
            val (key, entry) = iterator.next()
            if (predicate(key, entry)) {
                entry.handle.close()
                iterator.remove()
            }
        }
    }

    fun clear() {
        if (entries.isEmpty()) return
        entries.values.forEach { it.handle.close() }
        entries.clear()
    }

    override fun close() {
        clear()
    }
}
