package com.huashanlunjian.glbrender.tools

import com.huashanlunjian.glbrender.render.asset.AssetLoadState
import com.huashanlunjian.glbrender.render.asset.CachingClipLibraryProvider
import com.huashanlunjian.glbrender.render.asset.ClipBindingPolicy
import com.huashanlunjian.glbrender.render.asset.DefaultModelAssetLoader
import com.huashanlunjian.glbrender.render.asset.DefaultModelAssetManager
import com.huashanlunjian.glbrender.render.asset.DefaultModelDescriptorRegistry
import com.huashanlunjian.glbrender.render.asset.FileModelSource
import com.huashanlunjian.glbrender.render.asset.ModelAsset
import com.huashanlunjian.glbrender.render.asset.ModelDescriptor
import com.huashanlunjian.glbrender.render.asset.ModelPlacement
import com.huashanlunjian.glbrender.render.engine.DefaultGlbRenderEngine
import com.huashanlunjian.glbrender.render.engine.OffscreenRenderSurface
import com.huashanlunjian.glbrender.render.engine.RenderQueue
import com.huashanlunjian.glbrender.render.engine.SimpleFrameContext
import com.huashanlunjian.glbrender.render.entity.EntityAppearance
import com.huashanlunjian.glbrender.render.entity.EntityBody
import com.huashanlunjian.glbrender.render.entity.EntityPlacement
import com.huashanlunjian.glbrender.render.entity.EntityRenderAdapter
import com.huashanlunjian.glbrender.render.entity.EntityRenderer
import com.huashanlunjian.glbrender.render.pose.ClipOverrideIntent
import com.huashanlunjian.glbrender.render.pose.ClockAnimationContext
import com.huashanlunjian.glbrender.render.pose.LoopMode
import com.huashanlunjian.glbrender.render.pose.PoseContext
import com.huashanlunjian.glbrender.render.pose.PoseEvalResult
import com.huashanlunjian.glbrender.render.pose.PosePipeline
import com.huashanlunjian.glbrender.render.pose.PosePipelines
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.floatOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.joml.Matrix4f
import org.joml.Quaternionf
import org.joml.Vector3d
import org.joml.Vector3f
import org.lwjgl.glfw.Callbacks
import org.lwjgl.glfw.GLFW
import org.lwjgl.glfw.GLFWErrorCallback
import org.lwjgl.opengl.GL
import org.lwjgl.opengl.GL11
import org.lwjgl.opengl.GL43
import org.lwjgl.system.MemoryUtil
import top.fifthlight.blazerod.gl.Gl
import top.fifthlight.blazerod.model.Accessor
import top.fifthlight.blazerod.model.HumanoidTag
import top.fifthlight.blazerod.model.Model
import top.fifthlight.blazerod.model.Node
import top.fifthlight.blazerod.model.NodeComponent
import top.fifthlight.blazerod.model.NodeId
import top.fifthlight.blazerod.model.Primitive
import top.fifthlight.blazerod.model.RgbaColor
import top.fifthlight.blazerod.model.animation.Animation
import top.fifthlight.blazerod.model.animation.AnimationChannel
import top.fifthlight.blazerod.model.animation.SimpleAnimationState
import top.fifthlight.blazerod.model.forEach
import top.fifthlight.blazerod.model.read
import top.fifthlight.blazerod.model.readNormalized
import top.fifthlight.blazerod.render.api.resource.ModelInstance
import top.fifthlight.blazerod.render.api.resource.RenderScene
import top.fifthlight.blazerod.render.common.BlazeRod
import top.fifthlight.blazerod.render.common.debug.ResourceCountTracker
import top.fifthlight.blazerod.render.runtime.BlazeRodRuntime
import top.fifthlight.blazerod.render.runtime.animation.AnimationChannelItem
import top.fifthlight.blazerod.render.runtime.animation.AnimationItemImpl
import top.fifthlight.blazerod.render.runtime.resource.RenderTexture
import java.awt.Color
import java.awt.Font
import java.awt.RenderingHints
import java.awt.image.BufferedImage
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest
import java.util.HexFormat
import java.util.Locale
import java.util.concurrent.Executors
import javax.imageio.ImageIO
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/**
 * Headless zero-Minecraft Stage A + Stage B verification harness for the 16-model AI pack.
 *
 * Proves the refactored `:glb-core` architecture (R0-R4a) end to end:
 *  1. Parses all 16 real GLBs (static unskinned, dual-skin, 160MB 4K 28-texture/56-material, 12-clip animated)
 *  2. Computes true bind-pose world AABBs (skinned & unskinned) and calibrates/writes 16 model config JSONs
 *  3. Renders all 16 models through DefaultModelAssetManager + EntityRenderer + DefaultGlbRenderEngine
 *     into individual PNGs and a 4x4 overview sheet matching Blender's reference layout
 *  4. Samples all 12 built-in animations for Kemei and Xiaochai into 4x3 contact sheets
 *  5. Stress-tests async preload of the 160MB 4K model, live hot-reload generation bump,
 *     single-flush batched rendering of all 16 actors on a semi-circular stage, and strict
 *     zero-leak verification via ResourceCountTracker.
 */
