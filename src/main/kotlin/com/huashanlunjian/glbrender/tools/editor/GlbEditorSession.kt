package com.huashanlunjian.glbrender.tools.editor

import org.joml.Matrix4f
import org.joml.Matrix4fc
import org.joml.Quaternionf
import org.joml.Vector3f
import org.lwjgl.opengl.GL11
import org.lwjgl.opengl.GL30
import top.fifthlight.blazerod.gl.Gl
import top.fifthlight.blazerod.gl.GlbFrameContext
import top.fifthlight.blazerod.gl.GlFramebuffers
import top.fifthlight.blazerod.gl.GpuTexture
import top.fifthlight.blazerod.gl.TextureFormat
import top.fifthlight.blazerod.model.Model
import top.fifthlight.blazerod.model.Node
import top.fifthlight.blazerod.model.TransformId
import top.fifthlight.blazerod.model.animation.Animation
import top.fifthlight.blazerod.model.animation.AnimationState
import top.fifthlight.blazerod.model.loader.LoadContext
import top.fifthlight.blazerod.model.loader.ModelFileLoader
import top.fifthlight.blazerod.render.api.animation.AnimationItem
import top.fifthlight.blazerod.render.api.animation.AnimationItemInstance
import top.fifthlight.blazerod.render.common.runtime.uniform.UniformBuffer
import top.fifthlight.blazerod.render.api.loader.ModelLoader
import top.fifthlight.blazerod.render.api.render.GlbRenderTarget
import top.fifthlight.blazerod.render.api.render.Renderer
import top.fifthlight.blazerod.render.api.render.RendererTypeHolder
import top.fifthlight.blazerod.render.api.render.drawScene
import top.fifthlight.blazerod.render.api.resource.ModelInstance
import top.fifthlight.blazerod.render.api.resource.RenderScene
import com.huashanlunjian.glbrender.tools.TimedAnimationContext
import top.fifthlight.blazerod.render.api.resource.MaterialMode
import java.awt.Color
import java.awt.image.BufferedImage
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Path
import java.util.Locale
import kotlin.io.path.extension
import kotlin.io.path.inputStream
import kotlin.math.max
import java.util.ServiceLoader

/** One row of the scene hierarchy: a node name, its render-scene index, and its tree depth. */
data class BoneRow(val label: String, val nodeIndex: Int, val depth: Int)

/** A key of the additive layer, flattened to degrees for the UI and the sidecar file. */
data class KeyView(val time: Float, val x: Float, val y: Float, val z: Float)

/**
 * Owns everything the editor draws: the loaded model, its render scene and instance, the current clip and a
 * play head. All members except the plain data above are touched from the GL thread only.
 *
 * [load] is suspend because the GPU stage of the loader is pinned to [top.fifthlight.blazerod.render.common.BlazeRod.mainDispatcher],
 * which must be the thread holding the GL context; the editor installs the render loop's thread as that one.
 */
