package com.huashanlunjian.glbrender.npc.data

import net.minecraft.nbt.CompoundTag
import net.minecraft.network.syncher.EntityDataAccessor
import net.minecraft.network.syncher.SynchedEntityData

/** Logical configuration domains stored in [NpcDataStore]. */
enum class NpcDataDomain {
    APPEARANCE,
    CLIP,
    COMBAT,
    AI,
    SOCIAL,
    SCRIPT,
}

/**
 * Immutable snapshot of all six persistent NPC domains.
 * Pure value type usable for headless NBT v2 round-trip and legacy v1 migration tests.
 */
data class NpcProfileSnapshot(
    val appearance: NpcAppearanceData = NpcAppearanceData(),
    val clip: NpcClipData = NpcClipData(),
    val combat: NpcCombatData = NpcCombatData(),
    val ai: NpcAiData = NpcAiData(),
    val social: NpcSocialData = NpcSocialData(),
    val script: NpcScriptData = NpcScriptData(),
) {
    fun coerced(): NpcProfileSnapshot = NpcProfileSnapshot(
        appearance = appearance.coerced(),
        clip = clip.coerced(),
        combat = combat.coerced(),
        ai = ai.coerced(),
        social = social.coerced(),
        script = script.coerced(),
    )

    fun saveTo(tag: CompoundTag): CompoundTag {
        tag.putInt(KEY_DATA_VERSION, CURRENT_DATA_VERSION)
        tag.put(KEY_APPEARANCE, appearance.toTag())
        tag.put(KEY_CLIP, clip.toTag())
        tag.put(KEY_COMBAT, combat.toTag())
        tag.put(KEY_AI, ai.toTag())
        tag.put(KEY_SOCIAL, social.toTag())
        tag.put(KEY_SCRIPT, script.toTag())
        return tag
    }

    companion object {
        const val CURRENT_DATA_VERSION = 2

        const val KEY_DATA_VERSION = "NpcDataVersion"
        const val KEY_APPEARANCE = "NpcAppearance"
        const val KEY_CLIP = "NpcClip"
        const val KEY_COMBAT = "NpcCombat"
        const val KEY_AI = "NpcAi"
        const val KEY_SOCIAL = "NpcSocial"
        const val KEY_SCRIPT = "NpcScript"

        /**
         * Reads either v2 domain-grouped NBT or legacy v1 flat `Glb*` entity NBT without data loss.
         */
        fun loadFrom(tag: CompoundTag): NpcProfileSnapshot {
            val isV2 = tag.getInt(KEY_DATA_VERSION) >= CURRENT_DATA_VERSION ||
                tag.contains(KEY_APPEARANCE) ||
                tag.contains(KEY_CLIP) ||
                tag.contains(KEY_COMBAT) ||
                tag.contains(KEY_AI) ||
                tag.contains(KEY_SOCIAL) ||
                tag.contains(KEY_SCRIPT)
            return if (isV2) {
                NpcProfileSnapshot(
                    appearance = if (tag.contains(KEY_APPEARANCE)) {
                        NpcAppearanceData.fromTag(tag.getCompound(KEY_APPEARANCE))
                    } else {
                        NpcAppearanceData()
                    },
                    clip = if (tag.contains(KEY_CLIP)) {
                        NpcClipData.fromTag(tag.getCompound(KEY_CLIP))
                    } else {
                        NpcClipData()
                    },
                    combat = if (tag.contains(KEY_COMBAT)) {
                        NpcCombatData.fromTag(tag.getCompound(KEY_COMBAT))
                    } else {
                        NpcCombatData()
                    },
                    ai = if (tag.contains(KEY_AI)) {
                        NpcAiData.fromTag(tag.getCompound(KEY_AI))
                    } else {
                        NpcAiData()
                    },
                    social = if (tag.contains(KEY_SOCIAL)) {
                        NpcSocialData.fromTag(tag.getCompound(KEY_SOCIAL))
                    } else {
                        NpcSocialData()
                    },
                    script = if (tag.contains(KEY_SCRIPT)) {
                        NpcScriptData.fromTag(tag.getCompound(KEY_SCRIPT))
                    } else {
                        NpcScriptData()
                    },
                ).coerced()
            } else {
                NpcProfileSnapshot(
                    appearance = NpcAppearanceData.fromLegacyEntityTag(tag),
                    clip = NpcClipData.fromLegacyEntityTag(tag),
                    combat = NpcCombatData.fromLegacyEntityTag(tag),
                    ai = NpcAiData.fromLegacyEntityTag(tag),
                    social = NpcSocialData.fromLegacyEntityTag(tag),
                    script = NpcScriptData.fromLegacyEntityTag(tag),
                ).coerced()
            }
        }
    }
}

