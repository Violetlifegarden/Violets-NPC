package com.huashanlunjian.glbrender.tools

import com.google.gson.GsonBuilder
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path

/**
 * Rewrites a game-ripped rig's humanoid joints onto the standard Mixamo skeleton, so every rig in `models/`
 * (arms.glb, deepseek-chan.glb) binds through the same names and can receive the same clips.
 *
 * deepseek-chan.glb was exported with GBK-encoded Chinese bone names that were already U+FFFD by the time they
 * reached the GLB, so the semantic names are gone; what survives is a stable `_<n>` tail per joint. The table below
 * pairs those tails with Mixamo names, read off the joint dump and confirmed against the hierarchy (Hips > Spine >
 * Chest > Neck > Head, shoulder > arm > forearm > hand, up-leg > leg > foot > toe).
 *
 * The MMD export keeps two parallel chains per limb: an unweighted control chain and the weighted deform chain
 * (`D.<side>_<n>`, toe tip `EX.<side>_<n>`). Only the deform chain carries skin weights, so the mid-limb names
 * (leg/foot/toe, forearm/hand) must land there; renaming the control chain leaves the clips bending bones that
 * deform nothing.
 *
 * Usage: gradlew glbRename -Pglb=test-models/deepseek-chan.glb -Pout=run/models/deepseek-chan.glb
 */
fun main(args: Array<String>) {
    require(args.isNotEmpty()) { "usage: glbRename <source.glb> [target.glb]" }
    val source = Path.of(args[0])
    val target = if (args.size > 1) {
        Path.of(args[1])
    } else {
        Path.of(source.toString().removeSuffix(".glb").removeSuffix(".GLB") + "-mixamo.glb")
    }

    val document = readGlb(source)
    val nodes = document.json.getAsJsonArray("nodes")
        ?: error("${source.fileName} has no nodes array")

    val renamed = mutableListOf<String>()
    val hits = MIXAMO_RENAMES.keys.associateWith { 0 }.toMutableMap()
    for (element in nodes) {
        val node = element.asJsonObject
        val name = node.get("name")?.asString ?: continue
        val match = MIXAMO_RENAMES.entries
            .filter { name.endsWith(it.key) }
            .maxByOrNull { it.key.length }
            ?: continue
        hits[match.key] = hits.getValue(match.key) + 1
        renamed += "$name -> ${match.value}"
        node.addProperty("name", match.value)
    }

    for ((tail, count) in hits) {
        if (count != 1) {
            println("warning     = tail $tail matched $count nodes (expected 1): ${MIXAMO_RENAMES[tail]}")
        }
    }
    val missing = hits.filterValues { it == 0 }.keys
    if (missing.isNotEmpty()) {
        error("joints not found by tail: $missing (is this the rig the table was read from?)")
    }

    writeGlb(target, document)
    println("source      = ${source.toAbsolutePath()}")
    println("target      = ${target.toAbsolutePath()}")
    println("renamed     = ${renamed.size} joints")
    renamed.forEach { println("  $it") }
}

private const val GLB_MAGIC = 0x46546C67
private const val CHUNK_JSON = 0x4E4F534A
private const val CHUNK_BIN = 0x004E4942

/** deepseek-chan.glb joint-name tail -> the name models/arms.glb uses (and its 12 clips target). */
private val MIXAMO_RENAMES = linkedMapOf(
    "_264" to "mixamorig_Hips",
    "_162" to "mixamorig_Spine",
    "_161" to "mixamorig_Chest",
    "_56" to "mixamorig_Neck",
    "_55" to "mixamorig_Head",
    "_105" to "mixamorig_LeftShoulder",
    "_103" to "mixamorig_LeftArm",
    "_90" to "mixamorig_LeftForeArm",
    "_79" to "mixamorig_LeftHand",
    "_154" to "mixamorig_RightShoulder",
    "_152" to "mixamorig_RightArm",
    "_139" to "mixamorig_RightForeArm",
    "_128" to "mixamorig_RightHand",
    "_177" to "mixamorig_LeftUpLeg",
    "_174" to "mixamorig_LeftLeg",
    "_173" to "mixamorig_LeftFoot",
    "_172" to "mixamorig_LeftToeBase",
    "_192" to "mixamorig_RightUpLeg",
    "_189" to "mixamorig_RightLeg",
    "_188" to "mixamorig_RightFoot",
    "_187" to "mixamorig_RightToeBase",
)

private class GlbDocument(val version: Int, val json: JsonObject, val extraChunks: List<Pair<Int, ByteArray>>)

private fun readGlb(path: Path): GlbDocument {
    val buffer = ByteBuffer.wrap(Files.readAllBytes(path)).order(ByteOrder.LITTLE_ENDIAN)
    check(buffer.int == GLB_MAGIC) { "$path is not a GLB" }
    val version = buffer.int
    buffer.int // declared file length: recomputed on write
    var json: JsonObject? = null
    val extra = mutableListOf<Pair<Int, ByteArray>>()
    while (buffer.remaining() >= 8) {
        val length = buffer.int
        val type = buffer.int
        val data = ByteArray(length).also(buffer::get)
        if (type == CHUNK_JSON) {
            json = JsonParser.parseString(String(data, StandardCharsets.UTF_8)).asJsonObject
        } else {
            extra += type to data
        }
    }
    return GlbDocument(version, json ?: error("$path has no JSON chunk"), extra)
}

private fun writeGlb(path: Path, document: GlbDocument) {
    // Names only: Gson's default formatting is valid JSON and glTF readers do not care about the layout, but
    // pretty-printing keeps a future diff of the chunk readable.
    val jsonBytes = GsonBuilder().setPrettyPrinting().create()
        .toJson(document.json)
        .toByteArray(StandardCharsets.UTF_8)
    val jsonPadded = padTo4(jsonBytes, 0x20)
    val chunks = mutableListOf(CHUNK_JSON to jsonPadded)
    for ((type, data) in document.extraChunks) {
        chunks += type to padTo4(data, 0x00)
    }
    val total = 12 + chunks.sumOf { 8 + it.second.size }
    val out = ByteBuffer.allocate(total).order(ByteOrder.LITTLE_ENDIAN)
    out.putInt(GLB_MAGIC).putInt(document.version).putInt(total)
    for ((type, data) in chunks) {
        out.putInt(data.size).putInt(type).put(data)
    }
    Files.write(path, out.array())
}

/** glTF requires every chunk to be 4-byte aligned; JSON pads with spaces, binary with zeros. */
private fun padTo4(data: ByteArray, filler: Int): ByteArray {
    val remainder = data.size % 4
    if (remainder == 0) return data
    val padded = data.copyOf(data.size + (4 - remainder))
    for (index in data.size until padded.size) padded[index] = filler.toByte()
    return padded
}