class GlbEditorSession(
    val modelPath: Path,
    val size: Int,
) {
    lateinit var model: Model
        private set
    lateinit var scene: RenderScene
        private set
    var animations: List<Animation> = emptyList()
        private set

    lateinit var instance: ModelInstance
        private set

    private lateinit var picker: GlbPicker

    val renderer: Renderer<*, *> = RendererTypeHolder.vertexShaderTransform.create()

    val clipNames: List<String> get() = animations.mapIndexed { i, clip -> clip.name ?: "Clip ${i + 1}" }
    val modelName: String get() = modelPath.fileName.toString()

    var bones: List<BoneRow> = emptyList()
        private set

    /** -1 is the bind pose (nothing applied). */
    var clipIndex: Int = -1
        private set
    /** Timeline length: the clip's own duration until the user changes it. */
    var duration: Float = 2f
        private set
    var time: Float = 0f
        private set

    /** Read every frame by [advance]; the UI owns the value. */
    var playing: Boolean = true

    private var clipDuration: Float = 0f

    private var item: AnimationItem? = null
    private var itemInstance: AnimationItemInstance? = null
    private var clipState: AnimationState? = null
    private val clock = TimedAnimationContext()

    private var modelHeight: Float = 1.8f

    /**
     * The additive layer: per-bone rotation keys, written into [TransformId.RELATIVE_ANIMATION] so they
     * multiply on top of whatever the base clip wrote into [TransformId.ABSOLUTE]. Local space, so a bone's
     * gesture composes the same way over idle, walk or the bind pose.
     */
    private val tracks = HashMap<Int, MutableList<RotationKey>>()

    /** Uncommitted slider value; it outranks the sampled track until the value is written to a key. */
    private var overrideNode: Int = -1
    private val overrideRotation = Quaternionf()

    private val sampleRotation = Quaternionf()
    private val eulerTmp = Vector3f()

    private class RotationKey(val time: Float) {
        val rotation = Quaternionf()
    }

    suspend fun load() {
        val fileLoader = ServiceLoader.load(ModelFileLoader::class.java).toList()
            .firstOrNull { modelPath.extension.lowercase() in it.extensions.keys }
            ?: error("No ModelFileLoader for extension '${modelPath.extension}'")
        val header = ByteBuffer.wrap(modelPath.inputStream().use { it.readNBytes(fileLoader.probeLength ?: 4) })
            .order(ByteOrder.LITTLE_ENDIAN)
        check(fileLoader.probe(header)) { "${fileLoader.javaClass.simpleName} rejected $modelPath" }
        val loadResult = fileLoader.load(modelPath, LoadContext.File(modelPath.parent))
        model = loadResult.model ?: error("Loader returned no model")
        animations = loadResult.animations ?: emptyList()

        val loadedScene = ModelLoader.Factory.create().loadModel(model) ?: error("Model loaded into no scene")
        // The session outlives any single draw. A render task takes the instance's refcount 0 -> 1 and drops
        // it back to 0 on release, which closes the instance and its matrix buffers; holding a ref here keeps
        // the same instance drawable frame after frame.
        loadedScene.increaseReferenceCount()
        scene = loadedScene
        instance = ModelInstance.Factory.of(loadedScene).also { it.increaseReferenceCount() }
        // A fresh instance computes world transforms but leaves its skin buffer at identity until a
        // render-data update runs, and that update only runs while a node is dirty. Without this the
        // first frame draws raw vertex positions while the tree and the picker already work in joint
        // space, so the model on screen and the bone under the cursor disagree.
        instance.clearTransform()
        instance.updateRenderData(0f)

        bones = buildTree()
        picker = GlbPicker(model, scene)
        modelHeight = measureHeight()
    }

    /** Node index of the bone under a viewport pixel, or null when the ray misses the model. */
    fun pick(projection: Matrix4fc, view: Matrix4fc, pixelX: Float, pixelY: Float, imageSize: Int): Int? =
        picker.pick(instance, projection, view, pixelX, pixelY, imageSize)?.nodeIndex

    fun boneLabel(nodeIndex: Int): String = boneName(nodeIndex)

    /**
     * Colour the bone-region shader paints this node with: a golden-ratio hue walk over the skin slot.
     * Read-only state built at load, so the EDT may call it too.
     */
    fun boneColor(nodeIndex: Int): Color? {
        val slot = picker.jointSlotOf(nodeIndex) ?: return null
        val hue = (slot * 0.618033988749895 + 0.13) % 1.0
        val r = (0.5 + 0.5 * kotlin.math.cos(2.0 * Math.PI * hue)).toFloat()
        val g = (0.5 + 0.5 * kotlin.math.cos(2.0 * Math.PI * (hue + 0.33))).toFloat()
        val b = (0.5 + 0.5 * kotlin.math.cos(2.0 * Math.PI * (hue + 0.67))).toFloat()
        return Color(r, g, b)
    }

    /** Bind pose for -1, a fresh clip state for anything else. Edits in the additive layer survive. */
    fun selectClip(index: Int) {
        clipIndex = index
        instance.clearTransform()
        val clip = animations.getOrNull(index)
        val newItem = clip?.let { AnimationItem.Factory.load(scene, it) }
        item = newItem
        itemInstance = newItem?.let { AnimationItemInstance.Factory.of(it) }
        clipState = itemInstance?.createState(clock)
        clipDuration = newItem?.duration?.takeIf { it > 0f } ?: 0f
        duration = if (clipDuration > 0f) clipDuration else DEFAULT_DURATION
        time = 0f
        clock.tick = 0
        applyPose(0f)
    }

    fun seek(seconds: Float) {
        time = seconds.coerceIn(0f, duration)
        applyPose(0f)
    }

    fun advance(deltaSeconds: Float) {
        if (playing && duration > 0f) {
            time += deltaSeconds
            if (time >= duration) time %= duration
        }
        applyPose(deltaSeconds * TICKS_PER_SECOND)
    }

    fun setDuration(seconds: Float) {
        duration = seconds.coerceIn(0.1f, 60f)
        if (time > duration) time = duration
        applyPose(0f)
    }

    fun setLiveRotation(nodeIndex: Int, xDeg: Float, yDeg: Float, zDeg: Float) {
        overrideNode = nodeIndex
        overrideRotation.rotationXYZ(
            Math.toRadians(xDeg.toDouble()).toFloat(),
            Math.toRadians(yDeg.toDouble()).toFloat(),
            Math.toRadians(zDeg.toDouble()).toFloat(),
        )
    }

    fun clearLiveRotation() {
        overrideNode = -1
    }

    fun keysOf(nodeIndex: Int): List<KeyView> {
        val list = tracks[nodeIndex] ?: return emptyList()
        return list.map { key ->
            key.rotation.getEulerAnglesXYZ(eulerTmp)
            KeyView(
                time = key.time,
                x = Math.toDegrees(eulerTmp.x.toDouble()).toFloat(),
                y = Math.toDegrees(eulerTmp.y.toDouble()).toFloat(),
                z = Math.toDegrees(eulerTmp.z.toDouble()).toFloat(),
            )
        }
    }

    /** Records the slider rotation at [seconds], replacing a key already sitting on that instant. */
    fun addKey(nodeIndex: Int, seconds: Float, xDeg: Float, yDeg: Float, zDeg: Float) {
        val list = tracks.getOrPut(nodeIndex) { mutableListOf() }
        val key = list.firstOrNull { kotlin.math.abs(it.time - seconds) < KEY_MERGE_SECONDS }
            ?: RotationKey(seconds.coerceIn(0f, duration)).also {
                list.add(it)
                list.sortBy { other -> other.time }
            }
        key.rotation.rotationXYZ(
            Math.toRadians(xDeg.toDouble()).toFloat(),
            Math.toRadians(yDeg.toDouble()).toFloat(),
            Math.toRadians(zDeg.toDouble()).toFloat(),
        )
        applyPose(0f)
    }

    /** Removes the key closest to [seconds]; returns false when that bone has no keys. */
    fun removeKeyNear(nodeIndex: Int, seconds: Float): Boolean {
        val list = tracks[nodeIndex] ?: return false
        val key = list.minByOrNull { kotlin.math.abs(it.time - seconds) } ?: return false
        list.remove(key)
        if (list.isEmpty()) tracks.remove(nodeIndex)
        applyPose(0f)
        return true
    }

    /** Euler degrees of what the selected bone currently shows: its track sample, or the dragged value. */
    fun fillEffectiveEuler(nodeIndex: Int, dest: FloatArray) {
        val rotation = when {
            nodeIndex == overrideNode -> overrideRotation
            nodeIndex >= 0 -> sampleTrack(nodeIndex, time)
            else -> null
        }
        if (rotation == null) {
            dest[0] = 0f
            dest[1] = 0f
            dest[2] = 0f
            return
        }
        rotation.getEulerAnglesXYZ(eulerTmp)
        dest[0] = Math.toDegrees(eulerTmp.x.toDouble()).toFloat()
        dest[1] = Math.toDegrees(eulerTmp.y.toDouble()).toFloat()
        dest[2] = Math.toDegrees(eulerTmp.z.toDouble()).toFloat()
    }

    /** Writes the additive layer as a sidecar JSON the mod can load later. Returns a status line. */
    fun saveDraft(path: Path): String {
        val rows = tracks.entries
            .map { (node, keys) -> boneName(node) to keys }
            .sortedBy { it.first }
        val keyCount = rows.sumOf { it.second.size }
        val builder = StringBuilder()
        builder.append("{\n")
        builder.append("  \"format\": \"glbrender-clip\",\n")
        builder.append("  \"version\": 1,\n")
        builder.append("  \"model\": \"").append(jsonEscape(modelPath.fileName.toString())).append("\",\n")
        builder.append("  \"additive\": true,\n")
        builder.append("  \"duration\": ").append(fmt(duration)).append(",\n")
        builder.append("  \"tracks\": [\n")
        rows.forEachIndexed { index, (bone, keys) ->
            builder.append("    { \"bone\": \"").append(jsonEscape(bone)).append("\", \"keys\": [")
            keys.forEachIndexed { keyIndex, key ->
                if (keyIndex > 0) builder.append(", ")
                builder.append("{\"time\": ").append(fmt(key.time))
                builder.append(", \"rotation\": [")
                    .append(fmt(key.rotation.x)).append(", ")
                    .append(fmt(key.rotation.y)).append(", ")
                    .append(fmt(key.rotation.z)).append(", ")
                    .append(fmt(key.rotation.w))
                builder.append("]}")
            }
            builder.append("] }").append(if (index < rows.lastIndex) "," else "").append("\n")
        }
        builder.append("  ]\n}\n")
        path.toAbsolutePath().parent?.toFile()?.mkdirs()
        path.toFile().writeText(builder.toString())
        // The path already sits in the output field, so the status line only reports the counts.
        println("saved       = ${path.toAbsolutePath()}")
        return "已保存 ${rows.size} 根骨骼 / $keyCount 个关键帧"
    }

    private fun boneName(nodeIndex: Int): String =
        bones.firstOrNull { it.nodeIndex == nodeIndex }?.label ?: "node $nodeIndex"

    private fun sampleTrack(nodeIndex: Int, seconds: Float): Quaternionf? {
        val list = tracks[nodeIndex] ?: return null
        if (list.isEmpty()) return null
        if (seconds <= list.first().time) return list.first().rotation
        if (seconds >= list.last().time) return list.last().rotation
        for (index in 0 until list.size - 1) {
            val start = list[index]
            val end = list[index + 1]
            if (seconds > end.time) continue
            val span = end.time - start.time
            var weight = if (span <= 0f) 0f else (seconds - start.time) / span
            // Smoothstep on the interval: keys ease in and out instead of sliding at a constant rate.
            weight = weight * weight * (3f - 2f * weight)
            return sampleRotation.set(start.rotation).slerp(end.rotation, weight.coerceIn(0f, 1f))
        }
        return list.last().rotation
    }

    private fun applyPose(deltaTicks: Float) {
        val instanceItem = itemInstance
        val state = clipState
        if (instanceItem != null && state != null) {
            // The gesture timeline can be longer than the clip, so the base loops underneath it.
            val clipTime = if (clipDuration > 0f) time % clipDuration else time
            clock.tick = (clipTime * TICKS_PER_SECOND).toLong()
            state.updateTime(clock)
            instanceItem.apply(instance, instanceItem.update(clock, state))
        }
        applyAdditive()
        instance.updateRenderData(deltaTicks)
    }

    private fun applyAdditive() {
        for (node in tracks.keys) {
            if (node == overrideNode) continue
            val rotation = sampleTrack(node, time) ?: continue
            instance.setTransformDecomposed(node, TransformId.RELATIVE_ANIMATION) {
                this.rotation.set(rotation)
            }
        }
        if (overrideNode >= 0) {
            instance.setTransformDecomposed(overrideNode, TransformId.RELATIVE_ANIMATION) {
                rotation.set(overrideRotation)
            }
        }
    }

    /**
     * The white stand-ins are built lazily on first bind; the very first pass would otherwise sample a
     * texture whose upload has not happened yet and come out black. Touching them once up front, on the
     * GL thread, makes the first real frame usable (the offscreen harness hit this).
     */
    fun warmUpSamplers() {
        Gl.samplers.lightMap
        Gl.samplers.overlay
    }

    fun suggestedTargetY(): Float = modelHeight * 0.5f

    fun suggestedDistance(): Float = max(1.5f, modelHeight * 1.45f)

    fun cameraView(yawDegrees: Float, pitchDegrees: Float, distance: Float, targetY: Float): Matrix4f {
        val yaw = Math.toRadians(yawDegrees.toDouble()).toFloat()
        val pitch = Math.toRadians(pitchDegrees.toDouble()).toFloat()
        val eyeX = kotlin.math.sin(yaw) * kotlin.math.cos(pitch) * distance
        val eyeY = targetY + kotlin.math.sin(pitch) * distance
        val eyeZ = kotlin.math.cos(yaw) * kotlin.math.cos(pitch) * distance
        return Matrix4f().lookAt(eyeX, eyeY, eyeZ, 0f, targetY, 0f, 0f, 1f, 0f)
    }

    fun projection(fovDegrees: Float = 40f): Matrix4f =
        Matrix4f().perspective(Math.toRadians(fovDegrees.toDouble()).toFloat(), 1f, 0.05f, 200f)

    private fun measureHeight(): Float {
        val matrix = Matrix4f()
        val translation = Vector3f()
        var minY = Float.MAX_VALUE
        var maxY = -Float.MAX_VALUE
        for (index in scene.nodes.indices) {
            instance.copyNodeWorldTransform(index, matrix)
            matrix.getTranslation(translation)
            if (translation.y < minY) minY = translation.y
            if (translation.y > maxY) maxY = translation.y
        }
        if (maxY <= minY) return 1.8f
        // Props and IK helpers can sit far above the rig, so keep the framing sane for outliers.
        return (maxY - minY).coerceIn(0.5f, 3f)
    }

    private fun buildTree(): List<BoneRow> {
        val rows = mutableListOf<BoneRow>()
        val rootScene = model.defaultScene ?: model.scenes.first()

        fun walk(node: Node, depth: Int) {
            val renderNode = scene.nodeIdMap[node.id]
            val index = renderNode?.nodeIndex ?: -1
            val label = node.name ?: renderNode?.nodeName ?: "node ${node.id.index}"
            rows.add(BoneRow(label, index, depth))
            for (child in node.children) walk(child, depth + 1)
        }

        rootScene.nodes.forEach { walk(it, 0) }
        return rows
    }

    companion object {
        const val TICKS_PER_SECOND = 20f

        /** Looking down the -z side, which is where a glTF character's face points. */
        const val DEFAULT_YAW = 180f
        const val DEFAULT_PITCH = 8f

        /** Timeline length when no clip is selected (a standalone gesture has no other length). */
        const val DEFAULT_DURATION = 2f

        /** Adding a key this close to an existing one overwrites it instead of stacking. */
        private const val KEY_MERGE_SECONDS = 1f / 60f

        private fun fmt(value: Float): String = String.format(Locale.ROOT, "%.6f", value)

        private fun jsonEscape(text: String): String = buildString {
            for (c in text) {
                when {
                    c == '"' -> append("\\\"")
                    c == '\\' -> append("\\\\")
                    c < ' ' -> append(String.format(Locale.ROOT, "\\u%04x", c.code))
                    else -> append(c)
                }
            }
        }
    }
}

