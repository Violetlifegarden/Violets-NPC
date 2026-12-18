package com.huashanlunjian.glbrender.render.asset

import org.slf4j.LoggerFactory
import top.fifthlight.blazerod.model.Scene
import top.fifthlight.blazerod.model.animation.Animation
import top.fifthlight.blazerod.render.api.animation.AnimationItem
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

/** Read-only collection of animations already bound to a specific [ModelAsset]'s scene. */
interface ModelClipSet {
    val all: List<AnimationItem>
    val names: List<String>
    val isEmpty: Boolean
        get() = all.isEmpty()
    val size: Int
        get() = all.size

    /** Exact case-insensitive lookup by clip name. */
    fun findExact(name: String): AnimationItem?

    /**
     * Resolves the first clip whose name contains one of [keywords] (lowercase fragments).
     * When [fallbackToFirst] is true, returns the first clip if no keyword matched.
     */
    fun findFirstMatching(keywords: List<String>, fallbackToFirst: Boolean): AnimationItem?

    companion object {
        val EMPTY: ModelClipSet = DefaultModelClipSet(emptyList())
    }
}

class DefaultModelClipSet(
    override val all: List<AnimationItem>,
) : ModelClipSet {
    override val names: List<String> = all.mapNotNull { it.name }

    private val lowerNames: List<String> = all.map { (it.name ?: "").lowercase(Locale.ROOT) }

    private val byLowerName: Map<String, AnimationItem> = buildMap(all.size) {
        for (i in all.indices) {
            val key = lowerNames[i]
            if (key.isNotEmpty()) putIfAbsent(key, all[i])
        }
    }

    override fun findExact(name: String): AnimationItem? {
        if (name.isEmpty()) return null
        return byLowerName[name.lowercase(Locale.ROOT)]
    }

    override fun findFirstMatching(keywords: List<String>, fallbackToFirst: Boolean): AnimationItem? {
        for (rawKey in keywords) {
            val key = rawKey.lowercase(Locale.ROOT)
            for (i in all.indices) {
                if (lowerNames[i].contains(key)) return all[i]
            }
        }
        return if (fallbackToFirst) all.firstOrNull() else null
    }
}

/** Raw parsed animation library plus the source rig [Scene] used for retargeting. */
data class ClipLibrary(
    val animations: List<Animation>,
    val sourceScene: Scene,
    val debugName: String,
)

/** Supplies shared clip libraries for models whose [ClipBindingPolicy] allows borrowing. */
interface ClipLibraryProvider {
    suspend fun load(libraryId: String? = null): ClipLibrary?
    fun invalidate(libraryId: String? = null)
    fun invalidateAll()
}

/**
 * Caching [ClipLibraryProvider] backed by a caller-supplied `(libraryId) -> ModelSource?` resolver
 * and a [ModelAssetLoader] for parsing.
 */
class CachingClipLibraryProvider(
    private val loader: ModelAssetLoader,
    private val sourceResolver: (libraryId: String?) -> ModelSource?,
) : ClipLibraryProvider {
    private val cache = ConcurrentHashMap<String, ClipLibrary>()

    override suspend fun load(libraryId: String?): ClipLibrary? {
        val cacheKey = libraryId ?: DEFAULT_KEY
        cache[cacheKey]?.let { return it }
        val source = sourceResolver(libraryId) ?: return null
        val loaded = try {
            loader.parseSource(source)
        } catch (error: Throwable) {
            LOGGER.warn("glbrender: could not read clip library {}", source.debugName, error)
            return null
        }
        val model = loaded.model
        if (model == null) {
            LOGGER.warn("glbrender: clip library {} has no model, cannot retarget its clips", source.debugName)
            return null
        }
        val sourceScene = model.defaultScene ?: model.scenes.firstOrNull() ?: return null
        val animations = loaded.animations.orEmpty()
        LOGGER.info("glbrender: loaded {} clip(s) from library {}", animations.size, source.debugName)
        return ClipLibrary(animations, sourceScene, source.debugName).also { cache[cacheKey] = it }
    }

    override fun invalidate(libraryId: String?) {
        cache.remove(libraryId ?: DEFAULT_KEY)
    }

    override fun invalidateAll() {
        cache.clear()
    }

    private companion object {
        const val DEFAULT_KEY = "<default>"
        val LOGGER = LoggerFactory.getLogger(CachingClipLibraryProvider::class.java)
    }
}
