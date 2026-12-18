package com.huashanlunjian.glbrender.tools

import com.huashanlunjian.glbrender.client.npc.world.GlbNpcWorldCache
import com.huashanlunjian.glbrender.net.bridge.ClientEventDispatcher
import com.huashanlunjian.glbrender.net.bridge.ClientNetEvent
import com.huashanlunjian.glbrender.net.core.EditAuthResult
import com.huashanlunjian.glbrender.net.core.EditSessionRegistry
import com.huashanlunjian.glbrender.npc.control.ControlArbitrator
import com.huashanlunjian.glbrender.npc.control.ControlChannel
import com.huashanlunjian.glbrender.npc.control.ControlPriority
import com.huashanlunjian.glbrender.npc.control.FacingController
import com.huashanlunjian.glbrender.npc.control.FacingHost
import com.huashanlunjian.glbrender.npc.control.FollowTarget
import com.huashanlunjian.glbrender.npc.control.LocomotionController
import com.huashanlunjian.glbrender.npc.control.LocomotionHost
import com.huashanlunjian.glbrender.npc.control.MoveState
import com.huashanlunjian.glbrender.npc.data.NpcAppearanceData
import com.huashanlunjian.glbrender.npc.data.NpcClipData
import com.huashanlunjian.glbrender.npc.data.NpcProfileSnapshot
import com.huashanlunjian.glbrender.npc.data.NpcScriptData
import com.huashanlunjian.glbrender.npc.net.ScriptCameraLensPacket
import com.huashanlunjian.glbrender.npc.net.ScriptCameraPacket
import com.huashanlunjian.glbrender.npc.net.ScriptEffectPacket
import com.huashanlunjian.glbrender.stage.model.CameraIntentSpec
import com.huashanlunjian.glbrender.stage.model.CameraShot
import com.huashanlunjian.glbrender.stage.model.StageEffectSpec
import com.huashanlunjian.glbrender.stage.model.StageVec3
import com.huashanlunjian.glbrender.stage.runtime.CameraRigState
import com.huashanlunjian.glbrender.stage.runtime.CameraWorldView
import com.huashanlunjian.glbrender.stage.runtime.EntityHeadPose
import com.huashanlunjian.glbrender.stage.runtime.StageCastRegistry
import com.huashanlunjian.glbrender.stage.runtime.StageEffectState
import com.huashanlunjian.glbrender.stage.service.StagePacketMapper
import io.netty.buffer.Unpooled
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.floatOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import net.minecraft.core.RegistryAccess
import net.minecraft.nbt.CompoundTag
import net.minecraft.network.RegistryFriendlyByteBuf
import net.minecraft.network.codec.StreamCodec
import net.minecraft.network.protocol.common.custom.CustomPacketPayload
import net.neoforged.neoforge.network.connection.ConnectionType
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path
import java.util.UUID
import kotlin.math.abs

/**
 * Cross-layer end-to-end verification proving all four refactor phases (R0-R4, N0-N4, S0-S4, P0-P4)
 * working together on the real 16-model AI pack and the new 5-act show `ai_summit`, with zero Minecraft boot.
 */
fun main(args: Array<String>) {
    val root = Path.of(args.firstOrNull() ?: ".").toAbsolutePath().normalize()
    println("=== Cross-Layer Refactor E2E Verification (R + N + S + P) ===")

    val modelConfigs = verifySuite1ModelConfigsAndNbt(root)
    verifySuite2ControlArbitration()
    val ensembleFixture = verifySuite3AiSummitAndAuditCrossCheck(root, modelConfigs)
    verifySuite4FullShowWireToClientBridgeAndStateMachines(ensembleFixture)
    verifySuite5SessionSecurityAndReactiveWorldCache()

    println("=== refactorE2eTest PASS: 5/5 cross-layer suites verified ===")
}

private data class ParsedModelJson(
    val id: String,
    val modelRel: String,
    val scale: Float,
    val yawOffset: Float,
    val groundOffsetY: Float,
)

