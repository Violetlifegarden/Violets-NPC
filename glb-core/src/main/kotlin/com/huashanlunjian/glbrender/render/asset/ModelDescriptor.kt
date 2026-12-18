package com.huashanlunjian.glbrender.render.asset

import org.slf4j.LoggerFactory
import top.fifthlight.blazerod.model.loader.LoadContext
import top.fifthlight.blazerod.model.loader.LoadResult
import top.fifthlight.blazerod.model.loader.ModelFileLoader
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.extension
import kotlin.io.path.inputStream

/** Default placement transform applied to a model before per-instance overrides. */
data class ModelPlacement(
    val scale: Float = 1.0f,
    val yawOffset: Float = 0.0f,
    val groundOffsetY: Float = 0.0f,
)

/**
 * Extensible model byte/file source abstraction.
 * Keeps [ModelAssetLoader] agnostic of where bytes originate (local filesystem today; resource packs
 * or mod-provided streams later) while staying free of Minecraft types.
 */
interface ModelSource {
    val debugName: String
    val extension: String

    /** Reads up to [maxBytes] from the head of the asset for format probing. */
    fun readHeader(maxBytes: Int): ByteArray

    /** Parses the full asset through the selected [ModelFileLoader]. */
    fun loadWith(loader: ModelFileLoader): LoadResult
}

/** Local filesystem [ModelSource] backed by a [Path]. */
data class FileModelSource(val path: Path) : ModelSource {
    override val debugName: String
        get() = path.toString()

    override val extension: String
        get() = path.extension.lowercase()

    override fun readHeader(maxBytes: Int): ByteArray =
        path.inputStream().use { it.readNBytes(maxBytes) }

    override fun loadWith(loader: ModelFileLoader): LoadResult {
        val parent = path.toAbsolutePath().parent
        val context = if (parent != null) LoadContext.File(parent) else LoadContext.Empty
        return loader.load(path, context)
    }

    fun exists(): Boolean = Files.isRegularFile(path)
}

/** Policy governing which animation clips a loaded [ModelAsset] binds. */
sealed interface ClipBindingPolicy {
    /**
     * All-own-first: binds every clip carried by the model itself; only when none binds any bone
     * on the rig does it borrow and retarget clips from [ClipLibraryProvider] using [libraryId].
     */
    data class OwnOrLibrary(val libraryId: String? = null) : ClipBindingPolicy

    /** Model clips take precedence by name; borrow all other clips from the shared library. */
    data class OwnAndLibrary(val libraryId: String? = null) : ClipBindingPolicy

    /** Binds only clips shipped by the model itself; never borrows from an external clip library. */
    data object OwnOnly : ClipBindingPolicy

    /** Ignores the model's own clips and binds/retargets clips from an explicit external [source]. */
    data class ExplicitSource(val source: ModelSource) : ClipBindingPolicy
}

/**
 * Pure metadata describing one registered 3D model. Safe on both dedicated server and client because
 * it carries zero GL or rendering state.
 */
data class ModelDescriptor(
    val id: String,
    val source: ModelSource,
    val placement: ModelPlacement = ModelPlacement(),
    val clipPolicy: ClipBindingPolicy = ClipBindingPolicy.OwnOrLibrary(),
)

/** Ordered registry of [ModelDescriptor] entries, keyed by model id. */
interface ModelDescriptorRegistry {
    /** Fallback model id when a consumer does not specify one (the first registered id). */
    val defaultId: String?

    fun register(descriptor: ModelDescriptor)
    fun get(id: String): ModelDescriptor?
    fun ids(): List<String>
    fun clear()
}

/**
 * Insertion-ordered [ModelDescriptorRegistry].
 * Preserves registration order (which editors use when cycling through models).
 */
class DefaultModelDescriptorRegistry : ModelDescriptorRegistry {
    private val descriptors = LinkedHashMap<String, ModelDescriptor>()

    @Volatile
    override var defaultId: String? = null
        private set

    @Synchronized
    override fun register(descriptor: ModelDescriptor) {
        val previous = descriptors.put(descriptor.id, descriptor)
        if (previous != null) {
            LOGGER.warn("glbrender: model id {} registered twice, overriding", descriptor.id)
        }
        if (defaultId == null) {
            defaultId = descriptor.id
        }
    }

    @Synchronized
    override fun get(id: String): ModelDescriptor? = descriptors[id]

    @Synchronized
    override fun ids(): List<String> = descriptors.keys.toList()

    @Synchronized
    override fun clear() {
        descriptors.clear()
        defaultId = null
    }

    private companion object {
        val LOGGER = LoggerFactory.getLogger(DefaultModelDescriptorRegistry::class.java)
    }
}
