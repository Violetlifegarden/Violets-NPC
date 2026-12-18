package com.huashanlunjian.glbrender.tools

import com.huashanlunjian.glbrender.npc.script.GlbScriptEngines
import com.huashanlunjian.glbrender.npc.script.GlbScriptHost
import com.huashanlunjian.glbrender.npc.script.ScriptProgram
import com.huashanlunjian.glbrender.npc.script.ScriptSource
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest
import java.util.UUID
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

internal fun sceneSha256(bytes: ByteArray): String =
    MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it.toInt() and 255) }

internal fun JsonObject.sceneText(key: String): String? = (get(key) as? JsonPrimitive)?.contentOrNull
internal fun JsonObject.sceneInt(key: String): Int? = (get(key) as? JsonPrimitive)?.intOrNull

internal fun sceneJson(value: Any?): JsonElement = when (value) {
    null -> JsonNull
    is JsonElement -> value
    is String -> JsonPrimitive(value)
    is Boolean -> JsonPrimitive(value)
    is Number -> if (value.toDouble().isFinite()) JsonPrimitive(value) else JsonPrimitive(value.toString())
    is Iterable<*> -> JsonArray(value.map(::sceneJson))
    is Array<*> -> JsonArray(value.map(::sceneJson))
    is DoubleArray -> JsonArray(value.map(::JsonPrimitive))
    is Map<*, *> -> JsonObject(value.entries.associate { it.key.toString() to sceneJson(it.value) })
    else -> JsonPrimitive(value.toString())
}

internal data class SceneActorState(
    val uuid: String,
    val name: String,
    val position: List<Double>,
    val yaw: Double,
    val alive: Boolean,
    val clip: String,
    val clipMode: String,
    val clipSpeed: Double,
    val animSpeed: Double,
    val phase: Double,
    val paused: Boolean,
    val groundOffset: Double,
    val yawOffset: Double,
    val movementHeld: Boolean,
    val moveState: String,
    val moveError: Double,
    val sprint: Boolean,
    val facing: String?,
    val action: String,
) {
    val effectiveSpeed: Double get() = clipSpeed * animSpeed

    fun json(): JsonObject = sceneJson(
        linkedMapOf(
            "uuid" to uuid, "name" to name, "position" to position, "yaw" to yaw, "alive" to alive,
            "clip" to clip, "clipMode" to clipMode, "clipSpeed" to clipSpeed, "animSpeed" to animSpeed,
            "effectiveSpeed" to effectiveSpeed, "phase" to phase, "paused" to paused,
            "groundOffset" to groundOffset, "yawOffset" to yawOffset, "movementHeld" to movementHeld,
            "moveState" to moveState, "moveError" to moveError, "sprint" to sprint, "facing" to facing, "action" to action,
        ),
    ).jsonObject
}

internal data class SceneCameraState(
    val active: Boolean = false,
    val mode: String = "player",
    val position: List<Double>? = null,
    val look: List<Double>? = null,
    val subjects: List<String> = emptyList(),
    val fov: Double = 70.0,
    val roll: Double = 0.0,
    val clip: Boolean = true,
) {
    fun json(): JsonObject = sceneJson(
        linkedMapOf(
            "active" to active, "mode" to mode, "position" to position, "look" to look,
            "subjects" to subjects, "fov" to fov, "roll" to roll, "clip" to clip,
        ),
    ).jsonObject
}

internal data class SceneCall(
    val order: Int,
    val tick: Long,
    val subject: String,
    val method: String,
    val arguments: List<Any?>,
    val actor: SceneActorState? = null,
    val camera: SceneCameraState? = null,
) {
    fun json(part: String?, local: Long?): JsonObject = buildJsonObject {
        put("kind", "call")
        put("order", order)
        put("tick", tick)
        put("part", sceneJson(part))
        put("local", sceneJson(local))
        put("subject", subject)
        put("method", method)
        put("args", sceneJson(arguments))
        actor?.let { put("state", it.json()) }
        camera?.let { put("camera", it.json()) }
    }
}

internal data class SceneTick(
    val tick: Long,
    val actors: List<SceneActorState>,
    val camera: SceneCameraState,
    val pending: Int,
)

internal data class SceneSemantic(val tick: Long, val data: JsonObject, val callBoundary: Int)

internal enum class SceneMoveScenario { ARRIVE, BLOCKED, NEVER_ARRIVE, ARRIVE_SHORT }

class SceneCheckFailure(val part: String, val tick: Long, detail: String, val localTick: Long? = null) :
    IllegalStateException("part=$part tick=$tick${localTick?.let { " local=$it" }.orEmpty()}: $detail")

