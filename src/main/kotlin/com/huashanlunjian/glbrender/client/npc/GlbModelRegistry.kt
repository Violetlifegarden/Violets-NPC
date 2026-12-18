package com.huashanlunjian.glbrender.client.npc

import com.huashanlunjian.glbrender.client.GlbClipLibrary
import com.huashanlunjian.glbrender.client.render.MinecraftGlbRenderHost
import com.huashanlunjian.glbrender.npc.GlbModels
import com.huashanlunjian.glbrender.render.asset.DefaultModelAssetManager
import com.huashanlunjian.glbrender.render.asset.ModelAsset
import com.huashanlunjian.glbrender.render.asset.ModelAssetManager
import com.huashanlunjian.glbrender.render.pose.AnimationTable
import com.huashanlunjian.glbrender.render.pose.AnimationTables
import top.fifthlight.blazerod.render.api.animation.AnimationItem
import top.fifthlight.blazerod.render.api.resource.RenderScene

/**
 * Thin client-side facade over the R2 [ModelAssetManager] backed by the common [GlbModels] registry.
 * Retains compatibility accessors (`sceneFor`, `clipsFor`) for existing UI/editor screens while
 * delegating async loading, RefCount ownership, and hot-reload invalidation to `:glb-core`.
 */
object GlbModelRegistry {
    val assetManager: ModelAssetManager = DefaultModelAssetManager(
        descriptors = GlbModels.registry,
        loader = MinecraftGlbRenderHost.assetLoader,
        renderDispatcher = MinecraftGlbRenderHost.renderDispatcher,
        clipLibraryProvider = GlbClipLibrary,
    )

    /** Stock humanoid locomotion/life-state table shared across NPCs. */
    val animationTable: AnimationTable
        get() = AnimationTables.DEFAULT_HUMANOID

    fun assetFor(id: String): ModelAsset? = assetManager.get(id)

    fun sceneFor(id: String): RenderScene? = assetManager.get(id)?.scene

    fun clipsFor(id: String): List<AnimationItem>? = assetManager.get(id)?.clips?.all

    /** Hot-reloads a single model id safely (in-flight handles swap automatically on the next frame). */
    fun invalidate(id: String) = assetManager.invalidate(id)

    /** Hot-reloads every cached model asset and clears the shared clip library cache. */
    fun reloadAll() = assetManager.reloadAll()
}
