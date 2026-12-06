package com.huashanlunjian.glbrender.tools

import java.nio.charset.StandardCharsets.UTF_8
import java.nio.file.Files
import java.nio.file.Path
import kotlin.math.abs
import kotlin.math.max
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.intOrNull

private const val SOYO_SOURCE_SHA256 = "b3d43b43ca61f82e3de20f55240ec7a75f9e0ba9b4917eb950df0bf39fff8543"
private const val SOYO_STAGE_ANCHOR = "director-relative rehearsal stage; no location or scenery change"
private val soyoCast = listOf("长崎素世", "千早爱音")

private data class SoyoBlock(val id: String, val source: IntRange, val location: String) {
    val scene: String get() = id.substringBefore('_')
}

private val soyoBlocks = listOf(
    SoyoBlock("sf01_b01", 10..15, "loc_cafe"),
    SoyoBlock("sf01_b02", 16..25, "loc_cafe"),
    SoyoBlock("sf01_b03", 26..26, "loc_cafe"),
    SoyoBlock("sf01_b04", 27..33, "loc_cafe"),
    SoyoBlock("sf01_b05", 36..42, "loc_cafe"),
    SoyoBlock("sf02_b01", 60..61, "loc_oldroom"),
    SoyoBlock("sf02_b02", 63..73, "loc_oldroom"),
    SoyoBlock("sf02_b03", 74..78, "loc_oldroom"),
    SoyoBlock("sf02_b04", 79..86, "loc_oldroom"),
    SoyoBlock("sf02_b05", 89..94, "loc_oldroom"),
    SoyoBlock("sf03_b01", 114..115, "loc_konbini"),
    SoyoBlock("sf03_b02", 117..124, "loc_konbini"),
    SoyoBlock("sf03_b03", 125..130, "loc_konbini"),
    SoyoBlock("sf03_b04", 131..139, "loc_konbini"),
    SoyoBlock("sf03_b05", 140..148, "loc_konbini"),
    SoyoBlock("sf04_b01", 163..175, "loc_backstage"),
    SoyoBlock("sf04_b02", 176..186, "loc_backstage"),
    SoyoBlock("sf04_b03", 187..191, "loc_backstage"),
    SoyoBlock("sf04_b04", 193..194, "loc_backstage"),
)
private val soyoPartIds = soyoBlocks.map { it.id }
private data class SoyoShot(val id: String, val part: String, val line: Int, val mode: String, val simulated: Boolean = false, val offset: Int = 0)
private val soyoShots = listOf(
    SoyoShot("sf01_sh01", "sf01_b01", 10, "two"),
    SoyoShot("sf01_sh02", "sf01_b02", 21, "anon"),
    SoyoShot("sf01_sh03", "sf01_b02", 23, "soyo"),
    SoyoShot("sf01_sh04", "sf01_b03", 26, "two", true),
    SoyoShot("sf01_sh05", "sf01_b04", 27, "soyo"),
    SoyoShot("sf01_sh06", "sf01_b04", 33, "two"),
    SoyoShot("sf02_sh01", "sf02_b01", 60, "two"),
    SoyoShot("sf02_sh02", "sf02_b01", 61, "two", true),
    SoyoShot("sf02_sh03", "sf02_b01", 61, "two", offset = 60),
    SoyoShot("sf02_sh04", "sf02_b03", 74, "two", true),
    SoyoShot("sf02_sh05", "sf02_b04", 80, "two"),
    SoyoShot("sf03_sh01", "sf03_b01", 114, "two"),
    SoyoShot("sf03_sh02", "sf03_b01", 115, "two", true),
    SoyoShot("sf03_sh03", "sf03_b02", 117, "two"),
    SoyoShot("sf03_sh04", "sf03_b03", 130, "soyo"),
    SoyoShot("sf03_sh05", "sf03_b04", 134, "anon"),
    SoyoShot("sf03_sh06", "sf03_b05", 141, "two"),
    SoyoShot("sf04_sh01", "sf04_b01", 163, "two"),
    SoyoShot("sf04_sh02", "sf04_b02", 176, "soyo"),
    SoyoShot("sf04_sh03", "sf04_b02", 184, "anon"),
    SoyoShot("sf04_sh04", "sf04_b03", 187, "two", true),
    SoyoShot("sf04_sh05", "sf04_b03", 187, "two", true, 10),
    SoyoShot("sf04_sh06", "sf04_b03", 187, "two", offset = 40),
)
private val soyoOpeningShot = mapOf(
    "sf01_b01" to "sf01_sh01", "sf01_b02" to "sf01_sh01", "sf01_b03" to "sf01_sh04",
    "sf01_b04" to "sf01_sh05", "sf01_b05" to "sf01_sh06", "sf02_b01" to "sf02_sh01",
    "sf02_b02" to "sf02_sh03", "sf02_b03" to "sf02_sh04", "sf02_b04" to "sf02_sh05",
    "sf02_b05" to "sf02_sh05", "sf03_b01" to "sf03_sh01", "sf03_b02" to "sf03_sh03",
    "sf03_b03" to "sf03_sh03", "sf03_b04" to "sf03_sh04", "sf03_b05" to "sf03_sh06",
    "sf04_b01" to "sf04_sh01", "sf04_b02" to "sf04_sh02", "sf04_b03" to "sf04_sh04",
    "sf04_b04" to "sf04_sh06",
)

private data class SoyoSourceText(val part: String, val line: Int, val channel: String, val text: String)
private data class SoyoPage(val event: SceneSemantic, val end: SceneSemantic, val source: SoyoSourceText, val text: String, val ticks: Int)

private fun soyoInt(fixture: SceneFixture, event: SceneSemantic, key: String): Int {
    val value = event.data[key] as? JsonPrimitive
    return value?.takeUnless { it.isString }?.intOrNull
        ?: fixture.fail("soyo: $key must be a JSON integer: ${event.data}", event.tick)
}

private fun soyoString(fixture: SceneFixture, event: SceneSemantic, key: String): String =
    (event.data[key] as? JsonPrimitive)?.takeIf { it.isString }?.content
        ?: fixture.fail("soyo: $key must be a JSON string: ${event.data}", event.tick)