fun main(args: Array<String>) {
    val repoRoot = resolveProjectRoot()
    val riggedDir = args.firstOrNull { it.startsWith("--rigged-dir=") }?.substringAfter('=')
    if (riggedDir != null) {
        require(args.none { it == "--write-configs" || it == "--reset-yaw" }) {
            "Candidate verification does not support -PwriteConfigs or -PresetYaw."
        }
        verifyRiggedMotion(repoRoot, riggedDir, args)
        return
    }
    val candidateOptions = listOf("--rigged-models=", "--motion-clips=", "--motion-frames=")
    require(args.none { arg -> candidateOptions.any(arg::startsWith) }) {
        "-PriggedModels, -PmotionClips and -PmotionFrames require -PriggedDir."
    }
    val writeConfigs = "--write-configs" in args
    val overwriteYaw = "--reset-yaw" in args
    val skipStress = "--skip-stress" in args
    val packDir = repoRoot.resolve("run/models/ai_pack")
    val configDir = repoRoot.resolve("run/config/glbrender/models")
    val outDir = repoRoot.resolve("build/ai-pack-verify")
    val singleDir = outDir.resolve("single")
    Files.createDirectories(configDir)
    Files.createDirectories(singleDir)

    val armsPath = repoRoot.resolve("run/models/arms.glb").takeIf { Files.isRegularFile(it) }
    println("=== AI Pack Headless Audit & Offscreen Render (Zero-MC :glb-core) ===")
    println("repoRoot     = $repoRoot")
    println("packDir      = $packDir")
    println("configDir    = $configDir")
    println("clipLibrary  = ${armsPath ?: "<none>"}")
    println("writeConfigs = $writeConfigs (overwriteYaw=$overwriteYaw)")

    ResourceCountTracker.initialize()
    val glErrors = mutableListOf<String>()

    runWithOffscreenGl(glErrors) { glDispatcher ->
        BlazeRodRuntime.register()
        BlazeRod.mainDispatcher = glDispatcher
        // Touch process-lifetime shared fallback texture before taking the zero-leak baseline.
        RenderTexture.WHITE_RGBA_TEXTURE
        val baselineCounts = ResourceCountTracker.instance?.dumpData().orEmpty()

        val loader = DefaultModelAssetLoader()
        val clipLib = CachingClipLibraryProvider(loader) { _ -> armsPath?.let(::FileModelSource) }
        val registry = DefaultModelDescriptorRegistry()

        // Step 1: Parse, measure bind-pose bounds, calibrate & write/read JSON configs
        val audits = mutableListOf<ModelAudit>()
        val placements = LinkedHashMap<String, EntityPlacement>()

        println("\n--- [Stage A] Parsing & Bind-Pose AABB Calibration (16 models) ---")
        for (spec in AI_PACK_SPECS) {
            val configPath = configDir.resolve("${spec.id}.json")
            val rawConfig = readConfigObject(configPath)
            val relativeModel = rawConfig?.get("model")?.jsonPrimitive?.content ?: "models/ai_pack/${spec.fileName}"
            val glbPath = repoRoot.resolve("run").resolve(relativeModel)
            val clipPolicy = configClipPolicy(rawConfig)
            check(Files.isRegularFile(glbPath)) { "Missing GLB: $glbPath" }
            val fileBytes = Files.size(glbPath)

            val tParse0 = System.nanoTime()
            val parsed = loader.parseSource(FileModelSource(glbPath))
            val parseMs = (System.nanoTime() - tParse0) / 1_000_000.0
            val model = requireNotNull(parsed.model) { "No model parsed for ${spec.id}" }

            val rawStats = collectRawStats(model, parsed.animations.orEmpty())

            // Load into GPU once via R2 loader to compute exact skinned bind-pose AABB & verify own/library clips
            val descriptor = ModelDescriptor(
                id = spec.id,
                source = FileModelSource(glbPath),
                clipPolicy = clipPolicy,
            )
            val tUpload0 = System.nanoTime()
            val asset = loader.loadAsset(descriptor, generation = 1L, clipLibraryProvider = clipLib)
            val uploadMs = (System.nanoTime() - tUpload0) / 1_000_000.0

            val bounds: Bounds3f
            val humanoidHitCount: Int
            val hasHeadBone: Boolean
            val boundClipNames: List<String>
            try {
                val instance = ModelInstance.Factory.of(asset.scene)
                instance.increaseReferenceCount()
                try {
                    instance.clearTransform()
                    instance.updateRenderData(0f)
                    bounds = computeBindPoseBounds(model, asset.scene, instance)
                } finally {
                    instance.decreaseReferenceCount()
                }
                humanoidHitCount = HumanoidTag.entries.count { asset.skeleton.nodeIndexOf(it) != null }
                hasHeadBone = asset.skeleton.hasHeadBone
                boundClipNames = asset.clips.names
            } finally {
                asset.close()
            }

            val rawHeight = (bounds.maxY - bounds.minY).coerceAtLeast(1e-4f)
            val autoScale = round4(spec.targetHeight / rawHeight)
            val autoGroundOffsetY = round4(-bounds.minY)

            val existing = readExistingConfig(configPath)
            val finalYaw = if (!overwriteYaw && existing != null) existing.yawOffsetDeg else spec.defaultYawOffset
            val finalScale = if (!writeConfigs && existing != null) existing.scale else autoScale
            val finalGroundY = if (!writeConfigs && existing != null) existing.groundOffsetY else autoGroundOffsetY

            if (writeConfigs || !Files.isRegularFile(configPath)) {
                writeModelConfig(
                    path = configPath,
                    id = spec.id,
                    relativeModel = relativeModel,
                    existing = rawConfig,
                    scale = finalScale,
                    yawOffset = finalYaw,
                    groundOffsetY = finalGroundY,
                )
            }

            placements[spec.id] = EntityPlacement(
                scale = finalScale,
                yawOffsetDeg = finalYaw,
                groundOffsetY = finalGroundY,
            )
            registry.register(
                ModelDescriptor(
                    id = spec.id,
                    source = FileModelSource(glbPath),
                    placement = ModelPlacement(
                        scale = finalScale,
                        yawOffset = finalYaw,
                        groundOffsetY = finalGroundY,
                    ),
                    clipPolicy = clipPolicy,
                ),
            )

            val audit = ModelAudit(
                spec = spec,
                fileMb = fileBytes / (1024.0 * 1024.0),
                parseMs = parseMs,
                uploadMs = uploadMs,
                meshes = rawStats.meshes,
                triangles = rawStats.triangles,
                nodes = rawStats.nodes,
                skins = rawStats.skins,
                morphPrimitives = rawStats.morphPrimitives,
                ownAnimations = rawStats.animationNames,
                boundClips = boundClipNames,
                humanoidHits = humanoidHitCount,
                hasHeadBone = hasHeadBone,
                bounds = bounds,
                scale = finalScale,
                yawOffset = finalYaw,
                groundOffsetY = finalGroundY,
            )
            audits += audit
            println(
                String.format(
                    Locale.ROOT,
                    "  [OK] %-18s | %6.2f MB | parse=%5.0fms gpu=%5.0fms | tris=%7d skins=%d morph=%2d | " +
                        "H=%6.3f [y:%6.3f..%6.3f] -> scale=%.4f yOff=%.4f yaw=%.0f | head=%-5s hum=%2d clips=%2d",
                    spec.id, audit.fileMb, parseMs, uploadMs, rawStats.triangles, rawStats.skins,
                    rawStats.morphPrimitives, rawHeight, bounds.minY, bounds.maxY,
                    finalScale, finalGroundY, finalYaw, hasHeadBone, humanoidHitCount, boundClipNames.size,
                ),
            )
        }

        // Step 2: Offscreen render all 16 models through R1/R2/R3/R4a pipeline & generate 4x4 overview
        println("\n--- [Stage B-1] Offscreen Engine Render (16 models + 4x4 Overview) ---")
        val manager = DefaultModelAssetManager(registry, loader, glDispatcher, clipLib)
        val engine = DefaultGlbRenderEngine()
        val cellSize = 384
        val surface = OffscreenRenderSurface(cellSize, cellSize, label = "ai-pack-cell", withDepth = true)
        val adapter = VerifyActorAdapter(placements)
        val renderer = EntityRenderer(manager, adapter, engine, RenderQueue.WORLD_BATCHED)

        val singleImages = LinkedHashMap<String, BufferedImage>()
        val pixelRatios = LinkedHashMap<String, Double>()

        try {
            for (audit in audits) {
                val id = audit.spec.id
                val tLoad0 = System.nanoTime()
                manager.preload(id)
                waitUntilSuspend(timeoutMs = 120_000L) {
                    val st = manager.stateOf(id)
                    check(st != AssetLoadState.FAILED) { "Asset load FAILED for $id" }
                    st == AssetLoadState.READY
                }
                val asyncMs = (System.nanoTime() - tLoad0) / 1_000_000.0

                val targetH = audit.spec.targetHeight
                val camY = targetH * 0.52f
                val camDist = targetH * 1.68f
                val frameContext = SimpleFrameContext(
                    projection = Matrix4f().perspective(Math.toRadians(40.0).toFloat(), 1f, 0.05f, 100f),
                    view = Matrix4f().lookAt(0f, camY, camDist, 0f, targetH * 0.49f, 0f, 0f, 1f, 0f),
                )

                val actor = VerifyActor(key = "single-$id", modelId = id, x = 0.0, y = 0.0, z = 0.0, facingYaw = 0f)
                engine.beginFrame(surface)
                val pose = requireNotNull(renderer.submit(actor, 1L, 0f, FULL_BRIGHT, Vector3d(0.0, 0.0, 0.0))) {
                    "EntityRenderer.submit returned null for READY asset $id"
                }
                check(pose.modelTopHeight > 0f) { "Non-positive modelTopHeight for $id" }
                surface.renderWithScope(
                    frameContext = frameContext,
                    clearColor = RgbaColor(0.45f, 0.48f, 0.52f, 1f),
                ) {
                    engine.flush(RenderQueue.WORLD_BATCHED, surface)
                }
                GL11.glFinish()
                engine.endFrame()

                val (img, drawnRatio) = readSurfaceAsImage(surface)
                check(drawnRatio > 0.03) {
                    "Model $id rendered too few pixels (coverage=${"%.2f".format(drawnRatio * 100)}%)"
                }
                singleImages[id] = img
                pixelRatios[id] = drawnRatio
                ImageIO.write(img, "PNG", singleDir.resolve("$id.png").toFile())
                renderer.remove(actor.key)
                println(
                    String.format(
                        Locale.ROOT,
                        "  [RENDER] %-18s | async=%5.0fms | coverage=%5.1f%% | head=%-5s | clips=%d",
                        id, asyncMs, drawnRatio * 100.0, audit.hasHeadBone, audit.boundClips.size,
                    ),
                )
            }

            // Compose 4x4 overview sheet
            val overviewImg = composeGridSheet(
                title = "glbrender (:glb-core R0-R4a) Offscreen Render — All 16 Models",
                cols = 4,
                rows = 4,
                cellW = cellSize,
                cellH = cellSize,
                items = audits.map { audit ->
                    val ratio = pixelRatios[audit.spec.id] ?: 0.0
                    GridCell(
                        image = singleImages.getValue(audit.spec.id),
                        header = audit.spec.displayLabel,
                        footer = String.format(
                            Locale.ROOT,
                            "id=%s | %dk tris | s=%.3f yaw=%.0f | %.0f%%",
                            audit.spec.id, audit.triangles / 1000, audit.scale, audit.yawOffset, ratio * 100.0,
                        ),
                    )
                },
            )
            val overviewPath = outDir.resolve("00_engine_overview_4x4.png")
            ImageIO.write(overviewImg, "PNG", overviewPath.toFile())
            println("  -> Saved 4x4 overview: $overviewPath")

            // Step 3: Sample all 12 built-in animations for Kemei and Xiaochai
            println("\n--- [Stage B-2] Lead Actors 12-Clip Animation Contact Sheets ---")
            for (leadId in listOf("ai_kemei", "ai_xiaochai")) {
                val audit = audits.first { it.spec.id == leadId }
                val asset = requireNotNull(manager.get(leadId))
                check(asset.clips.size == 12) { "Expected 12 clips on $leadId, got ${asset.clips.size}: ${asset.clips.names}" }
                val cells = mutableListOf<GridCell>()
                val targetH = audit.spec.targetHeight
                val frameContext = SimpleFrameContext(
                    projection = Matrix4f().perspective(Math.toRadians(40.0).toFloat(), 1f, 0.05f, 100f),
                    view = Matrix4f().lookAt(0f, targetH * 0.54f, targetH * 1.85f, 0f, targetH * 0.48f, 0f, 0f, 1f, 0f),
                )
                val actor = VerifyActor(key = "clip-probe-$leadId", modelId = leadId, x = 0.0, y = 0.0, z = 0.0, facingYaw = 0f)
                asset.clips.all.forEachIndexed { idx, clipItem ->
                    val clipName = clipItem.name ?: "clip_$idx"
                    val samplePhase = if (clipName == "sitting_idle") 0.5f else 0.42f
                    actor.forcedClip = ClipOverrideIntent(
                        name = clipName,
                        loop = LoopMode.LOOP,
                        speed = 1f,
                        phase = samplePhase,
                        epoch = idx + 1,
                    )
                    actor.clockPaused = true
                    engine.beginFrame(surface)
                    renderer.submit(actor, (idx + 1).toLong(), 0f, FULL_BRIGHT, Vector3d(0.0, 0.0, 0.0))
                    surface.renderWithScope(
                        frameContext = frameContext,
                        clearColor = RgbaColor(0.36f, 0.40f, 0.46f, 1f),
                    ) {
                        engine.flush(RenderQueue.WORLD_BATCHED, surface)
                    }
                    GL11.glFinish()
                    engine.endFrame()
                    val (clipImg, cov) = readSurfaceAsImage(surface)
                    check(cov > 0.03) { "Clip $clipName on $leadId produced empty frame ($cov)" }
                    cells += GridCell(
                        image = clipImg,
                        header = clipName,
                        footer = String.format(Locale.ROOT, "dur=%.2fs | phase=%.2f | cov=%.0f%%", clipItem.duration, samplePhase, cov * 100.0),
                    )
                }
                renderer.remove(actor.key)
                val sheet = composeGridSheet(
                    title = "$leadId (${audit.spec.displayLabel}) — All 12 Built-in Animations",
                    cols = 4,
                    rows = 3,
                    cellW = cellSize,
                    cellH = cellSize,
                    items = cells,
                )
                val sheetPath = outDir.resolve("${leadId}_12_clips.png")
                ImageIO.write(sheet, "PNG", sheetPath.toFile())
                println("  [CLIPS] $leadId: 12/12 clips rendered -> $sheetPath")
            }

            // Step 4: Full 16-actor semi-circular stage batched render + Hot-reload + 4K memory stress
            if (!skipStress) {
                println("\n--- [Stage B-3] 16-Actor Batched Stage Render, Hot-Reload & 4K Stress ---")

                // 4a. Live generation hot-reload on ai_kemei
                val genBefore = requireNotNull(manager.get("ai_kemei")).generation
                val probeActor = VerifyActor(key = "hotreload-kemei", modelId = "ai_kemei", facingYaw = 0f)
                engine.beginFrame(surface)
                renderer.submit(probeActor, 10L, 0f, FULL_BRIGHT, Vector3d())
                surface.renderWithScope(
                    SimpleFrameContext(
                        projection = Matrix4f().perspective(Math.toRadians(40.0).toFloat(), 1f, 0.05f, 100f),
                        view = Matrix4f().lookAt(0f, 0.65f, 2.2f, 0f, 0.6f, 0f, 0f, 1f, 0f),
                    ),
                    clearColor = RgbaColor(0.2f, 0.2f, 0.25f, 1f),
                ) { engine.flush(RenderQueue.WORLD_BATCHED, surface) }
                engine.endFrame()

                manager.invalidate("ai_kemei")
                // Immediately after invalidate, previous generation must remain visible (no blink)
                check(manager.get("ai_kemei") != null) { "Hot-reload blinked null before replacement finished!" }
                waitUntilSuspend(timeoutMs = 30_000L) {
                    val current = manager.get("ai_kemei")
                    manager.stateOf("ai_kemei") == AssetLoadState.READY && current != null && current.generation > genBefore
                }
                val genAfter = requireNotNull(manager.get("ai_kemei")).generation
                // Render again so ModelInstanceHandle transparently upgrades to new generation
                engine.beginFrame(surface)
                renderer.submit(probeActor, 11L, 0f, FULL_BRIGHT, Vector3d())
                surface.renderWithScope(
                    SimpleFrameContext(
                        projection = Matrix4f().perspective(Math.toRadians(40.0).toFloat(), 1f, 0.05f, 100f),
                        view = Matrix4f().lookAt(0f, 0.65f, 2.2f, 0f, 0.6f, 0f, 0f, 1f, 0f),
                    ),
                    clearColor = RgbaColor(0.2f, 0.2f, 0.25f, 1f),
                ) { engine.flush(RenderQueue.WORLD_BATCHED, surface) }
                engine.endFrame()
                renderer.remove(probeActor.key)
                println("  [HOT-RELOAD] ai_kemei generation $genBefore -> $genAfter seamlessly swapped (0 blink)")

                // 4b. Single-flush batched stage render with ALL 16 models simultaneously on screen!
                val stageW = 1280
                val stageH = 720
                val stageSurface = OffscreenRenderSurface(stageW, stageH, label = "stage-all16", withDepth = true)
                try {
                    val stageActors = buildAll16StageActors()
                    val stageCam = SimpleFrameContext(
                        projection = Matrix4f().perspective(Math.toRadians(42.0).toFloat(), stageW.toFloat() / stageH, 0.1f, 100f),
                        view = Matrix4f().lookAt(0f, 1.85f, 7.2f, 0f, 0.95f, -0.6f, 0f, 1f, 0f),
                    )
                    val tBatch0 = System.nanoTime()
                    engine.beginFrame(stageSurface)
                    for (actor in stageActors) {
                        requireNotNull(renderer.submit(actor, 20L, 0f, FULL_BRIGHT, Vector3d(0.0, 0.0, 0.0))) {
                            "Stage submit returned null for ${actor.modelId}"
                        }
                    }
                    check(engine.pendingCount(RenderQueue.WORLD_BATCHED) == 16) {
                        "Expected 16 batched requests, got ${engine.pendingCount(RenderQueue.WORLD_BATCHED)}"
                    }
                    stageSurface.renderWithScope(
                        frameContext = stageCam,
                        clearColor = RgbaColor(0.16f, 0.20f, 0.27f, 1f),
                    ) {
                        engine.flush(RenderQueue.WORLD_BATCHED, stageSurface)
                    }
                    GL11.glFinish()
                    engine.endFrame()
                    val batchMs = (System.nanoTime() - tBatch0) / 1_000_000.0
                    check(engine.pendingCount(RenderQueue.WORLD_BATCHED) == 0)

                    val (stageImg, stageCov) = readSurfaceAsImage(stageSurface)
                    check(stageCov > 0.10) { "16-actor stage render coverage too low: $stageCov" }
                    val stagePath = outDir.resolve("stage_all16_preview.png")
                    ImageIO.write(stageImg, "PNG", stagePath.toFile())
                    stageActors.forEach { renderer.remove(it.key) }

                    val rt = Runtime.getRuntime()
                    val usedMb = (rt.totalMemory() - rt.freeMemory()) / (1024.0 * 1024.0)
                    val maxMb = rt.maxMemory() / (1024.0 * 1024.0)
                    println(
                        String.format(
                            Locale.ROOT,
                            "  [STAGE-16] All 16 models (330MB GLB incl. 160MB 4K) single-flush batched in %.1fms | " +
                                "coverage=%.1f%% | heap=%.0f/%.0f MB -> %s",
                            batchMs, stageCov * 100.0, usedMb, maxMb, stagePath,
                        ),
                    )
                } finally {
                    stageSurface.close()
                }
            }
        } finally {
            renderer.close()
            engine.close()
            surface.close()
            manager.close()
            clipLib.invalidateAll()
        }

        // Step 5: Strict RefCount / ResourceCountTracker leak check (delta against pre-load baseline)
        println("\n--- [Stage B-4] ResourceCountTracker Zero-Leak Verification ---")
        val counts = ResourceCountTracker.instance?.dumpData().orEmpty()
        val leaks = counts.mapNotNull { (k, v) ->
            val delta = v - (baselineCounts[k] ?: 0)
            if (delta != 0) k to delta else null
        }.toMap()
        println("  Tracked resource buckets = ${counts.size}, baseline=${baselineCounts.filterValues { it != 0 }}, delta leaks = ${leaks.size}")
        if (leaks.isNotEmpty()) {
            leaks.forEach { (k, v) -> System.err.println("  LEAK: $k = +$v") }
            error("Detected ${leaks.size} leaked GPU/scene resource bucket(s): $leaks")
        }
        println("  [ZERO-LEAK] All tracked scenes/instances/buffers/textures released cleanly (0 delta leaks)")

        if (glErrors.isNotEmpty()) {
            println("  GL debug messages (${glErrors.size}):")
            glErrors.take(10).forEach { println("    $it") }
        } else {
            println("  [GL-CLEAN] Zero OpenGL debug errors across all 16 models & 24 animation renders")
        }

        // Write machine-readable JSON audit summary
        val reportJson = buildJsonObject {
            put("totalModels", audits.size)
            put("glDebugMessages", glErrors.size)
            put("leakedBuckets", leaks.size)
            put("models", buildJsonArray {
                for (a in audits) {
                    add(buildJsonObject {
                        put("id", a.spec.id)
                        put("label", a.spec.displayLabel)
                        put("file", a.spec.fileName)
                        put("fileMb", round2(a.fileMb))
                        put("parseMs", round2(a.parseMs))
                        put("uploadMs", round2(a.uploadMs))
                        put("meshes", a.meshes)
                        put("triangles", a.triangles)
                        put("nodes", a.nodes)
                        put("skins", a.skins)
                        put("morphPrimitives", a.morphPrimitives)
                        put("hasHeadBone", a.hasHeadBone)
                        put("humanoidHits", a.humanoidHits)
                        put("ownAnimations", buildJsonArray { a.ownAnimations.forEach { add(JsonPrimitive(it)) } })
                        put("boundClips", buildJsonArray { a.boundClips.forEach { add(JsonPrimitive(it)) } })
                        put("rawBounds", buildJsonObject {
                            put("minX", round4(a.bounds.minX))
                            put("maxX", round4(a.bounds.maxX))
                            put("minY", round4(a.bounds.minY))
                            put("maxY", round4(a.bounds.maxY))
                            put("minZ", round4(a.bounds.minZ))
                            put("maxZ", round4(a.bounds.maxZ))
                            put("height", round4(a.bounds.maxY - a.bounds.minY))
                        })
                        put("config", buildJsonObject {
                            put("scale", a.scale)
                            put("yaw_offset", a.yawOffset)
                            put("ground_offset_y", a.groundOffsetY)
                        })
                        put("renderCoveragePct", round2((pixelRatios[a.spec.id] ?: 0.0) * 100.0))
                    })
                }
            })
        }
        val pretty = Json { prettyPrint = true }
        val reportPath = outDir.resolve("audit-report.json")
        Files.writeString(reportPath, pretty.encodeToString(reportJson), StandardCharsets.UTF_8)
        println("\n=== AI PACK AUDIT & OFFSCREEN VERIFICATION PASS (16/16) ===")
        println("Report: $reportPath")
    }
}

