package com.huashanlunjian.glbrender.render.entity

import com.huashanlunjian.glbrender.render.asset.AssetLoadState
import com.huashanlunjian.glbrender.render.asset.ClipBindingPolicy
import com.huashanlunjian.glbrender.render.asset.DefaultModelAssetLoader
import com.huashanlunjian.glbrender.render.asset.DefaultModelAssetManager
import com.huashanlunjian.glbrender.render.asset.DefaultModelDescriptorRegistry
import com.huashanlunjian.glbrender.render.asset.DefaultRigSkeleton
import com.huashanlunjian.glbrender.render.asset.FileModelSource
import com.huashanlunjian.glbrender.render.asset.ModelAsset
import com.huashanlunjian.glbrender.render.asset.ModelAssetManager
import com.huashanlunjian.glbrender.render.asset.ModelClipSet
import com.huashanlunjian.glbrender.render.asset.ModelDescriptor
import com.huashanlunjian.glbrender.render.engine.DefaultGlbRenderEngine
import com.huashanlunjian.glbrender.render.engine.GlbRenderEngine
import com.huashanlunjian.glbrender.render.engine.ModelRenderRequest
import com.huashanlunjian.glbrender.render.engine.OffscreenRenderSurface
import com.huashanlunjian.glbrender.render.engine.RenderQueue
import com.huashanlunjian.glbrender.render.engine.RenderSurface
import com.huashanlunjian.glbrender.render.engine.SimpleFrameContext
import com.huashanlunjian.glbrender.render.pose.ClipOverrideIntent
import com.huashanlunjian.glbrender.render.pose.DefaultRigSocketResolver
import com.huashanlunjian.glbrender.render.pose.LocomotionSnapshot
import com.huashanlunjian.glbrender.render.pose.PoseContext
import com.huashanlunjian.glbrender.render.pose.PoseEvalFrame
import com.huashanlunjian.glbrender.render.pose.PoseEvalResult
import com.huashanlunjian.glbrender.render.pose.PoseLayer
import com.huashanlunjian.glbrender.render.pose.PosePipeline
import com.huashanlunjian.glbrender.render.pose.PosePipelines
import com.huashanlunjian.glbrender.render.pose.PoseRuntimeState
import com.huashanlunjian.glbrender.render.pose.PoseStateKey
import com.huashanlunjian.glbrender.render.pose.RigSocket
import com.huashanlunjian.glbrender.render.pose.SocketTransform
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.joml.Matrix4f
import org.joml.Matrix4fc
import org.joml.Quaternionf
import org.joml.Vector3d
import org.joml.Vector3f
import org.lwjgl.glfw.Callbacks
import org.lwjgl.glfw.GLFW
import org.lwjgl.glfw.GLFWErrorCallback
import org.lwjgl.opengl.GL
import org.lwjgl.opengl.GL11
import org.lwjgl.system.MemoryUtil
import top.fifthlight.blazerod.gl.Gl
import top.fifthlight.blazerod.gl.GlbFrameContext
import top.fifthlight.blazerod.gl.GlbSamplers
import top.fifthlight.blazerod.model.Camera
import top.fifthlight.blazerod.model.HumanoidTag
import top.fifthlight.blazerod.model.NodeId
import top.fifthlight.blazerod.model.NodeTransform
import top.fifthlight.blazerod.model.NodeTransformView
import top.fifthlight.blazerod.model.RgbaColor
import top.fifthlight.blazerod.model.TransformId
import top.fifthlight.blazerod.render.api.resource.CameraTransform
import top.fifthlight.blazerod.render.api.resource.ModelInstance
import top.fifthlight.blazerod.render.api.resource.RenderExpression
import top.fifthlight.blazerod.render.api.resource.RenderExpressionGroup
import top.fifthlight.blazerod.render.api.resource.RenderNode
import top.fifthlight.blazerod.render.api.resource.RenderScene
import top.fifthlight.blazerod.render.api.resource.RenderTask
import top.fifthlight.blazerod.render.common.BlazeRod
import top.fifthlight.blazerod.render.runtime.BlazeRodRuntime
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.Executors
import java.util.function.Consumer
import kotlin.math.abs

