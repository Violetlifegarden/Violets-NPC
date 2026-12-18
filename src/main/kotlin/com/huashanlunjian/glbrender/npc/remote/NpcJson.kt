package com.huashanlunjian.glbrender.npc.remote

import com.google.gson.GsonBuilder
import com.google.gson.JsonElement
import com.google.gson.JsonNull
import com.google.gson.JsonObject
import com.google.gson.JsonPrimitive
import com.huashanlunjian.glbrender.npc.GlbNpc
import net.minecraft.core.registries.BuiltInRegistries
import net.minecraft.world.item.ItemStack
import net.minecraft.world.phys.Vec3
import kotlin.math.abs

private val json = GsonBuilder().serializeNulls().create()

/** Only snapshots and JSON primitives cross the thread boundary. */
internal fun obj(vararg pairs: Pair<String, Any?>) = JsonObject().apply {
    for ((key, value) in pairs) add(key, value as? JsonElement ?: json.toJsonTree(value))
}

internal fun vector(v: Vec3) = obj("x" to v.x, "y" to v.y, "z" to v.z)

/** Discovery, bind and state share the same metadata. Never send actual script source. */
internal fun JsonObject.withScripts(npc: GlbNpc) = apply {
    val script = npc.data.script
    addProperty("uuid", npc.stringUUID)
    addProperty("nameId", script.nameId)
    addProperty("worldScriptId", script.worldScriptId)
    addProperty("jsEnabled", script.enabled)
    addProperty("hasJsSource", script.source.isNotBlank())
    addProperty("pythonScriptId", script.pythonScriptId)
    addProperty("activePythonScriptId", npc.activePythonScriptId)
}

internal fun stack(item: ItemStack): JsonElement {
    if (item.isEmpty) return JsonNull.INSTANCE
    val registry = BuiltInRegistries.ITEM
    val id = registry.getKey(item.item)
    return obj(
        "name" to if (id.namespace == "minecraft") id.path else id.toString(),
        "registryName" to id.toString(), "type" to registry.getId(item.item),
        "displayName" to item.hoverName.string, "count" to item.count,
        "stackSize" to item.maxStackSize, "damage" to item.damageValue, "maxDamage" to item.maxDamage,
    )
}

private fun JsonObject.primitive(key: String): JsonPrimitive? {
    val v = get(key) ?: return null
    require(v.isJsonPrimitive) { "$key must be a primitive" }
    return v.asJsonPrimitive
}

internal fun JsonObject.str(key: String, fallback: String? = null): String {
    val v = primitive(key) ?: return fallback ?: throw IllegalArgumentException("Missing $key")
    require(v.isString) { "$key must be a string" }
    return v.asString
}

internal fun JsonObject.bool(key: String, fallback: Boolean = false): Boolean {
    val v = primitive(key) ?: return fallback
    require(v.isBoolean) { "$key must be boolean" }
    return v.asBoolean
}

internal fun JsonObject.num(key: String, fallback: Double? = null): Double {
    val v = primitive(key) ?: return fallback ?: throw IllegalArgumentException("Missing $key")
    require(v.isNumber && v.asDouble.isFinite()) { "$key must be a finite number" }
    return v.asDouble
}

internal fun JsonObject.int(key: String, fallback: Int? = null): Int {
    val n = num(key, fallback?.toDouble())
    require(n.toInt().toDouble() == n) { "$key must be an integer" }
    return n.toInt()
}

internal fun JsonObject.vec(key: String): Vec3 {
    var v = get(key) ?: throw IllegalArgumentException("Missing $key")
    if (v.isJsonObject && v.asJsonObject.has("position")) v = v.asJsonObject.get("position")
    if (v.isJsonArray && v.asJsonArray.size() == 3) {
        val a = v.asJsonArray
        v = obj("x" to a[0], "y" to a[1], "z" to a[2])
    }
    require(v.isJsonObject) { "$key requires [x,y,z] or {x,y,z}" }
    val p = v.asJsonObject.run { Vec3(num("x"), num("y"), num("z")) }
    require(maxOf(abs(p.x), abs(p.y), abs(p.z)) <= 30_000_000) { "$key is out of bounds" }
    return p
}
