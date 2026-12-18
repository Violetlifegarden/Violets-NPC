package com.huashanlunjian.glbrender.tools

import com.huashanlunjian.glbrender.npc.script.PerformanceScript
import com.huashanlunjian.glbrender.npc.script.PerformanceScripts
import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.nio.channels.OverlappingFileLockException
import java.nio.charset.CodingErrorAction
import java.nio.charset.StandardCharsets.UTF_8
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.nio.file.StandardOpenOption.CREATE
import java.nio.file.StandardOpenOption.TRUNCATE_EXISTING
import java.nio.file.StandardOpenOption.WRITE
import java.security.MessageDigest
import java.util.Locale

@Serializable
data class SceneSpec(val source: String, val parts: List<String>, val entries: List<String>, val actors: List<String>)

data class SceneBundle(
    val show: String,
    val parts: List<String>,
    val definition: SceneSpec,
    val path: Path,
    val sha256: String,
    val version: String,
    val repository: Path,
    val performance: PerformanceScript? = null,
)

@Serializable
private data class SceneManifest(val shows: Map<String, SceneSpec>)

@Serializable
private data class SceneOwner(
    val tool: String,
    val target: String,
    val show: String,
    val sha256: String,
    val previousSha256: String?,
)

object SceneArtifacts {
    private val id = Regex("[A-Za-z0-9][A-Za-z0-9_-]*")
    private val hash = Regex("[0-9a-f]{64}")
    private const val ownerId = "glbrender.scene.v1"
    private const val activeName = "scene.active.js"
    private const val ownerName = ".scene-owner.json"
    private const val previousName = "scene.previous.js.bak"

    fun build(
        root: Path,
        show: String,
        part: String? = null,
        rehearsal: Boolean = true,
        castMode: String = "named",
    ): SceneBundle {
        require(id.matches(show)) { "Unsafe show id: $show" }
        require(castMode == "named" || castMode == "nearby") { "Unknown cast mode: $castMode" }
        val repository = root.toAbsolutePath().normalize()
        directory(repository)
        val examples = repository.resolve("examples")
        val manifest = Json.decodeFromString<SceneManifest>(text(examples.resolve("scenes.json")))
        val folder = examples.resolve("performances").resolve(show)
        if (PerformanceScripts.isPackage(folder)) {
            require(show !in manifest.shows) { "Ambiguous show registered as both a script and a performance: $show" }
            directory(folder)
            val performance = PerformanceScripts.read(folder, part, rehearsal, castMode)
            val spec = SceneSpec("examples/performances/$show/${PerformanceScripts.MANIFEST}",
                performance.parts, performance.entries, performance.actors)
            return writeBundle(repository, show, performance.selected, rehearsal, castMode, spec,
                performance.version, performance.program.asScript().toByteArray(UTF_8), performance)
        }
        val definition = requireNotNull(manifest.shows[show]) { "Unregistered show: $show" }
        val parts = PerformanceScripts.selectParts(show, definition.parts, definition.entries, part)
        require(definition.actors.size == 2 && definition.actors.none(String::isBlank) &&
            definition.actors.distinct().size == definition.actors.size) { "A scene requires two distinct actors: $show" }
        val source = definition.source
        require(source.startsWith("examples/") && '\\' !in source &&
            source.split('/').none { it.isEmpty() || it == "." || it == ".." }) {
            "Source must be a repository-relative file inside examples: $source"
        }
        val relative = Path.of(source)
        require(!relative.isAbsolute) { "Source must be repository-relative: $source" }
        val sourcePath = repository.resolve(relative).normalize()
        require(sourcePath.startsWith(examples)) { "Source escapes examples: $source" }
        val common = text(examples.resolve("scripts/shared/scene.js"))
        require(sourcePath.toRealPath().startsWith(examples.toRealPath())) { "Source escapes examples: $source" }
        val script = text(sourcePath)
        val config = buildJsonObject {
            put("show", show)
            put("parts", JsonArray(parts.map(::JsonPrimitive)))
            put("rehearsal", rehearsal)
            put("castMode", castMode)
        }
        val version = PerformanceScripts.fingerprint(listOf(common, script, config.toString(), Json.encodeToString(definition)))
        val entry = JsonObject(config + ("version" to JsonPrimitive(version)))
        val bytes = (common + "var SCENE_ENTRY = $entry;\n" + script +
            "Scene.install(sceneShow, SCENE_ENTRY);\n").toByteArray(UTF_8)
        return writeBundle(repository, show, parts, rehearsal, castMode, definition, version, bytes)
    }