/**
 * Self-contained verification suite for R4a: the generic entity render orchestration layer.
 * Zero Minecraft dependency — consumer types are plain data classes and the engine is a recorder.
 */
fun main() {
    var passed = 0
    fun test(name: String, block: () -> Unit) {
        block()
        println("  PASS $name")
        passed++
    }
    suspend fun suspendTest(name: String, block: suspend () -> Unit) {
        block()
        println("  PASS $name")
        passed++
    }

    // ---- Part A: pure logic, no OpenGL ----
    val createdInstances = mutableListOf<FakeInstance>()
    val previousFactory = ModelInstance.Factory.impl
    ModelInstance.Factory.impl = object : ModelInstance.Factory {
        override fun of(scene: RenderScene): ModelInstance =
            FakeInstance(scene).also { createdInstances += it }
    }
    try {
        test("R4 EntityRenderer composes the camera-relative body matrix from placement") {
            val manager = FakeManager()
            val scene = FakeScene()
            manager.assets["hero"] = FakeAsset(scene, "hero", 1L)
            val engine = RecordingEngine()
            val adapter = TestAdapter(
                placement = EntityPlacement(scale = 2f, yawOffsetDeg = 90f, groundOffsetY = 0.5f),
            )
            val renderer = EntityRenderer(manager, adapter, engine)
            val actor = TestActor(x = 10.0, y = 64.0, z = 10.0, facingYaw = 0f)
            try {
                val pose = requireNotNull(renderer.submit(actor, 0L, 0f, FULL_BRIGHT, Vector3d(10.0, 65.0, 10.0))) {
                    "Expected a resolved pose"
                }
                val expected = Matrix4f()
                    .translation(0f, -1f, 0f)
                    .rotateY(Math.toRadians(270.0).toFloat())
                    .scale(2f)
                    .translate(0f, 0.5f, 0f)
                assertMatrixNear(expected, pose.bodyMatrix, "body matrix")
                check(abs(pose.modelTopHeight - 2f * (0.5f + 1.8f)) < 1e-5f) {
                    "modelTopHeight should be scale * (groundOffset + height), got ${pose.modelTopHeight}"
                }
                check(pose.bodyHeight == 1.8f)
                check(engine.requests.size == 1) { "Expected exactly one submission" }
                check(engine.requests[0].light == FULL_BRIGHT)
                check(engine.requests[0].depthTest)
                check(renderer.size == 1)
            } finally {
                renderer.clear()
                manager.close()
            }
            check(scene.referenceCount == 0) { "Scene must be released after renderer.clear() + manager.close()" }
        }

        test("R4 EntityRenderer uses asset.localTopY when available so scaled 1m models lift tags accurately") {
            val manager = FakeManager()
            val scene = FakeScene()
            manager.assets["hero"] = FakeAsset(scene, "hero", 1L, localTopY = 0.5f)
            val engine = RecordingEngine()
            val adapter = TestAdapter(
                placement = EntityPlacement(scale = 1.75f, yawOffsetDeg = 90f, groundOffsetY = 0.5f),
            )
            val renderer = EntityRenderer(manager, adapter, engine)
            val actor = TestActor()
            try {
                val pose = requireNotNull(renderer.submit(actor, 0L, 0f, FULL_BRIGHT, Vector3d()))
                check(abs(pose.modelTopHeight - 1.75f) < 1e-5f) {
                    "Expected real crown height 1.75, got ${pose.modelTopHeight}"
                }
            } finally {
                renderer.clear()
                manager.close()
            }
        }

        test("R4 VisualModifiers chain in order and an invisible appearance short-circuits submission") {
            val actor = TestActor()
            val order = mutableListOf<String>()
            val first = VisualModifier<TestActor> { _, appearance ->
                order += "first"
                appearance.copy(tint = RgbaColor(1f, 0f, 0f, 1f))
            }
            val second = VisualModifier<TestActor> { _, appearance ->
                order += "second"
                appearance.copy(depthTest = false)
            }
            val chained = VisualModifiers.stack(first, second).apply(actor, EntityAppearance())
            check(order == listOf("first", "second")) { "Modifiers must run in registration order, got $order" }
            check(chained.tint == RgbaColor(1f, 0f, 0f, 1f))
            check(!chained.depthTest)

            val manager = FakeManager()
            manager.assets["hero"] = FakeAsset(FakeScene(), "hero", 1L)
            val engine = RecordingEngine()
            val adapter = TestAdapter(appearance = { EntityAppearance(visible = false) })
            val renderer = EntityRenderer(manager, adapter, engine, modifier = VisualModifiers.stack(first))
            try {
                val pose = renderer.submit(actor, 0L, 0f, FULL_BRIGHT, Vector3d())
                check(pose != null) { "Geometry should still resolve for an invisible entity" }
                check(engine.requests.isEmpty()) { "Invisible appearance must not submit a draw" }
            } finally {
                renderer.clear()
                manager.close()
            }
        }

        test("R4 pool reuses instances, rebuilds on model switch, resets pose state, and returns RefCount to zero") {
            val manager = FakeManager()
            val sceneA = FakeScene()
            val sceneB = FakeScene()
            manager.assets["hero"] = FakeAsset(sceneA, "hero", 1L)
            manager.assets["hero2"] = FakeAsset(sceneB, "hero2", 1L)

            val counter = PoseStateKey<IntArray>("counter")
            var observedEvalCount = -1
            val countingLayer = object : PoseLayer {
                override val id: String = "counting"
                override val priority: Int = 1
                override fun apply(
                    asset: ModelAsset,
                    instance: ModelInstance,
                    state: PoseRuntimeState,
                    ctx: PoseContext,
                    frame: PoseEvalFrame,
                ) {
                    val slot = state.getOrPut(counter) { intArrayOf(0) }
                    slot[0]++
                    observedEvalCount = slot[0]
                }
            }
            val engine = RecordingEngine()
            val adapter = TestAdapter(pipeline = PosePipeline(listOf(countingLayer)))
            val renderer = EntityRenderer(manager, adapter, engine)
            val actor = TestActor(modelId = "hero")

            var lastInstance: ModelInstance? = null
            fun submit() {
                renderer.submit(actor, 0L, 0f, FULL_BRIGHT, Vector3d()) { context ->
                    lastInstance = context.instance
                }
            }

            try {
                submit()
                val firstInstance = requireNotNull(lastInstance)
                check(firstInstance.referenceCount == 1) {
                    "Instance must be ref-counted once, got ${firstInstance.referenceCount}"
                }
                check(observedEvalCount == 1) { "Expected one evaluation, got $observedEvalCount" }

                submit()
                check(lastInstance === firstInstance) { "Same model must reuse the pooled instance" }
                check(observedEvalCount == 2) { "Pose state must persist across frames on the same model" }

                actor.modelId = "hero2"
                submit()
                check(lastInstance !== firstInstance) { "Model switch must rebuild the instance" }
                check(firstInstance.closed) { "Previous instance must be released on model switch" }
                check(observedEvalCount == 1) { "Pose state must reset when the instance is rebuilt" }
                check(renderer.size == 1)

                val secondInstance = requireNotNull(lastInstance)
                val beforeClear = secondInstance.referenceCount
                renderer.clear()
                check(secondInstance.closed) {
                    "renderer.clear() must release the live instance " +
                        "(refCount before=$beforeClear, after=${secondInstance.referenceCount}, " +
                        "allRefs=${createdInstances.map { it.referenceCount }})"
                }
                check(renderer.size == 0)
            } finally {
                renderer.close()
                manager.close()
            }
            check(sceneA.referenceCount == 0 && sceneB.referenceCount == 0) {
                "Both scenes must close after manager.close(); got ${sceneA.referenceCount}/${sceneB.referenceCount}"
            }
        }

        test("R4 pruneIf releases departed entities and placementOf creates no pool entry") {
            val manager = FakeManager()
            manager.assets["hero"] = FakeAsset(FakeScene(), "hero", 1L)
            val renderer = EntityRenderer(manager, TestAdapter(), RecordingEngine())
            val alive = TestActor(key = "alive")
            val gone = TestActor(key = "gone")
            try {
                renderer.submit(alive, 0L, 0f, FULL_BRIGHT, Vector3d())
                renderer.submit(gone, 0L, 0f, FULL_BRIGHT, Vector3d())
                check(renderer.size == 2)

                gone.removed = true
                renderer.pruneRemoved()
                check(renderer.size == 1) { "Departed entity must be pruned" }

                val stranger = TestActor(key = "stranger")
                val pose = renderer.placementOf(stranger, 0f, Vector3d())
                check(pose != null) { "placementOf must resolve geometry without a pooled runtime" }
                check(renderer.size == 1) { "placementOf must not create a pool entry" }
                check(abs(pose!!.modelTopHeight - 1.8f) < 1e-5f)

                check(renderer.placementOf(TestActor(modelId = null), 0f, Vector3d()) == null)
            } finally {
                renderer.close()
                manager.close()
            }
        }

        test("R4 BillboardAnchor keeps the vanilla name-tag transform order") {
            val out = Matrix4f()
            BillboardAnchor.write(
                modelTopHeight = 2f,
                gap = 0.5f,
                scale = 0.025f,
                cameraOrientation = Quaternionf(),
                out = out,
            )
            val probe = out.transformPosition(Vector3f(0f, 1f, 0f))
            check(abs(probe.x) < 1e-6f && abs(probe.z) < 1e-6f) {
                "Anchor must stay on the vertical axis, got $probe"
            }
            check(abs(probe.y - (2.5f - 0.025f)) < 1e-6f) {
                "Y scale must be mirrored by the anchor scale, got ${probe.y}"
            }
        }
    } finally {
        ModelInstance.Factory.impl = previousFactory
    }

    // ---- Part B: real GLB + headless OpenGL ----
    val cesiumPath = resolveRepoFile("test-models/CesiumMan.glb")
    runWithOffscreenGl { glDispatcher ->
        BlazeRodRuntime.register()
        BlazeRod.mainDispatcher = glDispatcher

        suspendTest("R4 real GLB entity submit -> batched flush -> offscreen pixels") {
            val registry = DefaultModelDescriptorRegistry()
            registry.register(
                ModelDescriptor("cesium", FileModelSource(cesiumPath), clipPolicy = ClipBindingPolicy.OwnOnly),
            )
            val manager = DefaultModelAssetManager(registry, DefaultModelAssetLoader(), glDispatcher)
            val engine = DefaultGlbRenderEngine()
            val surface = OffscreenRenderSurface(128, 128, label = "r4 entity selftest", withDepth = true)
            val adapter = TestAdapter(
                pipeline = PosePipelines.humanoid(enableProceduralFallback = true),
                poseFactory = { _, gameTick, partialTick ->
                    PoseContext(
                        gameTick = gameTick,
                        partialTick = partialTick,
                        locomotion = LocomotionSnapshot(limbSwingAmount = 0.5f),
                    )
                },
            )
            val renderer = EntityRenderer(manager, adapter, engine)
            val actor = TestActor(modelId = "cesium", x = 0.0, y = 0.0, z = 0.0, facingYaw = 180f)
            try {
                manager.preload("cesium")
                waitUntilSuspend { manager.stateOf("cesium") == AssetLoadState.READY }

                val frameContext = SimpleFrameContext(
                    projection = Matrix4f().perspective(Math.toRadians(45.0).toFloat(), 1f, 0.05f, 100f),
                    view = Matrix4f().lookAt(0f, 0.9f, 3.2f, 0f, 0.9f, 0f, 0f, 1f, 0f),
                )
                engine.beginFrame(surface)
                val pose = requireNotNull(renderer.submit(actor, 1L, 0f, FULL_BRIGHT, Vector3d(0.0, 0.9, 3.2)))
                check(engine.pendingCount(RenderQueue.WORLD_BATCHED) == 1)
                surface.renderWithScope(
                    frameContext = frameContext,
                    clearColor = RgbaColor(0.05f, 0.05f, 0.1f, 1f),
                ) {
                    engine.flush(RenderQueue.WORLD_BATCHED, surface)
                }
                GL11.glFinish()
                check(engine.pendingCount(RenderQueue.WORLD_BATCHED) == 0)

                val depth = ByteBuffer.allocateDirect(128 * 128 * 4).order(ByteOrder.nativeOrder())
                surface.readDepthFloat(depth)
                val drawn = countDrawnDepthPixels(depth, 128 * 128)
                // The clear depth is 1.0, so any hit below it came from this submission.
                check(drawn > 150) { "Entity submit wrote too few model pixels: $drawn" }
                check(pose.modelTopHeight > 0f)
            } finally {
                renderer.close()
                engine.close()
                surface.close()
                manager.close()
            }
        }

        suspendTest("R4 HeldItemPlacement resolves a real node socket through the R3 resolver") {
            val asset = DefaultModelAssetLoader().loadAsset(
                ModelDescriptor("cesium", FileModelSource(cesiumPath), clipPolicy = ClipBindingPolicy.OwnOnly),
            )
            try {
                val nodeName = asset.scene.nodeNameMap.keys.firstOrNull()
                check(nodeName != null) { "CesiumMan must expose at least one named node" }
                val manager = FakeManager()
                manager.assets["cesium"] = asset
                val forcedName = asset.clips.names.firstOrNull()
                val adapter = TestAdapter(
                    pipeline = PosePipelines.humanoid(enableProceduralFallback = true),
                    poseFactory = { _, gameTick, partialTick ->
                        PoseContext(
                            gameTick = gameTick,
                            partialTick = partialTick,
                            forcedClip = forcedName?.let {
                                ClipOverrideIntent(name = it, phase = 0.25f, epoch = 1)
                            },
                        )
                    },
                )
                val renderer = EntityRenderer(manager, adapter, RecordingEngine())
                val actor = TestActor(modelId = "cesium")
                val resolver = DefaultRigSocketResolver()
                val socketScratch = SocketTransform()
                val matrix = Matrix4f()
                var resolved = false
                var missingResolved = true
                try {
                    renderer.submit(actor, 1L, 0f, FULL_BRIGHT, Vector3d()) { context ->
                        val placement = HeldItemPlacement()
                        resolved = placement.writeMatrix(
                            pose = context.pose,
                            asset = context.asset,
                            instance = context.instance,
                            resolver = resolver,
                            socket = RigSocket.NamedNode(nodeName),
                            leftHanded = false,
                            socketScratch = socketScratch,
                            out = matrix,
                        )
                        missingResolved = placement.writeMatrix(
                            pose = context.pose,
                            asset = context.asset,
                            instance = context.instance,
                            resolver = resolver,
                            socket = RigSocket.NamedNode("glbrender-no-such-node"),
                            leftHanded = false,
                            socketScratch = socketScratch,
                            out = matrix,
                        )
                    }
                    check(resolved) { "Named node socket \"$nodeName\" must resolve on a loaded rig" }
                    check(!missingResolved) { "An unknown node socket must report failure instead of drawing" }
                    check(matrix.isFinite) { "Item matrix must be finite" }
                    val scale = Matrix4f(matrix).getScale(Vector3f())
                    check(abs(scale.x - DefaultRigSocketResolver.HAND_ITEM_SCALE) < 1e-3f) {
                        "Unexpected item scale $scale"
                    }
                } finally {
                    renderer.close()
                }
            } finally {
                asset.close()
            }
        }
    }

    println("entity render self-tests: $passed run, 0 failed")
}

