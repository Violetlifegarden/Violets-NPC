package com.huashanlunjian.glbrender.render.engine

import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.runBlocking
import org.joml.Matrix4f
import org.joml.Matrix4fc
import org.joml.Vector3f
import org.lwjgl.glfw.Callbacks
import org.lwjgl.glfw.GLFW
import org.lwjgl.glfw.GLFWErrorCallback
import org.lwjgl.opengl.GL
import org.lwjgl.opengl.GL11
import org.lwjgl.opengl.GL30
import org.lwjgl.system.MemoryUtil
import top.fifthlight.blazerod.gl.FramebufferStatus
import top.fifthlight.blazerod.gl.Gl
import top.fifthlight.blazerod.gl.GlbFrameContext
import top.fifthlight.blazerod.gl.GlbSamplers
import top.fifthlight.blazerod.gl.GpuTexture
import top.fifthlight.blazerod.gl.GpuTextureView
import top.fifthlight.blazerod.gl.IdentityFrameContext
import top.fifthlight.blazerod.gl.TextureFormat
import top.fifthlight.blazerod.gl.WhiteSamplers
import top.fifthlight.blazerod.model.Camera
import top.fifthlight.blazerod.model.HumanoidTag
import top.fifthlight.blazerod.model.NodeId
import top.fifthlight.blazerod.model.NodeTransform
import top.fifthlight.blazerod.model.NodeTransformView
import top.fifthlight.blazerod.model.RgbaColor
import top.fifthlight.blazerod.model.TransformId
import top.fifthlight.blazerod.model.animation.AnimationContext
import top.fifthlight.blazerod.model.loader.LoadContext
import top.fifthlight.blazerod.model.loader.ModelFileLoader
import top.fifthlight.blazerod.model.util.MutableFloat
import top.fifthlight.blazerod.model.util.MutableLong
import top.fifthlight.blazerod.render.api.animation.AnimationItem
import top.fifthlight.blazerod.render.api.animation.AnimationItemInstance
import top.fifthlight.blazerod.render.api.animation.AnimationTransition
import top.fifthlight.blazerod.render.api.loader.ModelLoader
import top.fifthlight.blazerod.render.api.render.GlbRenderTarget
import top.fifthlight.blazerod.render.api.render.GpuBackendControl
import top.fifthlight.blazerod.render.api.render.Renderer
import top.fifthlight.blazerod.render.api.render.ScheduledRenderer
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
import java.util.ServiceLoader
import java.util.concurrent.Executors
import java.util.function.Consumer
import kotlin.io.path.extension
import kotlin.io.path.inputStream

/**
 * Self-contained verification suite for R0 API closure and R1 [GlbRenderEngine] / [RenderSurface].
 * Runs purely inside `:glb-core` with zero Minecraft dependency.
 */