private fun verifyRiggedMotion(repoRoot: Path, directory: String, args: Array<String>) {
    require(directory.isNotBlank()) { "Pass the GLB candidate directory with -PriggedDir." }
    val candidateDir = repoRoot.resolve(directory).normalize()
    require(Files.isDirectory(candidateDir)) { "Candidate directory does not exist: $candidateDir" }

    fun csvArgument(option: String): List<String>? = args.firstOrNull { it.startsWith("$option=") }
        ?.substringAfter('=')?.split(',')?.map(String::trim)?.filter(String::isNotEmpty)?.distinct()

    val ids = csvArgument("--rigged-models") ?: Files.list(candidateDir).use { files ->
        files.filter { Files.isRegularFile(it) && it.fileName.toString().endsWith(".glb") }
            .map { it.fileName.toString().removeSuffix(".glb") }.sorted().toList()
    }
    require(ids.isNotEmpty()) { "No GLB candidates selected in $candidateDir" }
    require(ids.all { it.matches(Regex("[A-Za-z0-9][A-Za-z0-9_-]*")) }) { "Use GLB basenames as model IDs: $ids" }
    val candidates = ids.sortedBy { it != "ai_doubao_v2" }.associateWith { id ->
        candidateDir.resolve("$id.glb").also { require(Files.isRegularFile(it)) { "Missing candidate GLB: $it" } }
    }
    val clipNames = csvArgument("--motion-clips") ?: listOf("idle", "walk", "run", "jump", "attack")
    require(clipNames.isNotEmpty()) { "-PmotionClips must contain at least one animation name." }
    val sequenceFrames = args.firstOrNull { it.startsWith("--motion-frames=") }?.substringAfter('=')?.let { raw ->
        requireNotNull(raw.toIntOrNull()?.takeIf { it >= 2 }) { "-PmotionFrames must be an integer of at least 2." }
    }
    val libraryPath = repoRoot.resolve("run/models/arms.glb")
    require(Files.isRegularFile(libraryPath)) { "Missing the project's shared clip library: $libraryPath" }
    val output = repoRoot.resolve(if (sequenceFrames == null) "build/ai-pack-motion" else "build/ai-pack-motion-frames")
    val pretty = Json { prettyPrint = true }
    val failures = mutableListOf<String>()
    val glErrors = mutableListOf<String>()
    println("=== AI Pack Shared Motion | candidates=$candidateDir | clips=$clipNames ===")
    runWithOffscreenGl(glErrors) { glDispatcher ->
        BlazeRodRuntime.register()
        BlazeRod.mainDispatcher = glDispatcher
        val loader = DefaultModelAssetLoader()
        val library = CachingClipLibraryProvider(loader) { _ -> FileModelSource(libraryPath) }
        try {
            val source = requireNotNull(library.load()) { "Could not load shared clip library $libraryPath" }
            val libraryHash = motionSha256(libraryPath)
            OffscreenRenderSurface(352, 352, label = "ai-pack-motion", withDepth = true).use { surface ->
                DefaultGlbRenderEngine().use { engine ->
                    for ((id, path) in candidates) {
                        val modelOutput = output.resolve(id).let { modelDir ->
                            if (sequenceFrames == null) modelDir else modelDir.resolve("$sequenceFrames-frames")
                        }
                        Files.createDirectories(modelOutput)
                        val reportPath = modelOutput.resolve("report.json")
                        var passed = false
                        val configPath = repoRoot.resolve("run/config/glbrender/models/$id.json")
                        val policy = configClipPolicy(readConfigObject(configPath))
                        val report = buildJsonObject {
                            put("id", id)
                            put("candidate", path.toString())
                            put("candidateSha256", motionSha256(path))
                            put("sharedLibrary", libraryPath.toString())
                            put("sharedLibrarySha256", libraryHash)
                            put("clipPolicy", if (policy is ClipBindingPolicy.OwnAndLibrary) "OwnAndLibrary" else "OwnOrLibrary")
                            try {
                                put("motion", previewCandidateMotion(
                                    id, path, modelOutput, repoRoot, clipNames, source.animations, loader, library,
                                    glDispatcher, engine, surface, sequenceFrames, policy,
                                ))
                                passed = true
                            } catch (error: Exception) {
                                if (error is kotlinx.coroutines.CancellationException) throw error
                                val message = "${error.javaClass.simpleName}: ${error.message}"
                                put("failure", message)
                                failures += "$id: $message"
                            }
                            put("passed", passed)
                        }
                        Files.writeString(reportPath, pretty.encodeToString(report), StandardCharsets.UTF_8)
                        println("  [${if (passed) "PASS" else "FAIL"}] $id -> $reportPath")
                    }
                }
            }
        } finally {
            library.invalidateAll()
        }
    }
    glErrors.forEach { println("  [GL DEBUG] $it") }
    check(failures.isEmpty()) { "Shared motion failed for ${failures.size}/${candidates.size} candidate(s): ${failures.joinToString()}" }
}

