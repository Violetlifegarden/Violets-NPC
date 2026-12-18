package com.huashanlunjian.glbrender.npc

import com.huashanlunjian.glbrender.npc.ai.GlbNpcNavigation
import com.huashanlunjian.glbrender.npc.ai.NpcGoalPriority
import com.huashanlunjian.glbrender.npc.ai.NpcGoalRegistrar
import com.huashanlunjian.glbrender.npc.combat.HitboxSpec
import com.huashanlunjian.glbrender.npc.combat.NpcSightPolicy
import com.huashanlunjian.glbrender.npc.combat.ResolvedHitbox
import com.huashanlunjian.glbrender.npc.component.NpcCombatComponent
import com.huashanlunjian.glbrender.npc.component.NpcComponent
import com.huashanlunjian.glbrender.npc.component.NpcComponentHost
import com.huashanlunjian.glbrender.npc.component.NpcDialogueVoiceComponent
import com.huashanlunjian.glbrender.npc.component.NpcFactionComponent
import com.huashanlunjian.glbrender.npc.component.NpcInteractionComponent
import com.huashanlunjian.glbrender.npc.component.NpcLifecycleComponent
import com.huashanlunjian.glbrender.npc.component.NpcMovementComponent
import com.huashanlunjian.glbrender.npc.component.NpcRoleJobComponent
import com.huashanlunjian.glbrender.npc.control.NpcControlHub
import com.huashanlunjian.glbrender.npc.data.NpcDataDomain
import com.huashanlunjian.glbrender.npc.data.NpcDataStore
import com.huashanlunjian.glbrender.npc.data.NpcSyncedSlots
import com.huashanlunjian.glbrender.npc.event.NpcEventBus
import net.minecraft.core.BlockPos
import net.minecraft.nbt.CompoundTag
import net.minecraft.network.syncher.EntityDataAccessor
import net.minecraft.network.syncher.EntityDataSerializers
import net.minecraft.network.syncher.SynchedEntityData
import net.minecraft.server.level.ServerLevel
import net.minecraft.sounds.SoundEvent
import net.minecraft.world.InteractionHand
import net.minecraft.world.InteractionResult
import net.minecraft.world.SimpleContainer
import net.minecraft.world.damagesource.DamageSource
import net.minecraft.world.effect.MobEffectInstance
import net.minecraft.world.entity.Entity
import net.minecraft.world.entity.EntityDimensions
import net.minecraft.world.entity.EntityType
import net.minecraft.world.entity.LivingEntity
import net.minecraft.world.entity.PathfinderMob
import net.minecraft.world.entity.Pose
import net.minecraft.world.entity.ai.attributes.AttributeSupplier
import net.minecraft.world.entity.ai.attributes.Attributes
import net.minecraft.world.entity.ai.control.MoveControl
import net.minecraft.world.entity.ai.goal.FloatGoal
import net.minecraft.world.entity.ai.navigation.PathNavigation
import net.minecraft.world.entity.monster.RangedAttackMob
import net.minecraft.world.entity.player.Player
import net.minecraft.world.level.Level
import net.minecraft.world.level.block.state.BlockState
import net.minecraft.world.phys.AABB
import net.minecraft.world.phys.Vec3

/**
 * The GLB NPC entity: a lean [PathfinderMob] host shell backed by the N0–N4 modular architecture:
 * - **N0** [data] ([NpcDataStore]): domain-grouped synced data, unified validation, NBT v2 + legacy v1 migration.
 * - **N1** [controls] ([NpcControlHub]): layered priority leases + Locomotion/Look/Facing/Action controllers.
 * - **N2** [components] ([NpcComponentHost]): pluggable capability units (movement, combat, lifecycle, faction,
 *   dialogue/voice, interaction).
 * - **N3** `npc.ai.*`: modular self-gating AI goals registered by each component.
 * - **N4** [NpcEventBus]: decoupled domain events consumed by scripts and external systems.
 *
 * All [EntityDataAccessor]s are declared in this class's companion so Minecraft's caller-class validation never
 * emits cross-class `defineId` warnings.
 */
