package com.huashanlunjian.glbrender.tools

import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.nio.charset.StandardCharsets.UTF_8
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.security.MessageDigest
import java.util.Base64
import java.util.Comparator
import java.util.Locale

fun runSceneArtifactSelfTests(): Unit {
    val temporary = Files.createTempDirectory("scene-artifacts-")
    try {
        val root = temporary.resolve("repository")
        fun write(path: Path, content: String): Path {
            Files.createDirectories(path.parent)
            return Files.writeString(path, content, UTF_8)
        }
        val source = write(root.resolve("examples/scripts/chase_168.js"), "var sceneShow = {name: 'first'};\r\n")
        val common = write(root.resolve("examples/scripts/shared/scene.js"),
            "var Scene = {install: function(show, entry) {}};\r\n")
        val manifestText = """{"shows":{"chase_168":{"source":"examples/scripts/chase_168.js","parts":["opening","dialogue","fight","tackle"],"entries":["dialogue","fight","tackle"],"actors":["A","B"]},"dialogue_sample":{"source":"examples/scripts/chase_168.js","parts":["dialogue"],"entries":["dialogue"],"actors":["A","B"]}}}"""
        val manifest = write(root.resolve("examples/scenes.json"), manifestText)
        fun proof(bundle: SceneBundle, path: Path = bundle.path.resolveSibling("check.json"),
                  passed: Boolean = true, sha256: String = bundle.sha256, show: String = bundle.show,
                  parts: List<String> = bundle.parts, version: String = bundle.version): Path = write(path, buildJsonObject {
            put("passed", passed)
            put("sha256", sha256)
            put("show", show)
            put("parts", JsonArray(parts.map(::JsonPrimitive)))
            put("version", version)
        }.toString())
        fun rejected(name: String, target: Path, action: () -> Unit): Throwable {
            val before = sceneArtifactSnapshot(target)
            val failure = runCatching(action).exceptionOrNull()
            check(failure != null) { "$name unexpectedly succeeded" }
            check(before == sceneArtifactSnapshot(target)) { "$name changed the original directory" }
            return failure
        }
        fun changeDefinition(show: String, definition: SceneSpec): String {
            val shows = (Json.parseToJsonElement(manifestText) as JsonObject)["shows"] as JsonObject
            return buildJsonObject {
                put("shows", JsonObject(shows + (show to Json.parseToJsonElement(Json.encodeToString(definition)))))
            }.toString()
        }

        val first = SceneArtifacts.build(root, "chase_168")
        val firstBytes = Files.readAllBytes(first.path)
        check(first.parts == listOf("opening", "dialogue", "fight", "tackle"))
        check(first.sha256 == sceneArtifactHash(firstBytes))
        check('\r' !in firstBytes.toString(UTF_8))
        check(firstBytes.toString(UTF_8).endsWith("Scene.install(sceneShow, SCENE_ENTRY);\n"))
        check(firstBytes.toString(UTF_8).indexOf("var SCENE_ENTRY = ") >
            firstBytes.toString(UTF_8).indexOf("var Scene = "))
        check(firstBytes.toString(UTF_8).indexOf("var sceneShow = ") >
            firstBytes.toString(UTF_8).indexOf("var SCENE_ENTRY = "))
        for (part in listOf(null, "", "all")) {
            val repeated = SceneArtifacts.build(root, "chase_168", part)
            check(repeated.path == first.path && repeated.version == first.version && repeated.sha256 == first.sha256)
            check(Files.readAllBytes(repeated.path).contentEquals(firstBytes))
        }
        write(source, Files.readString(source, UTF_8).replace("\r\n", "\n"))
        write(common, Files.readString(common, UTF_8).replace("\r\n", "\n"))
        check(SceneArtifacts.build(root, "chase_168").sha256 == first.sha256)
        val selected = SceneArtifacts.build(root, "chase_168", "fight,tackle", false, "nearby")
        check(selected.parts == listOf("fight", "tackle") && selected.version != first.version)
        check(Files.readString(selected.path, UTF_8).contains("\"castMode\":\"nearby\""))
        check(SceneArtifacts.build(root, "dialogue_sample").parts == listOf("dialogue"))
        for (part in listOf(",fight", "fight,", "fight,,tackle", "fight,fight", "tackle,fight",
            "dialogue,tackle", "unknown", "opening", "opening,dialogue")) {
            rejected("invalid selection $part", root.resolve("build")) {
                SceneArtifacts.build(root, "chase_168", part)
            }
        }
        for (show in listOf("unknown", "../chase_168", "chase/168", "")) {
            rejected("invalid show $show", root.resolve("build")) { SceneArtifacts.build(root, show) }
        }
        rejected("invalid cast", root.resolve("build")) { SceneArtifacts.build(root, "chase_168", castMode = "automatic") }
        for (unsafe in listOf("examples/../outside.js", "../outside.js", source.toString())) {
            write(manifest, manifestText.replace("examples/scripts/chase_168.js", unsafe.replace("\\", "/")))
            rejected("unsafe source $unsafe", root.resolve("build")) { SceneArtifacts.build(root, "chase_168") }
        }
        write(manifest, manifestText)

        // A missing manifest stops a broken guard before deployment can reach the real working directory.
        val commandRoot = temporary.resolve("command-repository")
        write(commandRoot.resolve("build/scenes/check.json"), "existing failure proof\n")
        write(commandRoot.resolve("build/scenes/keep.txt"), "existing build output\n")
        for (emptyTarget in listOf("", " ", " \t ")) {
            val before = sceneArtifactSnapshot(temporary)
            val buildBefore = sceneArtifactSnapshot(commandRoot.resolve("build"))
            check(runSceneCommand(arrayOf("deploy", commandRoot.toString(), "chase_168", "", "true", "named", emptyTarget)) == 1) {
                "Blank deployment target was accepted"
            }
            check(before == sceneArtifactSnapshot(temporary)) { "Blank deployment target changed the isolated directory" }
            check(buildBefore == sceneArtifactSnapshot(commandRoot.resolve("build"))) {
                "Blank deployment target wrote build output or a failure proof"
            }
        }

        val external = write(temporary.resolve("outside.js"), "var sceneShow = {};\n")
        val link = root.resolve("examples/scripts/link.js")
        if (runCatching { Files.createSymbolicLink(link, external) }.isSuccess) {
            write(manifest, manifestText.replace("examples/scripts/chase_168.js", "examples/scripts/link.js"))
            rejected("source symlink escape", root.resolve("build")) { SceneArtifacts.build(root, "chase_168") }
            write(manifest, manifestText)
        }

        val target = temporary.resolve("scripts")
        val note = write(target.resolve("keep.txt"), "Leave this file alone.\n")
        val checked = proof(first)
        val active = SceneArtifacts.deploy(first, target, checked)
        val owner = target.resolve(".scene-owner.json")
        val previous = target.resolve("scene.previous.js.bak")
        check(active == target.resolve("scene.active.js"))
        check(Files.readAllBytes(active).contentEquals(firstBytes))
        check(!Files.exists(previous, NOFOLLOW_LINKS))
        check(Files.readString(note, UTF_8) == "Leave this file alone.\n")
        var metadata = Json.parseToJsonElement(Files.readString(owner, UTF_8)) as JsonObject
        check(metadata["sha256"] == JsonPrimitive(first.sha256))

        for ((name, definition) in listOf(
            "actors" to first.definition.copy(actors = listOf("C", "D")),
            "entries" to first.definition.copy(entries = listOf("fight", "tackle")),
        )) {
            write(manifest, changeDefinition(first.show, definition))
            val changed = SceneArtifacts.build(root, first.show)
            check(changed.parts == first.parts && changed.path == first.path)
            check(changed.version != first.version && changed.sha256 != first.sha256) {
                "Changing current scene $name did not change version and bundle SHA-256"
            }
            rejected("stale proof after changing $name", target) { SceneArtifacts.deploy(changed, target, checked) }
            write(manifest, manifestText)
            val restored = SceneArtifacts.build(root, first.show)
            check(restored.version == first.version && restored.sha256 == first.sha256) {
                "Restoring the manifest did not restore the original fingerprint after changing $name"
            }
            check(Files.readAllBytes(restored.path).contentEquals(firstBytes))
        }
        val otherDefinition = SceneSpec(first.definition.source, listOf("dialogue"), listOf("dialogue"), listOf("E", "F"))
        write(manifest, changeDefinition("dialogue_sample", otherDefinition))
        val unrelated = SceneArtifacts.build(root, first.show)
        check(unrelated.version == first.version && unrelated.sha256 == first.sha256) {
            "Changing another scene changed the current scene fingerprint"
        }
        check(Files.readAllBytes(unrelated.path).contentEquals(firstBytes))
        val unrelatedBefore = sceneArtifactSnapshot(target)
        SceneArtifacts.deploy(unrelated, target, checked)
        check(unrelatedBefore == sceneArtifactSnapshot(target)) { "Unrelated manifest edit changed an idempotent deployment" }
        write(manifest, manifestText)
        val restored = SceneArtifacts.build(root, first.show)
        check(restored.version == first.version && restored.sha256 == first.sha256)
        check(Files.readAllBytes(restored.path).contentEquals(firstBytes))

        write(source, "var sceneShow = {name: 'second'};\n")
        val second = SceneArtifacts.build(root, "chase_168")
        val secondBytes = Files.readAllBytes(second.path)
        check(second.version != first.version && second.sha256 != first.sha256)
        proof(second)
        val beforeLock = sceneArtifactSnapshot(target)
        SceneArtifacts.withDeploymentLock(target) {
            val aliases = mutableListOf(target, target.resolve("unused/.."))
            if (target.fileSystem.separator == "\\") aliases.add(Path.of(target.toString().uppercase(Locale.ROOT)))
            for (alias in aliases) {
                val failure = rejected("concurrent deployment to $alias", target) {
                    SceneArtifacts.deploy(second, alias, checked)
                }
                check(failure is IllegalStateException && failure.message?.contains("already in progress") == true) {
                    "Concurrent deployment was not clearly rejected: $failure"
                }
            }
        }
        check(beforeLock == sceneArtifactSnapshot(target)) { "Acquiring or rejecting a deployment lock changed the target" }
        SceneArtifacts.deploy(second, target, checked)
        check(Files.readAllBytes(active).contentEquals(secondBytes))
        check(Files.readAllBytes(previous).contentEquals(firstBytes))
        metadata = Json.parseToJsonElement(Files.readString(owner, UTF_8)) as JsonObject
        check(metadata["sha256"] == JsonPrimitive(second.sha256))
        check(metadata["previousSha256"] == JsonPrimitive(first.sha256))
        val stable = sceneArtifactSnapshot(target)
        SceneArtifacts.withDeploymentLock(target) {
            val failure = rejected("concurrent idempotent deployment", target) { SceneArtifacts.deploy(second, target, checked) }
            check(failure is IllegalStateException && failure.message?.contains("already in progress") == true)
        }
        check(stable == sceneArtifactSnapshot(target)) { "Idempotent deployment bypassed the lock" }
        SceneArtifacts.deploy(second, target, checked)
        check(stable == sceneArtifactSnapshot(target)) { "Repeated deployment overwrote rollback history" }
        check(Files.list(target).use { stream -> stream.map { it.fileName.toString() }.sorted().toList() } ==
            listOf(".scene-owner.json", "keep.txt", "scene.active.js", "scene.previous.js.bak"))

        val unknown = write(target.resolve("unmanaged.js"), "// unknown enabled script\n")
        rejected("unknown enabled JS", target) { SceneArtifacts.deploy(second, target, checked) }
        Files.delete(unknown)
        write(active, "// manually edited\n")
        rejected("edited active JS", target) { SceneArtifacts.deploy(second, target, checked) }
        Files.write(active, secondBytes)
        rejected("missing proof", target) {
            SceneArtifacts.deploy(second, target, temporary.resolve("missing-proof.json"))
        }
        val wrong = proof(second, temporary.resolve("wrong-proof.json"), sha256 = "0".repeat(64))
        rejected("wrong proof SHA", target) { SceneArtifacts.deploy(second, target, wrong) }
        val failed = proof(second, temporary.resolve("failed-proof.json"), passed = false)
        rejected("failed proof", target) { SceneArtifacts.deploy(second, target, failed) }
        val incomplete = write(temporary.resolve("incomplete-proof.json"), buildJsonObject {
            put("passed", true)
            put("sha256", second.sha256)
        }.toString())
        val wrongIdentities = listOf(
            "missing identity" to incomplete,
            "wrong show" to proof(second, temporary.resolve("wrong-show.json"), show = "dialogue_sample"),
            "wrong parts" to proof(second, temporary.resolve("wrong-parts.json"), parts = listOf("fight", "tackle")),
            "reordered parts" to proof(second, temporary.resolve("reordered-parts.json"), parts = second.parts.reversed()),
            "wrong version" to proof(second, temporary.resolve("wrong-version.json"), version = first.version),
        )
        for ((name, invalidProof) in wrongIdentities) {
            rejected("$name on idempotent deployment", target) { SceneArtifacts.deploy(second, target, invalidProof) }
            val freshTarget = temporary.resolve("identity-target")
            rejected("$name on first deployment", freshTarget) { SceneArtifacts.deploy(second, freshTarget, invalidProof) }
        }
        write(second.path, "// replaced after verification\n")
        rejected("tampered bundle", target) { SceneArtifacts.deploy(second, target, checked) }
        Files.write(second.path, secondBytes)
        val ownerBytes = Files.readAllBytes(owner)
        write(owner, JsonObject(metadata + ("target" to JsonPrimitive(temporary.resolve("elsewhere").toString()))).toString())
        rejected("owner target mismatch", target) { SceneArtifacts.deploy(second, target, checked) }
        Files.write(owner, ownerBytes)
        write(previous, "// edited backup\n")
        rejected("edited previous JS", target) { SceneArtifacts.deploy(second, target, checked) }
        Files.write(previous, firstBytes)

        val unowned = temporary.resolve("unowned")
        write(unowned.resolve("scene.active.js"), "// old manual deployment\n")
        rejected("unowned active JS", unowned) { SceneArtifacts.deploy(second, unowned, checked) }
        val wrongType = temporary.resolve("wrong-type")
        Files.createDirectories(wrongType.resolve("scene.active.js"))
        rejected("active directory", wrongType) { SceneArtifacts.deploy(second, wrongType, checked) }
        val fileTarget = write(temporary.resolve("file-target"), "not a directory\n")
        rejected("file target", fileTarget) { SceneArtifacts.deploy(second, fileTarget, checked) }
        val targetLink = temporary.resolve("linked-target")
        if (runCatching { Files.createSymbolicLink(targetLink, target) }.isSuccess) {
            rejected("symlink target", target) { SceneArtifacts.deploy(second, targetLink, checked) }
        }
    } finally {
        Files.walk(temporary).use { stream -> stream.sorted(Comparator.reverseOrder()).forEach { Files.deleteIfExists(it) } }
    }
}

private fun sceneArtifactHash(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256").digest(bytes)
    .joinToString("") { "%02x".format(it.toInt() and 255) }

private fun sceneArtifactSnapshot(root: Path): Map<String, String> {
    if (!Files.exists(root, NOFOLLOW_LINKS)) return emptyMap()
    return Files.walk(root).use { stream ->
        stream.toList().associate { path ->
            root.relativize(path).toString() to when {
                Files.isSymbolicLink(path) -> "link:${Files.readSymbolicLink(path)}"
                Files.isDirectory(path, NOFOLLOW_LINKS) -> "directory"
                Files.isRegularFile(path, NOFOLLOW_LINKS) -> Base64.getEncoder().encodeToString(Files.readAllBytes(path))
                else -> "other"
            }
        }
    }
}
