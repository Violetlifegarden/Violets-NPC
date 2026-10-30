package top.fifthlight.blazerod.render.runtime.animation

import org.joml.Quaternionf
import org.joml.Vector3f
import top.fifthlight.blazerod.model.Node
import top.fifthlight.blazerod.model.NodeId
import top.fifthlight.blazerod.model.Scene
import top.fifthlight.blazerod.model.animation.AnimationChannel
import top.fifthlight.blazerod.render.runtime.RenderSceneImpl
import top.fifthlight.blazerod.render.runtime.node.RenderNodeImpl

/**
 * Per-frame swing-only retarget from a source rig onto a target rig.
 *
 * Copying the source's world orientations outright would overwrite each target bone's rest roll; rigs whose
 * deform bones are rolled differently (MMD skeletons routinely flip limb bones) then bend their children the wrong
 * way, because a child's rest offset is expressed in its parent's rest frame. Copying only the source's rotation
 * *delta* avoids that, but keeps the two rigs' rest poses apart (a T-pose stays spread while the clip hangs the arms).
 *
 * This plan transfers the one quantity that survives both differences: the direction each bone points. For every
 * driven bone the source's rest aim direction is rotated by the sampled pose into world space, then aligned onto the
 * target; a minimal swing rotation from the target's own rest aim lands on it, applied on top of the target's rest
 * orientation. Untransferred twist about the aim axis leaves the target's rest roll intact, so the skinned mesh is
 * never twisted away from its bind pose.
 *
 * The source hierarchy is re-posed each frame by forward kinematics from the sampled channel values; the target is
 * then walked parents-first, solving the local rotation that produces each desired world orientation under the
 * target's own parents (including undriven bones sitting between two driven joints).
 */