class GlbNpc(type: EntityType<out PathfinderMob>, level: Level) : PathfinderMob(type, level), RangedAttackMob {

    // Guarded nullable backing fields because Minecraft's Entity/Mob super-constructor invokes virtual hooks
    // (defineSynchedData, registerGoals, fireImmune, etc.) before Kotlin initializes subclass fields.
    private var dataOrNull: NpcDataStore? = null
    private var controlsOrNull: NpcControlHub? = null
    private var componentsOrNull: NpcComponentHost? = null
    private var configOrNull: GlbNpcConfig? = null
    private var behaviorOrNull: GlbNpcBehavior? = null

    private val ready: Boolean get() = componentsOrNull != null

    /** N0 domain-grouped data store (synced + persisted). */
    val data: NpcDataStore
        get() = dataOrNull ?: error("GlbNpc data accessed before initialization")

    /** N1 layered control hub (locomotion, look, facing, one-shot action). */
    val controls: NpcControlHub
        get() = controlsOrNull ?: error("GlbNpc controls accessed before initialization")

    /** N2 component host managing all mounted capabilities. */
    val components: NpcComponentHost
        get() = componentsOrNull ?: error("GlbNpc components accessed before initialization")

    /** Legacy compatibility facade over [data] for the editor UI and edit packets. */
    val config: GlbNpcConfig
        get() = configOrNull ?: error("GlbNpc config accessed before initialization")

    /** Legacy compatibility facade over [controls] for the scripting API. */
    val behavior: GlbNpcBehavior
        get() = behaviorOrNull ?: error("GlbNpc behavior accessed before initialization")

    // Direct typed references to the seven standard components for zero-lookup hot-path forwarding.
    val movement: NpcMovementComponent
    val combat: NpcCombatComponent
    val lifecycle: NpcLifecycleComponent
    val faction: NpcFactionComponent
    val dialogueVoice: NpcDialogueVoiceComponent
    val roleJob: NpcRoleJobComponent
    val interaction: NpcInteractionComponent

    /** Projectile + nine "NPC Inventory" drop slots in [GlbNpcInventory]'s storage order. */
    val storage = SimpleContainer(GlbNpcInventory.STORAGE_SLOTS)

    /** Whether server-only attributes and AI navigation state have been pushed once on the first server tick. */
    private var initialApplied = false

    init {
        dataOrNull = NpcDataStore(entityData, SYNCED_SLOTS, ::onDomainChanged)
        controlsOrNull = NpcControlHub(this)
        movement = NpcMovementComponent(this)
        combat = NpcCombatComponent(this)
        lifecycle = NpcLifecycleComponent(this)
        faction = NpcFactionComponent()
        dialogueVoice = NpcDialogueVoiceComponent(this)
        roleJob = NpcRoleJobComponent(this)
        interaction = NpcInteractionComponent()
        val host = NpcComponentHost(
            this,
            listOf(movement, combat, lifecycle, faction, dialogueVoice, roleJob, interaction),
        )
        componentsOrNull = host
        configOrNull = GlbNpcConfig(this)
        behaviorOrNull = GlbNpcBehavior(this)

        if (!level.isClientSide) {
            goalSelector.addGoal(NpcGoalPriority.FLOAT, FloatGoal(this))
            host.registerGoals(NpcGoalRegistrar(goalSelector, targetSelector))
        }
    }

    /** Convenience delegate to the model id stored in [data.appearance]. */
    var modelId: String
        get() = data.appearance.modelId
        set(value) = data.updateAppearance { it.copy(modelId = value) }

    /** Script-facing identity is independent of the mutable display name, model and runtime entity id. */
    val nameId: String get() = data.script.nameId
    val worldScriptId: String get() = data.script.worldScriptId
    val pythonScriptId: String get() = data.script.pythonScriptId

