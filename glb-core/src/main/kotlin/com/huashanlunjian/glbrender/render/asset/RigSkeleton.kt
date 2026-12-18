package com.huashanlunjian.glbrender.render.asset

import top.fifthlight.blazerod.model.HumanoidTag
import top.fifthlight.blazerod.render.api.resource.RenderNode
import top.fifthlight.blazerod.render.api.resource.RenderScene
import java.util.Locale

/**
 * Precomputed read-only skeleton lookup table and reusable bone masks built once per [RenderScene].
 *
 * Centralizes bone resolution (HumanoidTag -> VRM -> PMX -> Mixamo) so animation layers, procedural
 * pose drivers, first-person arm masks, and held-item sockets share one O(1) index without scanning
 * scene maps every frame.
 */
interface RigSkeleton {
    val nodeCount: Int
    val hasHeadBone: Boolean
    val leftUpperBodyMask: BooleanArray
    val rightUpperBodyMask: BooleanArray

    /** O(1) lookup for a humanoid bone's node index, or null if the rig does not carry it. */
    fun nodeIndexOf(tag: HumanoidTag): Int?

    /** Looks up a node index by name (exact first, then case-insensitive). */
    fun nodeIndexOf(name: String): Int?

    /**
     * Builds a node mask enabling [rootNodeIndex] and all of its descendants. When
     * [keepAncestorsOfNodeIndex] is provided, every ancestor from that node up to the scene root is
     * also enabled (preserving placement along the parent chain, e.g. for first-person arm masking).
     */
    fun buildBranchMask(rootNodeIndex: Int, keepAncestorsOfNodeIndex: Int? = null): BooleanArray
}

class DefaultRigSkeleton private constructor(
    private val nodes: List<RenderNode>,
    private val humanoidIndices: IntArray,
    private val exactNameMap: Map<String, Int>,
    private val lowerNameMap: Map<String, Int>,
    override val leftUpperBodyMask: BooleanArray,
    override val rightUpperBodyMask: BooleanArray,
) : RigSkeleton {
    override val nodeCount: Int
        get() = nodes.size

    override val hasHeadBone: Boolean
        get() = humanoidIndices[HumanoidTag.HEAD.ordinal] >= 0

    override fun nodeIndexOf(tag: HumanoidTag): Int? =
        humanoidIndices[tag.ordinal].takeIf { it >= 0 }

    override fun nodeIndexOf(name: String): Int? =
        exactNameMap[name] ?: lowerNameMap[name.lowercase(Locale.ROOT)]

    override fun buildBranchMask(rootNodeIndex: Int, keepAncestorsOfNodeIndex: Int?): BooleanArray {
        val mask = BooleanArray(nodes.size)
        if (keepAncestorsOfNodeIndex != null) {
            var ancestor: RenderNode? = nodes.getOrNull(keepAncestorsOfNodeIndex)
            while (ancestor != null) {
                if (ancestor.nodeIndex in mask.indices) {
                    mask[ancestor.nodeIndex] = true
                }
                ancestor = ancestor.parent
            }
        }
        nodes.getOrNull(rootNodeIndex)?.let { markSubtree(it, mask) }
        return mask
    }

    private fun markSubtree(node: RenderNode, mask: BooleanArray) {
        if (node.nodeIndex in mask.indices) {
            mask[node.nodeIndex] = true
        }
        for (child in node.children) {
            markSubtree(child, mask)
        }
    }

    companion object {
        private const val MIXAMO_PREFIX = "mixamorig_"

        private val TORSO_TAGS = arrayOf(
            HumanoidTag.SPINE,
            HumanoidTag.CHEST,
            HumanoidTag.UPPER_CHEST,
            HumanoidTag.NECK,
            HumanoidTag.HEAD,
        )

        private val MIXAMO_NAMES = HumanoidTag.mixamoNames

        fun fromScene(scene: RenderScene): RigSkeleton {
            val nodes = scene.nodes
            val nodeCount = nodes.size

            val exactNameMap = HashMap<String, Int>(scene.nodeNameMap.size)
            val lowerNameMap = HashMap<String, Int>(scene.nodeNameMap.size)
            for ((name, node) in scene.nodeNameMap) {
                exactNameMap[name] = node.nodeIndex
                lowerNameMap.putIfAbsent(name.lowercase(Locale.ROOT), node.nodeIndex)
            }

            val humanoidIndices = IntArray(HumanoidTag.entries.size) { -1 }
            for (tag in HumanoidTag.entries) {
                humanoidIndices[tag.ordinal] = resolveBone(scene, tag) ?: -1
            }

            val leftMask = BooleanArray(nodeCount)
            val rightMask = BooleanArray(nodeCount)
            fun enable(mask: BooleanArray, tag: HumanoidTag) {
                val index = humanoidIndices[tag.ordinal]
                if (index in mask.indices) mask[index] = true
            }
            for (tag in TORSO_TAGS) {
                enable(leftMask, tag)
                enable(rightMask, tag)
            }
            for (tag in HumanoidTag.entries) {
                val name = tag.name
                if (!isArmTag(name)) continue
                when {
                    name.startsWith("LEFT_") -> enable(leftMask, tag)
                    name.startsWith("RIGHT_") -> enable(rightMask, tag)
                }
            }

            return DefaultRigSkeleton(
                nodes = nodes,
                humanoidIndices = humanoidIndices,
                exactNameMap = exactNameMap,
                lowerNameMap = lowerNameMap,
                leftUpperBodyMask = leftMask,
                rightUpperBodyMask = rightMask,
            )
        }

        /**
         * Resolves a humanoid bone for rigs with or without explicit GLB humanoid tags:
         * humanoidTagMap -> VRM name -> PMX English name -> Mixamo naming (`mixamorig:Head` / `mixamorig_Head`).
         */
        fun resolveBone(scene: RenderScene, tag: HumanoidTag): Int? {
            scene.humanoidTagMap[tag]?.let { return it.nodeIndex }
            tag.vrmName?.let { scene.nodeNameMap[it] }?.let { return it.nodeIndex }
            tag.pmxEnglish?.let { scene.nodeNameMap[it] }?.let { return it.nodeIndex }
            val candidates = MIXAMO_NAMES[tag] ?: return null
            for (candidate in candidates) {
                val node = scene.nodeNameMap.entries.firstOrNull { (name, _) ->
                    isMixamoBoneNamed(name, candidate)
                }?.value
                if (node != null) return node.nodeIndex
            }
            return null
        }

        private fun isMixamoBoneNamed(name: String, want: String): Boolean {
            if (name.substringAfterLast(':').equals(want, ignoreCase = true)) return true
            val normalized = name.replace(':', '_')
            return normalized.startsWith(MIXAMO_PREFIX, ignoreCase = true) &&
                normalized.substring(MIXAMO_PREFIX.length).equals(want, ignoreCase = true)
        }

        private fun isArmTag(name: String): Boolean =
            name.contains("SHOULDER") ||
                name.contains("ARM") ||
                name.contains("HAND") ||
                name.contains("THUMB") ||
                name.contains("INDEX") ||
                name.contains("MIDDLE") ||
                name.contains("RING") ||
                name.contains("LITTLE")
    }
}