internal class SceneFixture(
    val names: List<String>,
    val moveScenario: SceneMoveScenario = SceneMoveScenario.ARRIVE,
    val repository: Path,
    val show: String,
    val durations: List<Int>? = null,
) {
    var tick = 0L
    val actors = mutableListOf<SceneActor>()
    val calls = mutableListOf<SceneCall>()
    val frames = mutableListOf<SceneTick>()
    val semantic = mutableListOf<SceneSemantic>()
    val output = mutableListOf<String>()
    val parseErrors = mutableListOf<String>()
    val director = SceneDirector(this, "Director", "director")
    val visitor = SceneDirector(this, "Visitor", "visitor")
    val cast = SceneCast(this)
    lateinit var host: GlbScriptHost

    init {
        names.forEachIndexed { index, name ->
            actors += SceneActor(this, name, "actor-$index", index * 3.0, 64.0, 0.0)
        }
    }

    fun load(source: String): SceneFixture = load(ScriptProgram(listOf(ScriptSource("scene-check.js", source))))

    fun load(program: ScriptProgram): SceneFixture {
        val engine = GlbScriptEngines.createRuntime(GlbScriptEngines.JAVASCRIPT)
            ?: throw SceneCheckFailure("load", 0, "Nashorn could not create an engine")
        host = GlbScriptHost("scene-check.js", engine, program, mapOf("cast" to cast)) { line ->
            output += line
            if (line.startsWith("@scene ")) {
                try {
                    semantic += SceneSemantic(tick, Json.parseToJsonElement(line.removePrefix("@scene ")).jsonObject, calls.size)
                } catch (failure: Exception) {
                    parseErrors += "tick=$tick invalid @scene record: ${failure.message}"
                }
            }
        }
        for (actor in actors) {
            val event = SceneEvent(actor, director)
            host.fire("init", event)
            host.fire("tick", event)
        }
        return this
    }

    fun record(subject: String, method: String, args: List<Any?>, actor: SceneActorState? = null, camera: SceneCameraState? = null) {
        calls += SceneCall(calls.size, tick, subject, method, args, actor, camera)
    }

    fun capture() {
        val frame = SceneTick(tick, actors.map { it.snapshot() }, director.cameraState, host.stage.size)
        if (frames.lastOrNull()?.tick == tick) frames[frames.lastIndex] = frame else frames += frame
    }

    fun interact(actor: SceneActor = actors.first(), player: SceneDirector = director) {
        host.fire("interact", SceneEvent(actor, player))
        capture()
    }

    fun death(actor: SceneActor) {
        actor.hp = 0.0
        host.fire("death", SceneEvent(actor, director))
        capture()
    }

    fun advance(count: Int = 1) {
        repeat(count) {
            tick++
            val before = calls.size
            val events = semantic.size
            actors.forEach { it.advance() }
            host.tickStage()
            // Long performances need snapshots at cue boundaries, not a copy of every idle tick.
            if (durations == null || calls.size != before || semantic.size != events) capture()
        }
    }

    fun runToFinish(limit: Long = durations?.sumOf { it.toLong() } ?: 20000L) {
        val deadline = tick + limit
        while (tick < deadline && !host.errored && semantic.lastOrNull()?.data?.sceneText("kind") != "finish") {
            if (host.stage.size == 0) break
            advance()
        }
    }

    fun label(at: Long): Pair<String?, Long?> {
        val enter = semantic.lastOrNull { it.tick <= at && it.data.sceneText("kind") == "enter" }
        return enter?.data?.sceneText("part") to enter?.let { at - it.tick }
    }

    fun fail(detail: String, at: Long = tick, part: String? = null): Nothing {
        val (current, local) = label(at)
        throw SceneCheckFailure(part ?: current ?: "start", at, detail, local)
    }

    fun expect(condition: Boolean, detail: String, at: Long = tick, part: String? = null) {
        if (!condition) fail(detail, at, part)
    }

    fun trace(): JsonArray = buildJsonArray {
        calls.forEach {
            val (part, local) = label(it.tick)
            add(it.json(part, local))
        }
        semantic.forEach { add(buildJsonObject { put("kind", "semantic"); put("hostTick", it.tick); put("callBoundary", it.callBoundary); put("event", it.data) }) }
        frames.forEach {
            val (part, local) = label(it.tick)
            add(buildJsonObject {
                put("kind", "state")
                put("tick", it.tick)
                put("part", sceneJson(part))
                put("local", sceneJson(local))
                put("actors", JsonArray(it.actors.map(SceneActorState::json)))
                put("camera", it.camera.json())
                put("pending", it.pending)
            })
        }
    }
}

