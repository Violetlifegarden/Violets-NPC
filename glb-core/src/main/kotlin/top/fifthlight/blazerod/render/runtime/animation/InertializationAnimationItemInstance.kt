package top.fifthlight.blazerod.render.runtime.animation

import org.joml.Quaternionf
import org.joml.Vector3f
import top.fifthlight.blazerod.model.animation.AnimationContext
import top.fifthlight.blazerod.model.animation.AnimationState
import top.fifthlight.blazerod.model.animation.SimpleAnimationState
import top.fifthlight.blazerod.model.util.MutableFloat
import top.fifthlight.blazerod.render.api.animation.AnimationItemInstance
import top.fifthlight.blazerod.render.api.animation.AnimationItemPendingValues
import top.fifthlight.blazerod.render.api.animation.AnimationTransitionState
import top.fifthlight.blazerod.render.api.resource.ModelInstance
import top.fifthlight.blazerod.render.runtime.ModelInstanceImpl
import kotlin.math.PI
import kotlin.math.acos
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

internal enum class InertializationKind { ROTATION, TRANSLATION, SCALE, OTHER }

/**
 * One bone channel's transition state. [offset] is the difference between the outgoing pose and the incoming clip's
 * value at the moment of the switch, [velocity] is the outgoing value's rate of change, both expressed in the channel
 * value's own space (rotation vector for rotations, delta for translations, ratio-minus-one for scales).
 */
internal class InertializationSlot(
    val kind: InertializationKind,
    /** Index into the incoming clip's pending values; -1 for a channel only the outgoing clip animates. */
    val targetIndex: Int,
    val offset: Vector3f = Vector3f(),
    val velocity: Vector3f = Vector3f(),
    /** Reusable value object for a channel only the outgoing clip animates. */
    val scratch: Any? = null,
    val apply: ((ModelInstanceImpl, Any) -> Unit)? = null,
    /** Outgoing value for [InertializationKind.OTHER] channels, which are switched at the midpoint, not decayed. */
    val sourceValue: Any? = null,
)

class InertializationAnimationItemPendingValues internal constructor(
    val targetPending: AnimationItemPendingValues,
    internal val sourceOnly: List<InertializationSlot>,
    val elapsed: Float,
    internal val midpoint: Float,
) : AnimationItemPendingValues

/**
 * Advances the incoming clip and reports how far the switch has settled. The outgoing state is only read once, when
 * the offset is captured, so it stops consuming time on the same frame the transition starts.
 */
class InertializationAnimationState(
    val sourceState: AnimationState,
    val targetState: AnimationState,
    context: AnimationContext,
    override val duration: Float,
) : AnimationTransitionState {
    override var elapsedTime: Float = 0f
        private set
    internal var captured: CapturedPose? = null

    private var prevGameTick: Long = context.getGameTick()
    private var prevDeltaTick: Float = context.getDeltaTick()

    override val playing: Boolean
        get() = true

    override fun updateTime(context: AnimationContext) {
        targetState.updateTime(context)

        val currentTick = context.getGameTick()
        val currentDelta = context.getDeltaTick()
        val timePassed = ((currentTick - prevGameTick).toFloat() + (currentDelta - prevDeltaTick)) *
            AnimationContext.SECONDS_PER_TICK

        prevGameTick = currentTick
        prevDeltaTick = currentDelta
        elapsedTime += max(0f, timePassed)
    }

    override fun getTime(): Float = elapsedTime
}

internal class CapturedPose(
    val targetSlots: List<InertializationSlot>,
    val sourceOnly: List<InertializationSlot>,
)

