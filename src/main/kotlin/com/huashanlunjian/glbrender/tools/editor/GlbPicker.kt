package com.huashanlunjian.glbrender.tools.editor

import org.joml.Matrix4f
import org.joml.Matrix4fc
import org.joml.Vector3f
import org.joml.Vector4f
import top.fifthlight.blazerod.model.Accessor
import top.fifthlight.blazerod.model.Model
import top.fifthlight.blazerod.model.Node
import top.fifthlight.blazerod.model.NodeComponent
import top.fifthlight.blazerod.model.Primitive
import top.fifthlight.blazerod.model.read
import top.fifthlight.blazerod.model.readNormalized
import top.fifthlight.blazerod.render.api.resource.ModelInstance
import top.fifthlight.blazerod.render.api.resource.RenderScene
import kotlin.math.abs

/**
 * Click-to-select for the editor viewport.
 *
 * The picking geometry is skinned on the CPU with the very same matrices the vertex shader uses
 * (`world(joint) * inverseBindMatrix`), so what gets selected is the bone region actually under the cursor.
 * One skin weight set is read per primitive (the shader ignores extra influences the same way), and the
 * triangle's flat colour is decided by its provoking vertex, so a click inside one coloured patch always
 * selects the bone that patch is painted with.
 *
 * Editor/GL thread only: the joint matrices come from [ModelInstance] and change with the pose.
 */
class GlbPicker(model: Model, private val scene: RenderScene) {
    class Hit(val nodeIndex: Int, val jointSlot: Int, val distance: Float)

    private class PickPrimitive(
        val positions: FloatArray,
        val joints: IntArray,
        val weights: FloatArray,
        val indices: IntArray,
        /** Skin slot -> render scene node index; empty for unskinned geometry. */
        val jointNodeIndices: IntArray,
        val inverseBind: List<Matrix4fc?>,
        val meshNodeIndex: Int,
    )

    private val primitives = mutableListOf<PickPrimitive>()
    private val jointSlotByNode = HashMap<Int, Int>()

    private var painted = FloatArray(0)
    private var dominantSlot = IntArray(0)

    init {
        val root = model.defaultScene ?: model.scenes.first()
        root.nodes.forEach(::walk)
    }

    private fun walk(node: Node) {
        val mesh = node.components.filterIsInstance<NodeComponent.MeshComponent>().firstOrNull()?.mesh
        val meshNodeIndex = scene.nodeIdMap[node.id]?.nodeIndex ?: -1
        if (mesh != null) {
            val skin = node.meshIdToSkinMap[mesh.id]?.skin
            val jointNodeIndices = skin?.joints
                ?.map { scene.nodeIdMap[it]?.nodeIndex ?: -1 }
                ?.toIntArray() ?: IntArray(0)
            val inverseBind = skin?.inverseBindMatrices.orEmpty()
            for (primitive in mesh.primitives) {
                if (primitive.mode != Primitive.Mode.TRIANGLES) continue
                val vertexCount = primitive.attributes.position.count
                val skinned = jointNodeIndices.isNotEmpty()
                primitives += PickPrimitive(
                    positions = readPositions(primitive.attributes.position),
                    joints = if (skinned) readJoints(primitive.attributes.joints, vertexCount) else IntArray(0),
                    weights = if (skinned) readWeights(primitive.attributes.weights, vertexCount) else FloatArray(0),
                    indices = readIndices(primitive, vertexCount),
                    jointNodeIndices = jointNodeIndices,
                    inverseBind = inverseBind,
                    meshNodeIndex = meshNodeIndex,
                )
                for (slot in jointNodeIndices.indices) {
                    val nodeIndex = jointNodeIndices[slot]
                    if (nodeIndex >= 0) jointSlotByNode.putIfAbsent(nodeIndex, slot)
                }
            }
        }
        node.children.forEach(::walk)
    }

    /** Skin slot of a render node, used to paint its tree row in the same colour the mesh shows. */
    fun jointSlotOf(nodeIndex: Int): Int? = jointSlotByNode[nodeIndex]