private fun soyoSource(fixture: SceneFixture, blocks: List<SoyoBlock>): List<SoyoSourceText> {
    val path = fixture.repository.resolve("examples/soyo_route.rpy")
    val source = try {
        Files.readString(path, UTF_8).replace("\r\n", "\n").replace('\r', '\n')
    } catch (failure: Exception) {
        fixture.fail("soyo: cannot read source snapshot $path: ${failure.message}", part = "source")
    }
    fixture.expect(sceneSha256(source.toByteArray(UTF_8)) == SOYO_SOURCE_SHA256,
        "soyo: LF-normalized source snapshot SHA-256 changed: $path", part = "source")
    val lines = source.split('\n')
    val spoken = Regex("""^\s*(n|soyo|anon|anon_in|system)\s+("(?:\\.|[^"\\])*")\s*$""")
    fun decode(value: String, line: Int): String {
        val decoded = try { Json.parseToJsonElement(value) as? JsonPrimitive } catch (_: Exception) { null }
        return decoded?.takeIf { it.isString }?.content
            ?: fixture.fail("soyo: source L$line is not a JSON string", part = "source")
    }
    return blocks.flatMap { block ->
        block.source.mapNotNull { line ->
            val raw = lines.getOrNull(line - 1)
                ?: fixture.fail("soyo: missing source L$line", part = "source")
            if (line == 36 || line == 89) {
                fixture.expect(raw.trimEnd().endsWith(':'), "soyo: choice L$line has no final colon", part = "source")
                SoyoSourceText(block.id, line, "choice", decode(raw.trim().removeSuffix(":").trimEnd(), line))
            } else {
                spoken.matchEntire(raw)?.let { match ->
                    SoyoSourceText(block.id, line, match.groupValues[1], decode(match.groupValues[2], line))
                }
            }
        }
    }
}

internal fun validateSoyoScene(fixture: SceneFixture, events: List<SceneSemantic>, parts: List<String>) {
    fixture.expect(parts.isNotEmpty() && parts.all { it in soyoPartIds } && parts.distinct().size == parts.size &&
        parts.map(soyoPartIds::indexOf).zipWithNext().all { (a, b) -> b == a + 1 },
        "soyo: parts must be a consecutive subset of the 19 selected-route blocks")
    val blocks = parts.map { id -> soyoBlocks.single { it.id == id } }
    val start = events.singleOrNull { it.data.sceneText("kind") == "start" }
        ?: fixture.fail("soyo: expected one start")
    val finish = events.singleOrNull { it.data.sceneText("kind") == "finish" }
        ?: fixture.fail("soyo: expected one finish")
    fixture.expect(events.zipWithNext().all { (a, b) -> a.tick <= b.tick }, "soyo: semantic events are out of order")
    fixture.expect(events.none { it.data.sceneText("kind") == "line" }, "soyo: text rehearsal must not emit legacy line events")
    val kinds = setOf("start", "scope", "enter", "block", "text", "textEnd", "shot", "cue", "finish")
    fixture.expect(events.all { it.data.sceneText("kind") in kinds },
        "soyo: unexpected semantic action outside the text-camera rehearsal contract")
    val calls = fixture.calls.filter { it.tick in start.tick..finish.tick }
    val scope = events.singleOrNull { it.data.sceneText("kind") == "scope" }
        ?: fixture.fail("soyo: each take needs exactly one scope notice", start.tick)
    fixture.expect(scope.tick == start.tick && scope.data.sceneText("mode") == "text-camera-rehearsal" &&
        scope.data.sceneText("sourceSha256") == SOYO_SOURCE_SHA256 && scope.data["choices"] == sceneJson(listOf(36, 89)),
        "soyo: scope must identify text-camera rehearsal, the source SHA and choices [36,89]: ${scope.data}", scope.tick)
    val limitations = (scope.data["limitations"] as? JsonArray)?.mapNotNull {
        (it as? JsonPrimitive)?.takeIf { value -> value.isString && value.content.isNotBlank() }?.content
    }
    val limitationText = limitations.orEmpty().joinToString("；").lowercase()
    fixture.expect(limitations != null && limitations.isNotEmpty() &&
        limitations.size == (scope.data["limitations"] as JsonArray).size &&
        ("道具" in limitationText || "props" in limitationText) &&
        ("表情" in limitationText || "facial" in limitationText || "expressions" in limitationText) &&
        ("布景" in limitationText || "场景" in limitationText || "scenery" in limitationText),
        "soyo: scope limitations must disclose missing props, expressions and scenery", scope.tick)
    fixture.expect(calls.any { it.tick == start.tick && it.subject == fixture.director.getUuid() && it.method == "sendMessage" &&
        it.arguments.firstOrNull().toString().let { text -> "文本与分镜排练" in text && "未演出" in text } },
        "soyo: director did not receive the text-camera rehearsal / 未演出 disclaimer", start.tick)

    val enters = events.filter { it.data.sceneText("kind") == "enter" }
    fixture.expect(enters.map { it.data.sceneText("part") } == parts, "soyo: entered blocks differ from selection", start.tick)
    val blockEvents = events.filter { it.data.sceneText("kind") == "block" }
    fixture.expect(blockEvents.size == blocks.size, "soyo: expected one block event per part", start.tick)
    blocks.zip(enters).forEach { (block, enter) ->
        val event = blockEvents.singleOrNull { it.data.sceneText("beat") == block.id }
            ?: fixture.fail("soyo: missing or repeated block ${block.id}", enter.tick, block.id)
        fixture.expect(event.tick == enter.tick && event.data.sceneText("part") == block.id &&
            event.data.sceneText("scene") == block.scene && event.data.sceneText("location") == block.location &&
            event.data.sceneText("anchor") == SOYO_STAGE_ANCHOR,
            "soyo: block must enter synchronously on the unchanged rehearsal stage: ${event.data}", event.tick, block.id)
    }
    val actors = soyoCast.map { name ->
        fixture.actors.singleOrNull { it.getDisplayName() == name }
            ?: fixture.fail("soyo: missing or ambiguous named actor $name", start.tick)
    }
    validateSoyoCalls(fixture, calls, actors, start.tick, finish.tick)
    val pages = validateSoyoText(fixture, events, calls, soyoSource(fixture, blocks), actors, enters, finish)
    validateSoyoSignature(fixture, events, calls, parts, enters, finish)
    validateSoyoShots(fixture, events, calls, blocks, actors, pages, start.tick)
    if ("sf03_b05" in parts) {
        val silence = pages.filter { it.source.line == 141 }
        val next = pages.firstOrNull { it.source.line == 142 }
        fixture.expect(silence.isNotEmpty() && next != null && silence.last().end.tick + 6 <= next.event.tick,
            "soyo: L141 silence must finish displaying before L142", next?.event?.tick ?: finish.tick, "sf03_b05")
    }
}

