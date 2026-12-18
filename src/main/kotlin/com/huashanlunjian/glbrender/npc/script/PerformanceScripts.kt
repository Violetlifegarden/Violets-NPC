package com.huashanlunjian.glbrender.npc.script

import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.nio.ByteBuffer
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.security.MessageDigest

/** One ordered source snapshot. Only the current part schedules work on the show's clock. */
class PerformanceScript internal constructor(
    val actors: List<String>,
    val parts: List<String>,
    val entries: List<String>,
    val selected: List<String>,
    val durations: List<Int>,
    val version: String,
    internal val program: ScriptProgram,
)

@Serializable
private data class PerformanceManifest(val title: String, val actors: List<String>, val parts: List<Part>) {
    @Serializable
    data class Part(val id: String, val ticks: Int, val entry: Boolean = false)
}

/** Shared by the server and sceneCheck. Scripts never receive a file or a resolver. */
internal object PerformanceScripts {
    const val MANIFEST = "performance.json"
    private val id = Regex("[A-Za-z0-9][A-Za-z0-9_-]*")

    private val runner by lazy {
        val stream = checkNotNull(javaClass.getResourceAsStream("/glbrender/scripts/scene.js")) {
            "Missing bundled scene runner"
        }
        normalize(stream.bufferedReader(Charsets.UTF_8).use { it.readText() })
    }

    fun isPackage(path: Path): Boolean = Files.isDirectory(path, NOFOLLOW_LINKS) &&
        Files.exists(path.resolve(MANIFEST), NOFOLLOW_LINKS)

    fun read(
        directory: Path,
        part: String? = null,
        rehearsal: Boolean = true,
        castMode: String = "named",
    ): PerformanceScript {
        val root = directory.toAbsolutePath().normalize()
        val show = root.fileName.toString()
        require(id.matches(show) && castMode in setOf("named", "nearby")) { "Invalid performance: $show / $castMode" }
        require(isPackage(root) && root.toRealPath() == root) { "Expected an unredirected performance directory: $root" }
        val manifest = Json.decodeFromString<PerformanceManifest>(text(root.resolve(MANIFEST)))
        val names = manifest.actors.map { it.trim().lowercase() }
        require(manifest.title.isNotBlank() && names.size == 2 && names.none(String::isBlank) && names.distinct().size == 2) {
            "$show requires a title and two distinct actor names"
        }
        val parts = manifest.parts.map { it.id }
        require(parts.distinctBy { it.lowercase() }.size == parts.size && "all" !in parts) { "Duplicate or reserved part in $show" }
        for (item in manifest.parts) require(item.ticks > 0) { "$show/${item.id}: ticks must be positive" }
        val entries = manifest.parts.filterIndexed { i, item -> i == 0 || item.entry }.map { it.id }
        val selected = selectParts(show, parts, entries, part)
        val byId = manifest.parts.associateBy { it.id }
        val units = mutableListOf(ScriptSource("shared/scene.js", runner))
        val roles = manifest.actors.map { actor ->
            buildJsonObject {
                put("label", actor)
                put("names", JsonArray(listOf(JsonPrimitive(actor.trim()))))
            }
        }
        val definition = buildJsonObject {
            put("id", show)
            put("title", manifest.title)
            put("prefix", "[${manifest.title}]")
            put("roles", JsonArray(roles))
        }
        units += ScriptSource("$show/$MANIFEST", "var sceneShow = $definition;\nsceneShow.parts = Object.create(null);\n")
        val prepare = root.resolve("prepare.js")
        if (Files.exists(prepare, NOFOLLOW_LINKS)) {
            units += ScriptSource("$show/prepare.js", "sceneShow.prepare = function(p, first) { 'use strict';\n${text(prepare)}\n};\n")
        }
        val scripts = root.resolve("parts")
        require(Files.isDirectory(scripts, NOFOLLOW_LINKS) && scripts.toRealPath() == scripts) { "Invalid parts directory: $scripts" }
        for (key in selected) {
            val file = "$key.js"
            val source = text(scripts.resolve(file))
            val ticks = byId.getValue(key).ticks
            units += ScriptSource("$show/parts/$file",
                "sceneShow.parts['$key'] = {duration: $ticks, play: function(p) { 'use strict';\n$source\n}};\n")
        }
        val config = buildJsonObject {
            put("show", show)
            put("parts", JsonArray(selected.map(::JsonPrimitive)))
            put("rehearsal", rehearsal)
            put("castMode", castMode)
            put("triggerNames", JsonArray(names.map(::JsonPrimitive)))
        }
        val install = "var __glbSceneUnload = Scene.install(sceneShow, SCENE_ENTRY);\n"
        val version = fingerprint(units.map { it.code } + listOf(Json.encodeToString(manifest), config.toString(), install))
        val entry = JsonObject(config + ("version" to JsonPrimitive(version)))
        units += ScriptSource("$show/install", "var SCENE_ENTRY = $entry;\n$install")
        return PerformanceScript(manifest.actors, parts, entries, selected,
            selected.map { byId.getValue(it).ticks }, version, ScriptProgram(units))
    }

    fun fingerprint(inputs: List<String>): String {
        val digest = MessageDigest.getInstance("SHA-256")
        for (input in inputs) {
            val bytes = input.toByteArray()
            digest.update(ByteBuffer.allocate(4).putInt(bytes.size).array())
            digest.update(bytes)
        }
        return digest.digest().toHexString()
    }

    fun selectParts(show: String, parts: List<String>, entries: List<String>, part: String?): List<String> {
        val ids = parts.toSet()
        require(parts.isNotEmpty() && parts.all(id::matches) && ids.size == parts.size) { "Invalid parts for $show" }
        require(entries.distinct().size == entries.size && entries.all { it in ids }) { "Invalid entries for $show" }
        val selection = part?.trim().orEmpty()
        if (selection.isEmpty() || selection == "all") return parts
        val selected = selection.split(',').map(String::trim)
        val start = parts.indexOf(selected.first())
        require(selected.first() in entries) { "Unsupported entry for $show: ${selected.first()}" }
        require(start + selected.size <= parts.size && parts.subList(start, start + selected.size) == selected) {
            "Parts must be consecutive and in manifest order for $show: $part"
        }
        return selected
    }

    private fun text(path: Path): String {
        require(Files.isRegularFile(path, NOFOLLOW_LINKS) && path.toRealPath() == path) { "Missing or redirected file: $path" }
        val bytes = Files.newInputStream(path, NOFOLLOW_LINKS).use { it.readBytes() }
        return normalize(Charsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString())
    }

    private fun normalize(text: String) = text.removePrefix("\uFEFF").replace("\r\n", "\n").replace('\r', '\n')
}