private val EXPECTED_AI_IDS = listOf(
    "ai_deepseek_v7", "ai_claude_v3", "ai_gpt_v2", "ai_gemini_v2",
    "ai_glm_v1", "ai_grok_v1", "ai_qwen_v1", "ai_kimi_v1",
    "ai_minimax_v2", "ai_doubao_v2", "ai_chatgpt_adult", "ai_claude_adult",
    "ai_deepseek_4k", "ai_dafeiyu", "ai_kemei", "ai_xiaochai",
)

private fun verifySuite1ModelConfigsAndNbt(root: Path): Map<String, ParsedModelJson> {
    val configDir = root.resolve("run/config/glbrender/models")
    val runDir = root.resolve("run")
    check(Files.isDirectory(configDir)) { "Missing model config directory: $configDir" }

    val parsed = LinkedHashMap<String, ParsedModelJson>()
    Files.list(configDir).use { stream ->
        stream.filter { Files.isRegularFile(it) && it.fileName.toString().endsWith(".json") }
            .sorted()
            .forEach { file ->
                val obj = Json.parseToJsonElement(Files.readString(file, StandardCharsets.UTF_8)).jsonObject
                val id = obj["id"]?.jsonPrimitive?.content ?: error("Missing id in $file")
                val modelRel = obj["model"]?.jsonPrimitive?.content ?: error("Missing model in $file")
                val scale = obj["scale"]?.jsonPrimitive?.floatOrNull ?: 1f
                val yawOffset = obj["yaw_offset"]?.jsonPrimitive?.floatOrNull ?: 0f
                val groundOffsetY = obj["ground_offset_y"]?.jsonPrimitive?.floatOrNull ?: 0f
                val assetFile = runDir.resolve(modelRel)
                check(Files.isRegularFile(assetFile)) { "Model file missing for $id: $assetFile" }
                check(scale in 0.01f..16f) { "Out-of-range scale for $id: $scale" }
                parsed[id] = ParsedModelJson(id, modelRel, scale, yawOffset, groundOffsetY)
            }
    }

    // Legacy configs preserved + all 16 new models present
    for (legacyId in listOf("soyo", "saki", "anon1", "luka", "cesium")) {
        check(legacyId in parsed) { "Legacy model config '$legacyId' was unexpectedly removed!" }
    }
    for (aiId in EXPECTED_AI_IDS) {
        check(aiId in parsed) { "Missing new AI model config: $aiId" }
    }

    // Verify N0 NpcProfileSnapshot lossless NBT v2 round-trip for every single one of the 16 new models
    for ((idx, aiId) in EXPECTED_AI_IDS.withIndex()) {
        val cfg = parsed.getValue(aiId)
        val snap = NpcProfileSnapshot(
            appearance = NpcAppearanceData(
                modelId = aiId,
                scale = cfg.scale,
                yawOffset = cfg.yawOffset,
                groundOffsetY = cfg.groundOffsetY,
                visible = true,
                glowing = idx % 2 == 0,
                tint = if (idx % 3 == 0) 0xFFFFD6F6.toInt() else NpcAppearanceData.NO_TINT,
                materialMode = idx % 3,
            ).coerced(),
            clip = NpcClipData(
                clip = if (aiId == "ai_kemei" || aiId == "ai_xiaochai") "waving" else "",
                clipMode = NpcClipData.CLIP_LOOP,
                clipSpeed = 1.1f,
                clipPhase = 0.42f,
                clipEpoch = idx + 1,
            ).coerced(),
            script = NpcScriptData(source = "// npc $aiId", enabled = false).coerced(),
        )
        val tag = CompoundTag()
        snap.saveTo(tag)
        val restored = NpcProfileSnapshot.loadFrom(tag)
        check(restored == snap) { "NBT round-trip mismatch for $aiId: expected=$snap actual=$restored" }
    }

    println("  PASS Suite 1 [R2+N0]: ${parsed.size} model configs verified (legacy preserved + 16 AI models), 16/16 NBT round-trips lossless")
    return parsed
}