private fun validateSoyoCalls(
    fixture: SceneFixture, calls: List<SceneCall>, actors: List<SceneActor>, start: Long, finish: Long,
) {
    val allowed = setOf("teleport", "stopMoving", "stopPath", "face", "facePoint", "faceActor", "lookAt", "lookAtPlayer",
        "clearFace", "releaseMovement", "setSprint", "cancelAction", "clearClip", "setAnimPaused", "setAnimSpeed", "setClipSpeed",
        "clearOffsets", "setGroundOffset", "setYawOffset", "bubble", "sendMessage",
        "cameraTo", "cameraFrame", "cameraFov", "cameraRoll", "cameraClip", "cameraReset")
    calls.forEach { call ->
        fixture.expect(call.method in allowed, "soyo: forbidden non-rehearsal command ${call.method}", call.tick)
        if (call.method.startsWith("camera")) {
            fixture.expect(call.subject == fixture.director.getUuid(), "soyo: camera command did not belong to the director", call.tick)
        }
        if (call.method == "setAnimPaused" || call.method == "setSprint") {
            fixture.expect(call.arguments.firstOrNull() == false, "soyo: ${call.method}(true) is not text-camera rehearsal", call.tick)
        }
        if (call.method in setOf("setAnimSpeed", "setClipSpeed", "setGroundOffset", "setYawOffset")) {
            val expected = if (call.method.endsWith("Speed")) 1.0 else 0.0
            fixture.expect((call.arguments.firstOrNull() as? Number)?.toDouble() == expected,
                "soyo: non-default playback/offset command ${call.method}", call.tick)
        }
    }
    fixture.frames.filter { it.tick in start until finish }.forEach { frame ->
        frame.actors.filter { state -> actors.any { it.getUuid() == state.uuid } }.forEach { state ->
            fixture.expect(state.clip.isEmpty() && state.action.isEmpty() && !state.paused && !state.sprint &&
                state.clipSpeed == 1.0 && state.animSpeed == 1.0 && state.groundOffset == 0.0 && state.yawOffset == 0.0,
                "soyo: rehearsal acquired an animation, action or offset: ${state.json()}", frame.tick)
        }
    }
    val resets = calls.filter { it.method == "cameraReset" }
    fixture.expect(resets.size == 1 && resets.single().tick == finish,
        "soyo: normal completion must return the camera exactly once through common cleanup", finish)
    actors.forEach { actor ->
        val releases = calls.filter { it.subject == actor.getUuid() && it.method == "releaseMovement" }
        fixture.expect(releases.size == 1 && releases.single().tick == finish,
            "soyo: normal completion must release ${actor.getDisplayName()} exactly once through common cleanup", finish)
    }
}

private fun validateSoyoText(
    fixture: SceneFixture, events: List<SceneSemantic>, calls: List<SceneCall>, source: List<SoyoSourceText>,
    actors: List<SceneActor>, enters: List<SceneSemantic>, finish: SceneSemantic,
): List<SoyoPage> {
    val text = events.filter { it.data.sceneText("kind") == "text" }
    val ends = events.filter { it.data.sceneText("kind") == "textEnd" }
    val groups = mutableListOf<MutableList<SceneSemantic>>()
    text.forEach { event ->
        val line = soyoInt(fixture, event, "sourceLine")
        if (groups.lastOrNull()?.last()?.data?.sceneInt("sourceLine") == line) groups.last().add(event)
        else groups.add(mutableListOf(event))
    }
    fixture.expect(groups.map { it.first().data.sceneInt("sourceLine") } == source.map { it.line },
        "soyo: text sourceLine coverage/order changed; expected=${source.map { it.line }}, actual=${groups.map { it.first().data.sceneInt("sourceLine") }}",
        text.firstOrNull()?.tick ?: finish.tick)
    fixture.expect(ends.size == text.size, "soyo: every text page needs exactly one textEnd", finish.tick)
    val result = mutableListOf<SoyoPage>()
    val usedBubbles = mutableSetOf<Int>()
    var previousEnd: Long? = null
    groups.zip(source).forEach { (group, original) ->
        val count = group.size
        val reassembled = StringBuilder()
        group.forEachIndexed { index, event ->
            val page = soyoInt(fixture, event, "page")
            val pages = soyoInt(fixture, event, "pages")
            val ticks = soyoInt(fixture, event, "ticks")
            val value = soyoString(fixture, event, "text")
            fixture.expect(page == index + 1 && pages == count && value.length in 1..54 &&
                event.data.sceneText("part") == original.part && soyoString(fixture, event, "channel") == original.channel,
                "soyo: L${original.line} page/channel/UTF-16 length differs from the source contract: ${event.data}", event.tick)
            fixture.expect(ticks == max(40, (value.length * 20 + 5) / 6) && ticks <= 180,
                "soyo: L${original.line} page $page has wrong reading ticks $ticks for ${value.length} UTF-16 units", event.tick)
            previousEnd?.let { end ->
                fixture.expect(event.tick >= end + if (index == 0) 6 else 0,
                    "soyo: text overlaps or omits the six-tick inter-line pause at L${original.line}/$page", event.tick)
            }
            val end = ends.singleOrNull { it.data.sceneInt("sourceLine") == original.line && it.data.sceneInt("page") == page }
                ?: fixture.fail("soyo: L${original.line} page $page has missing/repeated textEnd", event.tick)
            soyoInt(fixture, end, "sourceLine")
            soyoInt(fixture, end, "page")
            fixture.expect(end.tick == event.tick + ticks && end.data.sceneText("part") == original.part &&
                events.indexOf(end) > events.indexOf(event),
                "soyo: L${original.line} page $page textEnd must occur at start+$ticks, not ${end.tick - event.tick}", end.tick)
            val entryIndex = enters.indexOfFirst { it.data.sceneText("part") == original.part }
            val boundary = enters.getOrNull(entryIndex + 1) ?: finish
            fixture.expect(entryIndex >= 0 && event.tick >= enters[entryIndex].tick && end.tick <= boundary.tick &&
                events.indexOf(end) < events.indexOf(boundary),
                "soyo: part ended before L${original.line} page $page finished displaying", end.tick, original.part)
            val label = when (original.channel) {
                "soyo" -> "素世："
                "anon" -> "爱音："
                "anon_in" -> "[内心·爱音] "
                "choice" -> "[已选回应] "
                "system" -> "[片尾] "
                else -> if (original.line == 193) "[片尾] " else "[旁白] "
            }
            val message = soyoString(fixture, event, "message")
            fixture.expect(message == "$label$value", "soyo: L${original.line} page $page chat has the wrong type label or text: $message", event.tick)
            val chats = calls.filter { it.tick == event.tick && it.subject == fixture.director.getUuid() &&
                it.method == "sendMessage" && it.arguments.firstOrNull() == message }
            fixture.expect(chats.size == 1 && chats.single().order < event.callBoundary && chats.single().camera?.active == true,
                "soyo: L${original.line} page $page needs one actual director chat with an active rehearsal camera", event.tick)
            val bubbles = calls.filter { it.tick == event.tick && it.method == "bubble" }
            val actor = when (original.channel) { "soyo" -> actors[0]; "anon" -> actors[1]; else -> null }
            if (actor == null) {
                fixture.expect(bubbles.isEmpty(), "soyo: ${original.channel} L${original.line} must not become actor dialogue", event.tick)
            } else {
                fixture.expect(bubbles.size == 1 && bubbles.single().order < event.callBoundary && bubbles.single().subject == actor.getUuid() &&
                    bubbles.single().arguments.firstOrNull() == value &&
                    (bubbles.single().arguments.getOrNull(1) as? Number)?.toDouble() == ticks.toDouble(),
                    "soyo: L${original.line} page $page is not backed by the correct actor bubble(text,ticks)", event.tick)
                usedBubbles += bubbles.single().order
            }
            reassembled.append(value)
            previousEnd = end.tick
            result += SoyoPage(event, end, original, value, ticks)
        }
        fixture.expect(reassembled.toString() == original.text,
            "soyo: L${original.line} decoded text changed (including parentheses/selected-choice wording); expected=${original.text}, actual=$reassembled",
            group.first().tick, original.part)
    }
    fixture.expect(calls.filter { it.method == "bubble" }.all { it.order in usedBubbles },
        "soyo: an untraced or extra actor bubble escaped source text coverage", finish.tick)
    return result
}