    /** null = disconnected, empty = anonymous legacy session, otherwise the declared controller ID. */
    var activePythonScriptId: String?
        get() = data.activePythonScriptId
        internal set(value) { data.activePythonScriptId = value }

    /** Runtime-only one-shot action id (`""` = none), synced for the renderer. */
    val actionId: String get() = data.actionId

    /** Incremented each time an action starts so repeating the same action restarts its clip. */
    val actionEpoch: Int get() = data.actionEpoch

    /** Claimed body yaw synced from the server, or `Float.NaN` when vanilla owns body orientation. */
    val facingYaw: Float get() = data.facingYaw

    /** Freezes clip playback for tableau beats (runtime-only). */
    val animPaused: Boolean get() = data.animPaused

    /** Global clip playback speed multiplier (runtime-only). */
    val animSpeed: Float get() = data.animSpeed

    /** Mounts an extension [NpcComponent] onto this entity (registers goals & syncs config automatically). */
    fun addComponent(component: NpcComponent) {
        components.add(component)
    }

    override fun defineSynchedData(builder: SynchedEntityData.Builder) {
        super.defineSynchedData(builder)
        SYNCED_SLOTS.defineDefaults(builder)
    }

    /**
     * Intentionally empty: `Mob`'s super-constructor invokes this before Kotlin subclass fields exist.
     * Goals are registered once [data], [controls], and [components] are ready in `init`.
     */
    override fun registerGoals() {}

    override fun createNavigation(level: Level): PathNavigation = GlbNpcNavigation(this, level)

    /** Swaps the active path navigation when [movement] changes locomotion media (Ground / Flying / Swimming). */
    internal fun installNavigation(nav: PathNavigation) {
        this.navigation = nav
    }

    /** Swaps the active move control when [movement] changes locomotion media. */
    internal fun installMoveControl(control: MoveControl) {
        this.moveControl = control
    }

    private fun onDomainChanged(domain: NpcDataDomain) {
        if (!ready || level().isClientSide || !initialApplied) return
        components.syncConfig(domain)
        NpcEventBus.fireConfigChanged(this, domain)
    }

    // ---- Compatibility sync helpers (live edits also auto-sync via onDomainChanged) ----

    fun applyMaxHealth() {
        if (ready) combat.applyMaxHealth(this)
    }

    fun applyStats() {
        if (ready) combat.applyCombatStats(this)
    }

    fun applyAi() {
        if (ready) movement.onSyncConfig(this, NpcDataDomain.AI)
    }

    // ---- Core tick & lifecycle forwarding ----

    override fun tick() {
        super.tick()
        if (!ready) return
        if (level().isClientSide) {
            components.onClientTick()
            return
        }
        if (!initialApplied) {
            initialApplied = true
            components.syncConfig(null)
            return
        }
        components.onServerTick()
        NpcEventBus.fireServerTick(this)
    }

    override fun aiStep() {
        if (ready) components.onAiStep()
        super.aiStep()
    }

    override fun addAdditionalSaveData(tag: CompoundTag) {
        super.addAdditionalSaveData(tag)
        if (!ready) return
        data.save(tag)
        components.save(tag, registryAccess())
    }

    override fun readAdditionalSaveData(tag: CompoundTag) {
        super.readAdditionalSaveData(tag)
        if (!ready) return
        data.load(tag)
        components.load(tag, registryAccess())
    }

    // ---- Combat, passives, and faction forwarding ----

    override fun fireImmune(): Boolean = ready && combat.isFireImmune()

    override fun isInvertedHealAndHarm(): Boolean =
        (ready && combat.isInvertedHealAndHarm()) || super.isInvertedHealAndHarm()

    override fun canBeAffected(effect: MobEffectInstance): Boolean =
        if (ready && combat.blocksEffect(effect)) false else super.canBeAffected(effect)

