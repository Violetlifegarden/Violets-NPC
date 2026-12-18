package com.huashanlunjian.glbrender.client

import com.huashanlunjian.glbrender.client.render.MinecraftGlbRenderHost
import com.huashanlunjian.glbrender.render.asset.CachingClipLibraryProvider
import com.huashanlunjian.glbrender.render.asset.ClipLibrary
import com.huashanlunjian.glbrender.render.asset.ClipLibraryProvider
import com.huashanlunjian.glbrender.render.asset.FileModelSource
import com.huashanlunjian.glbrender.render.asset.ModelSource
import com.mojang.logging.LogUtils
import net.neoforged.fml.loading.FMLPaths
import java.nio.file.Path

/**
 * Local filesystem [ClipLibraryProvider] supplying the shared Mixamo clip library (default `models/arms.glb`,
 * overridable via `-Dglbrender.clipLibrary=<path|none>`). Delegates parsing and caching to R2's
 * [CachingClipLibraryProvider].
 */
object GlbClipLibrary : ClipLibraryProvider {
    private val LOGGER = LogUtils.getLogger()

    private val delegate = CachingClipLibraryProvider(MinecraftGlbRenderHost.assetLoader) { libraryId ->
        resolveSource(libraryId)
    }

    override suspend fun load(libraryId: String?): ClipLibrary? = delegate.load(libraryId)

    override fun invalidate(libraryId: String?) = delegate.invalidate(libraryId)

    override fun invalidateAll() = delegate.invalidateAll()

    /**
     * `-Dglbrender.clipLibrary=<path>` selects the default file, accepting `none` to switch borrowing off;
     * without the property the default is `models/arms.glb` under the game directory.
     */
    fun path(): Path? = resolvePath(null)

    private fun resolveSource(libraryId: String?): ModelSource? =
        resolvePath(libraryId)?.let(::FileModelSource)

    private fun resolvePath(libraryId: String?): Path? {
        val gameDir = FMLPaths.GAMEDIR.get()
        val configured = libraryId?.takeIf { it.isNotBlank() }
            ?: System.getProperty("glbrender.clipLibrary")?.takeIf { it.isNotBlank() }
            ?: return gameDir.resolve("models").resolve("arms.glb").takeIf { it.toFile().isFile }
        if (configured.equals("none", ignoreCase = true)) return null
        val given = Path.of(configured)
        return sequenceOf(given, gameDir.resolve(configured), gameDir.resolve("models").resolve(configured))
            .firstOrNull { it.toFile().isFile }
            ?: run {
                LOGGER.warn("glbrender: clip library {} not found under {}", configured, gameDir)
                null
            }
    }
}