private suspend fun previewCandidateMotion(
    id: String,
    path: Path,
    output: Path,
    repoRoot: Path,
    clipNames: List<String>,
    sharedAnimations: List<Animation>,
    loader: DefaultModelAssetLoader,
    library: CachingClipLibraryProvider,
    glDispatcher: CoroutineDispatcher,
    engine: DefaultGlbRenderEngine,
    surface: OffscreenRenderSurface,
    sequenceFrames: Int?,
    policy: ClipBindingPolicy,
): JsonObject {
    val source = FileModelSource(path)
    val parsed = loader.parseSource(source)
    val model = requireNotNull(parsed.model) { "No model parsed for $path" }
    val stats = collectRawStats(model, parsed.animations.orEmpty())
    val rawSkin = collectMotionSkin(model)
    check(rawSkin.weightedVertices > 0) { "No vertices are weighted to a skin on the active GLB scene." }

    val registry = DefaultModelDescriptorRegistry()
    registry.register(ModelDescriptor(id, source, clipPolicy = policy))
    DefaultModelAssetManager(registry, loader, glDispatcher, library).use { manager ->
        manager.preload(id)
        waitUntilSuspend(timeoutMs = 120_000) {
            val state = manager.stateOf(id)
            check(state != AssetLoadState.FAILED) { "Asset upload or clip binding failed for $id" }
            state == AssetLoadState.READY
        }
        val asset = requireNotNull(manager.get(id))
        // The asset manager reparses the file, creating fresh NodeId UUIDs. GLB node indices are stable.
        val nodeIndices = asset.scene.nodes.mapNotNull { node -> node.nodeId?.index?.let { it to node.nodeIndex } }.toMap()
        val weightedIndices = rawSkin.jointIds.mapNotNull { nodeIndices[it.index] }.toSet()
        val bounds = ModelInstance.Factory.of(asset.scene).let { bind ->
            bind.increaseReferenceCount()
            try {
                bind.updateRenderData(0f)
                computeBindPoseBounds(model, asset.scene, bind) { nodeIndices[it.index] }
            } finally {
                bind.decreaseReferenceCount()
            }
        }
        val spec = AI_PACK_SPECS.firstOrNull { it.id == id }
        val rawHeight = bounds.maxY - bounds.minY
        check(rawHeight > 1e-4f) { "Candidate has no usable height: $rawHeight" }
        val placement = readExistingConfig(repoRoot.resolve("run/config/glbrender/models/$id.json"))
            ?: EntityPlacement(
                scale = (spec?.targetHeight ?: 1.75f) / rawHeight,
                yawOffsetDeg = spec?.defaultYawOffset ?: 180f,
                groundOffsetY = -bounds.minY,
            )
        val height = rawHeight * placement.scale
        val ground = (bounds.minY + placement.groundOffsetY) * placement.scale
        val distance = height * 1.95f
        val camera = SimpleFrameContext(
            projection = Matrix4f().perspective(Math.toRadians(40.0).toFloat(), 1f, 0.05f, 100f),
            view = Matrix4f().lookAt(height * 0.58f, ground + height * 0.56f, distance,
                0f, ground + height * 0.50f, 0f, 0f, 1f, 0f),
        )

        val cells = mutableListOf<GridCell>()
        val phases = listOf(0.05f, 0.25f, 0.45f, 0.65f, 0.85f)
        val actor = VerifyActor(key = "shared-motion-$id", modelId = id, clockPaused = true)
        val adapter = VerifyActorAdapter(mapOf(id to placement))
        val clipReports = EntityRenderer(manager, adapter, engine, RenderQueue.WORLD_BATCHED).use { renderer ->
            var epoch = 0
            fun renderFrame(name: String, phase: Float, readPose: ((ModelInstance) -> Unit)? = null): Pair<BufferedImage, Double> {
                actor.forcedClip = ClipOverrideIntent(name, phase = phase, epoch = ++epoch)
                engine.beginFrame(surface)
                try {
                    val pose = renderer.submit(actor, epoch.toLong(), 0f, FULL_BRIGHT, Vector3d()) { ctx ->
                        readPose?.invoke(ctx.instance)
                    }
                    check(pose?.baseClipDriven == true) { "EntityRenderer did not apply '$name' at phase $phase" }
                    surface.renderWithScope(camera, clearColor = RgbaColor(0.36f, 0.40f, 0.46f, 1f)) {
                        engine.flush(RenderQueue.WORLD_BATCHED, surface)
                    }
                    GL11.glFinish()
                } finally {
                    engine.endFrame()
                }
                return readSurfaceAsImage(surface).also { (_, coverage) ->
                    check(coverage > 0.03) { "Clip '$name' rendered too few pixels at phase $phase: $coverage" }
                }
            }
            buildJsonArray {
                for (name in clipNames) {
                    val owned = parsed.animations.orEmpty().firstOrNull { it.name?.equals(name, ignoreCase = true) == true }
                    val inputAnimation = owned ?: sharedAnimations.firstOrNull { it.name?.equals(name, ignoreCase = true) == true }
                        ?: error("No source animation '$name' for $id")
                    val clip = asset.clips.findExact(name) as? AnimationItemImpl
                        ?: error("Clip '$name' not bound to $id. Bound clips: ${asset.clips.names}")
                    check(clip.isRetargeted == (owned == null) && clip.channelCount > 0) {
                        "Clip '$name' bound incorrectly on $id (retargeted=${clip.isRetargeted}, channels=${clip.channelCount})."
                    }
                    val rotationJoints = clip.channels.filterIsInstance<AnimationChannelItem.RotationItem>()
                        .map { it.targetNodeIndex }.distinct().filter { it in weightedIndices }
                        .map { asset.scene.nodes[it] }
                    check(rotationJoints.isNotEmpty()) { "Clip '$name' binds no rotations to weighted joints on $id" }
                    val duration = clip.duration ?: error("Shared clip '$name' has no duration")
                    check(duration > 0f && duration.isFinite()) { "Invalid duration on '$name': $duration" }
                    val sourceMotion = sampleSourceMotion(inputAnimation, phases, duration)
                    val wingIndices = rotationJoints.indices.filter { rotationJoints[it].nodeName in setOf("gptLeftWing", "gptRightWing") }
                    val frameReports = mutableListOf<JsonObject>()
                    var firstRotations: List<Quaternionf>? = null
                    var firstPixels: IntArray? = null
                    val maxJointDelta = FloatArray(rotationJoints.size)
                    var maxPixelDelta = 0.0
                    for (phase in phases) {
                        lateinit var rotations: List<Quaternionf>
                        val (image, coverage) = renderFrame(name, phase) { instance ->
                            val parent = Matrix4f()
                            val world = Matrix4f()
                            rotations = rotationJoints.map { node ->
                                instance.copyNodeWorldTransform(node.nodeIndex, world)
                                node.parent?.let {
                                    instance.copyNodeWorldTransform(it.nodeIndex, parent)
                                    world.set(parent.invert().mul(world))
                                }
                                world.getUnnormalizedRotation(Quaternionf()).normalize()
                            }
                        }
                        val pixels = image.getRGB(0, 0, image.width, image.height, null, 0, image.width)
                        val referenceRotations = firstRotations ?: rotations.also { firstRotations = it }
                        val referencePixels = firstPixels ?: pixels.also { firstPixels = it }
                        val pixelDelta = pixels.indices.count { pixels[it] != referencePixels[it] }.toDouble() / pixels.size
                        var jointDelta = 0f
                        for (i in rotations.indices) {
                            val degrees = motionRotationDelta(rotations[i], referenceRotations[i])
                            maxJointDelta[i] = max(maxJointDelta[i], degrees)
                            jointDelta = max(jointDelta, degrees)
                        }
                        maxPixelDelta = max(maxPixelDelta, pixelDelta)
                        cells += GridCell(image, "$name | ${round2((phase * duration).toDouble())} s",
                            String.format(Locale.ROOT, "phase=%.2f | cov=%.1f%% | joint delta=%.1f deg", phase, coverage * 100, jointDelta))
                        frameReports += buildJsonObject {
                            put("phase", phase)
                            put("seconds", phase * duration)
                            put("baseClipDriven", true)
                            put("coveragePct", round2(coverage * 100))
                            put("changedPixelsPctVsFirstSample", round2(pixelDelta * 100))
                            put("maxLocalRotationDeltaDegVsFirstSample", round2(jointDelta.toDouble()))
                        }
                    }
                    if (sourceMotion.first > 0.25f || sourceMotion.second > 1e-4f) {
                        check(maxJointDelta.max() > 0.25f && maxPixelDelta > 0.0005) {
                            "Clip '$name' shows no meaningful motion on $id (local joint delta=${maxJointDelta.max()} deg, changed pixels=${maxPixelDelta * 100}%)."
                        }
                    }
                    if (name.equals("fly", ignoreCase = true)) {
                        check(wingIndices.size == 2 && wingIndices.all { maxJointDelta[it] > 15f }) {
                            "Flight must flap both weighted wings on $id."
                        }
                    }
                    println("  [MOTION] $id/$name: ${clip.channelCount} ${if (clip.isRetargeted) "retargeted" else "native"} channels, " +
                        "max joint delta=${round2(maxJointDelta.max().toDouble())} deg, changed pixels=${round2(maxPixelDelta * 100)}%")
                    add(buildJsonObject {
                        put("name", name)
                        put("durationSeconds", duration)
                        put("isRetargeted", clip.isRetargeted)
                        put("boundChannels", clip.channelCount)
                        put("sourceSampleMaxLocalRotationDeltaDeg", round2(sourceMotion.first.toDouble()))
                        put("sourceSampleMaxLocalTranslationDelta", sourceMotion.second)
                        put("weightedRotationJoints", buildJsonArray {
                            rotationJoints.forEachIndexed { i, node ->
                                add(buildJsonObject {
                                    put("name", node.nodeName ?: "node_${node.nodeIndex}")
                                    put("maxLocalRotationDeltaDegVsFirstSample", round2(maxJointDelta[i].toDouble()))
                                })
                            }
                        })
                        put("frames", buildJsonArray { frameReports.forEach { add(it) } })
                        if (sequenceFrames != null) {
                            val clipDir = requireNotNull(clip.name)
                            check(clipDir.matches(Regex("[A-Za-z0-9][A-Za-z0-9_-]*"))) { "Unsafe clip name for PNG export: $clipDir" }
                            val sequenceDir = Files.createDirectories(output.resolve(clipDir))
                            val digits = maxOf(4, (sequenceFrames - 1).toString().length)
                            for (index in 0 until sequenceFrames) {
                                val (image, _) = renderFrame(name, index.toFloat() / sequenceFrames)
                                val framePath = sequenceDir.resolve("frame-${index.toString().padStart(digits, '0')}.png")
                                check(ImageIO.write(image, "PNG", framePath.toFile())) { "No PNG writer for $framePath" }
                            }
                            put("pngSequence", buildJsonObject {
                                put("pathPattern", "$clipDir/frame-%0${digits}d.png")
                                put("firstFrame", 0)
                                put("frameCount", sequenceFrames)
                                put("secondsPerFrame", duration.toDouble() / sequenceFrames)
                                put("playbackFps", sequenceFrames / duration.toDouble())
                            })
                            println("  [FRAMES] $id/$name: $sequenceFrames PNGs -> $sequenceDir")
                        }
                    })
                }
            }
        }
        val sheetName = "shared-motion.png"
        val sheet = composeGridSheet("$id | shared motion via glbrender", phases.size, clipNames.size, surface.width, surface.height, cells)
        check(ImageIO.write(sheet, "PNG", output.resolve(sheetName).toFile())) { "No PNG writer available" }
        return buildJsonObject {
            put("contactSheet", sheetName)
            put("skins", stats.skins)
            put("morphPrimitives", stats.morphPrimitives)
            put("skinnedPrimitives", rawSkin.primitives)
            put("weightedVertices", rawSkin.weightedVertices)
            put("totalPrimitiveVertices", rawSkin.totalVertices)
            put("weightedJoints", weightedIndices.size)
            put("humanoidHits", HumanoidTag.entries.count { asset.skeleton.nodeIndexOf(it) != null })
            put("ownAnimations", buildJsonArray { stats.animationNames.forEach { add(JsonPrimitive(it)) } })
            put("boundClips", buildJsonArray { asset.clips.names.forEach { add(JsonPrimitive(it)) } })
            put("placement", buildJsonObject {
                put("scale", placement.scale)
                put("yawOffset", placement.yawOffsetDeg)
                put("groundOffsetY", placement.groundOffsetY)
                put("bindMinY", bounds.minY)
                put("bindMaxY", bounds.maxY)
            })
            put("clips", clipReports)
        }
    }
}