    override fun decreaseAirSupply(airSupply: Int): Int =
        if (ready && combat.preventsDrowning()) airSupply else super.decreaseAirSupply(airSupply)

    override fun causeFallDamage(fallDistance: Float, multiplier: Float, damageSource: DamageSource): Boolean =
        if (ready && combat.preventsFallDamage()) false
        else super.causeFallDamage(fallDistance, multiplier, damageSource)

    override fun makeStuckInBlock(state: BlockState, motionMultiplier: Vec3) {
        if (ready && combat.ignoresStuckBlock(state)) return
        super.makeStuckInBlock(state, motionMultiplier)
    }

    override fun hurt(source: DamageSource, amount: Float): Boolean {
        val scaled = if (ready && !level().isClientSide) {
            components.filterIncomingDamage(source, amount)
        } else {
            amount
        }
        // Fire before hit lands so listeners observe a live NPC and can react.
        if (scaled > 0f && !level().isClientSide && !isInvulnerableTo(source)) {
            NpcEventBus.fireDamaged(this, source, scaled)
        }
        val hurt = super.hurt(source, scaled)
        if (hurt && ready && !level().isClientSide) {
            components.onAfterHurt(source, scaled)
        }
        return hurt
    }

    override fun knockback(strength: Double, x: Double, z: Double) {
        val scale = if (ready) combat.knockbackScale() else 1.0
        super.knockback(strength * scale, x, z)
    }

    override fun doHurtTarget(target: Entity): Boolean {
        if (ready && !components.canDamageTarget(target)) return false
        val living = target as? LivingEntity
        val beforeHealth = living?.health ?: 0f
        val beforeAbsorption = living?.absorptionAmount ?: 0f
        val hit = super.doHurtTarget(target)
        // Verify real damage actually landed (prevents cancelled/invulnerable hits from applying buffs or knockback).
        val didDamage = hit && (living == null || living.health < beforeHealth || living.absorptionAmount < beforeAbsorption)
        if (didDamage && living != null && ready) {
            components.onAttackHit(living)
        }
        return hit
    }

    override fun getDamageAfterArmorAbsorb(source: DamageSource, amount: Float): Float =
        if (ready) combat.applyArmorAbsorb(source, amount) { s, a -> super.getDamageAfterArmorAbsorb(s, a) }
        else super.getDamageAfterArmorAbsorb(source, amount)

    // ---- MC 1.21.1 rectangular hitbox, resting corpse & unloaded-chunk-safe sight guard ----

    private fun resolveHitboxFor(pose: Pose): ResolvedHitbox {
        val native = super.getDefaultDimensions(pose)
        if (ready && lifecycle.isRestingCorpse()) {
            return HitboxSpec(state = HitboxSpec.STATE_NONE).resolve(native.width(), native.height(), 1.0f)
        }
        val spec = if (ready) data.combat.stats.hitboxSpec() else HitboxSpec()
        val scale = if (ready) {
            val s = data.appearance.scale
            if (s.isFinite() && s > 0f) s else 1.0f
        } else {
            1.0f
        }
        return spec.resolve(native.width(), native.height(), scale)
    }

    /** Refreshes entity dimensions and enlarges the level's entity lookup radius when custom hitboxes exceed 2m. */
    fun syncHitboxGeometry() {
        if (!ready) return
        val resolved = resolveHitboxFor(pose)
        if (resolved.requiredEntityRadius > 0.0) {
            level().increaseMaxEntityRadius(resolved.requiredEntityRadius)
        }
        refreshDimensions()
    }

    override fun getDefaultDimensions(pose: Pose): EntityDimensions {
        val native = super.getDefaultDimensions(pose)
        if (!ready) return native
        val resolved = resolveHitboxFor(pose)
        val widthRatio = resolved.dimensionsWidth / native.width().coerceAtLeast(0.05f)
        return EntityDimensions(
            resolved.dimensionsWidth,
            resolved.dimensionsHeight,
            native.eyeHeight() * resolved.eyeHeightRatio,
            native.attachments().scale(widthRatio, resolved.eyeHeightRatio, widthRatio),
            native.fixed(),
        )
    }