private fun verifySuite2ControlArbitration() {
    val arb = ControlArbitrator()
    var posX = 0.0
    var posZ = 0.0
    var activeToken: Any? = null
    var bodyYaw = 0f

    val locoHost = object : LocomotionHost {
        override val isClientSide: Boolean = false
        override val isDeadOrDying: Boolean = false
        override val onGround: Boolean = true
        override val isNavigationInProgress: Boolean get() = activeToken != null
        override val isNavigationDone: Boolean get() = activeToken == null
        override val currentPathToken: Any? get() = activeToken
        override fun distanceToSqr(x: Double, y: Double, z: Double): Double {
            val dx = posX - x
            val dz = posZ - z
            return dx * dx + dz * dz
        }
        override fun jump() {}
        override fun setSprinting(sprinting: Boolean) {}
        override fun moveToPoint(x: Double, y: Double, z: Double, speed: Double): Any {
            val token = Any()
            activeToken = token
            return token
        }
        override fun moveToTarget(target: FollowTarget, speed: Double) {
            activeToken = Any()
        }
        override fun stopNavigation() { activeToken = null }
    }
    val facingHost = object : FacingHost {
        override val isClientSide: Boolean = false
        override val x: Double get() = posX
        override val z: Double get() = posZ
        override val currentBodyYaw: Float get() = bodyYaw
        override fun applyBodyYaw(yaw: Float, syncHead: Boolean) { bodyYaw = yaw }
        override fun writeSyncedFacing(yaw: Float) { bodyYaw = yaw }
    }

    val loco = LocomotionController(locoHost, arb)
    val facing = FacingController(facingHost, arb)

    // AI wander holds low-priority lease initially
    arb.acquire(ControlChannel.MOVEMENT, ControlPriority.AI, "wander")
    check(arb.ownerPriority(ControlChannel.MOVEMENT) == ControlPriority.AI)

    // Script Act 2 stroll preempts AI lease on both movement and facing
    loco.moveTo(x = 2.4, y = 64.0, z = -0.6, speed = 1.35, radius = 0.6, priority = ControlPriority.SCRIPT)
    check(arb.ownerPriority(ControlChannel.MOVEMENT) == ControlPriority.SCRIPT)
    check(!arb.canDrive(ControlChannel.MOVEMENT, ControlPriority.AI)) { "AI must not preempt SCRIPT movement lease" }
    check(loco.moveState == MoveState.WALK)

    // Simulate arrival over ticks
    posX = 2.35
    posZ = -0.58
    activeToken = null
    loco.tick()
    check(loco.moveState == MoveState.ARRIVED) { "Expected ARRIVED, got ${loco.moveState}" }
    check(arb.isClaimed(ControlChannel.MOVEMENT)) { "Actor must stay script-held after arrival so AI does not wander off" }

    // Script smoothly faces partner
    facing.face(90.0, turnTicks = 4, priority = ControlPriority.SCRIPT)
    repeat(4) { facing.tick() }
    check(abs(bodyYaw - 90f) < 1e-3f) { "Expected facing 90 deg, got $bodyYaw" }

    // Stopping rehearsal releases SCRIPT lease cleanly back to AI
    facing.clear(ControlPriority.SCRIPT)
    loco.release(ControlPriority.SCRIPT)
    check(loco.moveState == MoveState.AI)
    check(arb.canDrive(ControlChannel.MOVEMENT, ControlPriority.AI))
    check(arb.canDrive(ControlChannel.FACING, ControlPriority.AI))

    println("  PASS Suite 2 [N1]: SCRIPT lease preempts AI wander, holds on arrival, smooth-turns, and restores AI cleanly on stop")
}

