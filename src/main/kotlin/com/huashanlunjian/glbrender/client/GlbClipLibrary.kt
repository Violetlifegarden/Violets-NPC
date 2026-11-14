package com.huashanlunjian.glbrender.client

import com.mojang.logging.LogUtils
import net.neoforged.fml.loading.FMLPaths
import top.fifthlight.blazerod.model.Scene
import top.fifthlight.blazerod.model.animation.Animation
import top.fifthlight.blazerod.model.loader.LoadResult
import java.nio.file.Path

/**
 * The clip library that a rig without animations of its own borrows from.
 *
 * Every motion this project authors is baked onto arms.glb, one Mixamo skeleton, and a Mixamo clip transfers onto
 * any rig whose bones carry standard names. That is what makes a Blender-exported MMD model — an asset that ships
 * zero clips — playable without re-baking the whole action set per model.
 */
object GlbClipLibrary {
    private val LOGGER = LogUtils.getLogger()

    /** The library's clips, plus the rig they were authored on, which is what a retarget reads. */
    class Library(val animations: List<Animation>, val source: Scene)

    @Volatile
    private var cached: Library? = null

    /**
     * Reads the library with the caller's own file loader, or returns null when there is nothing to borrow.
     *
     * Parsed once: every clip-less model in the registry asks, and arms.glb is big enough that re-reading it per
     * model would dominate the load. Two models resolving at the same time may both parse; the second result is
     * discarded, so the cost is bounded at one extra read.
     */
    suspend fun load(parse: suspend (Path) -> LoadResult): Library? {
        cached?.let { return it }
        val path = path() ?: return null
        val loaded = try {
            parse(path)
        } catch (error: Throwable) {
            LOGGER.warn("glbrender: could not read clip library {}", path, error)
            return null
        }
        val model = loaded.model
        if (model == null) {
            LOGGER.warn("glbrender: clip library {} has no model, cannot retarget its clips", path.fileName)
            return null
        }
        LOGGER.info("glbrender: borrowing {} clip(s) from {}", loaded.animations?.size ?: 0, path.fileName)
        return Library(loaded.animations ?: emptyList(), model.defaultScene ?: model.scenes.first())
            .also { cached = it }
    }

    /**
     * `-Dglbrender.clipLibrary=<path>` selects the file, accepting `none` to switch borrowing off; without the
     * property the default is models/arms.glb under the game directory.
     */
    fun path(): Path? {
        val gameDir = FMLPaths.GAMEDIR.get()
        val configured = System.getProperty("glbrender.clipLibrary")?.takeIf { it.isNotBlank() }
            ?: return gameDir.resolve("models").resolve("arms.glb").takeIf { it.toFile().isFile }
        if (configured.equals("none", ignoreCase = true)) return null
        val given = Path.of(configured)
        return sequenceOf(given, gameDir.resolve(configured), gameDir.resolve("models").resolve(configured))
            .firstOrNull { it.toFile().isFile }
            ?: run {
                LOGGER.warn("glbrender: -Dglbrender.clipLibrary={} not found under {}", configured, gameDir)
                null
            }
    }
}