    private fun writeBundle(
        repository: Path, show: String, parts: List<String>, rehearsal: Boolean, castMode: String,
        definition: SceneSpec, version: String, bytes: ByteArray, performance: PerformanceScript? = null,
    ): SceneBundle {
        val mode = if (rehearsal) "rehearsal" else "performance"
        val selection = parts.joinToString("+").let {
            if (performance == null || it.length <= 100) it else "parts-${sha256(it.toByteArray()).take(16)}"
        }
        val output = repository.resolve("build/scenes/$show/$selection--$mode--$castMode/scene.js")
        directory(output.parent, create = true)
        if (optionalBytes(output)?.contentEquals(bytes) != true) atomicWrite(output, bytes)
        return SceneBundle(show, parts.toList(), definition, output, sha256(bytes), version, repository, performance)
    }

    fun deploy(bundle: SceneBundle, target: Path, proof: Path): Path {
        require(target.toString().isNotBlank()) { "An explicit scene target directory is required" }
        require(id.matches(bundle.show) && hash.matches(bundle.sha256)) { "Invalid scene bundle: ${bundle.path}" }
        val bytes = checkedBundle(bundle, proof)
        val destination = target.toAbsolutePath().normalize()
        return withDeploymentLock(destination) { deployLocked(bundle, destination, proof, bytes) }
    }

    internal fun <T> withDeploymentLock(target: Path, action: () -> T): T {
        require(target.toString().isNotBlank()) { "An explicit scene target directory is required" }
        val destination = target.toAbsolutePath().normalize()
        directory(destination, allowMissing = true)
        val key = if (destination.fileSystem.separator == "\\") destination.toString().lowercase(Locale.ROOT)
            else destination.toString()
        val temporary = Path.of(System.getProperty("java.io.tmpdir")).toAbsolutePath().normalize()
        directory(temporary)
        val lockPath = temporary.resolve("glbrender-scene-deploy-${sha256(key.toByteArray(UTF_8))}.lock")
        require(!lockPath.startsWith(destination)) { "Scene target cannot contain its deployment lock: $destination" }
        require(!Files.isSymbolicLink(lockPath) &&
            (!Files.exists(lockPath, NOFOLLOW_LINKS) || Files.isRegularFile(lockPath, NOFOLLOW_LINKS))) {
            "Expected a regular deployment lock without symbolic links: $lockPath"
        }
        // Keep the stable lock file: deleting it could let another process lock a different inode.
        return FileChannel.open(lockPath, CREATE, WRITE, NOFOLLOW_LINKS).use { channel ->
            val lock = try {
                channel.tryLock()
            } catch (failure: OverlappingFileLockException) {
                throw IllegalStateException("Scene deployment is already in progress: $destination", failure)
            } ?: throw IllegalStateException("Scene deployment is already in progress: $destination")
            lock.use { action() }
        }
    }