/**
 * A square color+depth framebuffer the editor draws one frame into and reads back as a [BufferedImage].
 * Called on the GL thread only.
 */
class EditorTarget(val size: Int, private val session: GlbEditorSession) {
    private val device = Gl.device

    private val color: GpuTexture = device.createTexture(
        labelGetter = { "editor color" },
        usage = GpuTexture.USAGE_RENDER_TARGET,
        format = TextureFormat.RGBA8,
        width = size,
        height = size,
        depth = 1,
        levels = 1,
    )
    private val depth: GpuTexture = device.createTexture(
        labelGetter = { "editor depth" },
        usage = GpuTexture.USAGE_RENDER_TARGET,
        format = TextureFormat.DEPTH24,
        width = size,
        height = size,
        depth = 1,
        levels = 1,
    )
    private val colorView = device.createTextureView(color)
    private val depthView = device.createTextureView(depth)
    private val framebuffer = GlFramebuffers.framebufferFor(colorView, depthView)

    private val pixels = ByteBuffer.allocateDirect(size * size * 4).order(ByteOrder.nativeOrder())
    private val texels = IntArray(size * size)
    private val frameContext = EditorFrameContext()

    fun draw(projection: Matrix4f, view: Matrix4f, boneRegions: Boolean = false): BufferedImage {
        frameContext.projection.set(projection)
        frameContext.view.set(view)

        // Both the CPU data pool and the uniform ring buffers only rewind on an explicit per-frame call,
        // and each draw appends a slice per primitive; skipping this doubles the storage every frame until
        // the GL buffer limit throws. The game drives the same two calls from its frame hooks.
        session.renderer.rotate()
        UniformBuffer.clear()

        GL30.glBindFramebuffer(GL30.GL_FRAMEBUFFER, framebuffer)
        GL11.glViewport(0, 0, size, size)
        GL11.glClearColor(0.10f, 0.10f, 0.15f, 1f)
        GL11.glClearDepth(1.0)
        GL11.glClear(GL11.GL_COLOR_BUFFER_BIT or GL11.GL_DEPTH_BUFFER_BIT)

        val previousContext = Gl.frameContext
        Gl.frameContext = frameContext
        try {
            session.renderer.drawScene(
                session.instance,
                GlbRenderTarget(colorView, depthView),
                Matrix4f(),
                FULL_BRIGHT,
            )
            if (boneRegions) {
                // Same geometry, second pass: the region shader only tests depth (LEQUAL) and does not
                // write it, so it paints over the shaded model without hiding parts behind it.
                session.renderer.drawScene(
                    session.instance,
                    GlbRenderTarget(colorView, depthView),
                    Matrix4f(),
                    FULL_BRIGHT,
                    materialMode = MaterialMode.BONE_REGION,
                )
            }
        } finally {
            Gl.frameContext = previousContext
        }
        GL11.glFinish()

        pixels.clear()
        GL11.glReadPixels(0, 0, size, size, GL11.GL_RGBA, GL11.GL_UNSIGNED_BYTE, pixels)
        pixels.rewind()
        // glReadPixels starts bottom-left, image rows start top-left.
        for (y in 0 until size) {
            val sourceRow = (size - 1 - y) * size * 4
            val destRow = y * size
            for (x in 0 until size) {
                val offset = sourceRow + x * 4
                val r = pixels.get(offset).toInt() and 0xFF
                val g = pixels.get(offset + 1).toInt() and 0xFF
                val b = pixels.get(offset + 2).toInt() and 0xFF
                val a = pixels.get(offset + 3).toInt() and 0xFF
                texels[destRow + x] = (a shl 24) or (r shl 16) or (g shl 8) or b
            }
        }
        return BufferedImage(size, size, BufferedImage.TYPE_INT_ARGB).apply {
            setRGB(0, 0, size, size, texels, 0, size)
        }
    }

    private class EditorFrameContext : GlbFrameContext {
        val projection = Matrix4f()
        val view = Matrix4f()

        override fun projectionMatrix(): Matrix4fc = projection
        override fun modelViewMatrix(): Matrix4fc = view

        override fun fogColor(dest: Vector3f) {
            dest.set(0.10f, 0.10f, 0.15f)
        }

        override fun fogShape(): Float = 0f
        override fun fogStart(): Float = 1000f
        override fun fogEnd(): Float = 2000f
    }

    private companion object {
        const val FULL_BRIGHT = 15728880
    }
}
