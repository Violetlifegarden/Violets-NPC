package com.huashanlunjian.glbrender.render.asset

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.joml.Matrix4f
import org.joml.Vector3f
import org.slf4j.LoggerFactory
import top.fifthlight.blazerod.model.Accessor
import top.fifthlight.blazerod.model.Model
import top.fifthlight.blazerod.model.Node
import top.fifthlight.blazerod.model.NodeComponent
import top.fifthlight.blazerod.model.NodeId
import top.fifthlight.blazerod.model.Primitive
import top.fifthlight.blazerod.model.Scene
import top.fifthlight.blazerod.model.animation.Animation
import top.fifthlight.blazerod.model.loader.LoadResult
import top.fifthlight.blazerod.model.loader.ModelFileLoader
import top.fifthlight.blazerod.model.read
import top.fifthlight.blazerod.model.readNormalized
import top.fifthlight.blazerod.render.api.animation.AnimationItem
import top.fifthlight.blazerod.render.api.loader.ModelLoader
import top.fifthlight.blazerod.render.api.resource.RenderScene
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.ServiceLoader
import java.util.concurrent.atomic.AtomicBoolean

/**
 * A fully loaded, read-only model asset.
 *
 * Ownership contract: the asset owns one baseline reference on [scene] for as long as it remains open.
 * Closing the asset drops only that baseline reference; any live [top.fifthlight.blazerod.render.api.resource.ModelInstance]
 * or in-flight [top.fifthlight.blazerod.render.api.resource.RenderTask] keeps [scene] alive until they release it.
 */
interface ModelAsset : AutoCloseable {
    val id: String
    val generation: Long
    val descriptor: ModelDescriptor
    val scene: RenderScene
    val skeleton: RigSkeleton
    val clips: ModelClipSet

    /**
     * Highest bind-pose vertex Y in model-local space (before `scale` and `groundOffsetY`), or null
     * when unavailable (e.g. synthetic test assets). Allows R4 placement to lift name tags, marks,
     * and speech bubbles to the model's real crown height instead of assuming 1.8m.
     */
    val localTopY: Float? get() = null
}

class DefaultModelAsset(
    override val descriptor: ModelDescriptor,
    override val generation: Long,
    override val scene: RenderScene,
    override val skeleton: RigSkeleton,
    override val clips: ModelClipSet,
    override val localTopY: Float? = null,
) : ModelAsset {
    override val id: String
        get() = descriptor.id

    private val closed = AtomicBoolean(false)

    init {
        scene.increaseReferenceCount()
    }

    override fun close() {
        if (closed.compareAndSet(false, true)) {
            scene.decreaseReferenceCount()
        }
    }
}

enum class AssetLoadState {
    NOT_LOADED,
    LOADING,
    READY,
    FAILED,
}

/**
 * Single authoritative loader that parses a [ModelSource] via [ModelFileLoader] SPI, uploads the
 * GPU scene through R0 [ModelLoader], precomputes [RigSkeleton], and binds/retargets [ModelClipSet].
 */
interface ModelAssetLoader {
    suspend fun parseSource(source: ModelSource): LoadResult

    suspend fun loadAsset(
        descriptor: ModelDescriptor,
        generation: Long = 1L,
        clipLibraryProvider: ClipLibraryProvider? = null,
    ): ModelAsset
}