private fun motionRotationDelta(a: Quaternionf, b: Quaternionf): Float {
    // Use the shorter quaternion difference so q and -q represent the same rotation.
    val d = Quaternionf(a).conjugate().mul(b)
    val vectorLength = kotlin.math.sqrt(d.x * d.x + d.y * d.y + d.z * d.z)
    return Math.toDegrees(2.0 * kotlin.math.atan2(vectorLength.toDouble(), kotlin.math.abs(d.w).toDouble())).toFloat()
}

@Suppress("UNCHECKED_CAST")
private fun sampleSourceMotion(animation: Animation, phases: List<Float>, duration: Float): Pair<Float, Float> {
    val context = ClockAnimationContext()
    val state = animation.createState(context) as SimpleAnimationState
    var rotation = 0f
    var translation = 0f
    for (channel in animation.channels) {
        state.seek(phases.first() * duration)
        when (channel.type) {
            AnimationChannel.Type.Rotation -> {
                val track = channel as AnimationChannel<Quaternionf, *>
                val initial = Quaternionf().also { track.getData(context, state, it) }.normalize()
                val value = Quaternionf()
                for (phase in phases.drop(1)) {
                    state.seek(phase * duration)
                    track.getData(context, state, value)
                    rotation = max(rotation, motionRotationDelta(initial, value.normalize()))
                }
            }
            AnimationChannel.Type.Translation -> {
                val track = channel as AnimationChannel<Vector3f, *>
                val initial = Vector3f().also { track.getData(context, state, it) }
                val value = Vector3f()
                for (phase in phases.drop(1)) {
                    state.seek(phase * duration)
                    track.getData(context, state, value)
                    translation = max(translation, initial.distance(value))
                }
            }
            else -> Unit
        }
    }
    return rotation to translation
}

