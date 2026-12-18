package com.huashanlunjian.glbrender.render.entity

import com.huashanlunjian.glbrender.render.engine.ModelRenderRequest
import top.fifthlight.blazerod.gl.GlbOverlay
import top.fifthlight.blazerod.model.RgbaColor
import top.fifthlight.blazerod.render.api.resource.MaterialMode

/**
 * Final, immutable appearance parameters for one submitted entity in one frame.
 *
 * Produced by a consumer adapter and then passed through the [VisualModifier] chain, so a modifier
 * can only change "how it looks", never the geometry or the pose.
 */
data class EntityAppearance(
    /**
     * `false` suppresses the body draw *and* every attachment for this entity this frame.
     * Note the three distinct visibility states are the caller's job:
     * a scene-staged actor (`config.visible = false`) must not reach the renderer at all, and
     * vanilla potion invisibility keeps the name tag while hiding the model.
     */
    val visible: Boolean = true,
    val tint: RgbaColor = ModelRenderRequest.WHITE_TINT,
    val materialMode: Int = MaterialMode.DEFAULT,
    /** Minecraft `packedLight`, or FULL_BRIGHT for self-illuminated models. */
    val light: Int = 0,
    /** Minecraft overlay atlas value: the red damage tint. */
    val overlay: Int = GlbOverlay.NO_OVERLAY,
    val depthTest: Boolean = true,
)

/**
 * Composable appearance transform (hit flash, scripted tint, glow, future stealth/highlight).
 *
 * Implementations must be pure: same inputs -> same output, no side effects, no allocation-heavy work
 * beyond what a chain of a few value remaps costs. Applied in registration order by
 * [VisualModifiers.stack].
 */
fun interface VisualModifier<T> {
    fun apply(entity: T, appearance: EntityAppearance): EntityAppearance
}

/** Factories for chainable [VisualModifier]s. */
object VisualModifiers {
    /** Identity modifier, used as the default so call sites never branch on "is there a modifier". */
    fun <T> none(): VisualModifier<T> = VisualModifier { _, appearance -> appearance }

    /** Applies [modifiers] left to right; an empty list is the identity. */
    fun <T> stack(vararg modifiers: VisualModifier<T>): VisualModifier<T> = stack(modifiers.toList())

    /** Applies [modifiers] in list order; an empty list is the identity. */
    fun <T> stack(modifiers: List<VisualModifier<T>>): VisualModifier<T> {
        if (modifiers.isEmpty()) return none()
        if (modifiers.size == 1) return modifiers[0]
        return VisualModifier { entity, appearance ->
            var out = appearance
            for (modifier in modifiers) {
                out = modifier.apply(entity, out)
            }
            out
        }
    }
}