private fun validateSoyoShots(
    fixture: SceneFixture, events: List<SceneSemantic>, calls: List<SceneCall>, blocks: List<SoyoBlock>,
    actors: List<SceneActor>, pages: List<SoyoPage>, start: Long,
) {
    val shots = events.filter { it.data.sceneText("kind") == "shot" }
    val scheduled = soyoShots.filter { shot -> blocks.any { it.id == shot.part } }
    val opening = soyoShots.single { it.id == soyoOpeningShot.getValue(blocks.first().id) }
    val firstPage = pages.firstOrNull { it.source.line == scheduled.firstOrNull()?.line }
    val openingIsScheduled = scheduled.firstOrNull()?.id == opening.id && firstPage?.event?.tick == start && opening.offset == 0
    val expected = if (openingIsScheduled) scheduled else listOf(opening) + scheduled
    val ids = shots.map { soyoString(fixture, it, "id") }
    val coldIsTraced = !openingIsScheduled && ids == expected.map { it.id }
    fixture.expect(ids == scheduled.map { it.id } || coldIsTraced,
        "soyo: shots differ from the selected original sequence (only one cold opening is permitted); expected=${scheduled.map { it.id }}, actual=$ids", start)
    val moves = calls.filter { it.method == "cameraTo" || it.method == "cameraFrame" }
    val cameraSubjects = if (coldIsTraced) expected else scheduled
    val untracedCold = !coldIsTraced && moves.size == cameraSubjects.size + 1
    fixture.expect(moves.size == cameraSubjects.size || untracedCold,
        "soyo: actual camera placements differ from shots plus one optional cold opening", start)
    val subjects = if (untracedCold) listOf(opening) + cameraSubjects else cameraSubjects
    fixture.expect(moves.isNotEmpty() && moves.first().tick == start,
        "soyo: cold entry did not establish its current opening shot", start)
    if (untracedCold) fixture.expect(moves.first().tick == start, "soyo: an untraced camera placement was not a cold opening", start)
    val assigned = shots.zip(cameraSubjects).associate { (event, spec) -> event to spec }
    shots.forEach { event ->
        val spec = assigned.getValue(event)
        val isCold = coldIsTraced && event === shots.first()
        val page = pages.firstOrNull { it.source.line == spec.line }
        val expectedTick = if (isCold) start else page?.event?.tick?.plus(spec.offset)
        fixture.expect(event.tick == expectedTick && event.data.sceneText("part") == (if (isCold) blocks.first().id else spec.part) &&
            event.data.sceneText("style") == "rehearsal" && event.data.sceneText("mode") == spec.mode &&
            event.data["simulated"] == JsonPrimitive(spec.simulated),
            "soyo: shot ${spec.id} lost its original text checkpoint, mode or simulated flag: ${event.data}", event.tick)
    }
    val claimedLens = mutableSetOf<Int>()
    moves.zip(subjects).forEachIndexed { moveIndex, (move, spec) ->
            val tick = move.tick
            val id = spec.id
            val mode = spec.mode
            val next = moves.getOrNull(moveIndex + 1)?.takeIf { it.tick == tick }?.order ?: Int.MAX_VALUE
            val trace = assigned.entries.firstOrNull { it.value.id == spec.id && it.key.tick == tick }?.key
            fixture.expect((untracedCold && moveIndex == 0 && tick == start) || trace != null,
                "soyo: camera placement $id has no same-tick semantic shot", tick)
            val lens = calls.filter { it.tick == tick && it.order > move.order && it.order < next &&
                it.method in setOf("cameraFov", "cameraRoll", "cameraClip") }
            fixture.expect(lens.map { it.method } == listOf("cameraFov", "cameraRoll", "cameraClip"),
                "soyo: shot $id must place the camera before same-tick FOV/roll/clip commands", tick)
            fixture.expect(trace == null || lens.last().order < trace.callBoundary,
                "soyo: shot $id was reported before its actual camera/lens commands", tick)
            claimedLens += lens.map { it.order }
            val camera = lens.last().camera ?: fixture.fail("soyo: shot $id has no actual camera state", tick)
            val fov = (lens[0].arguments.firstOrNull() as? Number)?.toDouble()
            val roll = (lens[1].arguments.firstOrNull() as? Number)?.toDouble()
            fixture.expect(camera.active && fov != null && fov.isFinite() &&
                fov in 1.0..179.0 && camera.fov == fov &&
                roll != null && roll.isFinite() && camera.roll == roll && lens[2].arguments.firstOrNull() == camera.clip,
                "soyo: shot $id lens/active state differs from actual commands: ${camera.json()}", tick)
            val expectedActors = when (mode) { "soyo" -> listOf(actors[0]); "anon" -> listOf(actors[1]); else -> actors }
            fun actorState(actor: SceneActor): SceneActorState = fixture.calls.lastOrNull {
                it.order < move.order && it.subject == actor.getUuid() && it.actor != null
            }?.actor ?: fixture.frames.lastOrNull { it.tick <= tick }?.actors?.singleOrNull { it.uuid == actor.getUuid() }
                ?: fixture.fail("soyo: shot $id has no actor coordinates", tick)
            val states = expectedActors.map(::actorState)
            val aimed = if (move.method == "cameraFrame") {
                camera.mode == "frame" && camera.subjects.size == expectedActors.size &&
                    camera.subjects.toSet() == expectedActors.map { it.getUuid() }.toSet()
            } else {
                val look = camera.look
                val target = (0..2).map { axis -> states.map { it.position[axis] }.average() }
                camera.mode == "to" && look != null && look.size == 3 && look.all { it.isFinite() } &&
                    abs(look[0] - target[0]) < 0.15 && abs(look[2] - target[2]) < 0.15 && look[1] in target[1]..(target[1] + 2.5)
            }
            fixture.expect(aimed && camera.position?.let { position -> position.size == 3 && position.all { it.isFinite() } } == true,
                "soyo: shot $id does not target ${expectedActors.map { it.getDisplayName() }} at actual coordinates: ${camera.json()}", tick)
            val displayAtTick = calls.filter { call -> call.tick == tick && (call.method == "bubble" ||
                (call.subject == fixture.director.getUuid() && call.method == "sendMessage" &&
                    events.any { event -> event.tick == tick && event.data.sceneText("kind") == "text" &&
                        event.data.sceneText("message") == call.arguments.firstOrNull() })) }
            fixture.expect(displayAtTick.all { it.order > lens.last().order }, "soyo: shot $id camera commands came after its text", tick)
            if (spec.simulated) {
                val entry = events.lastOrNull { it.tick <= tick && it.data.sceneText("kind") == "enter" }?.tick ?: start
                fixture.expect(mode == "two" && calls.any { it.tick in entry..tick && it.subject == fixture.director.getUuid() && it.method == "sendMessage" &&
                    it.arguments.firstOrNull().toString().let { message ->
                        ("未演出" in message || "替代" in message) && ("手" in message || "桌" in message || "道具" in message || "谱夹" in message || "可可" in message) } },
                    "soyo: simulated hand/table shot $id needs an actual two-shot and an honest director notice", tick)
            }
    }
    calls.filter { it.method in setOf("cameraFov", "cameraRoll", "cameraClip") && it.order !in claimedLens }.forEach { call ->
        fixture.expect(call.tick == start && call.method == "cameraClip" && call.arguments.firstOrNull() == true &&
            call.order < moves.first().order,
            "soyo: camera lens command has no corresponding shot", call.tick)
    }
}