/**
 * Handle bundle for all synced data slots owned by [com.huashanlunjian.glbrender.npc.GlbNpc].
 *
 * Every `SynchedEntityData.defineId(GlbNpc::class.java, ...)` call lives inside `GlbNpc.companion`,
 * avoiding vanilla's cross-class `defineId` warnings completely while passing typed accessors down to [NpcDataStore].
 */
class NpcSyncedSlots(
    val appearance: EntityDataAccessor<CompoundTag>,
    val clip: EntityDataAccessor<CompoundTag>,
    val combat: EntityDataAccessor<CompoundTag>,
    val ai: EntityDataAccessor<CompoundTag>,
    val social: EntityDataAccessor<CompoundTag>,
    val script: EntityDataAccessor<CompoundTag>,
    val facingYaw: EntityDataAccessor<Float>,
    val actionId: EntityDataAccessor<String>,
    val actionEpoch: EntityDataAccessor<Int>,
    val animPaused: EntityDataAccessor<Boolean>,
    val animSpeed: EntityDataAccessor<Float>,
    val pythonController: EntityDataAccessor<String>,
) {
    /** Registers fresh per-entity defaults into [builder] during `Entity.defineSynchedData`. */
    fun defineDefaults(builder: SynchedEntityData.Builder) {
        builder.define(appearance, NpcAppearanceData().toTag())
        builder.define(clip, NpcClipData().toTag())
        builder.define(combat, NpcCombatData().toTag())
        builder.define(ai, NpcAiData().toTag())
        builder.define(social, NpcSocialData().toTag())
        builder.define(script, NpcScriptData().toTag())
        builder.define(facingYaw, Float.NaN)
        builder.define(actionId, "")
        builder.define(actionEpoch, 0)
        builder.define(animPaused, false)
        builder.define(animSpeed, 1f)
        builder.define(pythonController, "")
    }
}

/**
 * Per-entity domain store backed by [SynchedEntityData] with tag-identity caching and equality short-circuiting.
 *
 * Reads are O(1) on the hot tick/render path (only re-parsing when the underlying [CompoundTag] reference changes).
 * Writes coerce inputs via each domain's single-source-of-truth validator, skip unchanged writes to avoid redundant
 * packets, and notify [onDomainChanged] whenever a domain actually changes.
 */
