package com.huashanlunjian.glbrender.client.npc.editor

import com.huashanlunjian.glbrender.client.ui.kit.FormBuilder
import com.huashanlunjian.glbrender.client.ui.kit.PanelScreen
import com.huashanlunjian.glbrender.client.ui.kit.UiTheme
import com.huashanlunjian.glbrender.npc.GlbNpcAdvanced
import com.huashanlunjian.glbrender.npc.rolejob.FollowerConfig
import com.huashanlunjian.glbrender.npc.rolejob.FollowerRole
import com.huashanlunjian.glbrender.npc.rolejob.HealerConfig
import com.huashanlunjian.glbrender.npc.rolejob.HealerJob
import com.huashanlunjian.glbrender.npc.rolejob.HealerTargetMode
import com.huashanlunjian.glbrender.npc.rolejob.JobIds
import com.huashanlunjian.glbrender.npc.rolejob.NpcJobRegistry
import com.huashanlunjian.glbrender.npc.rolejob.NpcRoleRegistry
import com.huashanlunjian.glbrender.npc.rolejob.RoleIds

/**
 * Pluggable editor section builder for one registered Role or Job id.
 *
 * New Roles (`Trader`, `VillagerTrader`, `Transporter`) and Jobs (`Guard`, `Spawner`, `ItemGiver`, etc.)
 * register their own form layout into [RoleJobEditorRegistry] without editing [GlbRoleJobSubScreen] or [GlbAdvancedTab].
 */
fun interface RoleJobEditorSection {
    fun build(form: FormBuilder, advanced: GlbNpcAdvanced, commit: () -> Unit, rebuild: () -> Unit)
}

object RoleJobEditorRegistry {
    private val roleEditors = LinkedHashMap<String, RoleJobEditorSection>()
    private val jobEditors = LinkedHashMap<String, RoleJobEditorSection>()

    init {
        registerBuiltins()
    }

    fun registerBuiltins() {
        registerRoleEditor(RoleIds.FOLLOWER, FollowerRoleEditor)
        registerJobEditor(JobIds.HEALER, HealerJobEditor)
        registerJobEditor(JobIds.BUILDER, BuilderJobEditor)
    }

    fun registerRoleEditor(roleId: String, section: RoleJobEditorSection) {
        roleEditors[roleId] = section
    }

    fun registerJobEditor(jobId: String, section: RoleJobEditorSection) {
        jobEditors[jobId] = section
    }

    fun roleEditorFor(roleId: String): RoleJobEditorSection? = roleEditors[roleId]

    fun jobEditorFor(jobId: String): RoleJobEditorSection? = jobEditors[jobId]

    fun registeredRoleEditorIds(): Set<String> = roleEditors.keys.toSet()

    fun registeredJobEditorIds(): Set<String> = jobEditors.keys.toSet()
}

/**
 * Unified Phase 5 editor sub-screen hosting whichever Role or Job is currently selected on [GlbNpcAdvanced].
 */
class GlbRoleJobSubScreen(
    private val isRole: Boolean,
    private val advanced: GlbNpcAdvanced,
    private val onCommit: () -> Unit,
    onNavigateBack: () -> Unit,
) : PanelScreen(resolveTitle(isRole, advanced), UiTheme.SUB_PANEL_W, UiTheme.SUB_PANEL_H, onNavigateBack) {

    override fun buildContent() {
        val section = if (isRole) {
            RoleJobEditorRegistry.roleEditorFor(advanced.roleId)
        } else {
            RoleJobEditorRegistry.jobEditorFor(advanced.jobId)
        }
        if (section == null) {
            hint(20, 44, "No editable settings for the selected ${if (isRole) "role" else "job"}.")
            return
        }
        section.build(form, advanced, onCommit) { rebuildWidgets() }
    }

    private companion object {
        fun resolveTitle(isRole: Boolean, advanced: GlbNpcAdvanced): String = if (isRole) {
            "Role: ${NpcRoleRegistry.resolve(advanced.roleId).displayName}"
        } else {
            "Job: ${NpcJobRegistry.resolve(advanced.jobId).displayName}"
        }
    }
}

