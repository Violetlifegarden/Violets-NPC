package top.fifthlight.blazerod.render.runtime.animation

import org.joml.Matrix3f
import org.joml.Quaternionf
import org.joml.Vector3f
import top.fifthlight.blazerod.model.HumanoidTag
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
 *
 * Aiming is done in world space, so the two rigs have to agree on where its axes point: [build] measures that off
 * anatomy (shoulder line and spine) rather than off a root bone, whose rest roll is a per-rig convention and would
 * otherwise ride into every bone the clip drives.
 */
class RetargetPlan internal constructor(
    private val entries: List<Entry>,
    private val translations: List<TranslationEntry>,
    /** Entry indices ordered source-parent first, for the source forward kinematics. */
    private val sourceOrder: IntArray,
    /** Entry indices ordered target-parent first, for solving locals against the target hierarchy. */
    private val solveOrder: IntArray,
    private val alignment: Quaternionf,
) {
    private val alignmentConjugate = Quaternionf(alignment).conjugate()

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
        /** Source rest world orientation, for bones whose full orientation delta is being transferred. */
        val sourceRestWorld: Quaternionf,
        /**
         * Root bones carry their full rotation delta, including the twist about the aim axis: swing alone cannot
         * tell a body landing on its back from one landing face down, and every other bone inherits the roll
         * through the hierarchy. Limbs keep swing-only so their authored rolls survive cross-rig playback.
         */
        val fullDelta: Boolean,
    )

    internal class TranslationEntry(
        val channelIndex: Int,
        /** The target rig's rest translation for the same node. */
        val targetRest: Vector3f,
        /** Source rest translation, subtracted from the sampled value to get a displacement. */
        val sourceRest: Vector3f,
        /** Source parent rest rotation, for taking the displacement from parent space into source world. */
        val sourceParentWorld: Quaternionf,
        /** Target parent rest rotation, for putting the aligned displacement back into parent space. */
        val targetParentWorld: Quaternionf,
        /** Target/Source rest segment length ratio: the displacement in the target rig's own units. */
        val scale: Float,
    )

    internal class Scratch(size: Int) {
        val sourceWorld = Array(size) { Quaternionf() }
        val targetWorld = Array(size) { Quaternionf() }
        val parent = Quaternionf()
        val swing = Quaternionf()
        val wanted = Vector3f()
        val delta = Quaternionf()
        val aligned = Quaternionf()
        val translation = Vector3f()
        val parentInverse = Quaternionf()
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
            val desired = targetWorld[index]
            if (entry.fullDelta) {
                // world delta from the source rest, then re-expressed in the target's world frame
                scratch.delta.set(entry.sourceRestWorld).conjugate().premul(sourceWorld[index]).normalize()
                scratch.aligned.set(alignment).mul(scratch.delta).mul(alignmentConjugate).normalize()
                desired.set(scratch.aligned).mul(entry.targetRestWorld)
            } else {
                wanted.set(entry.sourceAimLocal)
                sourceWorld[index].transform(wanted)
                alignment.transform(wanted)
                swing.rotationTo(entry.targetAimRest, wanted)
                desired.set(swing).mul(entry.targetRestWorld)
            }
            val parentWorld = if (entry.targetParentEntry >= 0) {
                scratch.parent.set(targetWorld[entry.targetParentEntry]).mul(entry.targetParentRatio)
            } else {
                scratch.parent.set(entry.targetParentRest)
            }
            val local = pendingValues[entry.channelIndex] as Quaternionf
            local.set(parentWorld).conjugate().mul(desired).normalize()
        }

        for (entry in translations) {
            val value = pendingValues[entry.channelIndex] as Vector3f
            val delta = scratch.translation.set(value).sub(entry.sourceRest)
            entry.sourceParentWorld.transform(delta)
            alignment.transform(delta)
            delta.mul(entry.scale)
            scratch.parentInverse.set(entry.targetParentWorld).conjugate().transform(delta)
            value.set(entry.targetRest).add(delta)
        }
    }

    companion object {
        /** Squared length under which a rest offset counts as a zero-length bone. */
        private const val DEGENERATE_OFFSET_SQUARED = 1e-8f

        /**
         * Which bone sits one step further out on each limb. A bone's aim is the segment joining it to that bone, so
         * the walk has to step past links that collapse onto each other — MMD rigs stack 腰, 下半身 and 上半身 on one
         * joint — and the order matters where a rig has an optional middle link: the chest aims at UpperChest when
         * the skeleton carries one, and at the neck when it folds that link away.
         *
         * Keyed by tag rather than by name because the target rig is free to call the same joint 腕.L or LeftArm.
         */
        private val CANONICAL_CHILD = mapOf(
            HumanoidTag.HIPS to listOf(HumanoidTag.SPINE),
            HumanoidTag.SPINE to listOf(HumanoidTag.CHEST),
            HumanoidTag.CHEST to listOf(HumanoidTag.UPPER_CHEST, HumanoidTag.NECK),
            HumanoidTag.UPPER_CHEST to listOf(HumanoidTag.NECK),
            HumanoidTag.NECK to listOf(HumanoidTag.HEAD),
            HumanoidTag.LEFT_SHOULDER to listOf(HumanoidTag.LEFT_UPPER_ARM),
            HumanoidTag.LEFT_UPPER_ARM to listOf(HumanoidTag.LEFT_LOWER_ARM),
            HumanoidTag.LEFT_LOWER_ARM to listOf(HumanoidTag.LEFT_HAND),
            HumanoidTag.RIGHT_SHOULDER to listOf(HumanoidTag.RIGHT_UPPER_ARM),
            HumanoidTag.RIGHT_UPPER_ARM to listOf(HumanoidTag.RIGHT_LOWER_ARM),
            HumanoidTag.RIGHT_LOWER_ARM to listOf(HumanoidTag.RIGHT_HAND),
            HumanoidTag.LEFT_UPPER_LEG to listOf(HumanoidTag.LEFT_LOWER_LEG),
            HumanoidTag.LEFT_LOWER_LEG to listOf(HumanoidTag.LEFT_FOOT),
            HumanoidTag.LEFT_FOOT to listOf(HumanoidTag.LEFT_TOES),
            HumanoidTag.RIGHT_UPPER_LEG to listOf(HumanoidTag.RIGHT_LOWER_LEG),
            HumanoidTag.RIGHT_LOWER_LEG to listOf(HumanoidTag.RIGHT_FOOT),
            HumanoidTag.RIGHT_FOOT to listOf(HumanoidTag.RIGHT_TOES),
        )

        /**
         * The segment direction this bone owns, following [CANONICAL_CHILD] outward until a link has some length.
         * [fallback] covers the bones at the end of a chain — hands, heads, toes — whose own segment toward their
         * parent is the direction they point.
         */
        private fun aimAlongChain(
            startTag: HumanoidTag,
            positionOf: (HumanoidTag) -> Vector3f?,
            fallback: () -> Vector3f,
        ): Vector3f {
            val delta = Vector3f()
            val visited = HashSet<HumanoidTag>()
            var tag = startTag
            while (visited.add(tag)) {
                val from = positionOf(tag) ?: break
                val child = CANONICAL_CHILD[tag]?.firstOrNull { positionOf(it) != null } ?: break
                delta.set(positionOf(child)!!).sub(from)
                if (delta.lengthSquared() > DEGENERATE_OFFSET_SQUARED) return delta.normalize()
                tag = child
            }
            return fallback()
        }

        private fun degenerate(delta: Vector3f): Boolean = delta.lengthSquared() <= DEGENERATE_OFFSET_SQUARED

        /**
         * Orientation of a rig's own frame — left, up, forward — read off its anatomy instead of off a bone. Rest
         * positions are enough; no bone direction convention is involved, which is the point: bones are rolled
         * differently between rig families, and a hip bone that points "backwards" in one of them would otherwise
         * tilt every bone the clip drives.
         */
        private fun facingOf(
            hips: Vector3f?,
            head: Vector3f?,
            left: Vector3f?,
            right: Vector3f?,
        ): Quaternionf? {
            if (hips == null || head == null || left == null || right == null) return null
            val side = Vector3f(left).sub(right)
            if (degenerate(side)) return null
            side.normalize()
            val up = Vector3f(head).sub(hips)
            up.sub(Vector3f(side).mul(up.dot(side)))
            if (degenerate(up)) return null
            up.normalize()
            val forward = Vector3f(side).cross(up)
            val quat = Matrix3f(side, up, forward).getNormalizedRotation(Quaternionf())
            return if (quat.lengthSquared() < 1e-6f) null else quat.normalize()
        }

        fun build(
            target: RenderSceneImpl,
            channels: List<AnimationChannelItem<*, *, *>>,
            source: Scene,
        ): RetargetPlan? {
            val sourceNodes = HashMap<NodeId, SourceNode>()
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
                    sourceNodes[node.id] = SourceNode(node.name, local, world, localPosition, position, parentId, depth)
                    collect(node.children, world, position, node.id, depth + 1)
                }
            }
            collect(source.nodes, Quaternionf(), Vector3f(), null, 0)

            val driven = ArrayList<Driven>()
            channels.forEachIndexed { index, channel ->
                val rotation = channel as? AnimationChannelItem.RotationItem ?: return@forEachIndexed
                val data = (rotation.channel as AnimationChannel<*, *>).typeData
                        as? AnimationChannel.Type.TransformData ?: return@forEachIndexed
                val node = data.node.targetNode ?: return@forEachIndexed
                val sourceNode = sourceNodes[node.id] ?: return@forEachIndexed
                val tag = data.node.targetHumanoidTag
                    ?: sourceNode.name?.let(HumanoidTag::fromBoneName)
                driven.add(Driven(index, node.id, sourceNode, rotation.targetNodeIndex, tag))
            }
            if (driven.isEmpty()) return null

            val sourceByTag = HashMap<HumanoidTag, SourceNode>()
            for (bone in driven) bone.tag?.let { sourceByTag.putIfAbsent(it, bone.node) }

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

            val targetTagOf = HashMap<Int, HumanoidTag>()
            for ((tag, node) in target.humanoidTagMap) targetTagOf.putIfAbsent(node.nodeIndex, tag)

            fun sourceAim(bone: Driven): Vector3f {
                val node = bone.node
                val fallback = {
                    val parent = node.parent?.let(sourceNodes::get)
                    val delta = parent?.let { Vector3f(node.position).sub(it.position) }
                    if (delta != null && !degenerate(delta)) delta.normalize()
                    else node.world.transform(Vector3f(0f, 1f, 0f))
                }
                val tag = bone.tag ?: return fallback()
                return aimAlongChain(tag, { sourceByTag[it]?.position }, fallback)
            }

            fun targetAim(index: Int): Vector3f {
                val bone = target.nodes[driven[index].targetNodeIndex]
                val positionOf = { tag: HumanoidTag ->
                    target.humanoidTagMap[tag]?.let { targetRestPosition(it) }
                }
                val fallback = {
                    val parent = bone.parent
                    val delta = parent?.let { Vector3f(targetRestPosition(bone)).sub(targetRestPosition(it)) }
                    if (delta != null && !degenerate(delta)) delta.normalize()
                    else targetRestWorld(bone).transform(Vector3f(0f, 1f, 0f))
                }
                val tag = targetTagOf[bone.nodeIndex] ?: driven[index].tag ?: return fallback()
                return aimAlongChain(tag, positionOf, fallback)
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

                val aim = sourceAim(bone)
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
                    targetAimRest = targetAim(index),
                    targetRestWorld = targetRestWorld(node),
                    targetParentEntry = targetParentEntry,
                    targetParentRatio = parentRatio,
                    targetParentRest = parentRest,
                    sourceRestWorld = Quaternionf(bone.node.world),
                    fullDelta = bone.tag == HumanoidTag.HIPS,
                )
            }

            fun targetPosition(tag: HumanoidTag): Vector3f? =
                target.humanoidTagMap[tag]?.let { targetRestPosition(it) }

            val sourceFacing = facingOf(
                hips = sourceByTag[HumanoidTag.HIPS]?.position,
                head = sourceByTag[HumanoidTag.HEAD]?.position,
                left = sourceByTag[HumanoidTag.LEFT_UPPER_ARM]?.position,
                right = sourceByTag[HumanoidTag.RIGHT_UPPER_ARM]?.position,
            )
            val targetFacing = facingOf(
                hips = targetPosition(HumanoidTag.HIPS),
                head = targetPosition(HumanoidTag.HEAD),
                left = targetPosition(HumanoidTag.LEFT_UPPER_ARM),
                right = targetPosition(HumanoidTag.RIGHT_UPPER_ARM),
            )
            val alignment = if (sourceFacing != null && targetFacing != null) {
                Quaternionf(targetFacing).mul(Quaternionf(sourceFacing).conjugate()).normalize()
            } else {
                // A rig missing the bones those four joints need — no arms to take a shoulder line from — gets the
                // older reading off its root bone instead. It also carries that bone's roll along, which is why it
                // is the fallback and not the rule.
                val topIndex = driven.indices.minBy { driven[it].node.depth }
                val top = driven[topIndex]
                Quaternionf(targetRestWorld(targetNodeOf(topIndex)))
                    .mul(Quaternionf(top.node.world).conjugate())
                    .normalize()
            }

            val translations = ArrayList<TranslationEntry>()
            channels.forEachIndexed { index, channel ->
                val translation = channel as? AnimationChannelItem.TranslationItem ?: return@forEachIndexed
                val data = (translation.channel as AnimationChannel<*, *>).typeData
                        as? AnimationChannel.Type.TransformData ?: return@forEachIndexed
                val node = data.node.targetNode ?: return@forEachIndexed
                val sourceNode = sourceNodes[node.id] ?: return@forEachIndexed
                val targetIndex = translation.targetNodeIndex ?: return@forEachIndexed
                val targetNode = target.nodes[targetIndex]
                val targetRestLocal = targetNode.absoluteTransform
                    ?.let { Vector3f().also(it::getTranslation) } ?: Vector3f()
                val sourceLength = sourceNode.localPosition.length()
                translations.add(
                    TranslationEntry(
                        channelIndex = index,
                        targetRest = targetRestLocal,
                        sourceRest = Vector3f(sourceNode.localPosition),
                        sourceParentWorld = sourceNode.parent?.let(sourceNodes::get)?.world?.let(::Quaternionf)
                            ?: Quaternionf(),
                        targetParentWorld = targetRestWorld(targetNode.parent),
                        scale = if (sourceLength > 1e-4f) targetRestLocal.length() / sourceLength else 1f,
                    ),
                )
            }

            return RetargetPlan(
                entries = entries,
                translations = translations,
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
        val localPosition: Vector3f,
        val position: Vector3f,
        val parent: NodeId?,
        val depth: Int,
    )

    private class Driven(
        val channelIndex: Int,
        val sourceId: NodeId,
        val node: SourceNode,
        val targetNodeIndex: Int,
        /** Anatomical role this bone plays, or null when neither the file nor its naming says. */
        val tag: HumanoidTag?,
    )
}