private const val FULL_BRIGHT = 15728880

private fun countDrawnDepthPixels(depthBuffer: ByteBuffer, count: Int): Int {
    val floats = depthBuffer.asFloatBuffer()
    var hits = 0
    for (i in 0 until count) {
        if (floats.get(i) < 0.9999f) hits++
    }
    return hits
}

private fun assertMatrixNear(expected: Matrix4fc, actual: Matrix4fc, what: String) {
    for (column in 0 until 4) {
        for (row in 0 until 4) {
            val want = expected.get(column, row)
            val got = actual.get(column, row)
            check(abs(want - got) < 1e-5f) {
                "$what mismatch at ($column,$row): expected $want, got $got\n$actual"
            }
        }
    }
}

private fun resolveRepoFile(relative: String): Path {
    val candidates = listOf(Path.of(relative), Path.of("..").resolve(relative), Path.of("../..").resolve(relative))
    return candidates.firstOrNull { Files.isRegularFile(it) }
        ?: error("Required test asset not found: $relative (looked in ${candidates.map { it.toAbsolutePath() }})")
}

private suspend fun waitUntilSuspend(timeoutMs: Long = 15000L, predicate: () -> Boolean) {
    val deadline = System.currentTimeMillis() + timeoutMs
    while (!predicate()) {
        check(System.currentTimeMillis() < deadline) { "Timed out waiting for async condition" }
        delay(5)
    }
}