private object FollowerRoleEditor : RoleJobEditorSection {
    override fun build(form: FormBuilder, advanced: GlbNpcAdvanced, commit: () -> Unit, rebuild: () -> Unit) {
        var cfg = FollowerRole.readConfig(advanced.roleConfig)
        fun save(next: FollowerConfig) {
            cfg = next.coerced()
            advanced.roleConfig = FollowerRole.writeConfig(cfg)
            commit()
        }

        var y = 30
        form.label(16, y + 5, "Hire item")
        form.textField(96, y, 160, cfg.hireItemId, maxLength = FollowerConfig.MAX_ID_LEN) {
            save(cfg.copy(hireItemId = it))
        }
        form.label(268, y + 5, "Cost")
        form.intStepper(312, y, 90, cfg.hireCost, 1, 0, FollowerConfig.MAX_HIRE_COST) {
            save(cfg.copy(hireCost = it))
        }
        y += 24

        form.label(16, y + 5, "Minutes")
        form.intStepper(
            96,
            y,
            96,
            cfg.hireDurationMinutes,
            5,
            FollowerConfig.MIN_DURATION_MINUTES,
            FollowerConfig.MAX_DURATION_MINUTES,
        ) { save(cfg.copy(hireDurationMinutes = it)) }
        form.label(210, y + 5, "Infinite")
        form.toggle(312, y, 90, cfg.infiniteDuration) { save(cfg.copy(infiniteDuration = it)) }
        y += 24

        form.label(16, y + 5, "Defend owner")
        form.toggle(96, y, 96, cfg.defendOwner) { save(cfg.copy(defendOwner = it)) }
        form.label(210, y + 5, "Teleport dist")
        form.intStepper(312, y, 90, cfg.teleportRange, 2, 0, FollowerConfig.MAX_TELEPORT_RANGE) {
            save(cfg.copy(teleportRange = it))
        }
        y += 24

        form.label(16, y + 5, "Max followers")
        form.intStepper(96, y, 96, cfg.maxFollowersPerPlayer, 1, 1, FollowerConfig.MAX_FOLLOWERS_CAP) {
            save(cfg.copy(maxFollowersPerPlayer = it))
        }
        form.hint(210, y + 5, "Cost 0 = free hire")
        y += 26

        form.label(16, y + 5, "Hire msg")
        form.textField(96, y, 306, cfg.hireMessage, maxLength = FollowerConfig.MAX_MSG_LEN) {
            save(cfg.copy(hireMessage = it))
        }
        y += 22
        form.label(16, y + 5, "Limit msg")
        form.textField(96, y, 306, cfg.limitMessage, maxLength = FollowerConfig.MAX_MSG_LEN) {
            save(cfg.copy(limitMessage = it))
        }
        y += 22
        form.label(16, y + 5, "Farewell")
        form.textField(96, y, 306, cfg.farewellMessage, maxLength = FollowerConfig.MAX_MSG_LEN) {
            save(cfg.copy(farewellMessage = it))
        }
    }
}

private object HealerJobEditor : RoleJobEditorSection {
    override fun build(form: FormBuilder, advanced: GlbNpcAdvanced, commit: () -> Unit, rebuild: () -> Unit) {
        var cfg = HealerJob.readConfig(advanced.jobConfig)
        fun save(next: HealerConfig) {
            cfg = next.coerced()
            advanced.jobConfig = HealerJob.writeConfig(cfg)
            commit()
        }

        var y = 30
        form.label(16, y + 5, "Range")
        form.intStepper(110, y, 94, cfg.range, 1, HealerConfig.MIN_RANGE, HealerConfig.MAX_RANGE) {
            save(cfg.copy(range = it))
        }
        form.label(220, y + 5, "Interval (t)")
        form.intStepper(
            310,
            y,
            92,
            cfg.intervalTicks,
            20,
            HealerConfig.MIN_INTERVAL_TICKS,
            HealerConfig.MAX_INTERVAL_TICKS,
        ) { save(cfg.copy(intervalTicks = it)) }
        y += 24

        form.label(16, y + 5, "Targets")
        form.cycle(110, y, 94, HealerTargetMode.DISPLAY_NAMES, cfg.targetMode) {
            save(cfg.copy(targetMode = it))
        }
        form.label(220, y + 5, "Direct heal")
        form.floatStepper(310, y, 92, cfg.healAmount, 1f, 0f, HealerConfig.MAX_HEAL_AMOUNT, 1) {
            save(cfg.copy(healAmount = it))
        }
        y += 24

        val effectOptions = HealerConfig.EDITOR_EFFECT_OPTIONS
        val effectLabels = effectOptions.map { if (it.isEmpty()) "None" else it.removePrefix("minecraft:") }.toTypedArray()
        val effectIndex = effectOptions.indexOf(cfg.effectId).let { if (it >= 0) it else effectOptions.lastIndex }

        form.label(16, y + 5, "Effect preset")
        form.cycle(110, y, 130, effectLabels, effectIndex) { idx ->
            save(cfg.copy(effectId = effectOptions[idx]))
            rebuild()
        }
        form.label(248, y + 5, "Amp")
        form.intStepper(310, y, 92, cfg.amplifier, 1, 0, HealerConfig.MAX_AMPLIFIER) {
            save(cfg.copy(amplifier = it))
        }
        y += 24

        form.label(16, y + 5, "Effect ID")
        form.textField(110, y, 180, cfg.effectId, maxLength = HealerConfig.MAX_ID_LEN) {
            save(cfg.copy(effectId = it))
        }
        form.label(298, y + 5, "Sec")
        form.intStepper(
            330,
            y,
            72,
            cfg.durationSeconds,
            1,
            HealerConfig.MIN_DURATION_SECONDS,
            HealerConfig.MAX_DURATION_SECONDS,
        ) { save(cfg.copy(durationSeconds = it)) }

        form.hint(16, y + 36, "Allies affects owner, same-faction NPCs, and non-rival players.")
        form.hint(16, y + 48, "Uses MC 1.21.1 BuiltInRegistries.MOB_EFFECT Holder lookup.")
    }
}
