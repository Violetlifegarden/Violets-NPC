package com.huashanlunjian.glbrender.npc.rolejob

import com.huashanlunjian.glbrender.npc.GlbNpc
import com.huashanlunjian.glbrender.npc.behavior.BehaviorDescriptor
import com.huashanlunjian.glbrender.npc.behavior.BehaviorRegistry
import net.minecraft.core.HolderLookup
import net.minecraft.nbt.CompoundTag
import net.minecraft.world.InteractionHand
import net.minecraft.world.InteractionResult
import net.minecraft.world.damagesource.DamageSource
import net.minecraft.world.entity.Entity
import net.minecraft.world.entity.player.Player
import java.util.UUID

/**
 * Pluggable player-facing NPC Role contract (Wave B3).
 *
 * Roles model interactive social/service identities (Follower, Trader, VillagerTrader, Transporter, Companion, etc.).
 * Each NPC mounts at most one active [NpcRole] instance managed by [com.huashanlunjian.glbrender.npc.component.NpcRoleJobComponent].
 */
interface NpcRole {
    val id: String

    fun onAttach(npc: GlbNpc) {}
    fun onDetach(npc: GlbNpc) {}

    /** Applies sanitized static editor config (`GlbNpcAdvanced.roleConfig`) onto this role instance. */
    fun applyConfig(npc: GlbNpc, config: CompoundTag) {}

    fun onServerTick(npc: GlbNpc) {}

    /**
     * Handles plain right-click interaction (after sneak-edit and usable-item priority checks).
     * Return a non-null [InteractionResult] to consume interaction, or `null` to fall through to default dialog.
     */
    fun onInteract(npc: GlbNpc, player: Player, hand: InteractionHand): InteractionResult? = null

    /** Return `false` to prevent friendly fire against protected entities (e.g. a Follower's owner). */
    fun canDamageTarget(npc: GlbNpc, target: Entity): Boolean = true

    fun onDie(npc: GlbNpc, source: DamageSource) {}

    /** Returns the role's current owner player UUID if this role has ownership semantics (e.g. Follower). */
    fun ownerUuid(): UUID? = null

    /** A role driving locomotion (such as an actively following hire) has priority over a work goal. */
    fun ownsLocomotion(): Boolean = false

    fun saveState(tag: CompoundTag, registries: HolderLookup.Provider) {}
    fun loadState(tag: CompoundTag, registries: HolderLookup.Provider) {}
}

/**
 * Pluggable autonomous NPC Job contract (Wave B3).
 *
 * Jobs model background autonomous duties (Healer, Guard, Spawner, ItemGiver, Conversation, Bard, Farmer, etc.).
 * Each NPC mounts at most one active [NpcJob] instance managed by [com.huashanlunjian.glbrender.npc.component.NpcRoleJobComponent].
 */
interface NpcJob {
    val id: String

    fun onAttach(npc: GlbNpc) {}
    fun onDetach(npc: GlbNpc) {}

    /** Applies sanitized static editor config (`GlbNpcAdvanced.jobConfig`) onto this job instance. */
    fun applyConfig(npc: GlbNpc, config: CompoundTag) {}

    fun onServerTick(npc: GlbNpc) {}
    fun onDie(npc: GlbNpc, source: DamageSource) {}

    fun saveState(tag: CompoundTag, registries: HolderLookup.Provider) {}
    fun loadState(tag: CompoundTag, registries: HolderLookup.Provider) {}
}

/** Jobs which need MOVE/LOOK run inside the vanilla goal selector, including stop on preemption. */
interface NpcWorkJob : NpcJob {
    fun wantsWork(npc: GlbNpc): Boolean
    fun workTick(npc: GlbNpc)
    fun interruptWork()
    fun workStatus(): String
}

