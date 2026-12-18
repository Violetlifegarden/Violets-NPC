package com.huashanlunjian.glbrender.render.asset

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import org.slf4j.LoggerFactory
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

/**
 * Asynchronous, generation-versioned cache of [ModelAsset]s backed by a [ModelDescriptorRegistry].
 *
 * Hot-reload contract:
 * - While a reload is in flight, [get] may continue returning the previous READY generation so active
 *   entities do not blink invisible until the replacement finishes uploading.
 * - When the replacement arrives, the manager swaps it in and drops only its own baseline reference
 *   on the evicted asset; existing instances stay valid until their [ModelInstanceHandle]s refresh.
 * - If [invalidate] or [close] fires while a load is in flight, the stale result is discarded and
 *   closed immediately on the render dispatcher.
 */
interface ModelAssetManager : AutoCloseable {
    fun get(modelId: String): ModelAsset?
    fun stateOf(modelId: String): AssetLoadState
    fun preload(modelId: String)
    fun invalidate(modelId: String)
    fun reloadAll()
}

class DefaultModelAssetManager(
    private val descriptors: ModelDescriptorRegistry,
    private val loader: ModelAssetLoader,
    private val renderDispatcher: CoroutineDispatcher,
    private val clipLibraryProvider: ClipLibraryProvider? = null,
) : ModelAssetManager {
    private class Slot {
        @Volatile
        var asset: ModelAsset? = null

        @Volatile
        var state: AssetLoadState = AssetLoadState.NOT_LOADED

        @Volatile
        var activeToken: Long = 0L

        @Volatile
        var activeJob: Job? = null
    }

    private val scope = CoroutineScope(SupervisorJob() + renderDispatcher)
    private val slots = ConcurrentHashMap<String, Slot>()
    private val generationCounter = AtomicLong(0L)
    private val tokenCounter = AtomicLong(0L)

    @Volatile
    private var closed = false

    override fun get(modelId: String): ModelAsset? {
        if (closed) return null
        val descriptor = descriptors.get(modelId) ?: return null
        val slot = slots.computeIfAbsent(modelId) { Slot() }
        if (slot.state == AssetLoadState.NOT_LOADED) {
            startLoad(descriptor, slot)
        }
        return slot.asset
    }

    override fun stateOf(modelId: String): AssetLoadState =
        slots[modelId]?.state ?: AssetLoadState.NOT_LOADED

    override fun preload(modelId: String) {
        if (closed) return
        val descriptor = descriptors.get(modelId) ?: return
        val slot = slots.computeIfAbsent(modelId) { Slot() }
        if (slot.state == AssetLoadState.NOT_LOADED || slot.state == AssetLoadState.FAILED) {
            startLoad(descriptor, slot)
        }
    }

    override fun invalidate(modelId: String) {
        if (closed) return
        val slot = slots[modelId] ?: return
        val descriptor = descriptors.get(modelId)
        if (descriptor == null) {
            synchronized(slot) {
                slot.activeJob?.cancel()
                slot.activeJob = null
                slot.activeToken = tokenCounter.incrementAndGet()
                val old = slot.asset
                slot.asset = null
                slot.state = AssetLoadState.NOT_LOADED
                old?.close()
                slots.remove(modelId, slot)
            }
            return
        }
        synchronized(slot) {
            slot.activeJob?.cancel()
            slot.activeJob = null
            slot.activeToken = tokenCounter.incrementAndGet()
            // Keep the previous asset visible while the refreshed generation loads; if it fails or
            // gets invalidated again, the old asset is cleanly released on replacement/close.
            slot.state = AssetLoadState.NOT_LOADED
        }
        startLoad(descriptor, slot)
    }

    override fun reloadAll() {
        if (closed) return
        clipLibraryProvider?.invalidateAll()
        val existingKeys = slots.keys.toList()
        for (id in existingKeys) {
            invalidate(id)
        }
    }

    override fun close() {
        if (closed) return
        closed = true
        scope.cancel()
        val snapshot = slots.values.toList()
        slots.clear()
        for (slot in snapshot) {
            synchronized(slot) {
                slot.activeJob?.cancel()
                slot.activeJob = null
                slot.asset?.close()
                slot.asset = null
                slot.state = AssetLoadState.NOT_LOADED
            }
        }
    }

    private fun startLoad(descriptor: ModelDescriptor, slot: Slot) {
        val token: Long
        val generation: Long
        synchronized(slot) {
            if (closed) return
            if (slot.state == AssetLoadState.LOADING || slot.state == AssetLoadState.READY) return
            token = tokenCounter.incrementAndGet()
            generation = generationCounter.incrementAndGet()
            slot.activeToken = token
            slot.state = AssetLoadState.LOADING
        }

        val job = scope.launch {
            try {
                val loaded = loader.loadAsset(descriptor, generation, clipLibraryProvider)
                val accepted = synchronized(slot) {
                    if (closed || slot.activeToken != token) {
                        false
                    } else {
                        val previous = slot.asset
                        slot.asset = loaded
                        slot.state = AssetLoadState.READY
                        slot.activeJob = null
                        previous?.close()
                        true
                    }
                }
                if (accepted) {
                    LOGGER.info(
                        "glbrender: model asset ready for {} gen={} ({} nodes, {} clips)",
                        descriptor.id, loaded.generation, loaded.scene.nodes.size, loaded.clips.size,
                    )
                } else {
                    loaded.close()
                }
            } catch (error: Throwable) {
                if (error is kotlinx.coroutines.CancellationException) throw error
                synchronized(slot) {
                    if (slot.activeToken == token) {
                        val previous = slot.asset
                        slot.asset = null
                        slot.state = AssetLoadState.FAILED
                        slot.activeJob = null
                        previous?.close()
                    }
                }
                LOGGER.error(
                    "glbrender: could not load model asset {} ({})",
                    descriptor.id, descriptor.source.debugName, error,
                )
            }
        }
        synchronized(slot) {
            if (slot.activeToken == token) {
                slot.activeJob = job
            }
        }
    }

    private companion object {
        val LOGGER = LoggerFactory.getLogger(DefaultModelAssetManager::class.java)
    }
}