class SceneActor internal constructor(
    private val fixture: SceneFixture,
    private val displayName: String,
    id: String,
    private var x: Double,
    private var y: Double,
    private var z: Double,
) {
    private val uuid = UUID.nameUUIDFromBytes(id.toByteArray(StandardCharsets.UTF_8)).toString()
    var hp: Double = 1.0e9
    private var yaw = 0.0
    private var clip = ""
    private var clipMode = "loop"
    private var clipSpeed = 1.0
    private var animSpeed = 1.0
    private var phase = 0.0
    private var paused = false
    private var groundOffset = 0.0
    private var yawOffset = 0.0
    private var movementHeld = false
    private var moveState = "ai"
    private var moveError = 0.0
    private var destination: DoubleArray? = null
    private var moveTicks = 0
    private var sprint = false
    private var facing: String? = null
    private var action = ""

    internal fun snapshot(): SceneActorState = SceneActorState(
        uuid, displayName, listOf(x, y, z), yaw, isAlive(), clip, clipMode, clipSpeed, animSpeed,
        phase, paused, groundOffset, yawOffset, movementHeld, moveState, moveError, sprint, facing, action,
    )

    private fun record(method: String, vararg args: Any?) =
        fixture.record(uuid, method, args.toList(), actor = snapshot())

    fun getUuid(): String = uuid
    fun getDisplayName(): String = displayName
    var fixtureModelId: String = when (displayName) {
        "丰川祥子" -> when (fixture.show) {
            "glb_rig_probe" -> "saki_correction_probe"
            "glb_rig_extra10" -> "saki_correction_extra10"
            else -> "saki"
        }
        "长崎素世" -> when (fixture.show) {
            "soyo_seat_sample" -> "soyo_seat_probe"
            "soyo_cafe" -> "soyo_cafe_batch"
            else -> "soyo"
        }
        "千早爱音" -> when (fixture.show) {
            "soyo_seat_sample" -> "anon_seat_probe"
            "soyo_cafe" -> "anon_cafe_batch"
            else -> "anon1"
        }
        "克妹" -> "ai_kemei"
        "小柴" -> "ai_xiaochai"
        else -> ""
    }
    fun getModelId(): String = fixtureModelId
    fun getX(): Double = x
    fun getY(): Double = y
    fun getZ(): Double = z
    fun getYaw(): Double = yaw
    fun isAlive(): Boolean = hp > 0.0
    fun getHealth(): Float = hp.toFloat()
    fun getMaxHealth(): Float = 1.0e9f
    fun getHealthFraction(): Double = (hp / 1.0e9).coerceIn(0.0, 1.0)
    fun getDimension(): String = "minecraft:overworld"
    fun getAction(): String = action
    fun getMoveState(): String = moveState
    fun getMoveError(): Double = moveError
    fun isMoving(): Boolean = moveState == "walk" || moveState == "follow"
    fun getDistanceTo(other: SceneActor): Double = distance(other.getX(), other.getY(), other.getZ())
    fun getDistanceTo(player: SceneDirector): Double = distance(player.getX(), player.getY(), player.getZ())

    private fun distance(tx: Double, ty: Double, tz: Double): Double =
        sqrt((x - tx) * (x - tx) + (y - ty) * (y - ty) + (z - tz) * (z - tz))

    @JvmOverloads
    fun nearbyActors(range: Double = 16.0): Array<SceneActor> = fixture.actors
        .filter { it !== this && it.isAlive() && range.isFinite() && range > 0 && getDistanceTo(it) <= range }
        .sortedBy { getDistanceTo(it) }.toTypedArray()

    private fun move(tx: Double, ty: Double, tz: Double) {
        require(listOf(tx, ty, tz).all { it.isFinite() }) { "non-finite movement destination" }
        movementHeld = true
        moveState = "walk"
        moveError = 0.0
        destination = doubleArrayOf(tx, ty, tz)
        moveTicks = 3
    }

    internal fun advance() {
        if (!isAlive() || moveState != "walk" || fixture.moveScenario == SceneMoveScenario.NEVER_ARRIVE) return
        if (--moveTicks > 0) return
        if (fixture.moveScenario == SceneMoveScenario.BLOCKED) {
            moveState = "blocked"
            moveError = destination?.let { distance(it[0], it[1], it[2]) } ?: 0.0
        } else {
            destination?.let {
                x = it[0] + if (fixture.moveScenario == SceneMoveScenario.ARRIVE_SHORT) 2.0 else 0.0
                y = it[1]
                z = it[2]
            }
            moveState = "arrived"
            moveError = destination?.let { distance(it[0], it[1], it[2]) } ?: 0.0
        }
        record("fixtureMove", moveState)
    }

    @JvmOverloads
    fun walkTo(x: Double, y: Double, z: Double, speed: Double = 1.0, radius: Double = 1.5) {
        move(x, y, z)
        record("walkTo", x, y, z, speed, radius)
    }

    @JvmOverloads
    fun walkToActor(actor: SceneActor, speed: Double = 1.0, radius: Double = 1.5) {
        move(actor.getX(), actor.getY(), actor.getZ())
        record("walkToActor", actor.getUuid(), speed, radius)
    }

    @JvmOverloads
    fun walkRelative(dx: Double, dy: Double, dz: Double, speed: Double = 1.0, radius: Double = 1.5) {
        move(x + dx, y + dy, z + dz)
        record("walkRelative", dx, dy, dz, speed, radius)
    }

    @JvmOverloads
    fun walkForward(blocks: Double, speed: Double = 1.0) {
        val rad = Math.toRadians(yaw)
        move(x - sin(rad) * blocks, y, z + cos(rad) * blocks)
        record("walkForward", blocks, speed)
    }

    fun teleport(x: Double, y: Double, z: Double) {
        require(listOf(x, y, z).all { it.isFinite() }) { "non-finite teleport" }
        this.x = x
        this.y = y
        this.z = z
        hold()
        record("teleport", x, y, z)
    }

    private fun hold() {
        destination = null
        moveTicks = 0
        moveState = "hold"
        movementHeld = true
        sprint = false
    }

    fun stopMoving() { hold(); record("stopMoving") }
    fun stopPath() { hold(); record("stopPath") }
    fun releaseMovement() {
        destination = null
        moveTicks = 0
        movementHeld = false
        moveState = "ai"
        sprint = false
        facing = null
        record("releaseMovement")
    }

    fun setSprint(on: Boolean) { sprint = on; record("setSprint", on) }
    fun lookAt(x: Double, y: Double, z: Double) { movementHeld = true; record("lookAt", x, y, z) }
    fun lookAtPlayer(player: SceneDirector) { movementHeld = true; record("lookAtPlayer", player.getUuid()) }

    @JvmOverloads
    fun face(yaw: Double, turnTicks: Int = 10) {
        this.yaw = yaw
        facing = "yaw:$yaw"
        record("face", yaw, turnTicks)
    }

    @JvmOverloads
    fun facePoint(x: Double, z: Double, turnTicks: Int = 10) {
        yaw = Math.toDegrees(atan2(-(x - this.x), z - this.z))
        facing = "point:$x,$z"
        record("facePoint", x, z, turnTicks)
    }

    @JvmOverloads
    fun faceActor(actor: SceneActor, turnTicks: Int = 10) {
        yaw = Math.toDegrees(atan2(-(actor.getX() - x), actor.getZ() - z))
        facing = actor.getUuid()
        record("faceActor", actor.getUuid(), turnTicks)
    }

    fun clearFace() { facing = null; record("clearFace") }
    fun playClip(name: String) { playClip(name, "loop") }
    fun playClip(name: String, mode: String) {
        clip = name.trim()
        clipMode = if (mode == "once" || mode == "hold") "once" else "loop"
        phase = 0.0
        record("playClip", name, mode)
    }
    fun clearClip() { clip = ""; record("clearClip") }
    fun setClipSpeed(speed: Double) { clipSpeed = speed; record("setClipSpeed", speed) }
    fun setAnimSpeed(scale: Double) { animSpeed = scale; record("setAnimSpeed", scale) }
    fun setAnimPaused(on: Boolean) { paused = on; record("setAnimPaused", on) }
    fun syncClip(value: Double) { phase = value; record("syncClip", value) }
    fun setGroundOffset(blocks: Double) { groundOffset = blocks; record("setGroundOffset", blocks) }
    fun setYawOffset(degrees: Double) { yawOffset = degrees; record("setYawOffset", degrees) }
    fun clearOffsets() { groundOffset = 0.0; yawOffset = 0.0; record("clearOffsets") }
    fun perform(name: String): Boolean { action = name; record("perform", name); return name.isNotBlank() }
    fun cancelAction() { action = ""; record("cancelAction") }
    fun jump(): Boolean { record("jump"); return true }

    @JvmOverloads
    fun attack(target: SceneActor, range: Double = 3.0): Boolean {
        record("attack", target.getUuid(), range)
        return false
    }

    @JvmOverloads
    fun bubble(text: String, ticks: Int = 60) { record("bubble", text, ticks) }
    fun say(text: String) { record("say", text) }
    @JvmOverloads
    fun flash(color: Int, ticks: Int = 8) { record("flash", color, ticks) }
    @JvmOverloads
    fun particles(name: String, count: Int = 8, spread: Double = 0.5, speed: Double = 0.0) {
        record("particles", name, count, spread, speed)
    }

    fun setVisible(visible: Boolean) { record("setVisible", visible) }
    fun setTint(rgb: Int) { record("setTint", rgb) }
    fun clearTint() { record("clearTint") }
    fun setGlow(glow: Boolean) { record("setGlow", glow) }
    fun setShading(mode: String) { record("setShading", mode) }
    fun setScale(scale: Double) { record("setScale", scale) }
    fun clearScale() { record("clearScale") }
}