    private fun deployLocked(bundle: SceneBundle, destination: Path, proof: Path, bytes: ByteArray): Path {
        directory(destination, allowMissing = true)
        val before = deploymentState(destination)
        val active = destination.resolve(activeName)
        if (before.active?.contentEquals(bytes) == true) return active
        val owner = destination.resolve(ownerName)
        val previous = destination.resolve(previousName)
        val ownerBytes = (Json.encodeToString(SceneOwner(
            ownerId, destination.toString(), bundle.show, bundle.sha256, before.active?.let(::sha256),
        )) + "\n").toByteArray(UTF_8)
        directory(destination, create = true)
        val temporary = mutableListOf<Path>()
        val changed = mutableListOf<Pair<Path, Path?>>()
        var keepRecovery = false
        fun stage(content: ByteArray): Path = temporaryFile(destination, content).also(temporary::add)
        try {
            val nextActive = stage(bytes)
            val nextOwner = stage(ownerBytes)
            val nextPrevious = before.active?.let(::stage)
            val restoreActive = before.active?.let(::stage)
            val restoreOwner = before.owner?.let(::stage)
            val restorePrevious = before.previous?.let(::stage)
            require(before.sameAs(deploymentState(destination, temporary.toSet()))) {
                "Scene directory changed during deployment: $destination"
            }
            checkedBundle(bundle, proof)
            fun replace(staged: Path, path: Path, restore: Path?) {
                atomicReplace(staged, path)
                changed.add(path to restore)
            }
            try {
                if (nextPrevious != null) replace(nextPrevious, previous, restorePrevious)
                replace(nextOwner, owner, restoreOwner)
                replace(nextActive, active, restoreActive)
                require(regularBytes(active).contentEquals(bytes)) { "Deployed scene differs from checked bundle: $active" }
                deploymentState(destination, temporary.filter { Files.exists(it, NOFOLLOW_LINKS) }.toSet())
            } catch (failure: Exception) {
                for ((path, restore) in changed.asReversed()) {
                    try {
                        if (restore != null) atomicReplace(restore, path) else {
                            regularBytes(path)
                            Files.delete(path)
                        }
                    } catch (recovery: Exception) {
                        keepRecovery = true
                        failure.addSuppressed(IllegalStateException("Recovery files retained in $destination", recovery))
                    }
                }
                throw failure
            }
        } finally {
            if (!keepRecovery) temporary.forEach { Files.deleteIfExists(it) }
        }
        return active
    }

    private fun checkedBundle(bundle: SceneBundle, proof: Path): ByteArray {
        val bytes = regularBytes(bundle.path)
        require(sha256(bytes) == bundle.sha256) { "Scene bundle was modified: ${bundle.path}" }
        val report = Json.parseToJsonElement(text(proof)) as? JsonObject
            ?: throw IllegalArgumentException("Invalid scene check proof: $proof")
        require(report["passed"] == JsonPrimitive(true)) { "Scene check did not pass: $proof" }
        require(report["sha256"] == JsonPrimitive(bundle.sha256)) { "Scene check SHA-256 mismatch: $proof" }
        require(report["show"] == JsonPrimitive(bundle.show) &&
            report["version"] == JsonPrimitive(bundle.version) &&
            report["parts"] == JsonArray(bundle.parts.map(::JsonPrimitive))) {
            "Scene check identity mismatch (show/version/parts): $proof"
        }
        return bytes
    }

    private data class DeploymentState(
        val names: List<String>,
        val active: ByteArray?,
        val owner: ByteArray?,
        val previous: ByteArray?,
    ) {
        fun sameAs(other: DeploymentState): Boolean = names == other.names &&
            sameBytes(active, other.active) && sameBytes(owner, other.owner) && sameBytes(previous, other.previous)
    }