private data class MotionSkin(
    val primitives: Int,
    val totalVertices: Int,
    val weightedVertices: Int,
    val jointIds: Set<NodeId>,
)

private fun collectMotionSkin(model: Model): MotionSkin {
    var skinnedPrimitives = 0
    var vertices = 0
    var weightedVertices = 0
    val weightedJoints = mutableSetOf<NodeId>()
    val scene = model.defaultScene ?: model.scenes.first()
    for (root in scene.nodes) root.forEach { node ->
        for (mesh in node.components.filterIsInstance<NodeComponent.MeshComponent>().map { it.mesh }) {
            val skin = node.meshIdToSkinMap[mesh.id]?.skin
            for (primitive in mesh.primitives) {
                if (primitive.mode != Primitive.Mode.TRIANGLES) continue
                val attributes = primitive.attributes
                val count = attributes.position.count
                vertices += count
                if (skin == null || attributes.joints.isEmpty() || attributes.weights.isEmpty()) continue
                skinnedPrimitives++
                val joints = readJoints(attributes.joints.first(), count)
                val weights = readWeights(attributes.weights.first(), count)
                for (v in 0 until count) {
                    var hasWeight = false
                    for (i in v * 4 until v * 4 + 4) {
                        if (weights[i] <= 0f || !weights[i].isFinite()) continue
                        val joint = skin.joints.getOrNull(joints[i]) ?: continue
                        hasWeight = true
                        weightedJoints += joint
                    }
                    if (hasWeight) weightedVertices++
                }
            }
        }
    }
    return MotionSkin(skinnedPrimitives, vertices, weightedVertices, weightedJoints)
}

private fun motionSha256(path: Path): String {
    val sha = MessageDigest.getInstance("SHA-256")
    Files.newInputStream(path).use { stream ->
        val buffer = ByteArray(64 * 1024)
        while (true) {
            val size = stream.read(buffer)
            if (size < 0) break
            sha.update(buffer, 0, size)
        }
    }
    return HexFormat.of().formatHex(sha.digest())
}

private const val FULL_BRIGHT = 15728880

private data class AiModelSpec(
    val id: String,
    val displayLabel: String,
    val fileName: String,
    val targetHeight: Float,
    val defaultYawOffset: Float = 180f,
)

private val AI_PACK_SPECS = listOf(
    // Row 1-3 (10 AI girls): authored facing +X in Blender -> yaw_offset = 90 deg rotates +X to +Z
    AiModelSpec("ai_deepseek_v7", "01 DeepSeek V7", "ai_deepseek_v7.glb", 1.75f, defaultYawOffset = 90f),
    AiModelSpec("ai_claude_v3", "02 Claude V3", "ai_claude_v3.glb", 1.75f, defaultYawOffset = 90f),
    AiModelSpec("ai_gpt_v2", "03 GPT V2", "ai_gpt_v2.glb", 1.75f, defaultYawOffset = 90f),
    AiModelSpec("ai_gemini_v2", "04 Gemini V2", "ai_gemini_v2.glb", 1.75f, defaultYawOffset = 90f),
    AiModelSpec("ai_glm_v1", "05 GLM V1", "ai_glm_v1.glb", 1.75f, defaultYawOffset = 90f),
    AiModelSpec("ai_grok_v1", "06 Grok V1", "ai_grok_v1.glb", 1.75f, defaultYawOffset = 90f),
    AiModelSpec("ai_qwen_v1", "07 Qwen V1", "ai_qwen_v1.glb", 1.75f, defaultYawOffset = 90f),
    AiModelSpec("ai_kimi_v1", "08 Kimi V1", "ai_kimi_v1.glb", 1.75f, defaultYawOffset = 90f),
    AiModelSpec("ai_minimax_v2", "09 MiniMax V2", "ai_minimax_v2.glb", 1.75f, defaultYawOffset = 90f),
    AiModelSpec("ai_doubao_v2", "10 Doubao V2", "ai_doubao_v2.glb", 1.75f, defaultYawOffset = 90f),
    // Adult pair: authored facing +Z -> yaw_offset = 180 deg preserves +Z under rotateY(180 - yaw + yawOffset)
    AiModelSpec("ai_chatgpt_adult", "ChatGPT Adult", "ai_chatgpt_adult.glb", 1.78f, defaultYawOffset = 180f),
    AiModelSpec("ai_claude_adult", "Claude Adult", "ai_claude_adult.glb", 1.78f, defaultYawOffset = 180f),
    // 4K DeepSeek & Dafeiyu: authored facing +X -> yaw_offset = 90 deg
    AiModelSpec("ai_deepseek_4k", "DeepSeek 4K (161MB)", "ai_deepseek_4k.glb", 1.78f, defaultYawOffset = 90f),
    AiModelSpec("ai_dafeiyu", "Dafeiyu (Dual-Skin)", "ai_dafeiyu.glb", 1.25f, defaultYawOffset = 90f),
    // Animated leads: authored facing +Z -> yaw_offset = 180 deg
    AiModelSpec("ai_kemei", "Kemei (12 Clips)", "ai_kemei.glb", 1.20f, defaultYawOffset = 180f),
    AiModelSpec("ai_xiaochai", "Xiaochai (12 Clips)", "ai_xiaochai.glb", 1.20f, defaultYawOffset = 180f),
)

private data class RawModelStats(
    val meshes: Int,
    val triangles: Int,
    val nodes: Int,
    val skins: Int,
    val morphPrimitives: Int,
    val animationNames: List<String>,
)

private data class Bounds3f(
    val minX: Float,
    val maxX: Float,
    val minY: Float,
    val maxY: Float,
    val minZ: Float,
    val maxZ: Float,
)

private data class ModelAudit(
    val spec: AiModelSpec,
    val fileMb: Double,
    val parseMs: Double,
    val uploadMs: Double,
    val meshes: Int,
    val triangles: Int,
    val nodes: Int,
    val skins: Int,
    val morphPrimitives: Int,
    val ownAnimations: List<String>,
    val boundClips: List<String>,
    val humanoidHits: Int,
    val hasHeadBone: Boolean,
    val bounds: Bounds3f,
    val scale: Float,
    val yawOffset: Float,
    val groundOffsetY: Float,
)