class SceneDirector internal constructor(private val fixture: SceneFixture, private val name: String, id: String) {
    private val uuid = UUID.nameUUIDFromBytes(id.toByteArray(StandardCharsets.UTF_8)).toString()
    internal var cameraState = SceneCameraState()
    internal val messages = mutableListOf<String>()
    fun getUuid(): String = uuid
    fun getName(): String = name
    fun getX(): Double = 1.0
    fun getY(): Double = 64.0
    fun getZ(): Double = -2.0
    fun getYaw(): Double = 0.0
    fun isAlive(): Boolean = true
    fun sendMessage(text: String) {
        messages += text
        fixture.record(uuid, "sendMessage", listOf(text), camera = cameraState)
    }

    private fun record(method: String, vararg args: Any?) =
        fixture.record(uuid, method, args.toList(), camera = cameraState)

    @JvmOverloads
    fun cameraTo(x: Double, y: Double, z: Double, lookX: Double, lookY: Double, lookZ: Double, ticks: Int = 20) {
        require(listOf(x, y, z, lookX, lookY, lookZ).all { it.isFinite() }) { "non-finite cameraTo" }
        cameraState = cameraState.copy(active = true, mode = "to", position = listOf(x, y, z), look = listOf(lookX, lookY, lookZ), subjects = emptyList())
        record("cameraTo", x, y, z, lookX, lookY, lookZ, ticks)
    }

    @JvmOverloads
    fun cameraFrame(x: Double, y: Double, z: Double, actors: Array<SceneActor>, ticks: Int = 20) {
        require(listOf(x, y, z).all { it.isFinite() }) { "non-finite cameraFrame" }
        cameraState = cameraState.copy(active = true, mode = "frame", position = listOf(x, y, z), look = null, subjects = actors.map { it.getUuid() })
        record("cameraFrame", x, y, z, actors.map { it.getUuid() }, ticks)
    }

    @JvmOverloads
    fun cameraTrack(actor: SceneActor, ticks: Int = 20) {
        cameraState = cameraState.copy(active = true, mode = "track", look = null, subjects = listOf(actor.getUuid()))
        record("cameraTrack", actor.getUuid(), ticks)
    }

    @JvmOverloads
    fun cameraAttach(actor: SceneActor, ticks: Int = 20) {
        cameraState = cameraState.copy(active = true, mode = "attach", look = null, subjects = listOf(actor.getUuid()))
        record("cameraAttach", actor.getUuid(), ticks)
    }

    @JvmOverloads
    fun cameraFov(fov: Double, ticks: Int = 20) {
        require(fov.isFinite() && fov in 1.0..179.0) { "invalid camera FOV $fov" }
        cameraState = cameraState.copy(fov = fov)
        record("cameraFov", fov, ticks)
    }

    @JvmOverloads
    fun cameraRoll(degrees: Double, ticks: Int = 20) {
        cameraState = cameraState.copy(roll = degrees)
        record("cameraRoll", degrees, ticks)
    }
    fun cameraClip(enabled: Boolean) { cameraState = cameraState.copy(clip = enabled); record("cameraClip", enabled) }
    @JvmOverloads
    fun cameraReset(ticks: Int = 20) { cameraState = SceneCameraState(); record("cameraReset", ticks) }
}