    override fun makeBoundingBox(): AABB {
        if (!ready) return super.makeBoundingBox()
        val resolved = resolveHitboxFor(pose)
        return AABB(
            x - resolved.halfX,
            y,
            z - resolved.halfZ,
            x + resolved.halfX,
            y + resolved.height,
            z + resolved.halfZ,
        )
    }

    override fun isPickable(): Boolean {
        if (ready) {
            if (lifecycle.isRestingCorpse()) return false
            if (data.combat.stats.hitboxState == HitboxSpec.STATE_NONE) return false
        }
        return super.isPickable()
    }

    override fun isPushable(): Boolean {
        if (ready) {
            if (lifecycle.isRestingCorpse()) return false
            if (data.combat.stats.hitboxState == HitboxSpec.STATE_NONE) return false
        }
        return super.isPushable()
    }

    override fun hasLineOfSight(other: Entity): Boolean {
        if (other.level() !== level()) return false
        if (!NpcSightPolicy.canTraceSight(x, eyeY, z, other.x, other.eyeY, other.z)) return false
        if (!level().isLoaded(blockPosition()) || !level().isLoaded(other.blockPosition())) return false
        return super.hasLineOfSight(other)
    }

    override fun killedEntity(serverLevel: ServerLevel, entity: LivingEntity): Boolean {
        val credited = super.killedEntity(serverLevel, entity)
        if (ready) components.onKilledOther(entity)
        return credited
    }

    override fun performRangedAttack(target: LivingEntity, velocity: Float) {
        if (ready) combat.performRangedAttack(target, velocity)
    }

    // ---- Death, respawn, and despawn forwarding ----

    override fun die(damageSource: DamageSource) {
        if (ready && !level().isClientSide) {
            controls.release()
            NpcEventBus.fireDeath(this, damageSource)
            components.onDie(damageSource)
        }
        super.die(damageSource)
    }

    override fun tickDeath() {
        if (!ready) {
            super.tickDeath()
            return
        }
        lifecycle.handleDeathTick(
            superTickDeath = { super.tickDeath() },
            clearDeadFlag = { dead = false },
        )
    }

    override fun removeWhenFarAway(distanceToClosestPlayer: Double): Boolean =
        ready && lifecycle.shouldDespawnNaturally()

    override fun checkDespawn() {
        if (ready && lifecycle.shouldDespawnNaturally()) super.checkDespawn()
    }

    // ---- Sounds forwarding ----

    override fun getAmbientSound(): SoundEvent? =
        (if (ready) dialogueVoice.ambientSound() else null) ?: super.getAmbientSound()

    override fun getHurtSound(source: DamageSource): SoundEvent? =
        (if (ready) dialogueVoice.hurtSound() else null) ?: super.getHurtSound(source)

    override fun getDeathSound(): SoundEvent? =
        (if (ready) dialogueVoice.deathSound() else null) ?: super.getDeathSound()

    override fun playStepSound(pos: BlockPos, state: BlockState) {
        val custom = if (ready) dialogueVoice.stepSound() else null
        if (custom == null) {
            super.playStepSound(pos, state)
            return
        }
        playSound(custom, 0.15f, voicePitch)
    }

    override fun getVoicePitch(): Float =
        if (ready) dialogueVoice.voicePitch(super.getVoicePitch()) else super.getVoicePitch()

    // ---- Mount control forwarding ----

    override fun getControllingPassenger(): LivingEntity? =
        if (ready) movement.controllingPassenger { super.getControllingPassenger() }
        else super.getControllingPassenger()

    override fun travel(input: Vec3) {
        if (!ready) {
            super.travel(input)
            return
        }
        movement.handleTravel(input) { super.travel(it) }
    }

