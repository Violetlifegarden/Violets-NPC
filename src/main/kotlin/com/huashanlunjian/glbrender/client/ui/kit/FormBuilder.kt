package com.huashanlunjian.glbrender.client.ui.kit

import com.huashanlunjian.glbrender.client.npc.editor.GlbClipCycleButton
import com.huashanlunjian.glbrender.client.npc.editor.GlbCommitField
import com.huashanlunjian.glbrender.client.npc.editor.GlbCycleButton
import com.huashanlunjian.glbrender.client.npc.editor.GlbLabel
import com.huashanlunjian.glbrender.client.npc.editor.GlbStepper
import com.huashanlunjian.glbrender.client.npc.editor.GlbToggleYesNo
import com.huashanlunjian.glbrender.client.ui.core.UiFormatters
import net.minecraft.client.gui.Font
import net.minecraft.client.gui.components.AbstractWidget
import net.minecraft.client.gui.components.Button
import net.minecraft.client.gui.components.EditBox
import net.minecraft.network.chat.Component

/**
 * Unified declarative form builder shared by editor tabs and sub-screens.
 *
 * All coordinates are relative to `(originX, originY)` supplied when the host tab/screen lays out its panel.
 * Use [withAutoCommit] to create a lightweight view whose mutating controls automatically invoke a shared commit
 * callback (e.g. `applyConfig`, `applyStats`, `applyAi`, `applyAdvanced`) without duplicating widget wrappers.
 */
class FormBuilder(
    private val fontProvider: () -> Font,
    private val originX: () -> Int,
    private val originY: () -> Int,
    private val addWidget: (AbstractWidget) -> Unit,
    private val addLabel: (GlbLabel) -> Unit,
    private val afterChange: (() -> Unit)? = null,
) {
    /** Returns a sibling builder sharing the same layout target whose changes invoke [onCommit] afterward. */
    fun withAutoCommit(onCommit: () -> Unit): FormBuilder =
        FormBuilder(fontProvider, originX, originY, addWidget, addLabel, onCommit)

    fun label(x: Int, y: Int, text: String, color: Int = UiTheme.COLOR_LABEL) {
        addLabel(GlbLabel(originX() + x, originY() + y, text, color))
    }

    fun hint(x: Int, y: Int, text: String) {
        label(x, y, text, UiTheme.COLOR_DIM)
    }

    fun floatStepper(
        x: Int,
        y: Int,
        w: Int,
        initial: Float,
        step: Float,
        min: Float,
        max: Float,
        decimals: Int,
        assign: (Float) -> Unit,
    ): GlbStepper = add(
        GlbStepper(
            originX() + x,
            originY() + y,
            w,
            initial,
            step,
            min,
            max,
            { UiFormatters.fixed(it, decimals) },
        ) { value ->
            assign(value)
            afterChange?.invoke()
        },
    )

    fun intStepper(
        x: Int,
        y: Int,
        w: Int,
        initial: Int,
        step: Int,
        min: Int,
        max: Int,
        assign: (Int) -> Unit,
    ): GlbStepper = add(
        GlbStepper(
            originX() + x,
            originY() + y,
            w,
            initial.toFloat(),
            step.toFloat(),
            min.toFloat(),
            max.toFloat(),
            { UiFormatters.fixed(it, 0) },
        ) { value ->
            assign(value.toInt())
            afterChange?.invoke()
        },
    )

    fun toggle(
        x: Int,
        y: Int,
        w: Int,
        initial: Boolean,
        assign: (Boolean) -> Unit,
    ): GlbToggleYesNo = add(
        GlbToggleYesNo(originX() + x, originY() + y, w, initial) { value ->
            assign(value)
            afterChange?.invoke()
        },
    )

    fun cycle(
        x: Int,
        y: Int,
        w: Int,
        options: Array<String>,
        initial: Int,
        assign: (Int) -> Unit,
    ): GlbCycleButton {
        val safeInitial = if (options.isEmpty()) 0 else initial.coerceIn(0, options.lastIndex)
        return add(
            GlbCycleButton(originX() + x, originY() + y, w, options, safeInitial) { index ->
                assign(index)
                afterChange?.invoke()
            },
        )
    }

    fun textField(
        x: Int,
        y: Int,
        w: Int,
        initial: String,
        maxLength: Int = GlbCommitField.MAX_LENGTH,
        commitOnBlur: Boolean = true,
        assign: (String) -> Unit,
    ): GlbCommitField = add(
        GlbCommitField(fontProvider(), originX() + x, originY() + y, w, initial, maxLength, commitOnBlur) { value ->
            assign(value)
            afterChange?.invoke()
        },
    )

    fun clipCycle(
        x: Int,
        y: Int,
        w: Int,
        options: () -> List<String>,
        current: () -> String,
        assign: (String) -> Unit,
    ): GlbClipCycleButton = add(
        GlbClipCycleButton(originX() + x, originY() + y, w, options, current) { name ->
            assign(name)
            afterChange?.invoke()
        },
    )

    fun button(
        x: Int,
        y: Int,
        w: Int,
        text: String,
        h: Int = 20,
        active: Boolean = true,
        onPress: () -> Unit,
    ): Button = add(
        Button.builder(Component.literal(text)) { onPress() }
            .bounds(originX() + x, originY() + y, w, h)
            .build()
            .also { it.active = active },
    )

    // --- non-functional CNPC placeholder controls ---

    fun stubButton(x: Int, y: Int, w: Int, text: String): Button =
        add(Button.builder(Component.literal(text)) {}.bounds(originX() + x, originY() + y, w, 20).build())

    fun stubField(x: Int, y: Int, w: Int, text: String = ""): EditBox {
        val box = EditBox(fontProvider(), originX() + x, originY() + y, w, 18, Component.literal(text))
        box.setEditable(false)
        box.value = text
        return add(box)
    }

    fun stubCycle(x: Int, y: Int, w: Int, vararg options: String): Button =
        stubButton(x, y, w, options.firstOrNull() ?: "")

    fun stubYesNo(x: Int, y: Int, w: Int, initial: Boolean = true): Button =
        stubButton(x, y, w, if (initial) "Yes" else "No")

    fun stubStepper(x: Int, y: Int, w: Int, text: String): Button =
        stubButton(x, y, w, "< $text >")

    fun <T : AbstractWidget> widget(widget: T): T = add(widget)

    private fun <T : AbstractWidget> add(widget: T): T {
        addWidget(widget)
        return widget
    }
}