    private fun deploymentState(target: Path, ignored: Set<Path> = emptySet()): DeploymentState {
        directory(target, allowMissing = true)
        if (!Files.exists(target, NOFOLLOW_LINKS)) return DeploymentState(emptyList(), null, null, null)
        val entries = Files.newDirectoryStream(target).use { stream -> stream.filter { it !in ignored }.toList() }
        require(entries.none(Files::isSymbolicLink)) { "Symbolic link in scene directory: $target" }
        val conflicts = entries.filter {
            PerformanceScripts.isPackage(it) ||
                (it.fileName.toString().lowercase(Locale.ROOT).endsWith(".js") && it.fileName.toString() != activeName)
        }
        require(conflicts.isEmpty()) { "Other enabled scene scripts: ${conflicts.joinToString()}" }
        val active = optionalBytes(target.resolve(activeName))
        val owner = optionalBytes(target.resolve(ownerName))
        val previous = optionalBytes(target.resolve(previousName))
        if (owner == null) {
            require(active == null && previous == null) { "Unknown scene files without ownership: $target" }
        } else {
            val state = Json.decodeFromString<SceneOwner>(decode(owner))
            require(state.tool == ownerId && state.target == target.toString() && id.matches(state.show)) {
                "Scene owner does not match target: $target"
            }
            require(active != null && hash.matches(state.sha256) && sha256(active) == state.sha256) {
                "Owned scene was modified or is missing: ${target.resolve(activeName)}"
            }
            require(if (state.previousSha256 == null) previous == null else
                previous != null && hash.matches(state.previousSha256) && sha256(previous) == state.previousSha256) {
                "Previous scene was modified or is missing: ${target.resolve(previousName)}"
            }
        }
        return DeploymentState(entries.map { it.fileName.toString() }.sorted(), active, owner, previous)
    }

    private fun directory(path: Path, allowMissing: Boolean = false, create: Boolean = false) {
        val absolute = path.toAbsolutePath().normalize()
        var current = absolute.root
        for (component in absolute) {
            current = current.resolve(component)
            if (Files.exists(current, NOFOLLOW_LINKS)) {
                require(!Files.isSymbolicLink(current) && Files.isDirectory(current, NOFOLLOW_LINKS) &&
                    current.toRealPath() == current) {
                    "Expected a directory without symbolic links or redirection: $current"
                }
            } else require(allowMissing || create) { "Directory does not exist: $current" }
        }
        if (create) {
            Files.createDirectories(absolute)
            directory(absolute)
        }
    }

    private fun optionalBytes(path: Path): ByteArray? =
        if (Files.exists(path, NOFOLLOW_LINKS)) regularBytes(path) else null

    private fun regularBytes(path: Path): ByteArray {
        val absolute = path.toAbsolutePath().normalize()
        directory(absolute.parent)
        require(!Files.isSymbolicLink(absolute) && Files.isRegularFile(absolute, NOFOLLOW_LINKS)) {
            "Expected a regular file without symbolic links: $absolute"
        }
        return Files.newInputStream(absolute, NOFOLLOW_LINKS).use { it.readBytes() }
    }

    private fun decode(bytes: ByteArray): String = UTF_8.newDecoder()
        .onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT)
        .decode(ByteBuffer.wrap(bytes)).toString().removePrefix("\uFEFF")
        .replace("\r\n", "\n").replace('\r', '\n')

    private fun text(path: Path): String = decode(regularBytes(path)).let { if (it.endsWith('\n')) it else "$it\n" }

    private fun temporaryFile(parent: Path, bytes: ByteArray): Path {
        directory(parent)
        val temporary = Files.createTempFile(parent, ".scene-", ".tmp")
        try {
            Files.write(temporary, bytes, WRITE, TRUNCATE_EXISTING, NOFOLLOW_LINKS)
            require(regularBytes(temporary).contentEquals(bytes)) { "Scene staging verification failed: $temporary" }
            return temporary
        } catch (failure: Exception) {
            Files.deleteIfExists(temporary)
            throw failure
        }
    }

    private fun atomicWrite(path: Path, bytes: ByteArray) {
        val temporary = temporaryFile(path.parent, bytes)
        try {
            atomicReplace(temporary, path)
        } finally {
            Files.deleteIfExists(temporary)
        }
    }

    private fun atomicReplace(from: Path, to: Path) {
        regularBytes(from)
        directory(to.parent)
        optionalBytes(to)
        Files.move(from, to, ATOMIC_MOVE, REPLACE_EXISTING)
    }

    private fun sameBytes(a: ByteArray?, b: ByteArray?): Boolean =
        if (a == null) b == null else b != null && a.contentEquals(b)

    private fun sha256(bytes: ByteArray): String = hex(MessageDigest.getInstance("SHA-256").digest(bytes))

    private fun hex(bytes: ByteArray): String = bytes.joinToString("") { "%02x".format(it.toInt() and 255) }
}
