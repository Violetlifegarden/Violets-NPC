package com.huashanlunjian.glbrender.npc

import com.google.gson.Gson
import com.huashanlunjian.glbrender.render.asset.DefaultModelDescriptorRegistry
import com.huashanlunjian.glbrender.render.asset.ModelDescriptorRegistry
import com.mojang.logging.LogUtils
import net.neoforged.fml.loading.FMLPaths
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files
import java.nio.file.InvalidPathException
import java.nio.file.Path
import kotlin.io.path.extension
import kotlin.io.path.name
import kotlin.io.path.nameWithoutExtension

/** Startup-only NPC catalog. The server validates IDs against it; the client resolves them to local assets. */
object GlbModels {
    private val LOGGER = LogUtils.getLogger()
    private val GSON = Gson()
    private val descriptors = LinkedHashMap<String, GlbModelDescriptor>()
    private var demoId: String? = null

    /** The client asset manager holds this instance, so update it in place. */
    val registry: ModelDescriptorRegistry = DefaultModelDescriptorRegistry()
    val defaultId: String? get() = registry.defaultId

    fun register(descriptor: GlbModelDescriptor) {
        descriptors[descriptor.id] = descriptor
        registry.register(descriptor.toCoreDescriptor())
    }

    fun descriptor(id: String): GlbModelDescriptor? = descriptors[id]
    fun ids(): List<String> = descriptors.keys.toList()

    /** Use the demo for missing or failed assets, without changing the NPC's saved/synced choice. */
    internal fun renderId(requested: String, failed: (String) -> Boolean): String? {
        val id = requested.ifEmpty { defaultId }
        if (id != null && id in descriptors && !failed(id)) return id
        return demoId?.takeUnless(failed) ?: defaultId?.takeUnless(failed)
    }

    fun load() = load(FMLPaths.GAMEDIR.get(), FMLPaths.CONFIGDIR.get())

    internal fun load(gameDir: Path, configDir: Path) {
        descriptors.clear()
        registry.clear()
        demoId = null
        val models = gameDir.resolve("models")
        val configs = configDir.resolve("glbrender/models")
        val demo = BundledNpcModel.install(models, configs)
        val example = loadFromConfig(gameDir, configs)
        val usedPaths = descriptors.values.mapTo(mutableSetOf()) { it.modelPath.key() }

        // Explicit descriptors can intentionally share an asset. Automatic entries must not create aliases.
        fun addIfFree(model: GlbModelDescriptor) {
            val key = model.modelPath.key()
            if (model.id in descriptors || key in usedPaths || !usable(model.modelPath)) return
            register(model)
            usedPaths.add(key)
        }

        if (descriptors.isEmpty()) {
            legacyLuka(gameDir)?.let(::addIfFree)
            val legacy = gameDir.resolve("cesium.glb")
            if (!Files.isRegularFile(models.resolve("cesium.glb")) && Files.isRegularFile(legacy)) {
                addIfFree(GlbModelDescriptor("cesium", legacy))
            }
        }
        example?.let(::addIfFree)
        for (path in files(models, "glb")) {
            val id = path.nameWithoutExtension
            if (id.isNotBlank()) addIfFree(GlbModelDescriptor(id, path))
        }

        // A user may own the ID "cesium", the demo filename, or both. Never replace their registration.
        if (demo != null) {
            val demoKey = demo.key()
            val existing = descriptors.values.firstOrNull { it.modelPath.key() == demoKey }
            if (existing != null) {
                demoId = existing.id
            } else {
                var id = "cesium"
                var suffix = 1
                while (id in descriptors) id = "cesium_demo${suffix++}"
                register(GlbModelDescriptor(id, demo))
                demoId = id
            }
        }
        if (descriptors.isEmpty()) LOGGER.error("glbrender: no usable NPC models found under {}", models)
        LOGGER.info("glbrender: {} npc model(s) registered: {} (default={}, demo={})", descriptors.size, ids(), defaultId, demoId)
    }

    /** User JSON in filename order wins over the generated example and all loose files. */
    private fun loadFromConfig(gameDir: Path, configs: Path): GlbModelDescriptor? {
        var example: GlbModelDescriptor? = null
        for (path in files(configs, "json")) {
            try {
                val info = Files.newBufferedReader(path).use { reader ->
                    requireNotNull(GSON.fromJson(reader, GlbModelInfo::class.java)) { "Empty JSON" }
                }
                val descriptor = info.decorate(path.name, gameDir)
                if (BundledNpcModel.isExample(path)) {
                    example = descriptor
                } else if (usable(descriptor.modelPath)) {
                    register(descriptor)
                }
            } catch (error: Exception) {
                LOGGER.warn("glbrender: skipping model config {}: {}", path, error.message)
            }
        }
        return example
    }

    private fun files(dir: Path, extension: String): List<Path> = try {
        Files.list(dir).use { paths ->
            paths.filter { it.extension.equals(extension, ignoreCase = true) && Files.isRegularFile(it) }
                .sorted(compareBy { it.name }).toList()
        }
    } catch (error: Exception) {
        LOGGER.warn("glbrender: could not scan {}: {}", dir, error.message)
        emptyList()
    }

    private fun Path.key(): Path = toAbsolutePath().normalize()

    /** Reject corrupt/truncated GLB containers cheaply; full decoding stays on the asynchronous client loader. */
    private fun usable(path: Path): Boolean = try {
        require(Files.isRegularFile(path) && Files.isReadable(path)) { "Missing or unreadable file" }
        if (path.extension.equals("glb", ignoreCase = true)) {
            val header = Files.newInputStream(path).use { ByteBuffer.wrap(it.readNBytes(20)).order(ByteOrder.LITTLE_ENDIAN) }
            val size = Files.size(path)
            require(header.remaining() == 20 && header.int == 0x46546C67 && header.int == 2) { "Invalid GLB 2.0 header" }
            val declaredSize = header.int.toUInt().toLong()
            val jsonLength = header.int.toUInt().toLong()
            require(declaredSize == size) { "GLB file length does not match its header" }
            require(jsonLength in 1..(size - 20) && header.int == 0x4E4F534A) { "Invalid GLB JSON chunk" }
        }
        true
    } catch (error: Exception) {
        LOGGER.warn("glbrender: skipping model {}: {}", path, error.message)
        false
    }

    /** Preserve the original no-config default, including the development JVM overrides. */
    private fun legacyLuka(gameDir: Path): GlbModelDescriptor? {
        val configured = System.getProperty("glbrender.npcModel")?.takeIf { it.isNotBlank() }
        val models = gameDir.resolve("models")
        val path = if (configured == null) {
            listOf(models.resolve("luka.glb"), gameDir.resolve("luka.glb")).firstOrNull { Files.isRegularFile(it) }
        } else try {
            listOf(Path.of(configured), gameDir.resolve(configured), models.resolve(configured))
                .firstOrNull { Files.isRegularFile(it) }
                .also { if (it == null) LOGGER.warn("glbrender: -Dglbrender.npcModel={} not found", configured) }
        } catch (error: InvalidPathException) {
            LOGGER.warn("glbrender: ignoring invalid -Dglbrender.npcModel: {}", error.reason)
            null
        }
        if (path == null) return null
        return GlbModelDescriptor(
            id = "luka",
            modelPath = path,
            scale = System.getProperty("glbrender.npc.scale")?.toFloatOrNull()?.takeIf { it.isFinite() } ?: 1.0f,
            yawOffset = System.getProperty("glbrender.npc.yawOffset")?.toFloatOrNull()?.takeIf { it.isFinite() } ?: 0.0f,
        )
    }
}