class SceneCast internal constructor(private val fixture: SceneFixture) {
    fun named(name: String): SceneActor? = fixture.actors.firstOrNull { it.getDisplayName().trim().equals(name.trim(), ignoreCase = true) }
    fun byUuid(uuid: String): SceneActor? = fixture.actors.firstOrNull { it.getUuid() == uuid }
    fun size(): Int = fixture.actors.size
}

class SceneEvent(private val npc: SceneActor, private val player: SceneDirector) {
    fun getNpc(): SceneActor = npc
    fun getPlayer(): SceneDirector = player
}

object SceneHarness {
    private val json = Json { prettyPrint = true }

    fun check(bundle: SceneBundle): Path {
        val proof = bundle.path.toAbsolutePath().parent.resolve("check.json")
        val trace = proof.resolveSibling("trace.json")
        var fixture: SceneFixture? = null
        val errors = mutableListOf<String>()
        var failure: Throwable? = null
        try {
            val bytes = Files.readAllBytes(bundle.path)
            if (sceneSha256(bytes) != bundle.sha256) throw SceneCheckFailure("artifact", 0, "artifact SHA-256 does not match bundle")
            val source = String(bytes, StandardCharsets.UTF_8)
            // Check the native file boundaries first, so authors get the failing source's name.
            val performance = bundle.performance
            if (performance != null) {
                fixture = SceneFixture(performance.actors, repository = bundle.repository, show = bundle.show,
                    durations = performance.durations).load(performance.program)
                fixture.expect(!fixture.host.errored, "performance load failed: ${fixture.output.takeLast(4)}")
            }
            fixture = create(bundle, "\"use strict\";\n$source")
            fixture.expect(!fixture.host.errored, "strict-load preflight failed: ${fixture.output.takeLast(4)}")
            fixture = create(bundle, source)
            fixture.interact()
            fixture.runToFinish()
            validate(fixture, bundle.parts)
            val start = fixture.semantic.single { it.data.sceneText("kind") == "start" }
            fixture.expect(start.data.sceneText("show") == bundle.show && start.data.sceneText("version") == bundle.version,
                "artifact entry identity differs from bundle: ${start.data}", start.tick)
            assertQuiescent(fixture)
            if (sceneSha256(Files.readAllBytes(bundle.path)) != bundle.sha256) {
                throw SceneCheckFailure("artifact", fixture.tick, "artifact changed during check")
            }
        } catch (caught: Throwable) {
            val contextual = if (caught is SceneCheckFailure) caught else {
                val current = fixture
                SceneCheckFailure(current?.let { it.label(it.tick).first } ?: "artifact", current?.tick ?: 0,
                    caught.message ?: caught.javaClass.simpleName).also { it.initCause(caught) }
            }
            failure = contextual
            errors += contextual.message.orEmpty()
        }
        Files.createDirectories(proof.parent)
        Files.writeString(trace, json.encodeToString(JsonElement.serializer(), fixture?.trace() ?: JsonArray(emptyList())), StandardCharsets.UTF_8)
        val report = buildJsonObject {
            put("passed", failure == null)
            put("sha256", bundle.sha256)
            put("show", bundle.show)
            put("parts", sceneJson(bundle.parts))
            put("version", bundle.version)
            put("artifact", bundle.path.toAbsolutePath().toString())
            put("trace", trace.fileName.toString())
            put("metrics", metrics(fixture))
            put("errors", sceneJson(errors))
        }
        Files.writeString(proof, json.encodeToString(JsonElement.serializer(), report), StandardCharsets.UTF_8)
        if (failure != null) {
            System.err.println("sceneCheck FAIL ${bundle.show}/${bundle.parts.joinToString(",")}: ${errors.first()}; proof=$proof")
            throw failure
        }
        val checked = fixture!!
        val duration = checked.semantic.single { it.data.sceneText("kind") == "finish" }.data.sceneInt("tick")
        println("sceneCheck PASS ${bundle.show}/${bundle.parts.joinToString(",")}: ticks=$duration, calls=${checked.calls.size}, sha256=${bundle.sha256.take(12)}; proof=$proof")
        return proof
    }

    internal fun create(bundle: SceneBundle, source: String, names: List<String> = bundle.definition.actors, scenario: SceneMoveScenario = SceneMoveScenario.ARRIVE): SceneFixture {
        if (names.isEmpty()) throw SceneCheckFailure("cast", 0, "fixture needs at least one clickable actor")
        return SceneFixture(names, scenario, bundle.repository, bundle.show, bundle.performance?.durations).load(source)
    }