private fun buildAll16StageActors(): List<VerifyActor> {
    val actors = mutableListOf<VerifyActor>()
    // 14 guest models arranged in a 2-tier semi-circular arc behind the center leads
    val guests = AI_PACK_SPECS.filter { it.id != "ai_kemei" && it.id != "ai_xiaochai" }
    val backRow = guests.take(8)
    val midRow = guests.drop(8) // 6 guests including adults, 4K DeepSeek, and Dafeiyu
    backRow.forEachIndexed { idx, spec ->
        val t = idx.toDouble() / (backRow.size - 1)
        val angle = -0.36 * PI + t * 0.72 * PI
        val radius = 4.6
        val x = sin(angle) * radius
        val z = -cos(angle) * radius + 1.2
        val yaw = (angle * 180.0 / PI).toFloat()
        actors += VerifyActor(key = "stage-${spec.id}", modelId = spec.id, x = x, y = 0.0, z = z, facingYaw = yaw)
    }
    midRow.forEachIndexed { idx, spec ->
        val t = idx.toDouble() / (midRow.size - 1)
        val angle = -0.31 * PI + t * 0.62 * PI
        val radius = 3.0
        val x = sin(angle) * radius
        val z = -cos(angle) * radius + 1.3
        val yaw = (angle * 180.0 / PI).toFloat()
        actors += VerifyActor(key = "stage-${spec.id}", modelId = spec.id, x = x, y = 0.0, z = z, facingYaw = yaw)
    }
    // Two center leads waving toward the audience/each other
    actors += VerifyActor(
        key = "stage-ai_kemei",
        modelId = "ai_kemei",
        x = -0.82,
        y = 0.0,
        z = 1.6,
        facingYaw = 15f,
        forcedClip = ClipOverrideIntent("waving", LoopMode.LOOP, phase = 0.42f, epoch = 1),
        clockPaused = true,
    )
    actors += VerifyActor(
        key = "stage-ai_xiaochai",
        modelId = "ai_xiaochai",
        x = 0.82,
        y = 0.0,
        z = 1.6,
        facingYaw = -15f,
        forcedClip = ClipOverrideIntent("happy", LoopMode.LOOP, phase = 0.42f, epoch = 1),
        clockPaused = true,
    )
    return actors
}

private fun collectRawStats(model: Model, animations: List<top.fifthlight.blazerod.model.animation.Animation>): RawModelStats {
    val scene = model.defaultScene ?: model.scenes.first()
    val nodes = mutableListOf<Node>()
    for (root in scene.nodes) root.forEach { nodes += it }
    val meshes = nodes.flatMap { it.components }.filterIsInstance<NodeComponent.MeshComponent>().map { it.mesh }
    var triangles = 0
    var morphPrimitives = 0
    for (mesh in meshes) {
        for (prim in mesh.primitives) {
            val idxCount = prim.indices?.count ?: prim.attributes.position.count
            triangles += idxCount / 3
            if (prim.targets.isNotEmpty()) morphPrimitives++
        }
    }
    return RawModelStats(
        meshes = meshes.size,
        triangles = triangles,
        nodes = nodes.size,
        skins = model.skins.size,
        morphPrimitives = morphPrimitives,
        animationNames = animations.mapNotNull { it.name },
    )
}

private fun computeBindPoseBounds(
    model: Model,
    scene: RenderScene,
    instance: ModelInstance,
    nodeIndexOf: (NodeId) -> Int? = { scene.nodeIdMap[it]?.nodeIndex },
): Bounds3f {
    var minX = Float.POSITIVE_INFINITY
    var maxX = Float.NEGATIVE_INFINITY
    var minY = Float.POSITIVE_INFINITY
    var maxY = Float.NEGATIVE_INFINITY
    var minZ = Float.POSITIVE_INFINITY
    var maxZ = Float.NEGATIVE_INFINITY

    val world = Matrix4f()
    val point = Vector3f()

    fun include(x: Float, y: Float, z: Float) {
        if (!x.isFinite() || !y.isFinite() || !z.isFinite()) return
        if (x < minX) minX = x
        if (x > maxX) maxX = x
        if (y < minY) minY = y
        if (y > maxY) maxY = y
        if (z < minZ) minZ = z
        if (z > maxZ) maxZ = z
    }

    fun walk(node: Node) {
        val mesh = node.components.filterIsInstance<NodeComponent.MeshComponent>().firstOrNull()?.mesh
        val meshNodeIndex = nodeIndexOf(node.id) ?: -1
        if (mesh != null) {
            val skin = node.meshIdToSkinMap[mesh.id]?.skin
            val jointNodeIndices = skin?.joints
                ?.map { nodeIndexOf(it) ?: -1 }
                ?.toIntArray() ?: IntArray(0)
            val inverseBind = skin?.inverseBindMatrices.orEmpty()
            val jointMatrices = if (jointNodeIndices.isNotEmpty()) {
                Array(jointNodeIndices.size) { slot ->
                    val m = Matrix4f()
                    val ni = jointNodeIndices[slot]
                    if (ni >= 0) {
                        instance.copyNodeWorldTransform(ni, m)
                        inverseBind.getOrNull(slot)?.let { m.mul(it) }
                    }
                    m
                }
            } else {
                emptyArray()
            }

            for (primitive in mesh.primitives) {
                if (primitive.mode != Primitive.Mode.TRIANGLES) continue
                val positions = readPositions(primitive.attributes.position)
                val vCount = positions.size / 3
                val hasSkin = jointMatrices.isNotEmpty() &&
                    primitive.attributes.joints.isNotEmpty() &&
                    primitive.attributes.weights.isNotEmpty()
                if (!hasSkin) {
                    if (meshNodeIndex >= 0) {
                        instance.copyNodeWorldTransform(meshNodeIndex, world)
                    } else {
                        world.identity()
                    }
                    for (v in 0 until vCount) {
                        point.set(positions[v * 3], positions[v * 3 + 1], positions[v * 3 + 2]).mulPosition(world)
                        include(point.x, point.y, point.z)
                    }
                } else {
                    val joints = readJoints(primitive.attributes.joints.first(), vCount)
                    val weights = readWeights(primitive.attributes.weights.first(), vCount)
                    for (v in 0 until vCount) {
                        val px = positions[v * 3]
                        val py = positions[v * 3 + 1]
                        val pz = positions[v * 3 + 2]
                        var sx = 0f
                        var sy = 0f
                        var sz = 0f
                        var wSum = 0f
                        for (inf in 0 until 4) {
                            val w = weights[v * 4 + inf]
                            if (w <= 0f) continue
                            val slot = joints[v * 4 + inf]
                            if (slot !in jointMatrices.indices) continue
                            point.set(px, py, pz).mulPosition(jointMatrices[slot])
                            sx += w * point.x
                            sy += w * point.y
                            sz += w * point.z
                            wSum += w
                        }
                        if (wSum > 1e-4f) {
                            include(sx, sy, sz)
                        } else {
                            include(px, py, pz)
                        }
                    }
                }
            }
        }
        node.children.forEach(::walk)
    }

    val root = model.defaultScene ?: model.scenes.first()
    root.nodes.forEach(::walk)
    check(minY.isFinite() && maxY.isFinite()) { "Model produced empty AABB" }
    return Bounds3f(minX, maxX, minY, maxY, minZ, maxZ)
}

private fun readPositions(accessor: Accessor): FloatArray {
    val out = FloatArray(accessor.count * 3)
    var i = 0
    accessor.read { buf ->
        out[i++] = buf.getFloat()
        out[i++] = buf.getFloat()
        out[i++] = buf.getFloat()
    }
    return out
}

private fun readJoints(accessor: Accessor, count: Int): IntArray {
    val out = IntArray(count * 4)
    var i = 0
    accessor.read { buf ->
        repeat(4) {
            out[i++] = when (accessor.componentType) {
                Accessor.ComponentType.UNSIGNED_BYTE -> buf.get().toInt() and 0xFF
                Accessor.ComponentType.UNSIGNED_SHORT -> buf.getShort().toInt() and 0xFFFF
                Accessor.ComponentType.UNSIGNED_INT -> buf.getInt()
                else -> 0
            }
        }
    }
    return out
}

private fun readWeights(accessor: Accessor, count: Int): FloatArray {
    val out = FloatArray(count * 4)
    var i = 0
    accessor.readNormalized { value ->
        if (i < out.size) out[i++] = value
    }
    return out
}

private fun readConfigObject(path: Path): JsonObject? {
    if (!Files.isRegularFile(path)) return null
    return Json.parseToJsonElement(Files.readString(path, StandardCharsets.UTF_8)).jsonObject
}

private fun configClipPolicy(config: JsonObject?): ClipBindingPolicy =
    if (config?.get("merge_shared_clips")?.jsonPrimitive?.content == "true") ClipBindingPolicy.OwnAndLibrary()
    else ClipBindingPolicy.OwnOrLibrary()