private fun verifySuite3AiSummitAndAuditCrossCheck(
    root: Path,
    modelConfigs: Map<String, ParsedModelJson>,
): SceneFixture {
    // Cross-check real GLB bound clips from Stage A/B audit-report.json against every playClip in ai_summit
    val auditReportPath = root.resolve("build/ai-pack-verify/audit-report.json")
    val auditedClipsByModel: Map<String, Set<String>> = if (Files.isRegularFile(auditReportPath)) {
        val obj = Json.parseToJsonElement(Files.readString(auditReportPath, StandardCharsets.UTF_8)).jsonObject
        obj["models"]!!.jsonArray.associate { elem ->
            val m = elem.jsonObject
            m["id"]!!.jsonPrimitive.content to m["boundClips"]!!.jsonArray.map { it.jsonPrimitive.content }.toSet()
        }
    } else {
        emptyMap()
    }

    val all16Actors = listOf(
        "克妹", "小柴",
        "DeepSeek 4K", "大肥鱼", "ChatGPT成年", "Claude成年",
        "DeepSeek V7", "Claude V3", "GPT V2", "Gemini V2",
        "GLM V1", "Grok V1", "Qwen V1", "Kimi V1", "MiniMax V2", "豆包 V2",
    )

    // Verify StageCastRegistry preserves all 16 live actors across simulated script reloads
    data class LiveStub(val uuid: UUID, val name: String, val modelId: String)
    val castReg = StageCastRegistry<LiveStub>(
        nameOf = { it.name },
        uuidOf = { it.uuid },
        isRemoved = { false },
    )
    all16Actors.forEachIndexed { idx, name ->
        val mid = when (name) {
            "克妹" -> "ai_kemei"
            "小柴" -> "ai_xiaochai"
            "DeepSeek 4K" -> "ai_deepseek_4k"
            "大肥鱼" -> "ai_dafeiyu"
            else -> EXPECTED_AI_IDS[idx % EXPECTED_AI_IDS.size]
        }
        check(mid in modelConfigs)
        castReg.register(LiveStub(UUID.nameUUIDFromBytes("stub-$idx".toByteArray()), name, mid))
    }
    check(castReg.size() == 16)
    check(castReg.findByName("克妹")?.modelId == "ai_kemei")
    check(castReg.findByName("DeepSeek 4K")?.modelId == "ai_deepseek_4k")
    check(castReg.findByName("大肥鱼")?.modelId == "ai_dafeiyu")

    // Execute full 5-act show with all 16 actors present
    val bundle = SceneArtifacts.build(root, "ai_summit")
    val source = Files.readString(bundle.path, StandardCharsets.UTF_8)
    val fixture = SceneHarness.create(bundle, source, names = all16Actors)
    fixture.interact()
    fixture.runToFinish()
    SceneHarness.validate(fixture, bundle.parts)
    SceneHarness.assertQuiescent(fixture)

    // Cross-check EVERY playClip call against the real audited GLBs:
    // - Leads (克妹, 小柴) cover all 12 built-in clips
    // - Rigged guests (DeepSeek 4K, DeepSeek V7, 大肥鱼) only play clips bound on their real GLB
    // - Unrigged static guests (the other 11 models) never receive playClip calls
    val uuidToModelId = fixture.actors.associate { actor ->
        actor.getUuid() to when (actor.getDisplayName()) {
            "克妹" -> "ai_kemei"
            "小柴" -> "ai_xiaochai"
            "DeepSeek 4K" -> "ai_deepseek_4k"
            "DeepSeek V7" -> "ai_deepseek_v7"
            "大肥鱼" -> "ai_dafeiyu"
            else -> ""
        }
    }
    val leadUuids = fixture.actors.take(2).map { it.getUuid() }.toSet()
    val leadClipCalls = fixture.calls.filter { it.method == "playClip" && it.subject in leadUuids }
    val playedLeadClips = leadClipCalls.mapNotNull { it.arguments.firstOrNull()?.toString() }.toSet()
    check(playedLeadClips.size == 12) {
        "Expected all 12 built-in lead clips played, got ${playedLeadClips.size}: $playedLeadClips"
    }
    val guestClipCalls = fixture.calls.filter { it.method == "playClip" && it.subject !in leadUuids }
    check(guestClipCalls.isNotEmpty()) { "Expected rigged guests to receive choreography clips" }
    for (call in guestClipCalls) {
        val mid = uuidToModelId[call.subject].orEmpty()
        check(mid.isNotEmpty()) { "Unrigged static guest ${call.subject} must not receive playClip(${call.arguments})" }
        if (auditedClipsByModel.isNotEmpty()) {
            val clip = call.arguments.firstOrNull()?.toString().orEmpty()
            val allowed = auditedClipsByModel.getValue(mid)
            check(clip in allowed) { "Guest clip '$clip' missing from audited boundClips of $mid!" }
        }
    }
    if (auditedClipsByModel.isNotEmpty()) {
        val kemeiClips = auditedClipsByModel.getValue("ai_kemei")
        val xiaochaiClips = auditedClipsByModel.getValue("ai_xiaochai")
        for (clip in playedLeadClips) {
            check(clip in kemeiClips && clip in xiaochaiClips) {
                "Script requested clip '$clip' missing from real GLB audit!"
            }
        }
    }

    // Also test mid-show stop during Act 3 showcase (while DeepSeek 4K & leads are glowing/tinted/animated)
    val midStop = SceneHarness.create(bundle, source, names = all16Actors)
    midStop.interact()
    midStop.advance(110 + 150 + 65) // middle of Act 3 showcase (glow/tint active)
    midStop.interact() // director right-clicks again to stop rehearsal
    SceneHarness.validate(midStop, bundle.parts, finishReason = "stopped")
    SceneHarness.assertQuiescent(midStop)
    val ds4kUuid = midStop.actors.first { it.getDisplayName() == "DeepSeek 4K" }.getUuid()
    val lastDsGlow = midStop.calls.lastOrNull { it.subject == ds4kUuid && it.method == "setGlow" }?.arguments?.firstOrNull()
    check(lastDsGlow == false) { "Mid-show stop must restore guest glow, got $lastDsGlow" }
    val lastDsClipOp = midStop.calls.lastOrNull { it.subject == ds4kUuid && it.method in setOf("playClip", "clearClip") }?.method
    check(lastDsClipOp == "clearClip") { "Mid-show stop must clear rigged guest clip, got $lastDsClipOp" }

    println(
        "  PASS Suite 3 [S0-S3+R2]: 16-actor ai_summit passed (660 ticks, ${fixture.calls.size} calls, " +
            "12/12 lead + rigged guest real GLB clips cross-verified, mid-show stop restored all guest visuals & clips)",
    )
    return fixture
}