private fun runWithOffscreenGl(block: suspend (CoroutineDispatcher) -> Unit) {
    val glExecutor = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "entity-render-selftest-gl").apply { isDaemon = true }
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
                window = GLFW.glfwCreateWindow(64, 64, "entity-render-selftest", MemoryUtil.NULL, MemoryUtil.NULL)
                check(window != MemoryUtil.NULL) { "glfwCreateWindow failed" }
                GLFW.glfwMakeContextCurrent(window)
                GL.createCapabilities()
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

// ---- Test entity + adapter ----

private class TestActor(
    var key: String = "actor",
    var modelId: String? = "hero",
    var x: Double = 0.0,
    var y: Double = 0.0,
    var z: Double = 0.0,
    var facingYaw: Float = 0f,
    var removed: Boolean = false,
)

private class TestAdapter(
    var placement: EntityPlacement = EntityPlacement(),
    var pipeline: PosePipeline = PosePipeline(emptyList()),
    var appearance: (TestActor) -> EntityAppearance = { EntityAppearance() },
    var poseFactory: (TestActor, Long, Float) -> PoseContext = { _, gameTick, partialTick ->
        PoseContext(gameTick = gameTick, partialTick = partialTick)
    },
) : EntityRenderAdapter<TestActor> {
    override fun keyOf(entity: TestActor): Any = entity.key

    override fun modelIdOf(entity: TestActor): String? = entity.modelId

    override fun placementOf(entity: TestActor, modelId: String): EntityPlacement = placement

    override fun poseOf(entity: TestActor, gameTick: Long, partialTick: Float): PoseContext =
        poseFactory(entity, gameTick, partialTick)

    override fun pipelineOf(entity: TestActor): PosePipeline = pipeline

    override fun appearanceOf(entity: TestActor, packedLight: Int): EntityAppearance =
        appearance(entity).copy(light = packedLight)

    override fun facingYawDegreesOf(
        entity: TestActor,
        partialTick: Float,
        asset: ModelAsset?,
        pose: PoseEvalResult?,
    ): Float = entity.facingYaw

    override fun bodyOf(entity: TestActor, partialTick: Float, out: EntityBody): EntityBody = out.apply {
        x = entity.x
        y = entity.y
        z = entity.z
        width = 0.6f
        height = 1.8f
    }

    override fun isRemoved(entity: TestActor): Boolean = entity.removed
}