    internal fun validate(fixture: SceneFixture, parts: List<String>, finishReason: String = "complete", startIndex: Int = 0) {
        val events = fixture.semantic.drop(startIndex)
        fixture.expect(!fixture.host.errored, "host failed: ${fixture.output.takeLast(4)}")
        fixture.expect(fixture.parseErrors.isEmpty(), fixture.parseErrors.joinToString("; "))
        val starts = events.filter { it.data.sceneText("kind") == "start" }
        val finishes = events.filter { it.data.sceneText("kind") == "finish" }
        fixture.expect(starts.size == 1, "expected one start, got ${starts.size}")
        fixture.expect(finishes.size == 1, "expected one finish, got ${finishes.map { it.data }}")
        val finish = finishes.single()
        fixture.expect(finish.data.sceneText("reason") == finishReason, "expected finish=$finishReason, got ${finish.data}; ${fixture.output.takeLast(3)}", finish.tick)
        fixture.expect(!finish.data.sceneText("detail").orEmpty().contains("清理未完成"), "scene reported incomplete cleanup: ${finish.data}", finish.tick)
        fixture.expect(fixture.host.stage.size == 0, "${fixture.host.stage.size} scheduled tasks leaked", finish.tick)
        if (finishReason == "complete") {
            fixture.expect(events.none { it.data.sceneText("kind") == "error" }, "scene reported an error", finish.tick)
            val enters = events.filter { it.data.sceneText("kind") == "enter" }
            fixture.expect(enters.map { it.data.sceneText("part") } == parts, "entered ${enters.map { it.data.sceneText("part") }}, expected $parts")
            fixture.durations?.forEachIndexed { index, ticks ->
                val enter = enters[index]
                val end = enters.getOrNull(index + 1) ?: finish
                fixture.expect(end.tick - enter.tick == ticks.toLong(), "expected $ticks ticks, got ${end.tick - enter.tick}",
                    enter.tick, parts[index])
            }
            enters.forEach { enter ->
                fixture.expect(enter.data.sceneInt("local") == 0, "entry was not synchronous: ${enter.data}", enter.tick)
            }
            val startTick = starts.single().tick
            fixture.expect(enters.firstOrNull()?.tick == startTick, "first part did not enter synchronously with start", startTick)
            events.forEach { event ->
                fixture.expect(event.data.sceneInt("tick")?.toLong() == event.tick - startTick, "semantic tick disagrees with real stage: ${event.data}", event.tick)
                val enter = enters.lastOrNull { it.tick <= event.tick }
                if (enter != null && event.data.sceneText("kind") != "start") {
                    fixture.expect(event.data.sceneText("part") == enter.data.sceneText("part"), "semantic part disagrees with entry: ${event.data}", event.tick)
                    fixture.expect(event.data.sceneInt("local")?.toLong() == event.tick - enter.tick, "semantic local disagrees with real stage: ${event.data}", event.tick)
                }
            }
            // These legacy contracts assume specific choreography for parts named "dialogue" or "tackle".
            if (fixture.durations == null) {
                validateDialogue(fixture, events)
                validateTackle(fixture, events)
            }
            validatePairs(fixture, events)
            validateLines(fixture, events)
            validateMoves(fixture, events)
            if (fixture.show == "soyo_route") validateSoyoScene(fixture, events, parts)
            if (fixture.show == "soyo_seat_sample") validateSoyoSeatSample(fixture, events)
            if (fixture.show == "soyo_cafe") validateSoyoCafe(fixture, events, parts)
        }
        validateRestored(fixture)
    }

    internal fun assertQuiescent(fixture: SceneFixture, ticks: Int = 20) {
        val count = fixture.calls.size
        val events = fixture.semantic.size
        fixture.advance(ticks)
        fixture.expect(fixture.calls.size == count && fixture.semantic.size == events && fixture.host.stage.size == 0,
            "callbacks or actor/camera writes continued after finish")
    }

    internal fun validateRestored(fixture: SceneFixture) {
        fixture.actors.forEach { actor ->
            val state = actor.snapshot()
            fixture.expect(state.clip.isEmpty() && near(state.clipSpeed, 1.0) && near(state.animSpeed, 1.0) && !state.paused &&
                near(state.groundOffset, 0.0) && near(state.yawOffset, 0.0) && !state.movementHeld && !state.sprint && state.facing == null && state.action.isEmpty(),
                "actor not restored: ${state.json()}")
        }
        fixture.expect(!fixture.director.cameraState.active, "director camera still owned")
        fixture.expect(fixture.calls.lastOrNull { it.method.startsWith("camera") }?.method == "cameraReset", "last camera command was not cameraReset")
    }

    private fun validateLines(fixture: SceneFixture, events: List<SceneSemantic>) {
        events.filter { it.data.sceneText("kind") == "line" }.forEach { event ->
            val index = roleIndex(fixture, event)
            val text = event.data.sceneText("text") ?: fixture.fail("line missing text", event.tick)
            val actor = fixture.actors[index]
            fixture.expect(fixture.calls.any { it.tick == event.tick && it.subject == actor.getUuid() && it.method == "bubble" && it.arguments.firstOrNull() == text },
                "semantic line has no actual speaker bubble: ${event.data}", event.tick)
            fixture.expect(fixture.calls.any { it.tick == event.tick && it.subject == fixture.director.getUuid() && it.method == "sendMessage" && it.arguments.firstOrNull().toString().contains(text) },
                "line missing director chat: ${event.data}", event.tick)
        }
    }

    private fun validateMoves(fixture: SceneFixture, events: List<SceneSemantic>) {
        events.filter { it.data.sceneText("kind") == "move" }.forEach { event ->
            val state = fixture.frames.last { it.tick <= event.tick }.actors[roleIndex(fixture, event)]
            val limit = event.data.sceneText("maxError")?.toDoubleOrNull()
                ?: fixture.fail("move cue missing arrival tolerance", event.tick)
            val error = event.data.sceneText("error")?.toDoubleOrNull()
                ?: fixture.fail("move cue missing arrival error", event.tick)
            fixture.expect(event.data.sceneText("result") == "arrived" && state.moveState == "arrived" &&
                limit.isFinite() && limit >= 0 && state.moveError.isFinite() && state.moveError <= limit && near(error, state.moveError),
                "move cue is not backed by an in-tolerance fixture arrival: ${event.data}; ${state.json()}", event.tick)
        }
    }