/**
 * Inertialization instead of a pose crossfade. At the switch both poses are compared once; from then on the incoming
 * clip plays normally and the difference to the outgoing pose is added on top as an offset that decays like a
 * critically damped spring:
 *
 *     offset(t) = (offset0 + (velocity0 + omega * offset0) * t) * exp(-omega * t)
 *
 * Seeding [InertializationSlot.velocity] from the outgoing clip keeps limbs moving through the transition instead of
 * easing out of a frozen pose, and because the envelope is exponential a small difference (idle -> idle variant)
 * settles almost at once while a large one (walk -> attack) takes the full [duration] — no fixed blend length to
 * tune. Channels that only one clip animates decay against the identity value, which is the same fade-in/fade-out a
 * crossfade gave them.
 *
 * The offset is expressed on the solved channel values and composed after the incoming value (quaternion
 * right-multiply), which is equivalent to blending the two poses but lets the offset evolve independently.
 */
class InertializationAnimationItemInstance(
    val sourceInstance: AnimationItemInstanceImpl,
    val targetInstance: AnimationItemInstanceImpl,
    val halfLife: Float,
) : AnimationItemInstance {

    private val omega = 2f / halfLife

    /**
     * Starts the transition from an already-running outgoing state, so its phase is kept (walk -> sprint continues
     * the walk instead of restarting it). The incoming state must not have been advanced yet.
     */
    fun createState(
        context: AnimationContext,
        sourceState: AnimationState,
        targetState: AnimationState,
    ) = InertializationAnimationState(sourceState, targetState, context, halfLife * SETTLE_HALF_LIVES)

    override fun createState(context: AnimationContext): AnimationState {
        val sourceState = sourceInstance.createState(context)
        val targetState = targetInstance.createState(context)
        return createState(context, sourceState, targetState)
    }

    override fun update(context: AnimationContext, state: AnimationState): AnimationItemPendingValues {
        val inertial = state as InertializationAnimationState
        val targetPending = targetInstance.update(context, inertial.targetState) as AnimationItemPendingValuesImpl
        val captured = inertial.captured ?: capture(inertial, targetPending, context).also { inertial.captured = it }
        val t = inertial.elapsedTime

        for (slot in captured.targetSlots) {
            val value = targetPending.pendingValues[slot.targetIndex]
            when (slot.kind) {
                InertializationKind.ROTATION -> {
                    decayVector(slot, t, tempVector)
                    val angle = tempVector.length()
                    if (angle > 1e-6f) {
                        val q = value as Quaternionf
                        // Right-multiply: the offset lives in the bone's own frame, so the incoming local rotation
                        // stays intact and only the residual from the outgoing pose is added.
                        q.mul(tempQuat.rotationAxis(min(angle, MAX_ROTATION_VECTOR), tempVector.div(angle, tempAxis)))
                        q.normalize()
                    }
                }
                InertializationKind.TRANSLATION -> {
                    decayVector(slot, t, tempVector)
                    (value as Vector3f).add(tempVector)
                }
                InertializationKind.SCALE -> {
                    decayVector(slot, t, tempVector)
                    (value as Vector3f).mul(1f + tempVector.x, 1f + tempVector.y, 1f + tempVector.z)
                }
                InertializationKind.OTHER -> {
                    val sourceValue = slot.sourceValue
                    if (sourceValue != null && t < inertial.duration * 0.5f) copyValue(value, sourceValue)
                }
            }
        }

        for (slot in captured.sourceOnly) {
            if (slot.kind == InertializationKind.OTHER) continue
            decayVector(slot, t, tempVector)
            when (slot.kind) {
                InertializationKind.ROTATION -> {
                    val angle = tempVector.length()
                    val q = slot.scratch as Quaternionf
                    if (angle > 1e-6f) {
                        q.rotationAxis(min(angle, MAX_ROTATION_VECTOR), tempVector.div(angle, tempAxis))
                    } else {
                        q.identity()
                    }
                }
                InertializationKind.TRANSLATION -> (slot.scratch as Vector3f).set(tempVector)
                InertializationKind.SCALE -> (slot.scratch as Vector3f).set(1f + tempVector.x, 1f + tempVector.y, 1f + tempVector.z)
                InertializationKind.OTHER -> Unit
            }
        }

        return InertializationAnimationItemPendingValues(
            targetPending = targetPending,
            sourceOnly = captured.sourceOnly,
            elapsed = t,
            midpoint = inertial.duration * 0.5f,
        )
    }

    override fun apply(instance: ModelInstance, pendingValues: AnimationItemPendingValues) {
        val values = pendingValues as InertializationAnimationItemPendingValues
        val modelImpl = instance as ModelInstanceImpl
        targetInstance.apply(modelImpl, values.targetPending)

        for (slot in values.sourceOnly) {
            // Non-TRS channels cannot be offset; they keep the older midpoint switch.
            if (slot.kind == InertializationKind.OTHER && values.elapsed >= values.midpoint) continue
            val apply = slot.apply ?: continue
            val value = slot.scratch ?: continue
            apply(modelImpl, value)
        }
    }

    /**
     * Compares both poses once. The outgoing pose is sampled at its current time (the frame that was on screen) and
     * once more one sample earlier to estimate its velocity; the incoming clip is sampled at the transition start.
     */
    private fun capture(
        state: InertializationAnimationState,
        targetPending: AnimationItemPendingValuesImpl,
        context: AnimationContext,
    ): CapturedPose {
        val sourcePending = sourceInstance.update(context, state.sourceState) as AnimationItemPendingValuesImpl
        val earlierPending = sampleSourceEarlier(state.sourceState, context)
        val aheadPending = sampleTargetAhead(state.targetState, context)

        val sourceChannels = sourceInstance.animationItem.channels
        val targetChannels = targetInstance.animationItem.channels

        val sourceIndices = HashMap<Pair<Int, Class<*>>, Int>()
        for (i in sourceChannels.indices) {
            val channel = sourceChannels[i]
            sourceIndices[slotKey(channel)] = i
        }

        val targetSlots = ArrayList<InertializationSlot>()
        val matchedSource = HashSet<Int>()

        for (i in targetChannels.indices) {
            val channel = targetChannels[i]
            val sourceIndex = sourceIndices[slotKey(channel)]
            if (sourceIndex != null) matchedSource.add(sourceIndex)
            val sourceValue = sourceIndex?.let { sourcePending.pendingValues[it] }
            val earlierValue = sourceIndex?.let { earlierPending?.pendingValues?.get(it) }
            val targetValue = targetPending.pendingValues[i]
            val aheadValue = aheadPending?.pendingValues?.get(i)

            val slot = when (channel) {
                is AnimationChannelItem.RotationItem -> {
                    val targetQuat = targetValue as Quaternionf
                    InertializationSlot(InertializationKind.ROTATION, i).also {
                        rotationVector(targetQuat, (sourceValue as? Quaternionf) ?: IDENTITY, it.offset)
                        if (sourceValue is Quaternionf && earlierValue is Quaternionf) {
                            rotationVector(earlierValue, sourceValue, it.velocity)
                            rejectLoopWrap(it.velocity)
                            it.velocity.div(VELOCITY_SAMPLE_SECONDS)
                            if (aheadValue is Quaternionf) {
                                rotationVector(targetQuat, aheadValue, tempVector)
                                rejectLoopWrap(tempVector)
                                it.velocity.sub(tempVector.div(VELOCITY_SAMPLE_SECONDS))
                            }
                        }
                    }
                }
                is AnimationChannelItem.TranslationItem -> {
                    val targetVec = targetValue as Vector3f
                    InertializationSlot(InertializationKind.TRANSLATION, i).also {
                        it.offset.set((sourceValue as? Vector3f) ?: ZERO).sub(targetVec)
                        if (sourceValue is Vector3f && earlierValue is Vector3f) {
                            it.velocity.set(sourceValue).sub(earlierValue).div(VELOCITY_SAMPLE_SECONDS)
                            if (aheadValue is Vector3f) {
                                it.velocity.sub(tempVector.set(aheadValue).sub(targetVec).div(VELOCITY_SAMPLE_SECONDS))
                            }
                            rejectTranslationWrap(it.velocity)
                        }
                    }
                }
                is AnimationChannelItem.ScaleItem -> {
                    InertializationSlot(InertializationKind.SCALE, i).also {
                        val source = sourceValue as? Vector3f ?: ONE
                        val target = targetValue as Vector3f
                        it.offset.set(source.x / target.x - 1f, source.y / target.y - 1f, source.z / target.z - 1f)
                    }
                }
                else -> InertializationSlot(
                    kind = InertializationKind.OTHER,
                    targetIndex = i,
                    sourceValue = sourceValue?.let(::copyValueOf),
                )
            }
            targetSlots.add(slot)
        }

        val sourceOnly = ArrayList<InertializationSlot>()
        for (i in sourceChannels.indices) {
            if (i in matchedSource) continue
            val channel = sourceChannels[i]
            val value = sourcePending.pendingValues[i]
            val slot = when (channel) {
                is AnimationChannelItem.RotationItem -> {
                    val sourceQuat = value as Quaternionf
                    InertializationSlot(
                        InertializationKind.ROTATION, -1,
                        scratch = Quaternionf(), apply = applyAction(channel),
                    ).also {
                        rotationVector(IDENTITY, sourceQuat, it.offset)
                        val earlier = earlierValueOf(earlierPending, i)
                        if (earlier is Quaternionf) {
                            rotationVector(earlier, sourceQuat, it.velocity)
                            rejectLoopWrap(it.velocity)
                            it.velocity.div(VELOCITY_SAMPLE_SECONDS)
                        }
                    }
                }
                is AnimationChannelItem.TranslationItem -> {
                    val sourceVec = value as Vector3f
                    InertializationSlot(
                        InertializationKind.TRANSLATION, -1,
                        scratch = Vector3f(), apply = applyAction(channel),
                    ).also {
                        it.offset.set(sourceVec)
                        val earlier = earlierValueOf(earlierPending, i)
                        if (earlier is Vector3f) {
                            it.velocity.set(sourceVec).sub(earlier).div(VELOCITY_SAMPLE_SECONDS)
                            rejectTranslationWrap(it.velocity)
                        }
                    }
                }
                is AnimationChannelItem.ScaleItem -> InertializationSlot(
                    InertializationKind.SCALE, -1,
                    scratch = Vector3f(), apply = applyAction(channel),
                ).also {
                    val v = value as Vector3f
                    it.offset.set(v.x - 1f, v.y - 1f, v.z - 1f)
                }
                else -> InertializationSlot(
                    InertializationKind.OTHER, -1,
                    scratch = copyValueOf(value), apply = applyAction(channel),
                    sourceValue = copyValueOf(value),
                )
            }
            sourceOnly.add(slot)
        }

        return CapturedPose(targetSlots, sourceOnly)
    }

    /**
     * Re-samples the outgoing clip one sample earlier so the offset can start with the outgoing motion's velocity.
     * Only [SimpleAnimationState] can seek; anything else transitions without inherited velocity.
     */
    private fun sampleSourceEarlier(sourceState: AnimationState, context: AnimationContext): AnimationItemPendingValuesImpl? {
        val simple = sourceState as? SimpleAnimationState ?: return null
        if (!simple.playing) return null
        val time = simple.getTime()
        simple.seek(time - VELOCITY_SAMPLE_SECONDS)
        val sampled = sourceInstance.update(context, sourceState) as AnimationItemPendingValuesImpl
        simple.seek(time)
        return sampled
    }

    /** Samples the incoming clip one step ahead; its own velocity is subtracted so the offset carries only the change. */
    private fun sampleTargetAhead(targetState: AnimationState, context: AnimationContext): AnimationItemPendingValuesImpl? {
        val simple = targetState as? SimpleAnimationState ?: return null
        val time = simple.getTime()
        simple.seek(time + VELOCITY_SAMPLE_SECONDS)
        val sampled = targetInstance.update(context, targetState) as AnimationItemPendingValuesImpl
        simple.seek(time)
        return sampled
    }

    private fun earlierValueOf(pending: AnimationItemPendingValuesImpl?, index: Int): Any? =
        pending?.pendingValues?.get(index)

    /** A jump that large within one sample is a loop wrap (last frame -> first frame), not motion. */
    private fun rejectLoopWrap(velocity: Vector3f) {
        if (velocity.length() > MAX_SOURCE_ROTATION_STEP) velocity.set(0f)
    }

    /** Same guard for translations, in model units per sample; skeletal motion stays well below it. */
    private fun rejectTranslationWrap(velocity: Vector3f) {
        if (velocity.length() * VELOCITY_SAMPLE_SECONDS > MAX_SOURCE_TRANSLATION_STEP) velocity.set(0f)
    }

    private fun decayVector(slot: InertializationSlot, time: Float, dest: Vector3f) {
        val envelope = exp(-omega * time)
        val offsetScale = (1f + omega * time) * envelope
        val velocityScale = time * envelope
        dest.set(slot.offset).mul(offsetScale).fma(velocityScale, slot.velocity)
    }

    private fun slotKey(channel: AnimationChannelItem<*, *, *>) =
        Pair(channel.targetNodeIndex ?: -1, channel.javaClass)

    @Suppress("UNCHECKED_CAST")
    private fun applyAction(channel: AnimationChannelItem<*, *, *>): (ModelInstanceImpl, Any) -> Unit {
        val typed = channel as AnimationChannelItem<Any, Any, Any>
        return { instance, value -> typed.apply(instance, value) }
    }

    companion object {
        /** Time (in half-lives) after which the offset is below 1/1000 of its initial value and is dropped. */
        private const val SETTLE_HALF_LIVES = 5f

        /** Outgoing velocity is measured over this window; two frames at 20 TPS would be too coarse. */
        private const val VELOCITY_SAMPLE_SECONDS = 1f / 40f

        /** Anything above this angular step inside [VELOCITY_SAMPLE_SECONDS] is treated as a loop wrap. */
        private const val MAX_SOURCE_ROTATION_STEP = 0.9f

        /** Same guard for translations, in model units per sample; skeletal motion stays well below it. */
        private const val MAX_SOURCE_TRANSLATION_STEP = 2f

        private const val MAX_ROTATION_VECTOR = PI.toFloat()

        private val IDENTITY = Quaternionf()
        private val ZERO = Vector3f()
        private val ONE = Vector3f(1f, 1f, 1f)

        private val tempVector = Vector3f()
        private val tempAxis = Vector3f()
        private val tempQuat = Quaternionf()

        private fun rotationVector(from: Quaternionf, to: Quaternionf, dest: Vector3f) {
            tempQuat.set(from).conjugate().mul(to).normalize()
            if (tempQuat.w < 0f) tempQuat.set(-tempQuat.x, -tempQuat.y, -tempQuat.z, -tempQuat.w)
            val w = tempQuat.w.coerceIn(-1f, 1f)
            val angle = 2f * acos(w)
            val sinHalf = sqrt(max(0f, 1f - w * w))
            if (sinHalf < 1e-5f || angle < 1e-6f) {
                dest.set(0f)
            } else {
                dest.set(tempQuat.x / sinHalf * angle, tempQuat.y / sinHalf * angle, tempQuat.z / sinHalf * angle)
            }
        }

        private fun copyValue(dest: Any, source: Any) {
            when {
                dest is Quaternionf && source is Quaternionf -> dest.set(source)
                dest is Vector3f && source is Vector3f -> dest.set(source)
                dest is MutableFloat && source is MutableFloat -> dest.value = source.value
            }
        }

        /** Fresh copy for values that must outlive the outgoing clip's pending array. */
        private fun copyValueOf(value: Any): Any = when (value) {
            is Quaternionf -> Quaternionf(value)
            is Vector3f -> Vector3f(value)
            is MutableFloat -> MutableFloat(value.value)
            else -> value
        }
    }
}