    private fun skin(
        primitive: PickPrimitive,
        instance: ModelInstance,
        out: FloatArray,
        dominantOut: IntArray,
        world: Matrix4f,
        point: Vector3f,
    ) {
        val vertexCount = primitive.positions.size / 3
        if (primitive.jointNodeIndices.isEmpty()) {
            if (primitive.meshNodeIndex < 0) {
                out.fill(0f, 0, vertexCount * 3)
                dominantOut.fill(-1, 0, vertexCount)
                return
            }
            instance.copyNodeWorldTransform(primitive.meshNodeIndex, world)
            for (vertex in 0 until vertexCount) {
                point.set(
                    primitive.positions[vertex * 3],
                    primitive.positions[vertex * 3 + 1],
                    primitive.positions[vertex * 3 + 2],
                ).mulPosition(world)
                out[vertex * 3] = point.x
                out[vertex * 3 + 1] = point.y
                out[vertex * 3 + 2] = point.z
                dominantOut[vertex] = -1
            }
            return
        }
        val slots = primitive.jointNodeIndices.size
        val matrices = Array(slots) { Matrix4f() }
        for (slot in 0 until slots) {
            val nodeIndex = primitive.jointNodeIndices[slot]
            if (nodeIndex < 0) continue
            instance.copyNodeWorldTransform(nodeIndex, matrices[slot])
            primitive.inverseBind.getOrNull(slot)?.let { matrices[slot].mul(it) }
        }
        for (vertex in 0 until vertexCount) {
            val px = primitive.positions[vertex * 3]
            val py = primitive.positions[vertex * 3 + 1]
            val pz = primitive.positions[vertex * 3 + 2]
            var x = 0f
            var y = 0f
            var z = 0f
            var strongest = -1f
            var strongestSlot = -1
            for (influence in 0 until 4) {
                val weight = primitive.weights[vertex * 4 + influence]
                if (weight <= 0f) continue
                val slot = primitive.joints[vertex * 4 + influence]
                if (slot < 0 || slot >= slots) continue
                point.set(px, py, pz).mulPosition(matrices[slot])
                x += weight * point.x
                y += weight * point.y
                z += weight * point.z
                if (weight > strongest) {
                    strongest = weight
                    strongestSlot = slot
                }
            }
            out[vertex * 3] = x
            out[vertex * 3 + 1] = y
            out[vertex * 3 + 2] = z
            dominantOut[vertex] = strongestSlot
        }
    }

