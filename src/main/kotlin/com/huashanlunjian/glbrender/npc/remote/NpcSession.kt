package com.huashanlunjian.glbrender.npc.remote

import com.google.gson.JsonElement
import com.google.gson.JsonNull
import com.google.gson.JsonObject
import com.google.gson.JsonPrimitive
import com.huashanlunjian.glbrender.npc.GlbNpc
import com.huashanlunjian.glbrender.npc.control.ControlPriority.EXTERNAL
import com.huashanlunjian.glbrender.npc.data.NpcScriptData
import com.huashanlunjian.glbrender.stage.service.StageWorld
import net.minecraft.server.MinecraftServer
import net.minecraft.server.level.ServerLevel
import net.minecraft.world.item.ItemStack
import net.minecraft.world.phys.Vec3
import java.util.UUID
import java.util.concurrent.CancellationException
import java.util.concurrent.TimeoutException

/** One socket can drive one live instance. Never silently rebind after unload or death. */
internal class NpcSession(
    private val server: MinecraftServer,
    private val owners: MutableMap<UUID, NpcSession>,
    private val send: (JsonObject) -> Unit,
) {
    private var bot: NpcBot? = null
    val npc get() = bot?.npc
    private var tick = 0L
    private var subscriptions = emptySet<String>()
    private var position = Vec3.ZERO
    private var yaw = 0f
    private var pitch = 0f
    private var health = 0f
    private var held = ItemStack.EMPTY
    private val pending = linkedMapOf<String, Wait>()

    private class Wait(val deadline: Long, val poll: () -> JsonElement?)

    private fun loaded(actor: GlbNpc): Boolean {
        val level = actor.level() as? ServerLevel ?: return false
        return level.server === server && !actor.isRemoved && actor.isAlive && !actor.isDeadOrDying &&
            level.getEntity(actor.uuid) === actor && level.isPositionEntityTicking(actor.blockPosition())
    }

    private fun available(actor: GlbNpc): Boolean = !actor.isVehicle && !actor.isPassenger &&
        !actor.movement.isMovementPaused() && !actor.controls.headClaimed &&
        !actor.controls.movementClaimed && actor.controls.action.currentAction == null

    private fun JsonObject.identifier(key: String): String = str(key).also {
        require(it.isNotEmpty() && NpcScriptData.validId(it)) { "Invalid $key: use 1..64 letters, digits, _, - or ." }
    }

    // Count names before filtering for ticking, availability, profile or page. A busy clone is still a clone.
    private fun actors() = StageWorld.cast.activeActors().filter { it.server === server && it.isAlive }

    private fun listNpcs(args: JsonObject): JsonObject {
        val scriptId = if (args.has("scriptId")) args.identifier("scriptId") else null
        val limit = args.int("limit", 256).also { require(it in 1..256) { "limit must be 1..256" } }
        val after = if (args.has("afterUuid")) UUID.fromString(args.str("afterUuid")).toString() else ""
        val all = actors()
        val counts = all.groupingBy { it.nameId }.eachCount()
        val page = all.asSequence().filter { scriptId == null || it.pythonScriptId == scriptId }
            .filter { it.stringUUID > after && loaded(it) }.sortedBy { it.stringUUID }.take(limit + 1).toList()
        val items = page.take(limit).map {
            obj("name" to it.name.string, "modelId" to it.modelId,
                "dimension" to it.level().dimension().location().toString(), "position" to vector(it.position()),
                "nameIdAmbiguous" to (it.nameId.isNotEmpty() && counts.getValue(it.nameId) > 1),
                "available" to (it.uuid !in owners && available(it))).withScripts(it)
        }
        return obj("items" to items, "nextAfterUuid" to if (page.size > limit) page[limit - 1].stringUUID else null)
    }

    private fun bind(args: JsonObject): JsonElement {
        check(bot == null) { "Release the current NPC before binding another" }
        require(args.has("uuid") xor args.has("nameId")) { "Specify exactly one of uuid or nameId" }
        val scriptId = if (args.has("scriptId")) args.identifier("scriptId") else ""
        val target = if (args.has("uuid")) {
            StageWorld.cast.findByUuid(UUID.fromString(args.str("uuid")))
        } else {
            val nameId = args.identifier("nameId")
            val matches = actors().filter { it.nameId == nameId }
            if (matches.size > 1) throw BindingError("AMBIGUOUS_NAME_ID", "Multiple NPCs have Name ID '$nameId'; bind by UUID")
            matches.singleOrNull()
        }
        val actor = target?.takeIf(::loaded) ?: error("NPC is unavailable")
        if (actor.pythonScriptId.isNotEmpty() && scriptId != actor.pythonScriptId) {
            throw BindingError("SCRIPT_MISMATCH", "NPC requires scriptId '${actor.pythonScriptId}'")
        }
        val uuid = actor.uuid
        if (uuid in owners || !available(actor)) throw Busy("NPC is already controlled, paused or mounted")
        val next = NpcBot(actor)
        actor.controls.locomotion.hold(EXTERNAL)
        owners[uuid] = this
        bot = next
        actor.activePythonScriptId = scriptId
        tick = 0
        position = actor.position()
        yaw = actor.yRot
        pitch = actor.xRot
        health = actor.health
        held = actor.mainHandItem.copy()
        return next.state(tick)
    }

    fun receive(frame: JsonObject) {
        var id = ""
        var parsed = false
        try {
            id = frame.str("request_id").also { require(it.isNotBlank() && it.length <= 128) { "Invalid request_id" } }
            require(frame.str("type") == "mineflayer") { "Expected type mineflayer" }
            val method = frame.str("method")
            val args = frame.get("args")?.let { require(it.isJsonObject) { "args must be an object" }; it.asJsonObject } ?: JsonObject()
            parsed = true
            if (id in pending) return fail(id, "DUPLICATE", "Duplicate in-flight request_id")
            if (method !in methods) return fail(id, "UNSUPPORTED", "Unsupported NPC method: ${method.take(128)}")
            val value = when (method) {
                "capabilities" -> obj("minecraft" to "1.21.1", "profile" to "glbrender:npc/v1", "methods" to methods, "events" to events)
                "listNpcs" -> listNpcs(args)
                "bind" -> bind(args)
                "release" -> { release("Released"); JsonNull.INSTANCE }
                else -> {
                    val active = bot ?: error("Call bind with a loaded NPC uuid or nameId first")
                    val actor = active.npc
                    check(loaded(actor) && active.inControl()) { "NPC no longer available" }
                    when (method) {
                        "subscribe" -> {
                            val list = args.get("events")
                            require(list?.isJsonArray == true && list.asJsonArray.size() <= 128) { "Expected events array" }
                            subscriptions = list.asJsonArray.map {
                                require(it.isJsonPrimitive && it.asJsonPrimitive.isString && (it.asString == "*" || it.asString in events)) { "Unknown event" }
                                it.asString
                            }.toSet()
                            list
                        }
                        "stop" -> { cancel("Stopped"); active.reset(release = false); JsonNull.INSTANCE }
                        "state" -> active.state(tick)
                        "waitForTicks" -> {
                            val ticks = args.int("ticks")
                            require(ticks in 0..72000) { "ticks must be 0..72000" }
                            val end = tick + ticks
                            if (ticks > 0) return wait(id, ticks) { if (tick >= end) JsonNull.INSTANCE else null }
                            JsonNull.INSTANCE
                        }
                        "updateHeldItem" -> NpcItems.call(actor, "heldItem", args).also { event(actor, "heldItemChanged") { it } }
                        else -> {
                            if (pending.size >= 64) throw Busy("Too many pending actions")
                            val result = active.call(method, args)
                            if (result is BotResult.Later) return wait(id, result.ticks, result.poll)
                            (result as BotResult.Now).value
                        }
                    }
                }
            }
            success(id, value)
        } catch (e: Exception) {
            if (parsed) failure(id, e) else fail(id, "INVALID_REQUEST", e.message ?: "Invalid request")
        }
    }

    private fun wait(id: String, ticks: Int, poll: () -> JsonElement?) {
        if (pending.size >= 64) throw Busy("Too many pending actions")
        pending[id] = Wait(tick + ticks, poll)
    }

    fun tick() {
        val active = bot ?: return
        val actor = active.npc
        if (!loaded(actor) || !active.inControl()) {
            event(actor, "controlLost") { JsonNull.INSTANCE }
            release("NPC unavailable, reassigned or taken over")
            return
        }
        tick++
        active.tick()
        for ((id, task) in pending.toMap()) {
            try {
                val result = task.poll()
                if (result != null) {
                    pending.remove(id)
                    success(id, result)
                } else if (tick >= task.deadline) throw TimeoutException("Tick deadline exceeded")
            } catch (e: Exception) {
                pending.remove(id)
                failure(id, e)
            }
        }
        if (subscriptions.isEmpty()) return
        event(actor, "physicsTick") { JsonNull.INSTANCE }
        if (position != actor.position() || yaw != actor.yRot || pitch != actor.xRot) {
            position = actor.position()
            yaw = actor.yRot
            pitch = actor.xRot
            event(actor, "move") { NpcWorld.describe(actor) }
        }
        if (health != actor.health) {
            health = actor.health
            event(actor, "health") { JsonPrimitive(health) }
        }
        if (!ItemStack.matches(held, actor.mainHandItem)) {
            held = actor.mainHandItem.copy()
            event(actor, "heldItemChanged") { stack(held) }
        }
    }

    fun event(actor: GlbNpc, name: String, data: () -> JsonElement) {
        if (npc === actor && (name in subscriptions || "*" in subscriptions)) {
            send(obj("type" to "mineflayer_event", "uuid" to actor.stringUUID, "nameId" to actor.nameId,
                "tick" to tick, "event" to name, "data" to data()))
        }
    }

    private fun cancel(reason: String) {
        pending.keys.forEach { fail(it, "CANCELLED", reason) }
        pending.clear()
    }

    fun release(reason: String) {
        val active = bot ?: return
        bot = null
        owners.remove(active.npc.uuid, this)
        active.npc.activePythonScriptId = null
        subscriptions = emptySet()
        cancel(reason)
        active.reset(release = true)
    }

    private class Busy(message: String) : IllegalStateException(message)
    private class BindingError(val code: String, message: String) : IllegalStateException(message)
    private fun failure(id: String, e: Exception) {
        val code = when (e) {
            is BindingError -> e.code
            is Busy -> "BUSY"
            is TimeoutException -> "TIMEOUT"
            is CancellationException -> "CANCELLED"
            is IllegalArgumentException -> "INVALID_ARGUMENT"
            else -> "ACTION_FAILED"
        }
        fail(id, code, e.message ?: code)
    }

    private fun success(id: String, value: JsonElement) = send(obj(
        "type" to "mineflayer_result", "request_id" to id, "ok" to true, "result" to value,
    ))

    private fun fail(id: String, code: String, message: String) = send(obj(
        "type" to "mineflayer_result", "request_id" to id, "ok" to false, "code" to code, "error" to message.take(256),
    ))

    companion object {
        val methods = (setOf("capabilities", "listNpcs", "bind", "release", "subscribe", "stop", "state", "waitForTicks", "updateHeldItem") +
            NpcBot.methods + NpcWorld.methods + NpcItems.methods).sorted()
        val events = setOf("physicsTick", "move", "health", "heldItemChanged", "interact", "damaged", "death", "controlLost")
    }
}
