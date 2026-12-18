package com.huashanlunjian.glbrender.npc.component

import com.huashanlunjian.glbrender.npc.GlbNpc
import com.huashanlunjian.glbrender.npc.ai.NpcGoalRegistrar
import com.huashanlunjian.glbrender.npc.data.NpcDataDomain
import net.minecraft.core.HolderLookup
import net.minecraft.nbt.CompoundTag
import net.minecraft.world.InteractionHand
import net.minecraft.world.InteractionResult
import net.minecraft.world.damagesource.DamageSource
import net.minecraft.world.entity.Entity
import net.minecraft.world.entity.LivingEntity
import net.minecraft.world.entity.player.Player

/**
 * Modular capability unit attached to a [GlbNpc].
 *
 * Each component owns one cohesive gameplay domain (movement, combat, lifecycle, faction, dialogue/voice,
 * interaction, or future extensions like shops/quests), registers its own AI goals, and reacts to lifecycle hooks
 * without bloating `GlbNpc`.
 */
interface NpcComponent {
    /** Stable identifier for logging/debugging and lookup. */
    val id: String

    /** Registers AI goals and target goals on the server. */
    fun registerGoals(npc: GlbNpc, registrar: NpcGoalRegistrar) {}

    /**
     * Pushes synced config onto vanilla attributes/navigation (server-only).
     * [domain] is null during initial first-tick sync (apply everything) or names the single changed domain.
     */
    fun onSyncConfig(npc: GlbNpc, domain: NpcDataDomain?) {}

    fun onServerTick(npc: GlbNpc) {}
    fun onClientTick(npc: GlbNpc) {}
    fun onAiStep(npc: GlbNpc) {}

    /** Transforms incoming damage amount before vanilla armor/hurt handling (server-only). */
    fun onBeforeHurt(npc: GlbNpc, source: DamageSource, amount: Float): Float = amount

    /** Runs after vanilla `super.hurt` succeeds (server-only). */
    fun onAfterHurt(npc: GlbNpc, source: DamageSource, amount: Float) {}

    /** Return false to block a melee hit against [target] (e.g. same-faction friendly fire). */
    fun canDamageTarget(npc: GlbNpc, target: Entity): Boolean = true

    /** Runs after a successful melee hit against a living [target]. */
    fun onAttackHit(npc: GlbNpc, target: LivingEntity) {}

    /** Runs when the NPC is credited with killing [victim]. */
    fun onKilledOther(npc: GlbNpc, victim: LivingEntity) {}

    /** Runs on the server during `die`, after `controls.release()` and script `death` listeners. */
    fun onDie(npc: GlbNpc, source: DamageSource) {}

    /** Handles player interaction; return non-null to short-circuit subsequent components. */
    fun onInteract(npc: GlbNpc, player: Player, hand: InteractionHand): InteractionResult? = null

    fun save(npc: GlbNpc, tag: CompoundTag, registries: HolderLookup.Provider) {}
    fun load(npc: GlbNpc, tag: CompoundTag, registries: HolderLookup.Provider) {}
}

/**
 * Ordered container managing all [NpcComponent] instances mounted on a single [GlbNpc].
 */
class NpcComponentHost(
    private val npc: GlbNpc,
    initial: List<NpcComponent>,
) {
    private val list = ArrayList<NpcComponent>(initial)
    private var goalsRegistered = false
    private var goalRegistrar: NpcGoalRegistrar? = null

    val all: List<NpcComponent> get() = list

    /**
     * Mounts an additional component dynamically. If server goals are already registered, the new component's
     * goals and initial config sync run immediately.
     */
    fun add(component: NpcComponent) {
        require(list.none { it.id == component.id }) { "Duplicate NpcComponent id: ${component.id}" }
        list += component
        if (goalsRegistered) {
            goalRegistrar?.let { component.registerGoals(npc, it) }
            if (!npc.level().isClientSide) {
                component.onSyncConfig(npc, null)
            }
        }
    }

    fun byId(id: String): NpcComponent? = list.firstOrNull { it.id == id }

    inline fun <reified T : NpcComponent> get(): T? = all.firstOrNull { it is T } as? T

    fun registerGoals(registrar: NpcGoalRegistrar) {
        goalRegistrar = registrar
        goalsRegistered = true
        for (component in list) {
            component.registerGoals(npc, registrar)
        }
    }

    fun syncConfig(domain: NpcDataDomain?) {
        for (component in list) {
            component.onSyncConfig(npc, domain)
        }
    }

    fun onServerTick() {
        for (component in list) component.onServerTick(npc)
    }

    fun onClientTick() {
        for (component in list) component.onClientTick(npc)
    }

    fun onAiStep() {
        for (component in list) component.onAiStep(npc)
    }

    fun filterIncomingDamage(source: DamageSource, amount: Float): Float {
        var scaled = amount
        for (component in list) {
            scaled = component.onBeforeHurt(npc, source, scaled)
        }
        return scaled
    }

    fun onAfterHurt(source: DamageSource, amount: Float) {
        for (component in list) component.onAfterHurt(npc, source, amount)
    }

    fun canDamageTarget(target: Entity): Boolean =
        list.all { it.canDamageTarget(npc, target) }

    fun onAttackHit(target: LivingEntity) {
        for (component in list) component.onAttackHit(npc, target)
    }

    fun onKilledOther(victim: LivingEntity) {
        for (component in list) component.onKilledOther(npc, victim)
    }

    fun onDie(source: DamageSource) {
        for (component in list) component.onDie(npc, source)
    }

    fun onInteract(player: Player, hand: InteractionHand): InteractionResult? {
        for (component in list) {
            component.onInteract(npc, player, hand)?.let { return it }
        }
        return null
    }

    fun save(tag: CompoundTag, registries: HolderLookup.Provider) {
        for (component in list) component.save(npc, tag, registries)
    }

    fun load(tag: CompoundTag, registries: HolderLookup.Provider) {
        for (component in list) component.load(npc, tag, registries)
    }
}
