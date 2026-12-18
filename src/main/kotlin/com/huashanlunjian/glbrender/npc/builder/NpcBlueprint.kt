package com.huashanlunjian.glbrender.npc.builder

import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonPrimitive
import com.google.gson.stream.JsonReader
import com.google.gson.stream.JsonToken
import com.mojang.brigadier.StringReader
import com.mojang.brigadier.exceptions.CommandSyntaxException
import net.minecraft.commands.arguments.blocks.BlockStateParser
import net.minecraft.core.BlockPos
import net.minecraft.core.registries.BuiltInRegistries
import net.minecraft.resources.ResourceLocation
import net.minecraft.server.packs.resources.ResourceManager
import net.minecraft.world.level.block.state.BlockState
import net.minecraft.world.level.block.state.properties.Property
import java.io.IOException
import java.lang.ref.WeakReference
import java.nio.ByteBuffer
import java.nio.charset.StandardCharsets
import java.util.Collections

/** Server datapack blueprint. Offsets start at the minimum corner. Air and sparse holes leave terrain alone. */
class NpcBlueprint private constructor(
    val width: Int, val height: Int, val length: Int,
    /** Bottom-up order (Y, then Z, then X) is independent of the input encoding. */
    val cells: List<Cell>,
) {
    class Cell internal constructor(val offset: BlockPos, val state: BlockState, private val explicit: Set<Property<*>>) {
        fun matches(actual: BlockState): Boolean = actual.block === state.block &&
            explicit.all { actual.values[it] == state.values[it] }
    }

    companion object {
        private const val MAX_BYTES = 512 * 1024
        private const val MAX_SIDE = 64
        private const val MAX_VOLUME = 65_536
        private const val MAX_TARGETS = 4096
        private const val MAX_PALETTE = 256
        private const val MAX_CACHE = 16
        private var generation = WeakReference<ResourceManager>(null)
        private val cache = LinkedHashMap<ResourceLocation, NpcBlueprint>(MAX_CACHE, 0.75f, true)

        /** Resolves only data/<namespace>/npc_blueprints/<path>.json. A server reload supplies a new manager. */
        @JvmStatic
        @Synchronized
        fun load(manager: ResourceManager, id: ResourceLocation): NpcBlueprint {
            fun safePart(s: String) = s.isNotEmpty() && s != "." && s != ".."
            require(id.toString().length <= 240 && safePart(id.namespace) && id.path.split('/').all(::safePart)) {
                "Invalid blueprint resource ID: ${id.toString().take(240)}"
            }
            if (generation.get() !== manager) {
                cache.clear()
                generation = WeakReference(manager)
            }
            cache[id]?.let { return it }
            val path = ResourceLocation.fromNamespaceAndPath(id.namespace, "npc_blueprints/${id.path}.json")
            val resource = manager.getResource(path).orElseThrow {
                IllegalArgumentException("Blueprint $id missing: expected data/${path.namespace}/${path.path}")
            }
            val source = "Blueprint $id (pack ${resource.sourcePackId()})"
            val blueprint = try {
                val bytes = resource.open().use { it.readNBytes(MAX_BYTES + 1) }
                require(bytes.size <= MAX_BYTES) { "file exceeds $MAX_BYTES bytes" }
                val text = StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString()
                JsonReader(text.reader()).use { reader ->
                    val root = BoundedJson(reader).read()
                    require(reader.peek() == JsonToken.END_DOCUMENT) { "trailing JSON" }
                    decode(root)
                }
            } catch (e: IOException) {
                throw IllegalArgumentException("$source: ${e.message ?: "could not read UTF-8 JSON"}", e)
            } catch (e: IllegalArgumentException) {
                throw IllegalArgumentException("$source: ${e.message}", e)
            }
            if (cache.size >= MAX_CACHE) cache.remove(cache.keys.first())
            cache[id] = blueprint
            return blueprint
        }

        private fun decode(root: JsonElement): NpcBlueprint {
            val data = root.fields("blueprint", "dimensions", "palette", "slices", "blocks")
            val dims = data.get("dimensions").fields("dimensions", "width", "height", "length")
            fun side(name: String) = dims.get(name).integer("dimensions.$name").also {
                require(it in 1..MAX_SIDE) { "dimensions.$name must be 1..$MAX_SIDE" }
            }
            val w = side("width")
            val h = side("height")
            val l = side("length")
            require(w * h * l <= MAX_VOLUME) { "volume exceeds $MAX_VOLUME cells" }
            require(data.has("slices") != data.has("blocks")) { "expected exactly one of slices and blocks" }
            val palette = parsePalette(data.get("palette"))
            val cells = ArrayList<Cell>()
            fun add(x: Int, y: Int, z: Int, key: String) {
                val entry = palette[key] ?: throw IllegalArgumentException("unknown palette key '$key' at ($x,$y,$z)")
                if (entry.state.isAir) return
                require(cells.size < MAX_TARGETS) { "more than $MAX_TARGETS non-air cells" }
                cells += Cell(BlockPos(x, y, z), entry.state, entry.explicit)
            }
            if (data.has("slices")) {
                require(palette.keys.all { it.length == 1 }) { "slice palette keys must be single characters" }
                require(palette[" "]?.state?.isAir != false) { "blank slice padding cannot represent a block" }
                val slices = data.get("slices").array("slices")
                require(slices.size() == h) { "expected $h slices" }
                for ((y, layer) in slices.withIndex()) {
                    val rows = layer.array("slices[$y]")
                    require(rows.size() == l) { "slices[$y] must have $l rows" }
                    for ((z, row) in rows.withIndex()) {
                        val line = row.string("slices[$y][$z]")
                        require(line.length == w) { "slices[$y][$z] must be $w characters wide" }
                        for ((x, key) in line.withIndex()) if (key != ' ') add(x, y, z, key.toString())
                    }
                }
            } else {
                val blocks = data.get("blocks").array("blocks")
                require(blocks.size() <= w * h * l) { "more blocks than coordinates in dimensions" }
                val seen = BooleanArray(w * h * l)
                for ((index, value) in blocks.withIndex()) {
                    val at = "blocks[$index]"
                    val block = value.fields(at, "coords", "palette_id")
                    val coords = block.get("coords").array("$at.coords")
                    require(coords.size() == 3) { "$at.coords must contain [x,y,z]" }
                    val x = coords[0].integer("$at.x")
                    val y = coords[1].integer("$at.y")
                    val z = coords[2].integer("$at.z")
                    require(x in 0 until w && y in 0 until h && z in 0 until l) { "$at ($x,$y,$z) outside dimensions" }
                    val slot = (y * l + z) * w + x
                    require(!seen[slot]) { "$at duplicate coordinates ($x,$y,$z)" }
                    seen[slot] = true
                    val id = block.get("palette_id")
                    val key = if (id is JsonPrimitive && id.isNumber) id.asString else id.string("$at.palette_id")
                    add(x, y, z, key)
                }
                cells.sortWith(compareBy({ it.offset.y }, { it.offset.z }, { it.offset.x }))
            }
            require(cells.isNotEmpty()) { "blueprint contains no non-air cells" }
            return NpcBlueprint(w, h, l, Collections.unmodifiableList(cells))
        }

        private data class Entry(val state: BlockState, val explicit: Set<Property<*>>)

        private fun parsePalette(raw: JsonElement?): Map<String, Entry> {
            val result = HashMap<String, Entry>()
            fun add(key: String, value: JsonElement?) {
                require(key.length in 1..64 && key.none { it.isISOControl() }) { "invalid palette key" }
                require(key !in result) { "duplicate palette key '$key'" }
                val state = value.string("palette[$key]")
                require(state.length in 1..256 && state.none { it.isISOControl() }) { "invalid state string for '$key'" }
                val reader = StringReader(state)
                val parsed = try {
                    BlockStateParser.parseForBlock(BuiltInRegistries.BLOCK.asLookup(), reader, false)
                } catch (e: CommandSyntaxException) {
                    throw IllegalArgumentException("palette[$key]: ${e.message}", e)
                }
                require(!reader.canRead() && parsed.nbt() == null) { "palette[$key]: unexpected trailing data (NBT unsupported)" }
                result[key] = Entry(parsed.blockState(), parsed.properties().keys.toSet())
            }
            when (raw) {
                is JsonObject -> {
                    require(raw.size() in 1..MAX_PALETTE) { "palette must have 1..$MAX_PALETTE entries" }
                    for ((key, entry) in raw.entrySet()) add(key, entry)
                }
                is JsonArray -> {
                    require(raw.size() in 1..MAX_PALETTE) { "palette must have 1..$MAX_PALETTE entries" }
                    for ((i, entry) in raw.withIndex()) {
                        if (entry is JsonObject) {
                            val pair = entry.fields("palette[$i]", "char", "block")
                            add(pair.get("char").string("palette[$i].char"), pair.get("block"))
                        } else add(i.toString(), entry)
                    }
                }
                else -> throw IllegalArgumentException("expected palette object or array")
            }
            return result
        }

        private fun JsonElement?.fields(at: String, vararg allowed: String): JsonObject {
            require(this is JsonObject) { "$at must be an object" }
            for (key in keySet()) require(key in allowed) { "$at: unsupported field '$key'" }
            return this
        }

        private fun JsonElement?.array(at: String): JsonArray {
            require(this is JsonArray) { "$at must be an array" }
            return this
        }

        private fun JsonElement?.integer(at: String): Int {
            require(this is JsonPrimitive && isNumber) { "$at must be an integer" }
            return asInt // BoundedJson only constructs Int number primitives.
        }

        private fun JsonElement?.string(at: String): String {
            require(this is JsonPrimitive && isString) { "$at must be a string" }
            return asString
        }
    }

    /** Validate depth and member uniqueness while reading, before a JSON tree can lose either fact. */
    private class BoundedJson(private val reader: JsonReader) {
        private var nodes = 0

        fun read(depth: Int = 0): JsonElement {
            require(depth <= 8 && ++nodes <= 65_536) { "JSON exceeds depth or element limit at ${reader.path}" }
            return when (reader.peek()) {
                JsonToken.BEGIN_OBJECT -> JsonObject().apply {
                    reader.beginObject()
                    while (reader.hasNext()) {
                        val name = reader.nextName()
                        require(name.length in 1..64 && name.none { it.isISOControl() }) { "invalid JSON field name" }
                        require(!has(name)) { "duplicate field at ${reader.path}" }
                        add(name, read(depth + 1))
                    }
                    reader.endObject()
                }
                JsonToken.BEGIN_ARRAY -> JsonArray().apply {
                    reader.beginArray()
                    while (reader.hasNext()) add(read(depth + 1))
                    reader.endArray()
                }
                JsonToken.STRING -> JsonPrimitive(reader.nextString().also {
                    require(it.length <= 256) { "string too long at ${reader.previousPath}" }
                })
                JsonToken.NUMBER -> JsonPrimitive(reader.nextString().toIntOrNull()
                    ?: throw IllegalArgumentException("expected 32-bit integer at ${reader.previousPath}"))
                else -> throw IllegalArgumentException("unexpected ${reader.peek()} at ${reader.path}")
            }
        }
    }
}