private fun validateSoyoSignature(
    fixture: SceneFixture, events: List<SceneSemantic>, calls: List<SceneCall>, parts: List<String>,
    enters: List<SceneSemantic>, finish: SceneSemantic,
) {
    val allCues = events.filter { it.data.sceneText("kind") == "cue" }
    fixture.expect(allCues.all { it.data["rendered"] == JsonPrimitive(false) },
        "soyo: timing cues must never claim a rendered gesture or contact", finish.tick)
    val cues = allCues.filter { it.data.sceneText("id").orEmpty().startsWith("signature_") }
    val expected = if ("sf02_b01" in parts) listOf("signature_contact", "signature_hold_end") else emptyList()
    fixture.expect(cues.map { it.data.sceneText("id") } == expected,
        "soyo: signature timing cues are missing, repeated or outside their source block", finish.tick)
    if (expected.isEmpty()) return
    val contact = cues[0]
    val end = cues[1]
    fixture.expect(cues.all { it.data.sceneText("part") == "sf02_b01" && it.data["rendered"] == JsonPrimitive(false) } &&
        end.tick - contact.tick == 60L,
        "soyo: signature hold must be exactly 60 ticks of unrendered timing rehearsal, got ${end.tick - contact.tick}", end.tick, "sf02_b01")
    val entry = enters.single { it.data.sceneText("part") == "sf02_b01" }
    val boundary = enters.getOrNull(enters.indexOf(entry) + 1) ?: finish
    fixture.expect(contact.tick >= entry.tick && end.tick < boundary.tick,
        "soyo: signature timing was cut by a part boundary", end.tick, "sf02_b01")
    val notices = calls.filter { it.tick in entry.tick..end.tick && it.subject == fixture.director.getUuid() && it.method == "sendMessage" }
        .map { it.arguments.firstOrNull().toString() }
    fixture.expect(notices.any { message -> "计时" in message && ("手指" in message || "指腹" in message) && "接触" in message &&
        listOf("未演出", "未实现", "不是实际", "不是真实", "不代表实际", "并非实际", "非实际", "未实际").any { it in message } },
        "soyo: signature cue must explicitly disclaim actual finger contact; narration alone is not a rendered action", contact.tick, "sf02_b01")
    val sourcePage = events.firstOrNull { it.data.sceneText("kind") == "text" && it.data.sceneInt("sourceLine") == 61 && it.data.sceneInt("page") == 1 }
    fixture.expect(sourcePage?.tick == contact.tick,
        "soyo: signature timing must begin with source L61, not an unrelated pause", contact.tick, "sf02_b01")
}

fun runSoyoSceneRegressionTests(root: Path) {
    val bundle = SceneArtifacts.build(root, "soyo_route")
    check(bundle.definition.parts == soyoPartIds && bundle.definition.entries == soyoPartIds) {
        "soyo manifest must expose all 19 ordered blocks as cold entries"
    }
    check(bundle.definition.actors == soyoCast) { "soyo manifest actor order must be [长崎素世,千早爱音]" }
    val source = Files.readString(bundle.path, UTF_8)
    val full = runSceneRegression(bundle, source)
    check(full.semantic.count { it.data.sceneText("kind") == "shot" } == 23) { "soyo full route must preserve all 23 original shots" }
    for (part in soyoPartIds) {
        compareScenePart(full, runSceneRegression(SceneArtifacts.build(root, bundle.show, part)), part)
    }
    for ((first, second) in soyoPartIds.zipWithNext()) {
        val adjacent = runSceneRegression(SceneArtifacts.build(root, bundle.show, "$first,$second"))
        compareScenePart(full, adjacent, first)
        compareScenePart(full, adjacent, second)
    }
    for (scene in soyoBlocks.map { it.scene }.distinct()) {
        val parts = soyoBlocks.filter { it.scene == scene }.map { it.id }
        val stitched = runSceneRegression(SceneArtifacts.build(root, bundle.show, parts.joinToString(",")))
        parts.forEach { compareScenePart(full, stitched, it) }
    }
    val ending = SceneArtifacts.build(root, bundle.show, "sf04_b02,sf04_b03,sf04_b04")
    verifySceneLifecycle(ending)
    verifyCastPreflight(ending)
    val endingSource = Files.readString(ending.path, UTF_8)
    for (names in listOf(listOf(soyoCast[1]), soyoCast.reversed())) {
        if (names.size == 2) {
            runSceneRegression(ending, endingSource, names)
        } else {
            val missing = SceneHarness.create(ending, endingSource, names)
            missing.interact()
            missing.advance(5)
            missing.expect(!missing.host.errored && missing.semantic.none { it.data.sceneText("kind") == "start" } &&
                missing.calls.none { it.actor != null || it.method.startsWith("camera") } && missing.director.messages.isNotEmpty() &&
                missing.host.stage.size == 0, "soyo: missing 素世 was not rejected without actor/camera writes")
        }
    }
    verifySoyoFormalRejection(root)
    verifySoyoMutations(bundle, source)
    println("soyo scene PASS: selected four-scene route, 19 cold entries, adjacent/four-scene ranges, source/pages/cameras, lifecycle/cast and mutation controls")
}