// ---- Pure test doubles ----

private class RecordingEngine : GlbRenderEngine {
    val requests = mutableListOf<ModelRenderRequest>()

    override var frameCount: Long = 0L
        private set

    override fun beginFrame(primarySurface: RenderSurface?) {
        frameCount++
    }

    override fun ensureFrameStarted(primarySurface: RenderSurface?) {
        if (frameCount == 0L) beginFrame(primarySurface)
    }

    override fun endFrame() {}

    override fun enqueue(queue: RenderQueue, request: ModelRenderRequest) {
        requests += request
    }

    override fun flush(
        queue: RenderQueue,
        surface: RenderSurface,
        frameContext: GlbFrameContext?,
        samplers: GlbSamplers?,
    ) = Unit

    override fun drawImmediate(
        request: ModelRenderRequest,
        surface: RenderSurface,
        frameContext: GlbFrameContext?,
        samplers: GlbSamplers?,
    ) = Unit

    override fun pendingCount(queue: RenderQueue): Int = 0

    override fun resetSession() {}

    override fun close() {}
}

private class FakeManager : ModelAssetManager {
    val assets = LinkedHashMap<String, ModelAsset>()

    override fun get(modelId: String): ModelAsset? = assets[modelId]

    override fun stateOf(modelId: String): AssetLoadState =
        if (assets.containsKey(modelId)) AssetLoadState.READY else AssetLoadState.NOT_LOADED