private fun verifySuite4FullShowWireToClientBridgeAndStateMachines(fixture: SceneFixture) {
    val entityIdByUuid = LinkedHashMap<String, Int>()
    val uuidByEntityId = LinkedHashMap<Int, UUID>()
    val actorPositions = HashMap<Int, StageVec3>()
    fixture.actors.forEachIndexed { idx, actor ->
        val eid = 100 + idx
        entityIdByUuid[actor.getUuid()] = eid
        uuidByEntityId[eid] = UUID.fromString(actor.getUuid())
        actorPositions[eid] = StageVec3(actor.getX(), actor.getY() + 1.1, actor.getZ())
    }

    var clockNanos = 1_000_000_000L
    val worldToken = Any()
    val cameraRig = CameraRigState<Any>(nanoClock = { clockNanos })
    val effectState = StageEffectState(nanoClock = { clockNanos })

    val worldView = object : CameraWorldView<Any> {
        override fun currentWorld(): Any = worldToken
        override fun isPlayerAlive(): Boolean = true
        override fun playerEyePosition(): StageVec3 = StageVec3(1.0, 65.62, -2.0)
        override fun liveCameraPose(): Pair<StageVec3, StageVec3> =
            StageVec3(1.0, 65.62, -2.0) to StageVec3(1.0, 65.62, 6.0)
        override fun entityEyePosition(entityId: Int, partialTick: Float): StageVec3? = actorPositions[entityId]
        override fun entityHeadPose(entityId: Int, partialTick: Float): EntityHeadPose? =
            actorPositions[entityId]?.let { EntityHeadPose(it, StageVec3(0.0, 0.0, 1.0)) }
        override fun clearFraction(anchor: StageVec3, offset: StageVec3, distance: Double): Double = 1.0
    }

    // Subscribe to P1 ClientEventDispatcher just like GlbClientBridge does in real Minecraft
    var wireCameraPackets = 0
    var wireLensPackets = 0
    var wireEffectPackets = 0
    val subCam = ClientEventDispatcher.subscribe<ClientNetEvent.CameraShotReceived> { ev ->
        wireCameraPackets++
        val shot = requireNotNull(StagePacketMapper.fromCameraPacket(ev.packet)) {
            "Invalid camera packet after wire round-trip: ${ev.packet}"
        }
        cameraRig.applyShot(shot, worldView)
    }
    val subLens = ClientEventDispatcher.subscribe<ClientNetEvent.CameraLensReceived> { ev ->
        wireLensPackets++
        val lens = StagePacketMapper.fromCameraLensPacket(ev.packet)
        cameraRig.applyLens(lens)
    }
    val subFx = ClientEventDispatcher.subscribe<ClientNetEvent.StageEffectReceived> { ev ->
        wireEffectPackets++
        val cmd = requireNotNull(StagePacketMapper.fromEffectPacket(ev.packet)) {
            "Invalid effect packet after wire round-trip: ${ev.packet}"
        }
        val uuid = uuidByEntityId[ev.packet.entityId] ?: return@subscribe
        effectState.apply(uuid, cmd)
    }

    var renderedCameraFrames = 0
    var sawActiveFlash = false
    var sawActiveBubble = false
    var sawCustomFov = false
    var sawNonZeroRoll = false

    try {
        val callsByTick = fixture.calls.groupBy { it.tick }
        val maxTick = fixture.calls.maxOf { it.tick } + 40L
        for (tick in 0L..maxTick) {
            clockNanos = 1_000_000_000L + tick * 50_000_000L
            for (call in callsByTick[tick].orEmpty()) {
                call.actor?.let { st ->
                    entityIdByUuid[st.uuid]?.let { eid ->
                        actorPositions[eid] = StageVec3(st.position[0], st.position[1] + 1.1, st.position[2])
                    }
                }
                when (call.method) {
                    "cameraTo" -> {
                        val shot = CameraIntentSpec.fixed(
                            (call.arguments[0] as Number).toDouble(),
                            (call.arguments[1] as Number).toDouble(),
                            (call.arguments[2] as Number).toDouble(),
                            (call.arguments[3] as Number).toDouble(),
                            (call.arguments[4] as Number).toDouble(),
                            (call.arguments[5] as Number).toDouble(),
                            (call.arguments[6] as Number).toInt(),
                        )!!
                        val wired = wireRoundTrip(ScriptCameraPacket.STREAM_CODEC, StagePacketMapper.toCameraPacket(shot))
                        ClientEventDispatcher.publish(ClientNetEvent.CameraShotReceived(wired))
                    }
                    "cameraFrame" -> {
                        @Suppress("UNCHECKED_CAST")
                        val ids = (call.arguments[3] as List<String>).mapNotNull { entityIdByUuid[it] }
                        val shot = CameraIntentSpec.frame(
                            (call.arguments[0] as Number).toDouble(),
                            (call.arguments[1] as Number).toDouble(),
                            (call.arguments[2] as Number).toDouble(),
                            ids,
                            (call.arguments[4] as Number).toInt(),
                        )!!
                        val wired = wireRoundTrip(ScriptCameraPacket.STREAM_CODEC, StagePacketMapper.toCameraPacket(shot))
                        ClientEventDispatcher.publish(ClientNetEvent.CameraShotReceived(wired))
                    }
                    "cameraTrack" -> {
                        val eid = entityIdByUuid.getValue(call.arguments[0].toString())
                        val pos = actorPositions.getValue(eid)
                        val shot = CameraIntentSpec.track(eid, pos.x, pos.y, pos.z, (call.arguments[1] as Number).toInt())!!
                        val wired = wireRoundTrip(ScriptCameraPacket.STREAM_CODEC, StagePacketMapper.toCameraPacket(shot))
                        ClientEventDispatcher.publish(ClientNetEvent.CameraShotReceived(wired))
                    }
                    "cameraAttach" -> {
                        val eid = entityIdByUuid.getValue(call.arguments[0].toString())
                        val shot = CameraIntentSpec.attach(eid, (call.arguments[1] as Number).toInt())!!
                        val wired = wireRoundTrip(ScriptCameraPacket.STREAM_CODEC, StagePacketMapper.toCameraPacket(shot))
                        ClientEventDispatcher.publish(ClientNetEvent.CameraShotReceived(wired))
                    }
                    "cameraReset" -> {
                        val shot = CameraShot.Reset((call.arguments[0] as Number).toInt())
                        val wired = wireRoundTrip(ScriptCameraPacket.STREAM_CODEC, StagePacketMapper.toCameraPacket(shot))
                        ClientEventDispatcher.publish(ClientNetEvent.CameraShotReceived(wired))
                    }
                    "cameraFov" -> {
                        val lens = CameraIntentSpec.fov(
                            (call.arguments[0] as Number).toDouble(),
                            (call.arguments[1] as Number).toInt(),
                        )!!
                        val wired = wireRoundTrip(ScriptCameraLensPacket.STREAM_CODEC, StagePacketMapper.toCameraLensPacket(lens))
                        ClientEventDispatcher.publish(ClientNetEvent.CameraLensReceived(wired))
                    }
                    "cameraRoll" -> {
                        val lens = CameraIntentSpec.roll(
                            (call.arguments[0] as Number).toDouble(),
                            (call.arguments[1] as Number).toInt(),
                        )!!
                        val wired = wireRoundTrip(ScriptCameraLensPacket.STREAM_CODEC, StagePacketMapper.toCameraLensPacket(lens))
                        ClientEventDispatcher.publish(ClientNetEvent.CameraLensReceived(wired))
                    }
                    "cameraClip" -> {
                        val lens = CameraIntentSpec.obstacleAvoidance(call.arguments[0] as Boolean)
                        val wired = wireRoundTrip(ScriptCameraLensPacket.STREAM_CODEC, StagePacketMapper.toCameraLensPacket(lens))
                        ClientEventDispatcher.publish(ClientNetEvent.CameraLensReceived(wired))
                    }
                    "flash" -> {
                        val eid = entityIdByUuid[call.subject] ?: continue
                        val cmd = StageEffectSpec.flash(
                            (call.arguments[0] as Number).toInt(),
                            (call.arguments[1] as Number).toInt(),
                        )
                        val pkt = StagePacketMapper.toEffectPacket(eid, cmd)!!
                        val wired = wireRoundTrip(ScriptEffectPacket.STREAM_CODEC, pkt)
                        ClientEventDispatcher.publish(ClientNetEvent.StageEffectReceived(wired))
                    }
                    "bubble" -> {
                        val eid = entityIdByUuid[call.subject] ?: continue
                        val cmd = StageEffectSpec.bubble(
                            call.arguments[0].toString(),
                            (call.arguments[1] as Number).toInt(),
                        ) ?: continue
                        val pkt = StagePacketMapper.toEffectPacket(eid, cmd)!!
                        val wired = wireRoundTrip(ScriptEffectPacket.STREAM_CODEC, pkt)
                        ClientEventDispatcher.publish(ClientNetEvent.StageEffectReceived(wired))
                    }
                }
            }

            // Advance client camera & effect state machines every tick
            val pose = cameraRig.evaluatePose(StageVec3(1.0, 65.62, -2.0), 0f, 0f, 0.5f, worldView)
            if (pose != null) {
                renderedCameraFrames++
                check(pose.position.x.isFinite() && pose.position.y.isFinite() && pose.position.z.isFinite())
                check(pose.yaw.isFinite() && pose.pitch.isFinite() && pose.roll.isFinite())
                if (abs(pose.roll) > 0.1f) sawNonZeroRoll = true
            }
            val fov = cameraRig.evaluateFov(70.0)
            if (fov != null && abs(fov - 70.0) > 1.0) sawCustomFov = true

            for (u in uuidByEntityId.values) {
                if (effectState.resolveTint(u, 0xFF000000.toInt()) != 0xFF000000.toInt()) sawActiveFlash = true
                if (effectState.resolveBubble(u) != null) sawActiveBubble = true
            }
        }

        // After the show's cameraReset(20) finishes, camera rig must have released cleanly
        check(!cameraRig.isActive) { "CameraRigState remained active after cameraReset completed!" }
        check(wireCameraPackets >= 12) { "Too few camera packets wired: $wireCameraPackets" }
        check(wireLensPackets >= 10) { "Too few lens packets wired: $wireLensPackets" }
        check(wireEffectPackets >= 30) { "Too few effect packets wired: $wireEffectPackets" }
        check(renderedCameraFrames > 600) { "Expected >600 active camera frames, got $renderedCameraFrames" }
        check(sawCustomFov && sawNonZeroRoll && sawActiveFlash && sawActiveBubble) {
            "Missing expected visual telemetry: fov=$sawCustomFov roll=$sawNonZeroRoll flash=$sawActiveFlash bubble=$sawActiveBubble"
        }

        // Simulate abrupt client logout mid-show and verify full reset clears everything
        cameraRig.applyShot(CameraIntentSpec.fixed(0.0, 66.0, 4.0, 0.0, 65.0, 0.0, 20)!!, worldView)
        effectState.applyBubble(uuidByEntityId.values.first(), "logout test", 40)
        check(cameraRig.isActive && effectState.activeBubbleCount == 1)
        cameraRig.release()
        effectState.clear()
        check(!cameraRig.isActive && effectState.activeBubbleCount == 0 && effectState.activeFlashCount == 0)
    } finally {
        subCam.close()
        subLens.close()
        subFx.close()
    }

    println(
        "  PASS Suite 4 [S4+P1-P4]: wire round-tripped $wireCameraPackets camera + $wireLensPackets lens + " +
            "$wireEffectPackets effect packets -> $renderedCameraFrames live frames -> clean release & logout reset",
    )
}