    private fun validateDialogue(fixture: SceneFixture, events: List<SceneSemantic>) {
        val entry = events.firstOrNull { it.data.sceneText("kind") == "enter" && it.data.sceneText("part") == "dialogue" } ?: return
        val dialogue = events.filter { it.data.sceneText("part") == "dialogue" }
        for (role in listOf("A", "B")) {
            val line = dialogue.firstOrNull { it.data.sceneText("kind") == "line" && it.data.sceneText("actor") == role }
                ?: fixture.fail("dialogue missing $role line", entry.tick, "dialogue")
            val shot = dialogue.take(dialogue.indexOf(line)).lastOrNull { it.data.sceneText("kind") == "shot" && it.data.sceneText("style") == "close" && it.data.sceneText("actor") == role }
                ?: fixture.fail("dialogue missing $role close before its line", line.tick, "dialogue")
            val actor = fixture.actors[if (role == "A") 0 else 1]
            val bubble = fixture.calls.firstOrNull { it.tick == line.tick && it.subject == actor.getUuid() && it.method == "bubble" && it.arguments.firstOrNull() == line.data.sceneText("text") }
                ?: fixture.fail("$role line has no actual bubble", line.tick, "dialogue")
            val cameraCall = fixture.calls.lastOrNull { it.order < bubble.order && it.method in setOf("cameraTo", "cameraTrack", "cameraAttach", "cameraFrame", "cameraReset") }
            fixture.expect(cameraCall != null && cameraCall.tick >= shot.tick, "$role close has no actual camera call before line", line.tick, "dialogue")
            val camera = cameraCall!!.camera!!
            val actorState = fixture.frames.lastOrNull { it.tick <= cameraCall.tick }?.actors?.firstOrNull { it.uuid == actor.getUuid() }
                ?: fixture.fail("missing actor state at camera call", cameraCall.tick, "dialogue")
            val aimedAtActor = if (camera.mode in setOf("track", "attach", "frame")) {
                camera.subjects == listOf(actor.getUuid())
            } else {
                camera.mode == "to" && camera.look?.let { abs(it[0] - actorState.position[0]) < 0.15 && abs(it[2] - actorState.position[2]) < 0.15 } == true
            }
            fixture.expect(camera.active && aimedAtActor, "$role close does not target the speaking actor: ${camera.json()}", line.tick, "dialogue")
            val state = bubble.camera ?: fixture.calls.lastOrNull { it.order < bubble.order && it.camera != null }?.camera
                ?: fixture.fail("missing camera state before $role line", line.tick, "dialogue")
            fixture.expect(state.fov in 25.0..60.0, "$role close has implausible FOV ${state.fov}", line.tick, "dialogue")
            fixture.expect(fixture.calls.any { it.tick >= shot.tick && it.order < bubble.order && it.method == "cameraFov" }, "$role close has no actual lens command", line.tick, "dialogue")
        }
    }

    private fun validatePairs(fixture: SceneFixture, events: List<SceneSemantic>) {
        events.filter { it.data.sceneText("kind") == "pair" }.forEach { event ->
            val clips = event.data["clips"]?.jsonArray?.map { it.jsonPrimitive.content }
                ?: fixture.fail("pair missing clips", event.tick)
            val clock = event.data.sceneText("clock")?.toDoubleOrNull() ?: fixture.fail("pair missing clock", event.tick)
            val phase = event.data.sceneText("phase")?.toDoubleOrNull() ?: fixture.fail("pair missing phase", event.tick)
            fixture.expect(clips.size == 2, "pair needs two clips", event.tick)
            val frame = fixture.frames.last { it.tick <= event.tick }
            frame.actors.take(2).forEachIndexed { index, state ->
                fixture.expect(state.clip == clips[index] && near(state.animSpeed, clock) && near(state.phase, phase),
                    "pair intent differs from actor ${state.name}: ${state.json()}", event.tick)
                fixture.expect(fixture.calls.any { it.tick == event.tick && it.subject == state.uuid && it.method == "syncClip" && near((it.arguments.first() as Number).toDouble(), phase) },
                    "pair ${state.name} had no actual same-tick phase sync", event.tick)
                fixture.expect(fixture.calls.any { it.tick == event.tick && it.subject == state.uuid && it.method == "playClip" && it.arguments.firstOrNull() == clips[index] },
                    "pair ${state.name} had no actual same-tick clip call", event.tick)
            }
            val a = frame.actors[0]
            val b = frame.actors[1]
            fixture.expect(near(a.clipSpeed, b.clipSpeed) && near(a.animSpeed, b.animSpeed) && near(a.effectiveSpeed, b.effectiveSpeed),
                "pair speeds differ: A clip=${a.clipSpeed} clock=${a.animSpeed} effective=${a.effectiveSpeed}; B clip=${b.clipSpeed} clock=${b.animSpeed} effective=${b.effectiveSpeed}", event.tick)
        }
    }