internal fun validateSoyoSeatSample(fixture: SceneFixture, events: List<SceneSemantic>) {
    val start = events.single { it.data.sceneText("kind") == "start" }.tick
    val finish = events.single { it.data.sceneText("kind") == "finish" }.tick
    fixture.expect(finish - start == 280L, "seat: sample must last 280 ticks", finish)
    val actors = soyoCast.map { name -> fixture.actors.single { it.getDisplayName() == name } }
    val cues = events.filter { it.data.sceneText("kind") == "seat" }
    fixture.expect(cues.map { it.data.sceneText("phase") } == listOf("sit", "seated") &&
        cues.map { it.tick - start } == listOf(0L, 120L) && cues.all { it.data["chair"] == JsonPrimitive(false) },
        "seat: sit/seated cues must occur at 0/120 and disclose missing chair", start)
    val calls = fixture.calls.filter { it.tick in start..finish }
    fixture.expect(calls.any { it.method == "sendMessage" && it.arguments.firstOrNull().toString().let { text ->
        "没有椅子" in text && "不证明椅面支撑" in text && "不演起身" in text } }, "seat: missing scope notice", start)
    val expected = listOf(
        Triple(actors[0].getUuid(), "soyo_seated_probe", start),
        Triple(actors[1].getUuid(), "soyo_sit_probe", start),
        Triple(actors[1].getUuid(), "soyo_seated_probe", start + 120),
    )
    val actual = calls.filter { it.method == "playClip" }
    fixture.expect(actual.map { Triple(it.subject, it.arguments[0], it.tick) } == expected,
        "seat: wrong actual clip actor/order/timing", start)
    actual.forEachIndexed { index, call ->
        fixture.expect(call.arguments[1] == if (index == 1) "once" else "loop", "seat: wrong actual clip mode", call.tick)
        val cue = cues.last { it.tick <= call.tick }
        fixture.expect(call.order < cue.callBoundary, "seat: semantic cue preceded actual clip command", call.tick)
    }
    cues.forEachIndexed { index, cue ->
        val clips = if (index == 0) listOf("soyo_seated_probe", "soyo_sit_probe") else listOf("soyo_seated_probe", "soyo_seated_probe")
        fixture.expect(cue.data["clips"] == sceneJson(clips), "seat: clip cue metadata differs", cue.tick)
    }
    fixture.frames.filter { it.tick in start until finish }.forEach { frame ->
        actors.forEachIndexed { index, actor ->
            val state = frame.actors.single { it.uuid == actor.getUuid() }
            val sitting = index == 1 && frame.tick < start + 120
            fixture.expect(state.clip == if (sitting) "soyo_sit_probe" else "soyo_seated_probe",
                "seat: lost seated body clip", frame.tick)
            fixture.expect(state.clipMode == if (sitting) "once" else "loop", "seat: seated loop lost its mode", frame.tick)
            fixture.expect(!state.paused && state.animSpeed == 1.0 && state.clipSpeed == 1.0 &&
                state.groundOffset == 0.0 && state.yawOffset == 0.0 && state.action.isEmpty() && state.movementHeld && !state.sprint,
                "seat: dirty playback or unowned movement", frame.tick)
        }
    }
    fixture.expect(calls.none { it.method in setOf("attack", "perform", "bubble", "walkTo", "setGroundOffset", "syncClip") },
        "seat: sample acquired unrelated action/dialogue/offset", start)
    fixture.expect(calls.count { it.method == "cameraReset" } == 1 &&
        calls.single { it.method == "cameraReset" }.tick == finish, "seat: camera was not returned exactly once", finish)
}

internal fun runSoyoSeatRegressionTests(root: Path) {
    val bundle = SceneArtifacts.build(root, "soyo_seat_sample")
    check(bundle.parts == listOf("seat") && bundle.definition.actors == soyoCast)
    val source = Files.readString(bundle.path, UTF_8)
    val normal = runSceneRegression(bundle, source)
    val strict = runSceneRegression(bundle, "\"use strict\";\n$source")
    compareScenePart(normal, strict, "seat")
    verifySceneLifecycle(bundle)
    verifyCastPreflight(bundle)
    runSceneRegression(bundle, source, soyoCast.reversed())
    for (wrong in listOf("soyo", "anon1", "")) {
        val fixture = SceneHarness.create(bundle, source)
        fixture.actors[1].fixtureModelId = wrong
        fixture.interact()
        fixture.advance(5)
        fixture.expect(!fixture.host.errored && fixture.semantic.isEmpty() && fixture.host.stage.size == 0 &&
            fixture.calls.all { it.method == "sendMessage" } && fixture.director.messages.any { "独立测试模型" in it },
            "seat: wrong model must reject before actor/camera writes")
    }
    val formal = SceneArtifacts.build(root, bundle.show, rehearsal = false)
    val rejected = SceneHarness.create(formal, Files.readString(formal.path, UTF_8))
    rejected.interact()
    rejected.expect(rejected.semantic.isEmpty() && rejected.calls.all { it.method == "sendMessage" } &&
        rejected.director.messages.any { "只允许排练模式" in it }, "seat: formal mode did not reject before takeover")
    for (tick in listOf(1, 119, 120, 121, 279)) {
        for (death in listOf(false, true)) {
            val fixture = SceneHarness.create(bundle, source)
            fixture.interact()
            fixture.advance(tick)
            if (death) fixture.death(fixture.actors[1]) else fixture.interact(fixture.actors[1])
            SceneHarness.validate(fixture, bundle.parts, if (death) "death" else "stopped")
            SceneHarness.assertQuiescent(fixture, 180)
        }
    }
    for ((anchor, replacement, expectedDetail) in listOf(
        Triple("p.after(120, function () {", "p.after(119, function () {", "sit/seated cues"),
        Triple("p.cue(p.actors[1], \"soyo_seated_probe\", 1.0, \"loop\");", "p.cue(p.actors[0], \"soyo_seated_probe\", 1.0, \"loop\");", "wrong actual clip"),
        Triple("p.cue(p.actors[1], \"soyo_seated_probe\", 1.0, \"loop\");", "p.actors[1].setAnimPaused(true);", "wrong actual clip"),
        Triple(
            "p.cue(p.actors[1], \"soyo_sit_probe\", 1.0, \"once\");\n" +
                "                p.trace(\"seat\", { phase: \"sit\", clips: [\"soyo_seated_probe\", \"soyo_sit_probe\"], chair: false });",
            "p.trace(\"seat\", { phase: \"sit\", clips: [\"soyo_seated_probe\", \"soyo_sit_probe\"], chair: false });\n" +
                "                p.cue(p.actors[1], \"soyo_sit_probe\", 1.0, \"once\");",
            "semantic cue preceded actual clip",
        ),
        Triple(
            "p.cue(p.actors[1], \"soyo_seated_probe\", 1.0, \"loop\");\n" +
                "                    p.trace(\"seat\", { phase: \"seated\", clips: [\"soyo_seated_probe\", \"soyo_seated_probe\"], chair: false });",
            "p.trace(\"seat\", { phase: \"seated\", clips: [\"soyo_seated_probe\", \"soyo_seated_probe\"], chair: false });\n" +
                "                    p.cue(p.actors[1], \"soyo_seated_probe\", 1.0, \"loop\");",
            "semantic cue preceded actual clip",
        ),
    )) {
        val failure = expectSceneFailure("seat mutation") { runSceneRegression(bundle, soyoMutation(source, anchor, replacement)) }
        check("seat:" in failure.message.orEmpty() && expectedDetail in failure.message.orEmpty()) { "$failure" }
    }
    println("seat sample PASS: 280 ticks, 0/120 clip phases, model/formal preflight, stop/death around transition, restart and negative controls; no pose or chair verdict")
}