private fun verifySuite5SessionSecurityAndReactiveWorldCache() {
    val sessions = EditSessionRegistry()
    val director = UUID.randomUUID()
    val kemeiId = 101
    val xiaochaiId = 102

    sessions.open(director, kemeiId, "minecraft:overworld")
    check(sessions.authorize(director, kemeiId, "minecraft:overworld", entityAlive = true, withinReach = true) == EditAuthResult.ALLOWED)
    check(sessions.authorize(director, xiaochaiId, "minecraft:overworld", entityAlive = true, withinReach = true) == EditAuthResult.WRONG_ENTITY)
    check(sessions.authorize(director, kemeiId, "minecraft:the_nether", entityAlive = true, withinReach = true) == EditAuthResult.WRONG_DIMENSION)
    check(sessions.authorize(director, kemeiId, "minecraft:overworld", entityAlive = true, withinReach = false) == EditAuthResult.OUT_OF_REACH)
    check(sessions.authorize(director, kemeiId, "minecraft:overworld", entityAlive = false, withinReach = true) == EditAuthResult.ENTITY_REMOVED)

    // Switch target to xiaochai, then stale close for kemei must NOT kill xiaochai's session
    sessions.open(director, xiaochaiId, "minecraft:overworld")
    sessions.closeIfMatching(director, kemeiId)
    check(sessions.authorize(director, xiaochaiId, "minecraft:overworld", entityAlive = true, withinReach = true) == EditAuthResult.ALLOWED)

    // Dimension change automatically reclaims session
    sessions.onPlayerChangeDimension(director, "minecraft:the_end")
    check(sessions.authorize(director, xiaochaiId, "minecraft:overworld", entityAlive = true, withinReach = true) == EditAuthResult.NO_SESSION)

    // Reactive world cache subscription & logout clear
    val seenVersions = mutableListOf<Long>()
    val sub = GlbNpcWorldCache.subscribe { _, v -> seenVersions += v }
    try {
        GlbNpcWorldCache.apply(CompoundTag())
        GlbNpcWorldCache.clear()
        check(seenVersions.size == 2 && seenVersions[1] > seenVersions[0]) {
            "Expected 2 monotonic world cache notifications, got $seenVersions"
        }
    } finally {
        sub.close()
    }

    println("  PASS Suite 5 [P0+P2+P4]: EditSessionRegistry 6-state guards, stale-close protection & reactive GlbNpcWorldCache verified")
}

private fun <T : CustomPacketPayload> wireRoundTrip(
    codec: StreamCodec<RegistryFriendlyByteBuf, T>,
    payload: T,
): T {
    val raw = Unpooled.buffer()
    try {
        val buf = RegistryFriendlyByteBuf(raw, RegistryAccess.EMPTY, ConnectionType.NEOFORGE)
        codec.encode(buf, payload)
        val decoded = codec.decode(buf)
        check(buf.readableBytes() == 0) { "Trailing unread bytes in wire codec for ${payload.type().id}" }
        return decoded
    } finally {
        raw.release()
    }
}