    private fun validateTackle(fixture: SceneFixture, events: List<SceneSemantic>) {
        val entry = events.firstOrNull { it.data.sceneText("kind") == "enter" && it.data.sceneText("part") == "tackle" } ?: return
        val pair = events.singleOrNull { it.data.sceneText("kind") == "pair" && it.data.sceneText("part") == "tackle" }
            ?: fixture.fail("tackle needs one pair cue", entry.tick, "tackle")
        fixture.expect(pair.tick == entry.tick, "tackle pair delayed beyond entry", pair.tick, "tackle")
        val frame = fixture.frames.last { it.tick <= entry.tick }
        frame.actors.take(2).forEachIndexed { index, state ->
            fixture.expect(state.clip == listOf("tackle_face_down", "tackled_on_back")[index] && near(state.clipSpeed, 1.0) && near(state.animSpeed, 0.9) && near(state.effectiveSpeed, 0.9) && near(state.phase, 0.0) && !state.paused,
                "tackle actual speed/phase: ${state.name} clip=${state.clipSpeed} clock=${state.animSpeed} effective=${state.effectiveSpeed} phase=${state.phase} paused=${state.paused}", entry.tick, "tackle")
        }
        fixture.actors.take(2).forEach { actor ->
            fixture.expect(fixture.calls.any { it.tick == entry.tick && it.subject == actor.getUuid() && it.method == "setClipSpeed" && near((it.arguments.first() as Number).toDouble(), 1.0) },
                "tackle did not explicitly reset ${actor.getDisplayName()} clip speed", entry.tick, "tackle")
            fixture.expect(fixture.calls.any { it.tick == entry.tick && it.subject == actor.getUuid() && it.method == "setAnimSpeed" && near((it.arguments.first() as Number).toDouble(), 0.9) },
                "tackle did not explicitly set ${actor.getDisplayName()} clock", entry.tick, "tackle")
            val pause = fixture.calls.firstOrNull { it.tick >= entry.tick && it.subject == actor.getUuid() && it.method == "setAnimPaused" && it.arguments.firstOrNull() == true }
                ?: fixture.fail("tackle missing freeze for ${actor.getDisplayName()}", entry.tick, "tackle")
            fixture.expect(pause.tick - entry.tick == 76L, "tackle freeze must occur at +76, got +${pause.tick - entry.tick}", pause.tick, "tackle")
        }
        val end = events.first { it.tick > entry.tick && it.data.sceneText("kind") in setOf("enter", "finish") }.tick
        val restart = fixture.calls.firstOrNull {
            it.tick > entry.tick && it.tick < end && it.method in setOf("playClip", "syncClip") &&
                it.subject in fixture.actors.take(2).map(SceneActor::getUuid)
        }
        fixture.expect(restart == null, "tackle restarted or reseeked an active pair: ${restart?.json("tackle", restart.tick - entry.tick)}",
            restart?.tick ?: entry.tick, "tackle")
        fixture.frames.filter { it.tick >= entry.tick && it.tick < end }.forEach { current ->
            val frozen = current.tick >= entry.tick + 76
            current.actors.take(2).forEachIndexed { index, state ->
                fixture.expect(state.clip == listOf("tackle_face_down", "tackled_on_back")[index] &&
                    state.clipMode == "once" && near(state.phase, 0.0) && near(state.clipSpeed, 1.0) &&
                    near(state.animSpeed, if (frozen) 1.0 else 0.9) && state.paused == frozen,
                    "tackle lost ${if (frozen) "held freeze" else "slow-motion synchronization"}: ${state.json()}", current.tick, "tackle")
            }
        }
        val freeze = fixture.frames.singleOrNull { it.tick == entry.tick + 76 }
            ?: fixture.fail("missing freeze frame", entry.tick + 76, "tackle")
        fixture.expect(freeze.actors.take(2).all { it.paused }, "tackle +76 did not freeze both actual actors", freeze.tick, "tackle")
        fixture.expect(fixture.calls.any { it.tick == entry.tick + 33 && it.method == "flash" }, "tackle landing missing at +33", entry.tick + 33, "tackle")
        fixture.expect(fixture.calls.any { it.tick == entry.tick + 43 && it.subject == fixture.actors[0].getUuid() && it.method == "setGroundOffset" && (it.arguments.first() as Number).toDouble() > 0 }, "tackle stack missing at +43", entry.tick + 43, "tackle")
    }

    private fun roleIndex(fixture: SceneFixture, event: SceneSemantic): Int = when (event.data.sceneText("actor")) {
        "A" -> 0
        "B" -> 1
        else -> fixture.fail("invalid line actor: ${event.data}", event.tick)
    }

    private fun metrics(fixture: SceneFixture?): JsonObject = buildJsonObject {
        put("ticks", fixture?.semantic?.lastOrNull { it.data.sceneText("kind") == "finish" }?.data?.sceneInt("tick") ?: fixture?.tick ?: 0)
        put("observedTicks", fixture?.tick ?: 0)
        put("calls", fixture?.calls?.size ?: 0)
        put("shots", fixture?.semantic?.count { it.data.sceneText("kind") == "shot" } ?: 0)
        put("lines", fixture?.semantic?.count { it.data.sceneText("kind") == "line" } ?: 0)
        put("textPages", fixture?.semantic?.count { it.data.sceneText("kind") == "text" } ?: 0)
        put("sourceLines", fixture?.semantic?.filter { it.data.sceneText("kind") == "text" }
            ?.map { it.data.sceneInt("sourceLine") }?.distinct()?.size ?: 0)
        if (fixture?.show == "soyo_route") {
            put("scope", "text-camera-rehearsal; no authored gestures, facial expressions, props, contact, scenery, dissolve or subtitle track")
        }
        if (fixture?.show == "soyo_seat_sample") {
            put("scope", "body-clip scheduling sample only; no pose, chair support, cloth collision, facial expression or full-scene verdict")
        }
        if (fixture?.show == "soyo_cafe") {
            put("scope", "batch body scheduling candidate; no game pose, chair support, hand-paper contact, facial expressions or full-scene verdict")
        }
        put("pairs", fixture?.semantic?.count { it.data.sceneText("kind") == "pair" } ?: 0)
        put("pending", fixture?.host?.stage?.size ?: 0)
        put("finishReason", sceneJson(fixture?.semantic?.lastOrNull { it.data.sceneText("kind") == "finish" }?.data?.sceneText("reason")))
        put("playbackModel", "forced-clip state and explicit seek only; no GLB playback or pose sampling")
        put("movementModel", "deterministic three-tick fixture; not Minecraft pathfinding")
        put("attackModel", "calls only; no hit or collision verification")
        put("cameraModel", "command/target state only; no rendered framing verification")
    }

    internal fun near(a: Double, b: Double): Boolean = abs(a - b) < 1.0e-6
}