    override fun preload(modelId: String) {}

    override fun invalidate(modelId: String) {}

    override fun reloadAll() {}

    override fun close() {
        assets.values.forEach { it.close() }
        assets.clear()
    }
}

private class FakeAsset(
    override val scene: FakeScene,
    override val id: String,
    override val generation: Long,
    override val localTopY: Float? = null,
) : ModelAsset {
    override val descriptor: ModelDescriptor =
        ModelDescriptor(id, FileModelSource(Path.of("$id.glb")), clipPolicy = ClipBindingPolicy.OwnOnly)
    override val skeleton = DefaultRigSkeleton.fromScene(scene)
    override val clips: ModelClipSet = ModelClipSet.EMPTY

    private var closed = false

    init {
        scene.increaseReferenceCount()
    }

    override fun close() {
        if (closed) return
        closed = true
        scene.decreaseReferenceCount()
    }
}

private class FakeScene : RenderScene {
    private var refs = 0
    private var released = false

    override val rootNode: RenderNode get() = error("unused")
    override val nodes: List<RenderNode> = emptyList()
    override val expressions: List<RenderExpression> = emptyList()
    override val expressionGroups: List<RenderExpressionGroup> = emptyList()
    override val cameras: List<Camera> = emptyList()
    override val nodeIdMap: Map<NodeId, RenderNode> = emptyMap()
    override val nodeNameMap: Map<String, RenderNode> = emptyMap()
    override val humanoidTagMap: Map<HumanoidTag, RenderNode> = emptyMap()
    override val renderTransform: NodeTransform? = null
    override val attachments: Map<Class<*>, Any> = emptyMap()

