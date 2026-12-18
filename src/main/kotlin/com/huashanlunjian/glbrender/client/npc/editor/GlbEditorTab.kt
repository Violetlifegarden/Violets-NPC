package com.huashanlunjian.glbrender.client.npc.editor

import com.huashanlunjian.glbrender.client.ui.kit.FormBuilder
import com.huashanlunjian.glbrender.client.ui.kit.UiTheme
import net.minecraft.client.gui.components.AbstractWidget

/**
 * Base class for one pluggable NPC editor tab (Display / Stats / AI / Inventory / Advanced / Global or extension).
 *
 * Delegates all control construction to [FormBuilder] bound to `(guiLeft, guiTop)` supplied by [rebuild]. Functional
 * helpers are split cleanly across [configForm], [statsForm], and [aiForm] so each mutating control commits its owning
 * payload block without duplicating widget boilerplate.
 */
abstract class GlbEditorTab(protected val ctx: GlbEditorContext) {
    abstract val title: String

    protected var guiLeft = 0
    protected var guiTop = 0

    private val _widgets = ArrayList<AbstractWidget>()
    private val _labels = ArrayList<GlbLabel>()

    val widgets: List<AbstractWidget> get() = _widgets
    val labels: List<GlbLabel> get() = _labels

    /** Raw form builder relative to `(guiLeft, guiTop)` with no automatic commit hook. */
    protected val form: FormBuilder = FormBuilder(
        fontProvider = { ctx.font() },
        originX = { guiLeft },
        originY = { guiTop },
        addWidget = { _widgets.add(it) },
        addLabel = { _labels.add(it) },
    )

    /** Form views wired to commit the corresponding NPC data section after each change. */
    protected val configForm: FormBuilder = form.withAutoCommit { ctx.applyConfig() }
    protected val statsForm: FormBuilder = form.withAutoCommit { ctx.applyStats() }
    protected val aiForm: FormBuilder = form.withAutoCommit { ctx.applyAi() }

    protected abstract fun build()

    fun rebuild(guiLeft: Int, guiTop: Int) {
        this.guiLeft = guiLeft
        this.guiTop = guiTop
        _widgets.clear()
        _labels.clear()
        build()
    }

    fun setVisible(visible: Boolean) {
        _widgets.forEach { it.visible = visible }
    }

    protected fun label(x: Int, y: Int, text: String, color: Int = COLOR_LABEL) = form.label(x, y, text, color)

    // --- functional config controls ---

    protected fun stepper(
        x: Int,
        y: Int,
        w: Int,
        initial: Float,
        step: Float,
        min: Float,
        max: Float,
        decimals: Int,
        assign: (Float) -> Unit,
    ) {
        configForm.floatStepper(x, y, w, initial, step, min, max, decimals, assign)
    }

    protected fun toggle(x: Int, y: Int, w: Int, initial: Boolean, assign: (Boolean) -> Unit) {
        configForm.toggle(x, y, w, initial, assign)
    }

    /** Editable text field that commits on Enter and on blur (with dirty-value deduplication). */
    protected fun textField(x: Int, y: Int, w: Int, initial: String, assign: (String) -> Unit) {
        configForm.textField(x, y, w, initial, commitOnBlur = true, assign = assign)
    }

    protected fun modelCycle(x: Int, y: Int, w: Int) {
        val options = ctx.modelIds.toTypedArray()
        val initial = options.indexOf(ctx.currentModelId()).coerceAtLeast(0)
        form.cycle(x, y, w, options, initial) { index ->
            options.getOrNull(index)?.let(ctx::applyModel)
        }
    }

    protected fun cycleOption(x: Int, y: Int, w: Int, options: Array<String>, initial: Int, assign: (Int) -> Unit) {
        configForm.cycle(x, y, w, options, initial, assign)
    }

    protected fun clipCycle(x: Int, y: Int, w: Int) {
        configForm.clipCycle(x, y, w, { ctx.clipNames() }, { ctx.clip }) { name ->
            ctx.clip = name
        }
    }

    protected fun button(x: Int, y: Int, w: Int, text: String, onPress: () -> Unit) {
        form.button(x, y, w, text, onPress = onPress)
    }

    // --- functional Stats controls ---

    protected fun statsStepper(x: Int, y: Int, w: Int, initial: Int, step: Int, min: Int, max: Int, assign: (Int) -> Unit) {
        statsForm.intStepper(x, y, w, initial, step, min, max, assign)
    }

    protected fun statsStepperF(
        x: Int,
        y: Int,
        w: Int,
        initial: Float,
        step: Float,
        min: Float,
        max: Float,
        decimals: Int,
        assign: (Float) -> Unit,
    ) {
        statsForm.floatStepper(x, y, w, initial, step, min, max, decimals, assign)
    }

    protected fun statsToggle(x: Int, y: Int, w: Int, initial: Boolean, assign: (Boolean) -> Unit) {
        statsForm.toggle(x, y, w, initial, assign)
    }

    protected fun statsCycle(x: Int, y: Int, w: Int, options: Array<String>, initial: Int, assign: (Int) -> Unit) {
        statsForm.cycle(x, y, w, options, initial, assign)
    }

    // --- functional AI controls ---

    protected fun aiStepper(x: Int, y: Int, w: Int, initial: Int, step: Int, min: Int, max: Int, assign: (Int) -> Unit) {
        aiForm.intStepper(x, y, w, initial, step, min, max, assign)
    }

    protected fun aiToggle(x: Int, y: Int, w: Int, initial: Boolean, assign: (Boolean) -> Unit) {
        aiForm.toggle(x, y, w, initial, assign)
    }

    protected fun aiCycle(x: Int, y: Int, w: Int, options: Array<String>, initial: Int, assign: (Int) -> Unit) {
        aiForm.cycle(x, y, w, options, initial, assign)
    }

    // --- placeholder controls (CNPC buttons we do not implement) ---

    protected fun stubButton(x: Int, y: Int, w: Int, text: String) {
        form.stubButton(x, y, w, text)
    }

    protected fun stubField(x: Int, y: Int, w: Int, text: String = "") {
        form.stubField(x, y, w, text)
    }

    protected fun stubCycle(x: Int, y: Int, w: Int, vararg options: String) {
        form.stubCycle(x, y, w, *options)
    }

    protected fun stubYesNo(x: Int, y: Int, w: Int, initial: Boolean = true) {
        form.stubYesNo(x, y, w, initial)
    }

    protected fun stubStepper(x: Int, y: Int, w: Int, text: String) {
        form.stubStepper(x, y, w, text)
    }

    companion object {
        const val COLOR_LABEL = UiTheme.COLOR_LABEL

        const val SCALE_STEP = 0.05f
        const val SCALE_MIN = 0.01f
        const val SCALE_MAX = 16.0f
        const val YAW_STEP = 5.0f
        const val YAW_MIN = -360.0f
        const val YAW_MAX = 360.0f
        const val GROUND_STEP = 0.05f
        const val GROUND_MIN = -16.0f
        const val GROUND_MAX = 16.0f
        const val HEALTH_STEP = 1.0f
        const val HEALTH_MIN = 1.0f
        const val HEALTH_MAX = 512.0f
    }
}