    /**
     * Casts a ray through a pixel of the square viewport (origin top-left) and returns the nearest hit,
     * or null when the ray misses the model.
     */
    fun pick(
        instance: ModelInstance,
        projection: Matrix4fc,
        view: Matrix4fc,
        pixelX: Float,
        pixelY: Float,
        imageSize: Int,
    ): Hit? {
        if (primitives.isEmpty()) return null
        val inverse = Matrix4f(projection).mul(view).invert()
        val ndcX = 2f * pixelX / imageSize - 1f
        val ndcY = 1f - 2f * pixelY / imageSize
        val near = unproject(inverse, ndcX, ndcY, -1f)
        val far = unproject(inverse, ndcX, ndcY, 1f)
        val dx = far.x - near.x
        val dy = far.y - near.y
        val dz = far.z - near.z
        val length = kotlin.math.sqrt(dx * dx + dy * dy + dz * dz)
        if (length < 1e-6f) return null
        val dirX = dx / length
        val dirY = dy / length
        val dirZ = dz / length

        var best = Float.MAX_VALUE
        var bestNode = -1
        var bestSlot = -1
        val world = Matrix4f()
        val point = Vector3f()

        for (primitive in primitives) {
            val vertexCount = primitive.positions.size / 3
            if (painted.size < vertexCount * 3) {
                painted = FloatArray(vertexCount * 3)
                dominantSlot = IntArray(vertexCount)
            }
            skin(primitive, instance, painted, dominantSlot, world, point)

            val indices = primitive.indices
            var index = 0
            while (index + 2 < indices.size) {
                val a = indices[index]
                val b = indices[index + 1]
                val c = indices[index + 2]
                index += 3
                if (a < 0 || b < 0 || c < 0 || a >= vertexCount || b >= vertexCount || c >= vertexCount) continue

                val ax = painted[a * 3]
                val ay = painted[a * 3 + 1]
                val az = painted[a * 3 + 2]
                val e1x = painted[b * 3] - ax
                val e1y = painted[b * 3 + 1] - ay
                val e1z = painted[b * 3 + 2] - az
                val e2x = painted[c * 3] - ax
                val e2y = painted[c * 3 + 1] - ay
                val e2z = painted[c * 3 + 2] - az
                val px = dirY * e2z - dirZ * e2y
                val py = dirZ * e2x - dirX * e2z
                val pz = dirX * e2y - dirY * e2x
                val det = e1x * px + e1y * py + e1z * pz
                // Two-sided on purpose: the model is skinned, so back faces of thin clothing are clickable.
                if (abs(det) < 1e-9f) continue
                val invDet = 1f / det
                val tx = near.x - ax
                val ty = near.y - ay
                val tz = near.z - az
                val u = (tx * px + ty * py + tz * pz) * invDet
                if (u < 0f || u > 1f) continue
                val qx = ty * e1z - tz * e1y
                val qy = tz * e1x - tx * e1z
                val qz = tx * e1y - ty * e1x
                val v = (dirX * qx + dirY * qy + dirZ * qz) * invDet
                if (v < 0f || u + v > 1f) continue
                val t = (e2x * qx + e2y * qy + e2z * qz) * invDet
                if (t <= 1e-4f || t >= best) continue
                best = t
                // The fragment stage paints this triangle with the flat attribute of its provoking (last)
                // vertex, so the selection follows the colour the user actually clicked on.
                val slot = if (dominantSlot[c] >= 0) primitive.jointNodeIndices[dominantSlot[c]] else -1
                bestNode = if (slot >= 0) slot else primitive.meshNodeIndex
                bestSlot = if (dominantSlot[c] >= 0) dominantSlot[c] else -1
            }
        }
        return if (bestNode >= 0) Hit(bestNode, bestSlot, best) else null
    }

    private fun unproject(inverse: Matrix4fc, x: Float, y: Float, z: Float): Vector3f {
        val v = Vector4f(x, y, z, 1f).mul(inverse)
        return Vector3f(v.x / v.w, v.y / v.w, v.z / v.w)
    }

    private fun readPositions(accessor: Accessor): FloatArray {
        val out = FloatArray(accessor.count * 3)
        var offset = 0
        accessor.read { buffer ->
            out[offset++] = buffer.getFloat()
            out[offset++] = buffer.getFloat()
            out[offset++] = buffer.getFloat()
        }
        return out
    }

    private fun readIndices(primitive: Primitive, vertexCount: Int): IntArray {
        val accessor = primitive.indices ?: return IntArray(vertexCount) { it }
        val out = IntArray(accessor.count)
        var offset = 0
        accessor.read { buffer ->
            out[offset++] = when (accessor.componentType) {
                Accessor.ComponentType.UNSIGNED_BYTE -> buffer.get().toInt() and 0xFF
                Accessor.ComponentType.UNSIGNED_SHORT -> buffer.getShort().toInt() and 0xFFFF
                Accessor.ComponentType.UNSIGNED_INT -> buffer.getInt()
                else -> 0
            }
        }
        return out
    }

    private fun readJoints(accessors: List<Accessor>, vertexCount: Int): IntArray {
        val accessor = accessors.firstOrNull() ?: return IntArray(0)
        val out = IntArray(vertexCount * 4)
        var offset = 0
        accessor.read { buffer ->
            repeat(4) {
                out[offset++] = when (accessor.componentType) {
                    Accessor.ComponentType.BYTE -> buffer.get().toInt()
                    Accessor.ComponentType.SHORT -> buffer.getShort().toInt()
                    else -> buffer.get().toInt() and 0xFF
                }
            }
        }
        return out
    }

    private fun readWeights(accessors: List<Accessor>, vertexCount: Int): FloatArray {
        val accessor = accessors.firstOrNull() ?: return FloatArray(0)
        val out = FloatArray(vertexCount * 4)
        var offset = 0
        accessor.readNormalized { out[offset++] = it }
        return out
    }
}