    // ---- Interaction forwarding ----

    override fun mobInteract(player: Player, hand: InteractionHand): InteractionResult =
        if (ready) components.onInteract(player, hand) ?: InteractionResult.PASS
        else InteractionResult.PASS

    companion object {
        // All SynchedEntityData accessors are defined directly in GlbNpc's class initializer so vanilla's
        // caller-class check passes cleanly with zero cross-class warnings.
        private val DATA_APPEARANCE: EntityDataAccessor<CompoundTag> =
            SynchedEntityData.defineId(GlbNpc::class.java, EntityDataSerializers.COMPOUND_TAG)
        private val DATA_CLIP: EntityDataAccessor<CompoundTag> =
            SynchedEntityData.defineId(GlbNpc::class.java, EntityDataSerializers.COMPOUND_TAG)
        private val DATA_COMBAT: EntityDataAccessor<CompoundTag> =
            SynchedEntityData.defineId(GlbNpc::class.java, EntityDataSerializers.COMPOUND_TAG)
        private val DATA_AI: EntityDataAccessor<CompoundTag> =
            SynchedEntityData.defineId(GlbNpc::class.java, EntityDataSerializers.COMPOUND_TAG)
        private val DATA_SOCIAL: EntityDataAccessor<CompoundTag> =
            SynchedEntityData.defineId(GlbNpc::class.java, EntityDataSerializers.COMPOUND_TAG)
        private val DATA_SCRIPT: EntityDataAccessor<CompoundTag> =
            SynchedEntityData.defineId(GlbNpc::class.java, EntityDataSerializers.COMPOUND_TAG)
        private val DATA_FACING: EntityDataAccessor<Float> =
            SynchedEntityData.defineId(GlbNpc::class.java, EntityDataSerializers.FLOAT)
        private val DATA_ACTION: EntityDataAccessor<String> =
            SynchedEntityData.defineId(GlbNpc::class.java, EntityDataSerializers.STRING)
        private val DATA_ACTION_EPOCH: EntityDataAccessor<Int> =
            SynchedEntityData.defineId(GlbNpc::class.java, EntityDataSerializers.INT)
        private val DATA_ANIM_PAUSED: EntityDataAccessor<Boolean> =
            SynchedEntityData.defineId(GlbNpc::class.java, EntityDataSerializers.BOOLEAN)
        private val DATA_ANIM_SPEED: EntityDataAccessor<Float> =
            SynchedEntityData.defineId(GlbNpc::class.java, EntityDataSerializers.FLOAT)
        private val DATA_PYTHON_CONTROLLER: EntityDataAccessor<String> =
            SynchedEntityData.defineId(GlbNpc::class.java, EntityDataSerializers.STRING)

        internal val SYNCED_SLOTS = NpcSyncedSlots(
            appearance = DATA_APPEARANCE,
            clip = DATA_CLIP,
            combat = DATA_COMBAT,
            ai = DATA_AI,
            social = DATA_SOCIAL,
            script = DATA_SCRIPT,
            facingYaw = DATA_FACING,
            actionId = DATA_ACTION,
            actionEpoch = DATA_ACTION_EPOCH,
            animPaused = DATA_ANIM_PAUSED,
            animSpeed = DATA_ANIM_SPEED,
            pythonController = DATA_PYTHON_CONTROLLER,
        )

        fun attributes(): AttributeSupplier.Builder =
            PathfinderMob.createMobAttributes()
                .add(Attributes.MAX_HEALTH, 20.0)
                .add(Attributes.MOVEMENT_SPEED, 0.27)
                .add(Attributes.FLYING_SPEED, 0.5)
                .add(Attributes.FOLLOW_RANGE, 16.0)
                .add(Attributes.ATTACK_DAMAGE, 4.0)
                .add(Attributes.ATTACK_KNOCKBACK, 0.0)
    }
}