    override val referenceCount: Int get() = refs
    override val closed: Boolean get() = released

    override fun increaseReferenceCount() {
        refs++
    }

    override fun decreaseReferenceCount() {
        refs--
        if (refs == 0) released = true
    }
}

private class FakeInstance(override val scene: RenderScene) : ModelInstance {
    private var refs = 0

    override var lodDistance: Float = 0f
    override val referenceCount: Int get() = refs
    override val closed: Boolean get() = refs <= 0

    override fun increaseReferenceCount() {
        refs++
    }

    override fun decreaseReferenceCount() {
        refs--
    }

    override fun createRenderTask(
        modelMatrix: Matrix4fc,
        light: Int,
        overlay: Int,
        tint: RgbaColor,
        materialMode: Int,
    ): RenderTask = error("RecordingEngine never creates render tasks")

    override fun clearTransform() {}
    override fun setTransformMatrix(nodeIndex: Int, transformId: TransformId, matrix: Matrix4f) {}
    override fun setTransformMatrix(nodeIndex: Int, transformId: TransformId, updater: Consumer<NodeTransform.Matrix>) {}
    override fun setTransformMatrix(nodeIndex: Int, transformId: TransformId, updater: NodeTransform.Matrix.() -> Unit) {}
    override fun setTransformDecomposed(
        nodeIndex: Int,
        transformId: TransformId,
        decomposed: NodeTransformView.Decomposed,
    ) {}

    override fun setTransformDecomposed(
        nodeIndex: Int,
        transformId: TransformId,
        updater: Consumer<NodeTransform.Decomposed>,
    ) {}

    override fun setTransformDecomposed(
        nodeIndex: Int,
        transformId: TransformId,
        updater: NodeTransform.Decomposed.() -> Unit,
    ) {}

    override fun setTransformBedrock(nodeIndex: Int, transformId: TransformId, updater: NodeTransform.Bedrock.() -> Unit) {}
    override fun setGroupWeight(morphedPrimitiveIndex: Int, targetGroupIndex: Int, weight: Float) {}
    override fun copyNodeWorldTransform(nodeIndex: Int, dest: Matrix4f) {}
    override fun getCameraTransform(index: Int): CameraTransform? = null
    override fun updateRenderData(time: Float) {}
}