fun main(args: Array<String>) {
    var passed = 0
    fun test(name: String, block: () -> Unit) {
        block()
        println("  PASS $name")
        passed++
    }

    // ---- Part A: Pure unit tests (no GL context required) ----
    test("RenderFrameScope restores context on normal exit and throw") {
        val origCtx = Gl.frameContext
        val origSamplers = Gl.samplers
        val customCtx = SimpleFrameContext()
        val customSamplers = object : GlbSamplers by WhiteSamplers {}

        RenderFrameScope.withContext(customCtx, customSamplers) {
            check(Gl.frameContext === customCtx)
            check(Gl.samplers === customSamplers)
        }
        check(Gl.frameContext === origCtx)
        check(Gl.samplers === origSamplers)

        val thrown = runCatching {
            RenderFrameScope.withContext(customCtx, customSamplers) {
                error("boom")
            }
        }
        check(thrown.isFailure)
        check(Gl.frameContext === origCtx)
        check(Gl.samplers === origSamplers)
    }

    test("GlbRenderEngine beginFrame rotates, clears uniforms, detects surface change, and drops stale tasks") {
        val backend = FakeBackendControl()
        val fakeRenderer = FakeScheduledRenderer()
        val engine = DefaultGlbRenderEngine(
            rendererFactory = { fakeRenderer },
            backendControl = backend,
            glDepthControl = {},
        )
        val instance = FakeModelInstance()
        val surface = FakeRenderSurface(SurfaceSignature(1, 2, 1280, 720))

        // First draw forces lazy creation of renderer.
        engine.enqueue(RenderQueue.WORLD_BATCHED, ModelRenderRequest(instance, Matrix4f(), 0))
        engine.flush(RenderQueue.WORLD_BATCHED, surface)
        check(fakeRenderer.executedBatches == 1)
        check(instance.activeTasks == 0) { "Flushed task must be released" }

        // Enqueue a stale task that is never flushed, then beginFrame must release it.
        engine.enqueue(RenderQueue.WORLD_BATCHED, ModelRenderRequest(instance, Matrix4f(), 0))
        check(instance.activeTasks == 1)
        engine.beginFrame(surface)
        check(instance.activeTasks == 0) { "beginFrame must release stale un-flushed tasks" }
        check(backend.beginFrameCalls == 1)
        check(fakeRenderer.rotateCalls == 1)
        check(backend.invalidateCalls == 0) { "First surface observation should not invalidate" }

        // Same signature -> no invalidation.
        engine.beginFrame(surface)
        check(backend.invalidateCalls == 0)

        // Dimension change with identical texture ids (Intel driver resize pattern) -> must invalidate.
        surface.sig = SurfaceSignature(1, 2, 1920, 1080)
        engine.beginFrame(surface)
        check(backend.invalidateCalls == 1) { "Resize with same texture id must trigger FBO invalidation" }

        engine.close()
        check(fakeRenderer.closed)
    }

    test("GlbRenderEngine flush partitions mixed depthTest and restores GL depth state") {
        val backend = FakeBackendControl()
        val fakeRenderer = FakeScheduledRenderer()
        val depthEvents = mutableListOf<Boolean>()
        val engine = DefaultGlbRenderEngine(
            rendererFactory = { fakeRenderer },
            backendControl = backend,
            glDepthControl = { depthEvents += it },
        )
        val instance = FakeModelInstance()
        val surface = FakeRenderSurface(SurfaceSignature(10, 11, 640, 480))

        engine.enqueue(RenderQueue.WORLD_BATCHED, ModelRenderRequest(instance, Matrix4f(), 0, depthTest = true))
        engine.enqueue(RenderQueue.WORLD_BATCHED, ModelRenderRequest(instance, Matrix4f(), 0, depthTest = false))
        engine.enqueue(RenderQueue.WORLD_BATCHED, ModelRenderRequest(instance, Matrix4f(), 0, depthTest = true))
        check(engine.pendingCount(RenderQueue.WORLD_BATCHED) == 3)

        engine.flush(RenderQueue.WORLD_BATCHED, surface)
        check(engine.pendingCount(RenderQueue.WORLD_BATCHED) == 0)
        check(instance.activeTasks == 0) { "All tasks must be released after partitioned flush" }
        check(fakeRenderer.executedBatches == 2) { "Expected 2 batches (depthOn + depthOff), got ${fakeRenderer.executedBatches}" }
        check(depthEvents == listOf(false, true)) { "Expected depth disabled then re-enabled, got $depthEvents" }
        engine.close()
    }

    test("GlbRenderEngine flush failure releases all tasks and clears scheduled renderer") {
        val backend = FakeBackendControl()
        val fakeRenderer = FakeScheduledRenderer(failOnExecute = true)
        val engine = DefaultGlbRenderEngine(
            rendererFactory = { fakeRenderer },
            backendControl = backend,
            glDepthControl = {},
        )
        val instance = FakeModelInstance()
        val surface = FakeRenderSurface(SurfaceSignature(3, 4, 256, 256))

        engine.enqueue(RenderQueue.WORLD_BATCHED, ModelRenderRequest(instance, Matrix4f(), 0))
        engine.enqueue(RenderQueue.WORLD_BATCHED, ModelRenderRequest(instance, Matrix4f(), 0))
        check(instance.activeTasks == 2)

        val result = runCatching { engine.flush(RenderQueue.WORLD_BATCHED, surface) }
        check(result.isFailure)
        check(fakeRenderer.clearScheduledCalls >= 1)
        check(instance.activeTasks == 0) { "Failed flush leaked ${instance.activeTasks} RenderTask(s)" }
        engine.close()
    }

    test("GlbRenderEngine resetSession releases queued tasks across all queues") {
        val backend = FakeBackendControl()
        val fakeRenderer = FakeScheduledRenderer()
        val engine = DefaultGlbRenderEngine(
            rendererFactory = { fakeRenderer },
            backendControl = backend,
            glDepthControl = {},
        )
        val instance = FakeModelInstance()
        engine.enqueue(RenderQueue.WORLD_BATCHED, ModelRenderRequest(instance, Matrix4f(), 0))
        engine.enqueue(RenderQueue.OFFSCREEN, ModelRenderRequest(instance, Matrix4f(), 0))
        check(instance.activeTasks == 2)

        engine.resetSession()
        check(instance.activeTasks == 0)
        check(engine.pendingCount(RenderQueue.WORLD_BATCHED) == 0)
        check(engine.pendingCount(RenderQueue.OFFSCREEN) == 0)
        engine.close()
    }

    // ---- Part B: Headless OpenGL + real GLB integration tests ----
    val modelPath = resolveSampleModel(args.getOrNull(0))
    runWithOffscreenGl { glDispatcher ->
        BlazeRodRuntime.register()
        BlazeRod.mainDispatcher = glDispatcher
        val loaded = loadGlb(modelPath)
        val model = requireNotNull(loaded.model) { "Sample GLB produced no model: $modelPath" }
        val scene = ModelLoader.Factory.create().loadModel(model)
            ?: error("Sample GLB produced no RenderScene")
        scene.increaseReferenceCount()

        try {
            test("R0 RenderNode exposes parent/children tree without runtime cast") {
                val visited = HashSet<Int>()
                fun walk(node: RenderNode, expectedParent: RenderNode?) {
                    check(node.parent === expectedParent) { "Node ${node.nodeIndex} parent mismatch" }
                    check(visited.add(node.nodeIndex)) { "Cycle detected at node ${node.nodeIndex}" }
                    for (child in node.children) {
                        walk(child, node)
                    }
                }
                walk(scene.rootNode, null)
                check(visited.size == scene.nodes.size) {
                    "Tree traversal visited ${visited.size} nodes, expected ${scene.nodes.size}"
                }
            }

            test("R0 AnimationItem.Factory.bind and AnimationTransition.Factory.createInertialization") {
                val animations = loaded.animations.orEmpty()
                check(animations.isNotEmpty()) { "Expected animations in $modelPath" }
                val sourceScene = model.defaultScene ?: model.scenes.first()
                val clip = AnimationItem.Factory.bind(scene, animations.first(), sourceScene)
                check(!clip.isEmpty && clip.channelCount > 0) { "Bound clip should have channels" }

                val instA = AnimationItemInstance.Factory.of(clip)
                val instB = AnimationItemInstance.Factory.of(clip)
                val clock = ManualAnimationContext()
                val stateA = instA.createState(clock)
                val stateB = instB.createState(clock)
                clock.advance(0.1f)
                stateA.updateTime(clock)

                val transition = AnimationTransition.Factory.createInertialization(
                    source = instA,
                    sourceState = stateA,
                    target = instB,
                    targetState = stateB,
                    context = clock,
                    halfLifeSeconds = 0.1f,
                )
                check(transition != null) { "Expected inertialization transition handle" }
                check(!transition.state.isFinished)

                val modelInst = ModelInstance.Factory.of(scene).also { it.increaseReferenceCount() }
                try {
                    clock.advance(0.05f)
                    transition.state.updateTime(clock)
                    transition.instance.apply(modelInst, transition.instance.update(clock, transition.state))
                    check(transition.state.elapsedTime > 0f)

                    clock.advance(1.0f)
                    transition.state.updateTime(clock)
                    check(transition.state.isFinished) { "Transition should finish once duration elapses" }
                } finally {
                    modelInst.decreaseReferenceCount()
                }
            }

            test("R1 OffscreenRenderSurface + DefaultGlbRenderEngine immediate, batched, resize, and GL state restore") {
                val modelInst = ModelInstance.Factory.of(scene).also { it.increaseReferenceCount() }
                val engine = DefaultGlbRenderEngine()
                val surface = OffscreenRenderSurface(128, 128, label = "r1 selftest", withDepth = true)
                val ctx = SimpleFrameContext(
                    projection = Matrix4f().perspective(Math.toRadians(45.0).toFloat(), 1f, 0.05f, 100f),
                    view = Matrix4f().lookAt(0f, 0.9f, 3.2f, 0f, 0.9f, 0f, 0f, 1f, 0f),
                )
                try {
                    modelInst.updateRenderData(0f)

                    // Set distinct sentinel GL state to verify renderWithScope restores it verbatim.
                    GL30.glBindFramebuffer(GL30.GL_FRAMEBUFFER, 0)
                    GL11.glViewport(3, 5, 17, 19)
                    GL11.glClearColor(0.25f, 0.5f, 0.75f, 1.0f)
                    GL11.glEnable(GL11.GL_SCISSOR_TEST)

                    engine.beginFrame(surface)
                    surface.renderWithScope(
                        frameContext = ctx,
                        clearColor = RgbaColor(0.05f, 0.05f, 0.1f, 1f),
                    ) {
                        engine.drawImmediate(
                            request = ModelRenderRequest(modelInst, Matrix4f(), FULL_BRIGHT),
                            surface = surface,
                        )
                    }
                    GL11.glFinish()

                    val viewportAfter = IntArray(4).also { GL11.glGetIntegerv(GL11.GL_VIEWPORT, it) }
                    val clearAfter = FloatArray(4).also { GL11.glGetFloatv(GL11.GL_COLOR_CLEAR_VALUE, it) }
                    check(GL11.glGetInteger(GL30.GL_FRAMEBUFFER_BINDING) == 0) { "FBO binding not restored" }
                    check(viewportAfter.contentEquals(intArrayOf(3, 5, 17, 19))) { "Viewport not restored" }
                    check(GL11.glIsEnabled(GL11.GL_SCISSOR_TEST)) { "Scissor test not restored" }
                    check(kotlin.math.abs(clearAfter[0] - 0.25f) < 1e-3f) { "Clear color not restored" }
                    GL11.glDisable(GL11.GL_SCISSOR_TEST)

                    val rgba = ByteBuffer.allocateDirect(128 * 128 * 4).order(ByteOrder.nativeOrder())
                    val depth = ByteBuffer.allocateDirect(128 * 128 * 4).order(ByteOrder.nativeOrder())
                    surface.readColorRgba(rgba)
                    surface.readDepthFloat(depth)
                    val immediatePixels = countDrawnDepthPixels(depth, 128 * 128)
                    check(immediatePixels > 200) { "Immediate draw wrote too few model pixels: $immediatePixels" }

                    // Batched path: enqueue 2 instances (instanced draw) into resized surface.
                    surface.resize(96, 96)
                    engine.beginFrame(surface)
                    engine.enqueue(
                        RenderQueue.WORLD_BATCHED,
                        ModelRenderRequest(modelInst, Matrix4f().translation(-0.4f, 0f, 0f), FULL_BRIGHT),
                    )
                    engine.enqueue(
                        RenderQueue.WORLD_BATCHED,
                        ModelRenderRequest(modelInst, Matrix4f().translation(0.4f, 0f, 0f), FULL_BRIGHT),
                    )
                    surface.renderWithScope(
                        frameContext = ctx,
                        clearColor = RgbaColor(0.05f, 0.05f, 0.1f, 1f),
                    ) {
                        engine.flush(RenderQueue.WORLD_BATCHED, surface)
                    }
                    GL11.glFinish()

                    val depthResized = ByteBuffer.allocateDirect(96 * 96 * 4).order(ByteOrder.nativeOrder())
                    surface.readDepthFloat(depthResized)
                    val batchedPixels = countDrawnDepthPixels(depthResized, 96 * 96)
                    check(batchedPixels > 200) { "Batched draw wrote too few model pixels: $batchedPixels" }

                    // AdoptedRenderSurface wraps the live GL color texture and reflects dimensions accurately.
                    val adopted = AdoptedRenderSurface()
                    val firstChanged = adopted.adopt(surface.colorTextureId, null)
                    check(!firstChanged)
                    check(adopted.width == 96 && adopted.height == 96)
                    check(adopted.inspectStatus().isComplete)
                    adopted.close()
                } finally {
                    engine.close()
                    surface.close()
                    modelInst.decreaseReferenceCount()
                }
            }
        } finally {
            scene.decreaseReferenceCount()
        }
    }

    println("render engine self-tests: $passed run, 0 failed")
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

private fun resolveSampleModel(arg: String?): Path {
    val candidates = buildList {
        if (!arg.isNullOrBlank()) add(Path.of(arg))
        add(Path.of("test-models/CesiumMan.glb"))
        add(Path.of("../test-models/CesiumMan.glb"))
    }
    return candidates.firstOrNull { Files.isRegularFile(it) }
        ?: error("Sample model CesiumMan.glb not found in ${candidates.map { it.toAbsolutePath() }}")
}

private fun loadGlb(path: Path) = run {
    val fileLoader = ServiceLoader
        .load(ModelFileLoader::class.java, ModelFileLoader::class.java.classLoader)
        .toList()
        .firstOrNull { path.extension.lowercase() in it.extensions.keys }
        ?: error("No ModelFileLoader for ${path.extension}")
    val header = ByteBuffer.wrap(path.inputStream().use { it.readNBytes(fileLoader.probeLength ?: 4) })
        .order(ByteOrder.LITTLE_ENDIAN)
    check(fileLoader.probe(header)) { "${fileLoader.javaClass.simpleName} rejected $path" }
    fileLoader.load(path, LoadContext.File(path.parent))
}

private fun runWithOffscreenGl(block: suspend (kotlinx.coroutines.CoroutineDispatcher) -> Unit) {
    val glExecutor = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "render-engine-selftest-gl").apply { isDaemon = true }
    }
    val glDispatcher = glExecutor.asCoroutineDispatcher()
    try {
        // Main thread hosts runBlocking while glExecutor stays free to service coroutine resumptions
        // dispatched back to BlazeRod.mainDispatcher on the OpenGL context owner thread.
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
                window = GLFW.glfwCreateWindow(64, 64, "render-engine-selftest", MemoryUtil.NULL, MemoryUtil.NULL)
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

private class ManualAnimationContext : AnimationContext {
    private var seconds = 0f

    fun advance(deltaSeconds: Float) {
        seconds += deltaSeconds
    }

    override fun getGameTick(): Long = (seconds / AnimationContext.SECONDS_PER_TICK).toLong()

    override fun getDeltaTick(): Float {
        val ticks = seconds / AnimationContext.SECONDS_PER_TICK
        return ticks - ticks.toLong()
    }

    override fun <T> getProperty(type: AnimationContext.Property<T>): T? = null
    override fun getPropertyTypes(): Set<AnimationContext.Property<*>> = emptySet()
}

// ---- Pure test doubles (no GL) ----

private class FakeBackendControl : GpuBackendControl {
    var beginFrameCalls = 0
    var invalidateCalls = 0

    override fun beginFrame() {
        beginFrameCalls++
    }

    override fun invalidateFramebuffers() {
        invalidateCalls++
    }

    override fun framebufferCacheSize(): Int = 1

    override fun inspectFramebuffer(color: GpuTextureView, depth: GpuTextureView?): FramebufferStatus =
        FramebufferStatus(1, GL30.GL_FRAMEBUFFER_COMPLETE)

    override fun readColorRgba(color: GpuTextureView, depth: GpuTextureView?, dest: ByteBuffer) {}
    override fun readDepthFloat(color: GpuTextureView, depth: GpuTextureView, dest: ByteBuffer) {}
}

private class FakeRenderSurface(var sig: SurfaceSignature) : RenderSurface {
    override val width: Int get() = sig.width
    override val height: Int get() = sig.height
    override fun signature(): SurfaceSignature = sig

    override fun target(): GlbRenderTarget = DUMMY_TARGET

    override fun close() {}

    private companion object {
        val DUMMY_TARGET: GlbRenderTarget by lazy {
            val dummyColor = GpuTexture(
                id = 0,
                format = TextureFormat.RGBA8,
                width = 1,
                height = 1,
                depth = 1,
                levels = 1,
                usage = 0,
                label = "fake",
                owned = false,
            ).createView(TextureFormat.RGBA8)
            GlbRenderTarget(dummyColor, null)
        }
    }
}

private class FakeScheduledRenderer(private val failOnExecute: Boolean = false) :
    ScheduledRenderer<FakeScheduledRenderer, FakeScheduledRenderer.Type> {
    object Type : Renderer.Type<FakeScheduledRenderer, Type>() {
        override val id: String = "fake"
        override val isAvailable: Boolean = true
        override val supportScheduling: Boolean = true
        override fun create(): FakeScheduledRenderer = FakeScheduledRenderer()
    }

    override val type: Type = Type
    private val queued = mutableListOf<RenderTask>()
    var rotateCalls = 0
    var executedBatches = 0
    var clearScheduledCalls = 0
    var closed = false

    override fun schedule(task: RenderTask) {
        queued += task
    }

    override fun clearScheduled() {
        clearScheduledCalls++
        queued.forEach { it.release() }
        queued.clear()
    }

    override fun executeTasks(colorFrameBuffer: GpuTextureView, depthFrameBuffer: GpuTextureView?) {
        if (failOnExecute) {
            error("simulated executeTasks failure")
        }
        executedBatches++
        queued.forEach { it.release() }
        queued.clear()
    }

    override fun render(
        colorFrameBuffer: GpuTextureView,
        depthFrameBuffer: GpuTextureView?,
        task: RenderTask,
        scene: RenderScene,
    ) {
        executedBatches++
    }

    override fun rotate() {
        rotateCalls++
    }

    override fun close() {
        closed = true
        clearScheduled()
    }
}

private class FakeRenderScene : RenderScene {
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
    override val referenceCount: Int = 1
    override val closed: Boolean = false
    override fun increaseReferenceCount() {}
    override fun decreaseReferenceCount() {}
}

private class FakeModelInstance : ModelInstance {
    override val scene: RenderScene = FakeRenderScene()
    override var lodDistance: Float = 0f
    var activeTasks = 0

    override fun createRenderTask(
        modelMatrix: Matrix4fc,
        light: Int,
        overlay: Int,
        tint: RgbaColor,
        materialMode: Int,
    ): RenderTask {
        activeTasks++
        return object : RenderTask {
            private var released = false
            override fun release() {
                if (released) return
                released = true
                activeTasks--
            }
        }
    }

    override fun clearTransform() {}
    override fun setTransformMatrix(nodeIndex: Int, transformId: TransformId, matrix: Matrix4f) {}
    override fun setTransformMatrix(nodeIndex: Int, transformId: TransformId, updater: Consumer<NodeTransform.Matrix>) {}
    override fun setTransformMatrix(nodeIndex: Int, transformId: TransformId, updater: NodeTransform.Matrix.() -> Unit) {}
    override fun setTransformDecomposed(nodeIndex: Int, transformId: TransformId, decomposed: NodeTransformView.Decomposed) {}
    override fun setTransformDecomposed(nodeIndex: Int, transformId: TransformId, updater: Consumer<NodeTransform.Decomposed>) {}
    override fun setTransformDecomposed(nodeIndex: Int, transformId: TransformId, updater: NodeTransform.Decomposed.() -> Unit) {}
    override fun setTransformBedrock(nodeIndex: Int, transformId: TransformId, updater: NodeTransform.Bedrock.() -> Unit) {}
    override fun setGroupWeight(morphedPrimitiveIndex: Int, targetGroupIndex: Int, weight: Float) {}
    override fun copyNodeWorldTransform(nodeIndex: Int, dest: Matrix4f) {}
    override fun getCameraTransform(index: Int): CameraTransform? = null
    override fun updateRenderData(time: Float) {}
    override val referenceCount: Int = 1
    override val closed: Boolean = false
    override fun increaseReferenceCount() {}
    override fun decreaseReferenceCount() {}
}