data class NpcRoleDescriptor(
    override val id: String,
    override val wireId: Int,
    override val displayName: String,
    override val order: Int,
    val hasEditor: Boolean,
    val defaultConfig: () -> CompoundTag = { CompoundTag() },
    val sanitizeConfig: (CompoundTag) -> CompoundTag = { it.copy() },
    val factory: () -> NpcRole,
) : BehaviorDescriptor

data class NpcJobDescriptor(
    override val id: String,
    override val wireId: Int,
    override val displayName: String,
    override val order: Int,
    val hasEditor: Boolean,
    val defaultConfig: () -> CompoundTag = { CompoundTag() },
    val sanitizeConfig: (CompoundTag) -> CompoundTag = { it.copy() },
    val factory: () -> NpcJob,
) : BehaviorDescriptor

object NoneRole : NpcRole {
    override val id: String = RoleIds.NONE
}

object NoneJob : NpcJob {
    override val id: String = JobIds.NONE
}

/**
 * Global extensible registry of NPC Roles.
 * Built-ins ship `None` + `Follower`; future roles (`Trader`, `VillagerTrader`, `Transporter`, etc.) register via [register].
 */
object NpcRoleRegistry {
    const val BUILTIN_MODULE = "glbrender:builtin_roles"

    private val registry = BehaviorRegistry<NpcRoleDescriptor>(RoleIds.NONE)

    init {
        registerBuiltins()
    }

    fun registerBuiltins() {
        registry.registerModule(
            BUILTIN_MODULE,
            listOf(
                NpcRoleDescriptor(
                    id = RoleIds.NONE,
                    wireId = RoleIds.WIRE_NONE,
                    displayName = "None",
                    order = 0,
                    hasEditor = false,
                    factory = { NoneRole },
                ),
                FollowerRole.DESCRIPTOR,
            ),
        )
    }

    fun register(moduleId: String, descriptor: NpcRoleDescriptor): Boolean =
        registry.register(moduleId, descriptor)

    fun unregisterModule(moduleId: String): Boolean = registry.unregisterModule(moduleId)

    fun get(id: String): NpcRoleDescriptor? = registry.get(id)

    fun resolve(id: String): NpcRoleDescriptor =
        registry.resolve(id) ?: error("No NPC roles registered")

    fun all(): List<NpcRoleDescriptor> = registry.all()

    fun displayNames(): Array<String> = registry.displayNames()

    fun indexOf(id: String): Int = registry.indexOf(id)
}

/**
 * Global extensible registry of NPC Jobs.
 * Built-ins ship `None` + `Healer`; future jobs (`Guard`, `Spawner`, `ItemGiver`, `Conversation`, etc.) register via [register].
 */
object NpcJobRegistry {
    const val BUILTIN_MODULE = "glbrender:builtin_jobs"

    private val registry = BehaviorRegistry<NpcJobDescriptor>(JobIds.NONE)

    init {
        registerBuiltins()
    }

    fun registerBuiltins() {
        registry.registerModule(
            BUILTIN_MODULE,
            listOf(
                NpcJobDescriptor(
                    id = JobIds.NONE,
                    wireId = JobIds.WIRE_NONE,
                    displayName = "None",
                    order = 0,
                    hasEditor = false,
                    factory = { NoneJob },
                ),
                HealerJob.DESCRIPTOR,
                com.huashanlunjian.glbrender.npc.builder.BuilderJob.DESCRIPTOR,
            ),
        )
    }

    fun register(moduleId: String, descriptor: NpcJobDescriptor): Boolean =
        registry.register(moduleId, descriptor)

    fun unregisterModule(moduleId: String): Boolean = registry.unregisterModule(moduleId)

    fun get(id: String): NpcJobDescriptor? = registry.get(id)

    fun resolve(id: String): NpcJobDescriptor =
        registry.resolve(id) ?: error("No NPC jobs registered")

    fun all(): List<NpcJobDescriptor> = registry.all()

    fun displayNames(): Array<String> = registry.displayNames()

    fun indexOf(id: String): Int = registry.indexOf(id)
}
