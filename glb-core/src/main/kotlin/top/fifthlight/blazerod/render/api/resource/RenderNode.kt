package top.fifthlight.blazerod.render.api.resource

import top.fifthlight.blazerod.model.HumanoidTag
import top.fifthlight.blazerod.model.NodeId
import top.fifthlight.blazerod.model.NodeTransformView
import top.fifthlight.blazerod.render.api.refcount.RefCount

interface RenderNode : RefCount {
    val nodeIndex: Int
    val absoluteTransform: NodeTransformView?

    val parent: RenderNode?
    val children: List<RenderNode>

    val nodeId: NodeId?
    val nodeName: String?
    val humanoidTags: List<HumanoidTag>
}