class RetargetPlan internal constructor(
    private val entries: List<Entry>,
    /** Entry indices ordered source-parent first, for the source forward kinematics. */
    private val sourceOrder: IntArray,
    /** Entry indices ordered target-parent first, for solving locals against the target hierarchy. */
    private val solveOrder: IntArray,
    private val alignment: Quaternionf,
) {
    internal class Entry(
        val channelIndex: Int,
        /** Nearest driven source ancestor entry, or -1 when the chain above this bone stays at rest. */
        val sourceParent: Int,
        /** `restWorld(parent)^-1 * restWorld(parent-of-bone)` in the source rig, i.e. world -> bone-local rest step. */
        val sourcePre: Quaternionf,
        /** Rest aim direction expressed in the source bone's local frame. */
        val sourceAimLocal: Vector3f,
        /** Rest aim direction of the target bone in target world space. */
        val targetAimRest: Vector3f,
        /** Target rest world orientation, the base the swing is applied on top of. */
        val targetRestWorld: Quaternionf,
        /** Nearest driven target ancestor entry, or -1. */
        val targetParentEntry: Int,
        /** `restWorld(ancestor)^-1 * restWorld(actualParent)` when the actual parent is not driven itself. */
        val targetParentRatio: Quaternionf,
        /** Rest world orientation of the actual parent when there is no driven ancestor above it. */
        val targetParentRest: Quaternionf,
    )

    internal class Scratch(size: Int) {
        val sourceWorld = Array(size) { Quaternionf() }
        val targetWorld = Array(size) { Quaternionf() }
        val parent = Quaternionf()
        val swing = Quaternionf()
        val wanted = Vector3f()
    }

    internal fun createScratch() = Scratch(entries.size)

    internal fun solve(pendingValues: Array<Any>, scratch: Scratch) {
        val sourceWorld = scratch.sourceWorld
        for (index in sourceOrder) {
            val entry = entries[index]
            val sampled = pendingValues[entry.channelIndex] as Quaternionf
            sourceWorld[index].set(entry.sourcePre).mul(sampled)
            if (entry.sourceParent >= 0) {
                sourceWorld[index].premul(sourceWorld[entry.sourceParent])
            }
        }

        val targetWorld = scratch.targetWorld
        val wanted = scratch.wanted
        val swing = scratch.swing
        for (index in solveOrder) {
            val entry = entries[index]
            wanted.set(entry.sourceAimLocal)
            sourceWorld[index].transform(wanted)
            alignment.transform(wanted)
            swing.rotationTo(entry.targetAimRest, wanted)
            val desired = targetWorld[index].set(swing).mul(entry.targetRestWorld)
            val parentWorld = if (entry.targetParentEntry >= 0) {
                scratch.parent.set(targetWorld[entry.targetParentEntry]).mul(entry.targetParentRatio)
            } else {
                scratch.parent.set(entry.targetParentRest)
            }
            val local = pendingValues[entry.channelIndex] as Quaternionf
            local.set(parentWorld).conjugate().mul(desired).normalize()
        }
    }

    companion object {
        /** Squared length under which a rest offset counts as a zero-length bone. */
        private const val DEGENERATE_OFFSET_SQUARED = 1e-8f

        /** Standard Mixamo continuation, used to find the segment a bone owns when its own child sits on top of it. */
        private val CANONICAL_CHILD = mapOf(
            "Hips" to "Spine", "Spine" to "Chest", "Chest" to "Neck", "Neck" to "Head",
            "LeftShoulder" to "LeftArm", "LeftArm" to "LeftForeArm", "LeftForeArm" to "LeftHand",
            "RightShoulder" to "RightArm", "RightArm" to "RightForeArm", "RightForeArm" to "RightHand",
            "LeftUpLeg" to "LeftLeg", "LeftLeg" to "LeftFoot", "LeftFoot" to "LeftToeBase",
            "RightUpLeg" to "RightLeg", "RightLeg" to "RightFoot", "RightFoot" to "RightToeBase",
        )

        private fun shortName(name: String): String = name.substringAfterLast('_')

        fun build(
            target: RenderSceneImpl,
            channels: List<AnimationChannelItem<*, *, *>>,
            source: Scene,
        ): RetargetPlan? {
            val sourceNodes = HashMap<NodeId, SourceNode>()
            val sourceByName = HashMap<String, SourceNode>()
            fun collect(
                nodes: List<Node>,
                parentWorld: Quaternionf,
                parentPosition: Vector3f,
                parentId: NodeId?,
                depth: Int,
            ) {
                for (node in nodes) {
                    val local = node.transform?.getRotation(Quaternionf())?.normalize() ?: Quaternionf()
                    val world = parentWorld.mul(local, Quaternionf())
                    val localPosition = node.transform?.getTranslation(Vector3f()) ?: Vector3f()
                    val position = parentWorld.transform(localPosition, Vector3f()).add(parentPosition)
                    val info = SourceNode(node.name, local, world, position, parentId, depth)
                    sourceNodes[node.id] = info
                    node.name?.let { sourceByName[shortName(it)] = info }
                    collect(node.children, world, position, node.id, depth + 1)
                }
            }
            collect(source.nodes, Quaternionf(), Vector3f(), null, 0)

            val driven = ArrayList<Driven>()
            channels.forEachIndexed { index, channel ->
                val rotation = channel as? AnimationChannelItem.RotationItem ?: return@forEachIndexed
                val node = ((rotation.channel as AnimationChannel<*, *>).typeData
                        as? AnimationChannel.Type.TransformData)?.node?.targetNode ?: return@forEachIndexed
                val sourceNode = sourceNodes[node.id] ?: return@forEachIndexed
                driven.add(Driven(index, node.id, sourceNode, rotation.targetNodeIndex))
            }
            if (driven.isEmpty()) return null

            val targetRest = HashMap<Int, Quaternionf>()
            fun targetRestWorld(node: RenderNodeImpl?): Quaternionf {
                if (node == null) return Quaternionf()
                return targetRest.getOrPut(node.nodeIndex) {
                    val local = node.absoluteTransform
                        ?.let { transform -> Quaternionf().also { transform.getRotation(it) }.normalize() }
                        ?: Quaternionf()
                    Quaternionf(targetRestWorld(node.parent)).mul(local)
                }
            }

            val targetRestPositions = HashMap<Int, Vector3f>()
            fun targetRestPosition(node: RenderNodeImpl?): Vector3f {
                if (node == null) return Vector3f()
                return targetRestPositions.getOrPut(node.nodeIndex) {
                    val local = node.absoluteTransform?.let { Vector3f().also(it::getTranslation) } ?: Vector3f()
                    targetRestWorld(node.parent).transform(local).add(targetRestPosition(node.parent))
                }
            }

            val targetByName = HashMap<String, RenderNodeImpl>()
            for (node in target.nodes) {
                node.nodeName?.let { targetByName.putIfAbsent(shortName(it), node) }
            }

            fun sourceAim(bone: SourceNode): Vector3f {
                var current = bone
                var name = shortName(bone.name ?: "")
                val delta = Vector3f()
                while (true) {
                    val child = CANONICAL_CHILD[name]?.let(sourceByName::get) ?: break
                    delta.set(child.position).sub(current.position)
                    if (delta.lengthSquared() > DEGENERATE_OFFSET_SQUARED) return delta.normalize()
                    current = child
                    name = shortName(child.name ?: "")
                }
                val parent = current.parent?.let(sourceNodes::get)
                if (parent != null) {
                    delta.set(current.position).sub(parent.position)
                    if (delta.lengthSquared() > DEGENERATE_OFFSET_SQUARED) return delta.normalize()
                }
                return current.world.transform(Vector3f(0f, 1f, 0f))
            }

            fun targetAim(bone: RenderNodeImpl, fallbackName: String?): Vector3f {
                var current = bone
                var name = shortName(bone.nodeName ?: fallbackName ?: "")
                val delta = Vector3f()
                while (true) {
                    val child = CANONICAL_CHILD[name]?.let(targetByName::get) ?: break
                    delta.set(targetRestPosition(child)).sub(targetRestPosition(current))
                    if (delta.lengthSquared() > DEGENERATE_OFFSET_SQUARED) return delta.normalize()
                    current = child
                    name = shortName(child.nodeName ?: "")
                }
                val parent = current.parent
                if (parent != null) {
                    delta.set(targetRestPosition(current)).sub(targetRestPosition(parent))
                    if (delta.lengthSquared() > DEGENERATE_OFFSET_SQUARED) return delta.normalize()
                }
                return targetRestWorld(current).transform(Vector3f(0f, 1f, 0f))
            }

            val targetDepth = HashMap<Int, Int>()
            fun targetDepthOf(node: RenderNodeImpl?): Int =
                if (node == null) 0 else targetDepth.getOrPut(node.nodeIndex) { targetDepthOf(node.parent) + 1 }

            val drivenBySource = HashMap<NodeId, Int>()
            driven.forEachIndexed { index, bone -> drivenBySource.putIfAbsent(bone.sourceId, index) }
            val drivenByTarget = HashMap<Int, Int>()
            driven.forEachIndexed { index, bone -> drivenByTarget[bone.targetNodeIndex] = index }
            fun targetNodeOf(index: Int) = target.nodes[driven[index].targetNodeIndex]

            val entries = driven.mapIndexed { index, bone ->
                var sourceParent = -1
                var sourceCursor = bone.node.parent
                while (sourceCursor != null) {
                    val found = drivenBySource[sourceCursor]
                    if (found != null) {
                        sourceParent = found
                        break
                    }
                    sourceCursor = sourceNodes[sourceCursor]?.parent
                }
                val sourcePre = Quaternionf()
                if (sourceParent >= 0) {
                    sourcePre.set(driven[sourceParent].node.world).conjugate().mul(bone.node.world)
                } else {
                    sourcePre.set(bone.node.world)
                }
                sourcePre.mul(Quaternionf(bone.node.local).conjugate()).normalize()

                val aim = sourceAim(bone.node)
                val sourceAimLocal = Quaternionf(bone.node.world).conjugate()
                    .transform(aim, Vector3f()).normalize()

                val node = targetNodeOf(index)
                var targetParentEntry = -1
                var targetCursor = node.parent
                while (targetCursor != null) {
                    val found = drivenByTarget[targetCursor.nodeIndex]
                    if (found != null) {
                        targetParentEntry = found
                        break
                    }
                    targetCursor = targetCursor.parent
                }
                val parentRest = targetRestWorld(node.parent)
                val parentRatio = if (targetParentEntry >= 0) {
                    Quaternionf(targetRestWorld(targetNodeOf(targetParentEntry))).conjugate().mul(parentRest)
                } else {
                    Quaternionf()
                }

                Entry(
                    channelIndex = bone.channelIndex,
                    sourceParent = sourceParent,
                    sourcePre = sourcePre,
                    sourceAimLocal = sourceAimLocal,
                    targetAimRest = targetAim(node, bone.node.name),
                    targetRestWorld = targetRestWorld(node),
                    targetParentEntry = targetParentEntry,
                    targetParentRatio = parentRatio,
                    targetParentRest = parentRest,
                )
            }

            val topIndex = driven.indices.minBy { driven[it].node.depth }
            val top = driven[topIndex]
            val alignment = Quaternionf(targetRestWorld(targetNodeOf(topIndex)))
                .mul(Quaternionf(top.node.world).conjugate())
                .normalize()

            return RetargetPlan(
                entries = entries,
                sourceOrder = entries.indices.sortedBy { driven[it].node.depth }.toIntArray(),
                solveOrder = entries.indices.sortedBy { targetDepthOf(targetNodeOf(it)) }.toIntArray(),
                alignment = alignment,
            )
        }
    }

    private class SourceNode(
        val name: String?,
        val local: Quaternionf,
        val world: Quaternionf,
        val position: Vector3f,
        val parent: NodeId?,
        val depth: Int,
    )

    private class Driven(
        val channelIndex: Int,
        val sourceId: NodeId,
        val node: SourceNode,
        val targetNodeIndex: Int,
    )
}