class DefaultModelAssetLoader(
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.Default,
    private val modelLoaderFactory: () -> ModelLoader = { ModelLoader.Factory.create() },
    private val fileLoadersProvider: () -> List<ModelFileLoader> = {
        ServiceLoader.load(ModelFileLoader::class.java, ModelFileLoader::class.java.classLoader).toList()
    },
) : ModelAssetLoader {

    override suspend fun parseSource(source: ModelSource): LoadResult = withContext(ioDispatcher) {
        val ext = source.extension.lowercase()
        val fileLoader = fileLoadersProvider().firstOrNull { ext in it.extensions.keys }
            ?: error("No ModelFileLoader registered for extension '$ext' (${source.debugName})")
        val probeLen = fileLoader.probeLength ?: 4
        val header = ByteBuffer.wrap(source.readHeader(probeLen)).order(ByteOrder.LITTLE_ENDIAN)
        check(fileLoader.probe(header)) { "${fileLoader.javaClass.simpleName} rejected ${source.debugName}" }
        source.loadWith(fileLoader)
    }

    override suspend fun loadAsset(
        descriptor: ModelDescriptor,
        generation: Long,
        clipLibraryProvider: ClipLibraryProvider?,
    ): ModelAsset {
        val loaded = parseSource(descriptor.source)
        val model = requireNotNull(loaded.model) {
            "Loader returned no model for ${descriptor.id} (${descriptor.source.debugName})"
        }
        val localTopY = withContext(ioDispatcher) {
            runCatching { computeBindPoseTopY(model) }.getOrNull()
        }
        val scene = modelLoaderFactory().loadModel(model)
            ?: error("ModelLoader produced no RenderScene for ${descriptor.id} (${descriptor.source.debugName})")

        // Acquire the baseline scene reference right away so any failure during skeleton/clip setup
        // cleanly releases GPU buffers instead of leaking an unowned RenderScene.
        scene.increaseReferenceCount()
        try {
            val skeleton = DefaultRigSkeleton.fromScene(scene)
            val clips = resolveClips(descriptor, scene, loaded, clipLibraryProvider)
            // Transfer baseline ownership cleanly to DefaultModelAsset (whose init increments refCount).
            val asset = DefaultModelAsset(
                descriptor = descriptor,
                generation = generation,
                scene = scene,
                skeleton = skeleton,
                clips = clips,
                localTopY = localTopY,
            )
            scene.decreaseReferenceCount()
            return asset
        } catch (error: Throwable) {
            scene.decreaseReferenceCount()
            throw error
        }
    }

    private suspend fun resolveClips(
        descriptor: ModelDescriptor,
        scene: RenderScene,
        loaded: LoadResult,
        clipLibraryProvider: ClipLibraryProvider?,
    ): ModelClipSet {
        return when (val policy = descriptor.clipPolicy) {
            is ClipBindingPolicy.ExplicitSource -> {
                val explicit = parseSource(policy.source)
                val sourceScene = explicit.model?.let { it.defaultScene ?: it.scenes.firstOrNull() }
                    ?: return ModelClipSet.EMPTY
                DefaultModelClipSet(bindClips(descriptor.id, scene, explicit.animations.orEmpty(), sourceScene, "explicit"))
            }

            is ClipBindingPolicy.OwnOnly -> {
                val own = bindOwnClips(descriptor.id, scene, loaded)
                DefaultModelClipSet(own)
            }

            is ClipBindingPolicy.OwnAndLibrary -> {
                val own = bindOwnClips(descriptor.id, scene, loaded)
                val library = clipLibraryProvider?.load(policy.libraryId) ?: return DefaultModelClipSet(own)
                val ownNames = own.mapNotNull { it.name }
                val missing = library.animations.filter { clip -> ownNames.none { it.equals(clip.name, ignoreCase = true) } }
                DefaultModelClipSet(own + bindClips(descriptor.id, scene, missing, library.sourceScene, "library"))
            }

            is ClipBindingPolicy.OwnOrLibrary -> {
                val own = bindOwnClips(descriptor.id, scene, loaded)
                if (own.isNotEmpty()) {
                    return DefaultModelClipSet(own)
                }
                val library = clipLibraryProvider?.load(policy.libraryId) ?: return ModelClipSet.EMPTY
                DefaultModelClipSet(bindClips(descriptor.id, scene, library.animations, library.sourceScene, "library"))
            }
        }
    }

    private fun bindOwnClips(id: String, scene: RenderScene, loaded: LoadResult): List<AnimationItem> {
        val model = loaded.model ?: return emptyList()
        val sourceScene = model.defaultScene ?: model.scenes.firstOrNull() ?: return emptyList()
        return bindClips(id, scene, loaded.animations.orEmpty(), sourceScene, "model")
    }

    private fun bindClips(
        modelId: String,
        scene: RenderScene,
        animations: List<Animation>,
        sourceScene: Scene,
        sourceTag: String,
    ): List<AnimationItem> = animations.mapNotNull { animation ->
        val item = runCatching { AnimationItem.Factory.bind(scene, animation, sourceScene) }
            .onFailure { LOGGER.warn("glbrender: [{}] could not bind {} clip {}", modelId, sourceTag, animation.name, it) }
            .getOrNull() ?: return@mapNotNull null
        if (item.isEmpty) {
            LOGGER.info("glbrender: [{}] {} clip \"{}\" binds no bone on this rig, skipped", modelId, sourceTag, animation.name)
            return@mapNotNull null
        }
        item
    }

    private companion object {
        val LOGGER = LoggerFactory.getLogger(DefaultModelAssetLoader::class.java)

        /**
         * Computes the highest bind-pose vertex Y in model-local space on the CPU (zero GL state).
         * Unskinned meshes use their glTF accessor AABB corners directly; skinned meshes apply
         * `world(joint) * inverseBind` so Mixamo/centimeter rigs report true meter-space crown height.
         */
        fun computeBindPoseTopY(model: Model): Float? {
            val scene = model.defaultScene ?: model.scenes.firstOrNull() ?: return null
            val worldById = HashMap<NodeId, Matrix4f>()
            fun collectWorld(node: Node, parent: Matrix4f) {
                val world = Matrix4f(parent)
                node.transform?.applyOnMatrix(world)
                worldById[node.id] = world
                for (child in node.children) collectWorld(child, world)
            }
            val identity = Matrix4f()
            for (root in scene.nodes) collectWorld(root, identity)

            var maxY = Float.NEGATIVE_INFINITY
            val point = Vector3f()

            fun include(y: Float) {
                if (y.isFinite() && y > maxY) maxY = y
            }

            fun walk(node: Node) {
                val mesh = node.components.filterIsInstance<NodeComponent.MeshComponent>().firstOrNull()?.mesh
                if (mesh != null) {
                    val meshWorld = worldById[node.id] ?: identity
                    val skin = node.meshIdToSkinMap[mesh.id]?.skin
                    val jointMatrices = if (skin != null && skin.joints.isNotEmpty()) {
                        val invBind = skin.inverseBindMatrices.orEmpty()
                        Array(skin.joints.size) { slot ->
                            val m = Matrix4f(worldById[skin.joints[slot]] ?: identity)
                            invBind.getOrNull(slot)?.let { m.mul(it) }
                            m
                        }
                    } else {
                        emptyArray()
                    }
                    for (prim in mesh.primitives) {
                        if (prim.mode != Primitive.Mode.TRIANGLES) continue
                        val posAcc = prim.attributes.position
                        val hasSkin = jointMatrices.isNotEmpty() &&
                            prim.attributes.joints.isNotEmpty() &&
                            prim.attributes.weights.isNotEmpty()
                        if (!hasSkin) {
                            val aMin = posAcc.min
                            val aMax = posAcc.max
                            if (aMin != null && aMax != null && aMin.size >= 3 && aMax.size >= 3) {
                                for (cx in 0..1) for (cy in 0..1) for (cz in 0..1) {
                                    point.set(
                                        if (cx == 0) aMin[0] else aMax[0],
                                        if (cy == 0) aMin[1] else aMax[1],
                                        if (cz == 0) aMin[2] else aMax[2],
                                    ).mulPosition(meshWorld)
                                    include(point.y)
                                }
                            } else {
                                posAcc.read { buf ->
                                    point.set(buf.float, buf.float, buf.float).mulPosition(meshWorld)
                                    include(point.y)
                                }
                            }
                        } else {
                            val vCount = posAcc.count
                            val positions = FloatArray(vCount * 3)
                            var pi = 0
                            posAcc.read { buf ->
                                positions[pi++] = buf.float
                                positions[pi++] = buf.float
                                positions[pi++] = buf.float
                            }
                            val joints = readJointIndices(prim.attributes.joints.first(), vCount)
                            val weights = FloatArray(vCount * 4)
                            var wi = 0
                            prim.attributes.weights.first().readNormalized { v ->
                                if (wi < weights.size) weights[wi++] = v
                            }
                            for (v in 0 until vCount) {
                                val px = positions[v * 3]
                                val py = positions[v * 3 + 1]
                                val pz = positions[v * 3 + 2]
                                var sy = 0f
                                var wSum = 0f
                                for (inf in 0 until 4) {
                                    val w = weights[v * 4 + inf]
                                    if (w <= 0f) continue
                                    val slot = joints[v * 4 + inf]
                                    if (slot !in jointMatrices.indices) continue
                                    point.set(px, py, pz).mulPosition(jointMatrices[slot])
                                    sy += w * point.y
                                    wSum += w
                                }
                                include(if (wSum > 1e-4f) sy else py)
                            }
                        }
                    }
                }
                for (child in node.children) walk(child)
            }
            for (root in scene.nodes) walk(root)
            return maxY.takeIf { it.isFinite() && it > -100f && it < 100f }
        }

        private fun readJointIndices(accessor: Accessor, vertexCount: Int): IntArray {
            val out = IntArray(vertexCount * 4)
            var i = 0
            accessor.read { buf ->
                repeat(4) {
                    val idx = when (accessor.componentType) {
                        Accessor.ComponentType.UNSIGNED_BYTE -> buf.get().toInt() and 0xFF
                        Accessor.ComponentType.UNSIGNED_SHORT -> buf.short.toInt() and 0xFFFF
                        Accessor.ComponentType.UNSIGNED_INT -> buf.int
                        Accessor.ComponentType.BYTE -> buf.get().toInt()
                        Accessor.ComponentType.SHORT -> buf.short.toInt()
                        Accessor.ComponentType.FLOAT -> buf.float.toInt()
                    }
                    if (i < out.size) out[i++] = idx
                }
            }
            return out
        }
    }
}