internal fun validateSoyoCafe(fixture: SceneFixture, events: List<SceneSemantic>, parts: List<String>) {
    val blocks = parts.map { id -> soyoBlocks.single { it.id == id && it.scene == "sf01" } }
    val start = events.single { it.data.sceneText("kind") == "start" }
    val finish = events.single { it.data.sceneText("kind") == "finish" }
    val enters = events.filter { it.data.sceneText("kind") == "enter" }
    val calls = fixture.calls.filter { it.tick in start.tick..finish.tick }
    val actors = soyoCast.map { name -> fixture.actors.single { it.getDisplayName() == name } }
    validateSoyoText(fixture, events, calls, soyoSource(fixture, blocks), actors, enters, finish)
    val expected = listOf(
        listOf("sf01_b01", "soyo", "cafe_invite", "12", "0"),
        listOf("sf01_b01", "anon", "soyo_sit_probe", "13", "0"),
        listOf("sf01_b02", "soyo", "cafe_explain", "16", "0"),
        listOf("sf01_b02", "anon", "cafe_question", "17", "0"),
        listOf("sf01_b02", "soyo", "cafe_explain", "23", "0"),
        listOf("sf01_b03", "soyo", "cafe_push_list", "26", "0"),
        listOf("sf01_b03", "anon", "cafe_read_list", "26", "50"),
    ).filter { it[0] in parts }
    val bodies = events.filter { it.data.sceneText("kind") == "body" }
    fixture.expect(bodies.size == expected.size, "cafe: body coverage differs")
    bodies.zip(expected).forEach { (event, cue) ->
        val line = events.first { it.data.sceneText("kind") == "text" && it.data.sceneInt("sourceLine") == cue[3].toInt() }
        fixture.expect(event.data.sceneText("part") == cue[0] && event.data.sceneText("actor") == cue[1] &&
            event.data.sceneText("clip") == cue[2] && event.tick == line.tick + cue[4].toInt(),
            "cafe: body cue differs from source anchor", event.tick)
        val actor = actors[if (cue[1] == "soyo") 0 else 1]
        val actual = calls.singleOrNull { it.tick == event.tick && it.subject == actor.getUuid() &&
            it.method == "playClip" && it.arguments == listOf(cue[2], "once") }
        fixture.expect(actual != null && actual.order < event.callBoundary,
            "cafe: body cue has no preceding actual clip", event.tick)
        val end = events.firstOrNull { it.data.sceneText("kind") == "bodyEnd" &&
            it.data.sceneText("part") == cue[0] && it.data.sceneText("actor") == cue[1] &&
            it.data.sceneText("asset") == event.data.sceneText("asset") && it.tick > event.tick }
        val duration = when (cue[2]) {
            "soyo_sit_probe" -> 120
            "cafe_explain" -> 80
            "cafe_push_list" -> 100
            else -> 60
        }
        fixture.expect(end?.tick == event.tick + duration && fixture.frames.filter { it.tick in event.tick until event.tick + duration }.all { frame ->
            frame.actors.single { it.uuid == actor.getUuid() }.let { it.clip == cue[2] && it.clipMode == "once" }
        }, "cafe: gesture duration or continuous clip state changed", event.tick)
        fixture.expect(end != null && calls.any { it.tick == end.tick && it.subject == actor.getUuid() &&
            it.method == "playClip" && it.arguments == listOf("soyo_seated_probe", "loop") && it.order < end.callBoundary },
            "cafe: gesture did not return to seated loop", event.tick)
    }
    fixture.expect(events.filter { it.data.sceneText("kind") == "expression" }.all {
        it.data["rendered"] == JsonPrimitive(false)
    }, "cafe: deferred expressions were reported as rendered")
    fixture.expect(calls.any { it.method == "sendMessage" && "没有椅子、桌纸与面部表情" in it.arguments.firstOrNull().toString() },
        "cafe: missing capability disclaimer")
    fixture.expect(calls.none { it.method in setOf("attack", "perform", "setGroundOffset", "syncClip") },
        "cafe: unrelated motion control")
    fixture.expect(fixture.frames.filter { it.tick in start.tick until finish.tick }.all { frame ->
        frame.actors.all { !it.paused && it.animSpeed == 1.0 && it.clipSpeed == 1.0 && it.groundOffset == 0.0 }
    }, "cafe: playback clock or offsets contaminated")
}

internal fun runSoyoCafeRegressionTests(root: Path) {
    val bundle = SceneArtifacts.build(root, "soyo_cafe")
    val full = runSceneRegression(bundle)
    bundle.parts.forEach { part ->
        val single = runSceneRegression(SceneArtifacts.build(root, bundle.show, part))
        compareScenePart(full, single, part)
    }
    bundle.parts.zipWithNext().forEach { (a, b) ->
        runSceneRegression(SceneArtifacts.build(root, bundle.show, "$a,$b"))
    }
    verifySceneLifecycle(bundle)
    verifyCastPreflight(bundle)
    val source = Files.readString(bundle.path, UTF_8)
    for (invalid in listOf("soyo", "")) {
        val fixture = SceneHarness.create(bundle, source)
        fixture.actors[0].fixtureModelId = invalid
        fixture.interact()
        fixture.expect(fixture.semantic.isEmpty() && fixture.calls.all { it.method == "sendMessage" } && fixture.host.stage.size == 0,
            "cafe: wrong model took control")
    }
    val formal = SceneArtifacts.build(root, bundle.show, rehearsal = false)
    val rejected = SceneHarness.create(formal, Files.readString(formal.path, UTF_8))
    rejected.interact()
    rejected.expect(rejected.semantic.isEmpty() && rejected.calls.all { it.method == "sendMessage" }, "cafe: formal candidate took control")
    val mutated = source.replace("p.cue(p.actors[index], cue.clip, 1.0, \"once\");", "p.actors[index].setAnimPaused(true);")
    check(mutated != source)
    val failure = expectSceneFailure("cafe missing actual gesture") { runSceneRegression(bundle, mutated) }
    check("cafe:" in failure.message.orEmpty())
    println("cafe batch PASS: original text, five entries, adjacent parts, actual body cues, cleanup, model/formal rejection and negative control; visual/contact acceptance pending")
}