private fun readExistingConfig(path: Path): EntityPlacement? {
    val obj = readConfigObject(path) ?: return null
    val scale = obj["scale"]?.jsonPrimitive?.floatOrNull ?: 1f
    val yaw = obj["yaw_offset"]?.jsonPrimitive?.floatOrNull ?: 0f
    val groundY = obj["ground_offset_y"]?.jsonPrimitive?.floatOrNull ?: 0f
    return EntityPlacement(scale = scale, yawOffsetDeg = yaw, groundOffsetY = groundY)
}

private fun writeModelConfig(
    path: Path,
    id: String,
    relativeModel: String,
    existing: JsonObject?,
    scale: Float,
    yawOffset: Float,
    groundOffsetY: Float,
) {
    val content = buildJsonObject {
        existing?.forEach { (key, value) -> put(key, value) }
        put("id", id)
        put("model", relativeModel)
        put("scale", scale)
        put("yaw_offset", yawOffset)
        put("ground_offset_y", groundOffsetY)
    }
    Files.writeString(path, Json { prettyPrint = true }.encodeToString(content) + "\n", StandardCharsets.UTF_8)
}

private fun readSurfaceAsImage(surface: OffscreenRenderSurface): Pair<BufferedImage, Double> {
    val w = surface.width
    val h = surface.height
    val pixels = ByteBuffer.allocateDirect(w * h * 4).order(ByteOrder.nativeOrder())
    val depths = ByteBuffer.allocateDirect(w * h * 4).order(ByteOrder.nativeOrder())
    surface.readColorRgba(pixels)
    surface.readDepthFloat(depths)

    val depthFloats = depths.asFloatBuffer()
    var hits = 0
    for (i in 0 until w * h) {
        if (depthFloats.get(i) < 0.9999f) hits++
    }

    val img = BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB)
    for (y in 0 until h) {
        val srcRow = (h - 1 - y) * w * 4
        for (x in 0 until w) {
            val o = srcRow + x * 4
            val r = pixels.get(o).toInt() and 0xFF
            val g = pixels.get(o + 1).toInt() and 0xFF
            val b = pixels.get(o + 2).toInt() and 0xFF
            val a = 255
            img.setRGB(x, y, (a shl 24) or (r shl 16) or (g shl 8) or b)
        }
    }
    return img to (hits.toDouble() / (w * h))
}

private data class GridCell(
    val image: BufferedImage,
    val header: String,
    val footer: String,
)

private fun composeGridSheet(
    title: String,
    cols: Int,
    rows: Int,
    cellW: Int,
    cellH: Int,
    items: List<GridCell>,
): BufferedImage {
    val titleH = 44
    val headerH = 26
    val footerH = 22
    val pad = 8
    val tileW = cellW + pad * 2
    val tileH = cellH + headerH + footerH + pad * 2
    val out = BufferedImage(cols * tileW, titleH + rows * tileH, BufferedImage.TYPE_INT_ARGB)
    val g = out.createGraphics()
    g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON)
    g.color = Color(30, 34, 42)
    g.fillRect(0, 0, out.width, out.height)

    g.color = Color(235, 240, 248)
    g.font = Font(Font.SANS_SERIF, Font.BOLD, 20)
    g.drawString(title, 16, 29)

    items.forEachIndexed { idx, cell ->
        val col = idx % cols
        val row = idx / cols
        val x0 = col * tileW + pad
        val y0 = titleH + row * tileH + pad

        g.color = Color(48, 53, 62)
        g.fillRect(x0 - 2, y0 - 2, cellW + 4, cellH + headerH + footerH + 4)

        g.color = Color(240, 244, 250)
        g.font = Font(Font.SANS_SERIF, Font.BOLD, 14)
        g.drawString(cell.header, x0 + 6, y0 + 18)

        g.drawImage(cell.image, x0, y0 + headerH, cellW, cellH, null)

        g.color = Color(195, 205, 220)
        g.font = Font(Font.MONOSPACED, Font.PLAIN, 11)
        g.drawString(cell.footer, x0 + 4, y0 + headerH + cellH + 15)
    }
    g.dispose()
    return out
}

private class VerifyActor(
    val key: String,
    val modelId: String,
    val x: Double = 0.0,
    val y: Double = 0.0,
    val z: Double = 0.0,
    val facingYaw: Float = 0f,
    var forcedClip: ClipOverrideIntent? = null,
    var clockPaused: Boolean = false,
)

private class VerifyActorAdapter(
    private val placements: Map<String, EntityPlacement>,
) : EntityRenderAdapter<VerifyActor> {
    private val pipeline: PosePipeline = PosePipelines.humanoid(enableProceduralFallback = false)

    override fun keyOf(entity: VerifyActor): Any = entity.key
    override fun modelIdOf(entity: VerifyActor): String = entity.modelId
    override fun placementOf(entity: VerifyActor, modelId: String): EntityPlacement =
        placements[modelId] ?: EntityPlacement()

    override fun poseOf(entity: VerifyActor, gameTick: Long, partialTick: Float): PoseContext =
        PoseContext(
            gameTick = gameTick,
            partialTick = partialTick,
            forcedClip = entity.forcedClip,
            clockPaused = entity.clockPaused,
            clockSpeed = 1f,
        )

    override fun pipelineOf(entity: VerifyActor): PosePipeline = pipeline
    override fun appearanceOf(entity: VerifyActor, packedLight: Int): EntityAppearance =
        EntityAppearance(light = packedLight)

    override fun facingYawDegreesOf(
        entity: VerifyActor,
        partialTick: Float,
        asset: ModelAsset?,
        pose: PoseEvalResult?,
    ): Float = entity.facingYaw

    override fun bodyOf(entity: VerifyActor, partialTick: Float, out: EntityBody): EntityBody {
        out.x = entity.x
        out.y = entity.y
        out.z = entity.z
        out.width = 0.6f
        out.height = 1.8f
        return out
    }
}

private fun resolveProjectRoot(): Path {
    val candidates = listOf(Path.of("."), Path.of(".."), Path.of("Violets-NPC"))
    return candidates.map { it.toAbsolutePath().normalize() }
        .firstOrNull { Files.isDirectory(it.resolve("run/models/ai_pack")) }
        ?: error("Could not locate Violets-NPC root containing run/models/ai_pack")
}

private fun round4(v: Float): Float = (kotlin.math.round(v * 10000f) / 10000f).let { if (it == 0f) 0f else it }
private fun round2(v: Double): Double = kotlin.math.round(v * 100.0) / 100.0

private suspend fun waitUntilSuspend(timeoutMs: Long = 30_000L, predicate: () -> Boolean) {
    val deadline = System.currentTimeMillis() + timeoutMs
    while (!predicate()) {
        check(System.currentTimeMillis() < deadline) { "Timed out waiting for async asset load after ${timeoutMs}ms" }
        delay(10)
    }
}

private fun runWithOffscreenGl(glErrors: MutableList<String>, block: suspend (CoroutineDispatcher) -> Unit) {
    val glExecutor = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "ai-pack-verify-gl").apply { isDaemon = true }
    }
    val glDispatcher = glExecutor.asCoroutineDispatcher()
    try {
        runBlocking(glDispatcher) {
            GLFWErrorCallback.createPrint(System.err).set()
            check(GLFW.glfwInit()) { "glfwInit failed" }
            var window = MemoryUtil.NULL
            try {
                GLFW.glfwDefaultWindowHints()
                GLFW.glfwWindowHint(GLFW.GLFW_VISIBLE, GLFW.GLFW_FALSE)
                GLFW.glfwWindowHint(GLFW.GLFW_CONTEXT_VERSION_MAJOR, 4)
                GLFW.glfwWindowHint(GLFW.GLFW_CONTEXT_VERSION_MINOR, 3)
                GLFW.glfwWindowHint(GLFW.GLFW_OPENGL_PROFILE, GLFW.GLFW_OPENGL_CORE_PROFILE)
                GLFW.glfwWindowHint(GLFW.GLFW_OPENGL_DEBUG_CONTEXT, GLFW.GLFW_TRUE)
                window = GLFW.glfwCreateWindow(64, 64, "ai-pack-verify", MemoryUtil.NULL, MemoryUtil.NULL)
                check(window != MemoryUtil.NULL) { "glfwCreateWindow failed" }
                GLFW.glfwMakeContextCurrent(window)
                GL.createCapabilities()
                GL11.glEnable(GL43.GL_DEBUG_OUTPUT)
                GL11.glEnable(GL43.GL_DEBUG_OUTPUT_SYNCHRONOUS)
                GL43.glDebugMessageCallback({ source, type, _, severity, length, message, _ ->
                    if (severity != GL43.GL_DEBUG_SEVERITY_NOTIFICATION) {
                        val text = "src=0x${source.toString(16)} type=0x${type.toString(16)} " +
                            MemoryUtil.memUTF8(message, length.toInt())
                        glErrors += text
                    }
                }, MemoryUtil.NULL)
                Gl.init()
                block(glDispatcher)
            } finally {
                if (window != MemoryUtil.NULL) {
                    Callbacks.glfwFreeCallbacks(window)
                    GLFW.glfwDestroyWindow(window)
                }
                GLFW.glfwTerminate()
                GLFW.glfwSetErrorCallback(null)?.free()
            }
        }
    } finally {
        glDispatcher.close()
        glExecutor.shutdownNow()
    }
}
