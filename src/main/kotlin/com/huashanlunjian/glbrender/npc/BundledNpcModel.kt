package com.huashanlunjian.glbrender.npc

import com.mojang.logging.LogUtils
import java.nio.file.FileAlreadyExistsException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardOpenOption.CREATE_NEW

/** Installs editable copies, never replacing a user's model or configuration. */
internal object BundledNpcModel {
    private val LOGGER = LogUtils.getLogger()
    private const val ASSETS = "/assets/glbrender/defaults/"
    private val template by lazy { resource("cesium.json") }

    /** An untouched example should not displace the first configured model on an existing installation. */
    fun isExample(file: Path): Boolean {
        if (file.fileName.toString() != "cesium.json") return false
        return matches(file, template ?: return false)
    }

    private fun matches(file: Path, expected: ByteArray): Boolean =
        Files.isRegularFile(file) && Files.size(file) == expected.size.toLong() &&
            Files.newInputStream(file).use { it.readNBytes(expected.size).contentEquals(expected) }

    /** The returned path always points to the original demo, even if the editable copy was replaced. */
    fun install(models: Path, configs: Path): Path? {
        for (dir in listOf(models, configs)) {
            try {
                if (!Files.isDirectory(dir)) {
                    Files.createDirectories(dir)
                    LOGGER.info("glbrender: created {}", dir)
                }
            } catch (error: Exception) {
                LOGGER.warn("glbrender: could not create {}: {}", dir, error.message)
            }
        }

        val bytes = resource("cesium.glb") ?: return null
        val target = models.resolve("cesium.glb")
        val legacy = models.resolveSibling("cesium.glb")
        // The old lookup also accepted a file directly in the game directory. Don't shadow it on upgrade.
        val path = if (!Files.exists(target) && Files.isRegularFile(legacy)) legacy else target
        if (path == target) writeMissing(target, bytes)
        try {
            if (matches(path, bytes)) {
                if (path == target) template?.let { writeMissing(configs.resolve("cesium.json"), it) }
                return path
            }
        } catch (error: Exception) {
            LOGGER.warn("glbrender: could not check {}: {}", path, error.message)
        }

        // The loader needs a real path. Don't repair a damaged or customized file in place.
        return try {
            val copy = Files.createTempFile("glbrender-cesium-", ".glb")
            copy.toFile().deleteOnExit()
            Files.write(copy, bytes)
            LOGGER.warn("glbrender: {} is unavailable or customized; using a temporary demo copy", path)
            copy
        } catch (error: Exception) {
            LOGGER.error("glbrender: could not make the bundled NPC demo available", error)
            null
        }
    }

    private fun resource(name: String): ByteArray? = try {
        checkNotNull(javaClass.getResourceAsStream(ASSETS + name)) { "Missing bundled resource $name" }
            .use { it.readBytes() }
    } catch (error: Exception) {
        LOGGER.error("glbrender: could not read bundled {}", name, error)
        null
    }

    private fun writeMissing(path: Path, bytes: ByteArray) {
        try {
            Files.write(path, bytes, CREATE_NEW)
            LOGGER.info("glbrender: installed {}", path)
        } catch (_: FileAlreadyExistsException) {
            // CREATE_NEW also protects an existing symlink and competing startup attempts.
        } catch (error: Exception) {
            LOGGER.warn("glbrender: could not install {}: {}", path, error.message)
        }
    }
}