private fun verifySoyoFormalRejection(root: Path) {
    val bundle = SceneArtifacts.build(root, "soyo_route", "sf04_b02,sf04_b03,sf04_b04", rehearsal = false)
    val fixture = SceneHarness.create(bundle, Files.readString(bundle.path, UTF_8))
    fixture.interact()
    fixture.runToFinish()
    fixture.expect(!fixture.host.errored, "soyo: prepare rejection must use the guarded common finish, not host failure")
    val failure = expectSceneFailure("soyo formal performance rejection") { SceneHarness.validate(fixture, bundle.parts) }
    fixture.expect("expected finish=complete" in failure.message.orEmpty(), "soyo: formal rejection failed for an unrelated reason")
    SceneHarness.validate(fixture, bundle.parts, "error")
    val finish = fixture.semantic.single { it.data.sceneText("kind") == "finish" }
    fixture.expect(finish.tick == 0L && finish.data.sceneText("detail").orEmpty().contains("文本与分镜排练") &&
        fixture.semantic.none { it.data.sceneText("kind") in setOf("enter", "block", "text", "shot", "cue") } &&
        fixture.calls.none { it.method in setOf("bubble", "teleport", "cameraTo", "cameraFrame") },
        "soyo: -Prehearsal=false must reject in prepare before any scene/text/camera placement", finish.tick)
    SceneHarness.assertQuiescent(fixture, 180)
}

private fun soyoMutation(source: String, anchor: String, replacement: String): String {
    check(anchor.isNotEmpty() && anchor != replacement && source.indexOf(anchor) >= 0 && source.indexOf(anchor) == source.lastIndexOf(anchor)) {
        "soyo mutation anchor changed or is not unique: $anchor"
    }
    return source.replace(anchor, replacement).also { check(it != source) { "soyo mutation was a no-op" } }
}

private fun verifySoyoMutations(bundle: SceneBundle, source: String) {
    fun reject(label: String, mutated: String, detail: String) {
        val fixture = SceneHarness.create(bundle, mutated)
        fixture.interact()
        fixture.runToFinish()
        fixture.expect(!fixture.host.errored && fixture.parseErrors.isEmpty(), "soyo: $label broke JS instead of exercising a contract")
        val finish = fixture.semantic.singleOrNull { it.data.sceneText("kind") == "finish" }
        fixture.expect(finish?.data?.sceneText("reason") == "complete", "soyo: $label aborted playback instead of reaching the semantic negative control")
        val failure = expectSceneFailure("soyo $label") { SceneHarness.validate(fixture, bundle.parts) }
        check("soyo:" in failure.message.orEmpty() && detail in failure.message.orEmpty()) {
            "soyo mutation '$label' failed for the wrong reason: $failure"
        }
        SceneHarness.validateRestored(fixture)
        SceneHarness.assertQuiescent(fixture, 180)
    }
    val original = "[15, \"soyo\", \"温柔是分工，不是天赋。\"]"
    reject("changed source wording", soyoMutation(source, original,
        "[15, \"soyo\", \"温柔是天赋，不是分工。\"]"), "decoded text changed")
    reject("changed source speaker", soyoMutation(source, original,
        "[15, \"anon\", \"温柔是分工，不是天赋。\"]"), "page/channel/UTF-16")
    reject("deleted source text", soyoMutation(source, "[10, \"n\", \"（咖啡店二层 ／ 午休 ／ 靠窗的位置）\"],", ""),
        "sourceLine coverage/order")
    reject("choice became actor speech", soyoMutation(source,
        "[36, \"choice\", \"接受交易——但我也要知道你在交易什么\"]",
        "[36, \"anon\", \"接受交易——但我也要知道你在交易什么\"]"), "page/channel/UTF-16")
    reject("wrong actual bubble actor", soyoMutation(source,
        "p.actors[channel === \"soyo\" ? 0 : 1].bubble(item.text, item.ticks);",
        "p.actors[channel === \"soyo\" ? 1 : 0].bubble(item.text, item.ticks);"), "correct actor bubble")
    reject("deleted semantic shot", soyoMutation(source,
        "if (record) p.trace(\"shot\", { id: id, style: \"rehearsal\", mode: shot[0], simulated: shot[1] });",
        "if (record && id !== \"sf01_sh02\") p.trace(\"shot\", { id: id, style: \"rehearsal\", mode: shot[0], simulated: shot[1] });"),
        "shots differ")
    reject("shot without actual camera placement", soyoMutation(source,
        "function camera(p, id, record) {",
        "function camera(p, id, record) {\n" +
            "        if (id === \"sf01_sh02\" && record) { p.trace(\"shot\", { id: id, style: \"rehearsal\", mode: \"anon\", simulated: false }); return; }"),
        "camera placement")
    reject("close has no active lens command", soyoMutation(source,
        "p.player.cameraFov(42, 0);", "/* deliberately omitted close lens command */"), "FOV/roll/clip")
    reject("early textEnd", soyoMutation(source, "p.after(item.at + item.ticks, function () {",
        "p.after(item.at + item.ticks - 1, function () {"), "textEnd must occur")
    reject("signature hold one tick short", soyoMutation(source, "p.after(item.at + 60, function () {",
        "p.after(item.at + 59, function () {"), "exactly 60 ticks")
    reject("close targets the other actor", soyoMutation(source,
        "p.z(forward + facing * 1.7, 2.6), p.x(forward, 0), p.ground + 1.32, p.z(forward, 0), 0);",
        "p.z(forward + facing * 1.7, 2.6), p.x(-forward, 0), p.ground + 1.32, p.z(-forward, 0), 0);"),
        "actual coordinates")
    reject("two-shot targets one actor", soyoMutation(source,
        "p.player.cameraFrame(p.x(0, 4.8), p.ground + 1.45, p.z(0, 4.8), p.actors, 0);",
        "p.player.cameraFrame(p.x(0, 4.8), p.ground + 1.45, p.z(0, 4.8), [p.actors[0]], 0);"),
        "actual coordinates")
}