class NpcDataStore(
    private val entityData: SynchedEntityData,
    private val slots: NpcSyncedSlots,
    private val onDomainChanged: (NpcDataDomain) -> Unit = {},
) {
    private val appearanceSlot = CachedDomainSlot(
        accessor = slots.appearance,
        domain = NpcDataDomain.APPEARANCE,
        readTag = NpcAppearanceData::fromTag,
        writeTag = NpcAppearanceData::toTag,
        coerce = NpcAppearanceData::coerced,
    )
    private val clipSlot = CachedDomainSlot(
        accessor = slots.clip,
        domain = NpcDataDomain.CLIP,
        readTag = NpcClipData::fromTag,
        writeTag = NpcClipData::toTag,
        coerce = NpcClipData::coerced,
    )
    private val combatSlot = CachedDomainSlot(
        accessor = slots.combat,
        domain = NpcDataDomain.COMBAT,
        readTag = NpcCombatData::fromTag,
        writeTag = NpcCombatData::toTag,
        coerce = NpcCombatData::coerced,
    )
    private val aiSlot = CachedDomainSlot(
        accessor = slots.ai,
        domain = NpcDataDomain.AI,
        readTag = NpcAiData::fromTag,
        writeTag = NpcAiData::toTag,
        coerce = NpcAiData::coerced,
    )
    private val socialSlot = CachedDomainSlot(
        accessor = slots.social,
        domain = NpcDataDomain.SOCIAL,
        readTag = NpcSocialData::fromTag,
        writeTag = NpcSocialData::toTag,
        coerce = NpcSocialData::coerced,
    )
    private val scriptSlot = CachedDomainSlot(
        accessor = slots.script,
        domain = NpcDataDomain.SCRIPT,
        readTag = NpcScriptData::fromTag,
        writeTag = NpcScriptData::toTag,
        coerce = NpcScriptData::coerced,
    )

    var appearance: NpcAppearanceData
        get() = appearanceSlot.get()
        set(value) = appearanceSlot.set(value)

    var clip: NpcClipData
        get() = clipSlot.get()
        set(value) = clipSlot.set(value)

    var combat: NpcCombatData
        get() = combatSlot.get()
        set(value) = combatSlot.set(value)

    var ai: NpcAiData
        get() = aiSlot.get()
        set(value) = aiSlot.set(value)

    var social: NpcSocialData
        get() = socialSlot.get()
        set(value) = socialSlot.set(value)

    var script: NpcScriptData
        get() = scriptSlot.get()
        set(value) = scriptSlot.set(value)

    inline fun updateAppearance(transform: (NpcAppearanceData) -> NpcAppearanceData) {
        appearance = transform(appearance)
    }

    inline fun updateClip(transform: (NpcClipData) -> NpcClipData) {
        clip = transform(clip)
    }

    inline fun updateCombat(transform: (NpcCombatData) -> NpcCombatData) {
        combat = transform(combat)
    }

    inline fun updateAi(transform: (NpcAiData) -> NpcAiData) {
        ai = transform(ai)
    }

    inline fun updateSocial(transform: (NpcSocialData) -> NpcSocialData) {
        social = transform(social)
    }

    inline fun updateScript(transform: (NpcScriptData) -> NpcScriptData) {
        script = transform(script)
    }

    // ---- Runtime-only synced slots (never saved to NBT) ----

    // Prefix connected values so an anonymous session differs from no session, in a single slot.
    internal var activePythonScriptId: String?
        get() = entityData.get(slots.pythonController).takeIf { it.isNotEmpty() }?.drop(1)
        set(value) = entityData.set(slots.pythonController, if (value == null) "" else "+$value")

    var facingYaw: Float
        get() = entityData.get(slots.facingYaw)
        set(value) = entityData.set(slots.facingYaw, value)

    val actionId: String
        get() = entityData.get(slots.actionId)

    val actionEpoch: Int
        get() = entityData.get(slots.actionEpoch)

    fun startRuntimeAction(id: String) {
        entityData.set(slots.actionId, id)
        entityData.set(slots.actionEpoch, entityData.get(slots.actionEpoch) + 1)
    }

    fun clearRuntimeAction() {
        if (entityData.get(slots.actionId).isNotEmpty()) {
            entityData.set(slots.actionId, "")
        }
    }

    var animPaused: Boolean
        get() = entityData.get(slots.animPaused)
        set(value) = entityData.set(slots.animPaused, value)

    var animSpeed: Float
        get() = entityData.get(slots.animSpeed)
        set(value) = entityData.set(slots.animSpeed, NpcClipData.coerceSpeed(value))

    // ---- Persistence ----

    fun snapshot(): NpcProfileSnapshot = NpcProfileSnapshot(
        appearance = appearance,
        clip = clip,
        combat = combat,
        ai = ai,
        social = social,
        script = script,
    )

    fun save(tag: CompoundTag): CompoundTag = snapshot().saveTo(tag)

    fun load(tag: CompoundTag) {
        val loaded = NpcProfileSnapshot.loadFrom(tag)
        appearanceSlot.setQuiet(loaded.appearance)
        clipSlot.setQuiet(loaded.clip)
        combatSlot.setQuiet(loaded.combat)
        aiSlot.setQuiet(loaded.ai)
        socialSlot.setQuiet(loaded.social)
        scriptSlot.setQuiet(loaded.script)
    }

    private inner class CachedDomainSlot<T : Any>(
        private val accessor: EntityDataAccessor<CompoundTag>,
        private val domain: NpcDataDomain,
        private val readTag: (CompoundTag) -> T,
        private val writeTag: (T) -> CompoundTag,
        private val coerce: (T) -> T,
    ) {
        private var cachedTag: CompoundTag? = null
        private var cachedValue: T? = null

        fun get(): T {
            val tag = entityData.get(accessor)
            if (tag !== cachedTag) {
                cachedTag = tag
                cachedValue = readTag(tag)
            }
            return cachedValue!!
        }

        fun set(value: T) {
            val normalized = coerce(value)
            val tag = writeTag(normalized)
            if (tag == entityData.get(accessor)) {
                cachedValue = normalized
                return
            }
            cachedTag = tag
            cachedValue = normalized
            entityData.set(accessor, tag)
            onDomainChanged(domain)
        }

        /** Writes without firing [onDomainChanged] (used during NBT load before initial server tick). */
        fun setQuiet(value: T) {
            val normalized = coerce(value)
            val tag = writeTag(normalized)
            cachedTag = tag
            cachedValue = normalized
            entityData.set(accessor, tag)
        }
    }
}
