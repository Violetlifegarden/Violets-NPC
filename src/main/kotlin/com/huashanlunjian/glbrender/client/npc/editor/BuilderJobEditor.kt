package com.huashanlunjian.glbrender.client.npc.editor

import com.huashanlunjian.glbrender.client.ui.kit.FormBuilder
import com.huashanlunjian.glbrender.npc.GlbNpcAdvanced
import com.huashanlunjian.glbrender.npc.builder.BuilderConfig

internal object BuilderJobEditor : RoleJobEditorSection {
    override fun build(form: FormBuilder, advanced: GlbNpcAdvanced, commit: () -> Unit, rebuild: () -> Unit) {
        var config = BuilderConfig.fromTag(advanced.jobConfig)
        fun save(next: BuilderConfig) {
            config = next
            advanced.jobConfig = next.toTag()
            commit()
        }

        val blueprint = form.textField(110, 59, 294, config.blueprint, maxLength = BuilderConfig.MAX_ID) {
            save(config.copy(blueprint = it))
        }
        blueprint.setEditable(!config.enabled)
        form.label(16, 35, "Construction")
        form.button(110, 30, 96, if (config.enabled) "Pause" else "Start / Resume") {
            blueprint.commitIfDirty()
            save(config.copy(enabled = !config.enabled))
            rebuild()
        }
        form.label(222, 35, "Travel")
        form.cycle(286, 30, 118, arrayOf("Walk only", "Can fly"), if (config.flying) 1 else 0) {
            save(config.copy(flying = it == 1))
        }

        form.label(16, 64, "Blueprint ID")
        form.label(16, 88, "Site offset from marker (world X / Y / Z)")
        for ((i, value) in listOf(config.offsetX, config.offsetY, config.offsetZ).withIndex()) {
            form.intStepper(16 + 132 * i, 102, 124, value, 1, -BuilderConfig.RANGE, BuilderConfig.RANGE) {
                save(when (i) {
                    0 -> config.copy(offsetX = it)
                    1 -> config.copy(offsetY = it)
                    else -> config.copy(offsetZ = it)
                })
            }.active = !config.enabled
        }
        form.button(16, 130, 190, "Start new site here", active = !config.enabled) {
            blueprint.commitIfDirty()
            save(config.copy(enabled = true, siteRevision = config.siteRevision + 1))
            rebuild()
        }
        form.hint(16, 162, "First start marks the NPC's position. Resume keeps that marker.")
        form.hint(16, 176, "Right-click the robot to see progress or a blocked position.")
    }
}
