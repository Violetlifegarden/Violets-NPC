package com.huashanlunjian.glbrender.client.npc.editor

import com.huashanlunjian.glbrender.npc.rolejob.NpcJobRegistry
import com.huashanlunjian.glbrender.npc.rolejob.NpcRoleRegistry

/**
 * Advanced tab — the CustomNPC `GuiNpcAdvanced` surface: live pluggable Role/Job selectors backed by
 * [NpcRoleRegistry] and [NpcJobRegistry], plus two-column sub-screen launchers for Lines, Factions, Dialogs,
 * Sounds, Linked NPC, Script, Marks, and Script Console.
 */
class GlbAdvancedTab(ctx: GlbEditorContext) : GlbEditorTab(ctx) {
    override val title = "Advanced"

    override fun build() {
        val roles = NpcRoleRegistry.all()
        val roleLabels = roles.map { it.displayName }.toTypedArray()
        val roleIndex = roles.indexOfFirst { it.id == ctx.advanced.roleId }.coerceAtLeast(0)
        val initialRole = roles.getOrNull(roleIndex)

        val jobs = NpcJobRegistry.all()
        val jobLabels = jobs.map { it.displayName }.toTypedArray()
        val jobIndex = jobs.indexOfFirst { it.id == ctx.advanced.jobId }.coerceAtLeast(0)
        val initialJob = jobs.getOrNull(jobIndex)

        var y = 8
        label(5, y + 5, "Role")
        val roleEditButton = form.button(
            245,
            y,
            52,
            "Edit",
            active = initialRole?.hasEditor == true,
        ) { ctx.openAdvancedSub(GlbEditorContext.ADVANCED_ROLE) }
        form.cycle(85, y, 155, roleLabels, roleIndex) { idx ->
            val selected = roles.getOrNull(idx) ?: return@cycle
            if (ctx.advanced.roleId != selected.id) {
                ctx.advanced.roleId = selected.id
                ctx.advanced.roleConfig = selected.defaultConfig()
                ctx.applyAdvanced()
            }
            roleEditButton.active = selected.hasEditor
        }
        y += 22

        label(5, y + 5, "Job")
        val jobEditButton = form.button(
            245,
            y,
            52,
            "Edit",
            active = initialJob?.hasEditor == true,
        ) { ctx.openAdvancedSub(GlbEditorContext.ADVANCED_JOB) }
        form.cycle(85, y, 155, jobLabels, jobIndex) { idx ->
            val selected = jobs.getOrNull(idx) ?: return@cycle
            if (ctx.advanced.jobId != selected.id) {
                ctx.advanced.jobId = selected.id
                ctx.advanced.jobConfig = selected.defaultConfig()
                ctx.applyAdvanced()
            }
            jobEditButton.active = selected.hasEditor
        }
        y += 22

        button(15, y, 190, "Lines") { ctx.openAdvancedSub(GlbEditorContext.ADVANCED_LINES) }
        button(208, y, 190, "Factions") { ctx.openAdvancedSub(GlbEditorContext.ADVANCED_FACTION) }
        y += 22
        button(15, y, 190, "Dialogs") { ctx.openAdvancedSub(GlbEditorContext.ADVANCED_DIALOGS) }
        button(208, y, 190, "Sounds") { ctx.openAdvancedSub(GlbEditorContext.ADVANCED_SOUNDS) }
        y += 22
        stubButton(15, y, 190, "Day/Night")
        button(208, y, 190, "Linked NPC") { ctx.openAdvancedSub(GlbEditorContext.ADVANCED_LINKED) }
        y += 22
        button(15, y, 190, "Script (JS / Python)") { ctx.openScriptSub() }
        button(208, y, 190, "Marks") { ctx.openAdvancedSub(GlbEditorContext.ADVANCED_MARKS) }
        y += 22
        button(15, y, 190, "Script Console") { ctx.openScriptConsole() }
    }
}
