# NPC Behavior Framework (Waves B1–B3, MC 1.21.1 / NeoForge 21.1)

This document records the framework-first, NeoForge 1.21.1-native NPC behavior architecture built across **Wave B1 (Movement)**, **Wave B2 (Combat / Damage / Hitbox / Respawn)**, and **Wave B3 (Roles & Jobs)** on top of the 5 foundation layers (`R0–R4`, `N0–N4`, `S0–S4`, `P0–P4`, `U0–U4`).

All behavior registries share one zero-MC, thread-safe, module-scoped primitive:
- `npc/behavior/BehaviorRegistry.kt` (`BehaviorDescriptor`, `BehaviorRegistry<D>`)

Wire compatibility is preserved with `GlbPayloadRegistry` protocol `"1"` (all 13 existing `glbrender:*` payloads unchanged; B1/B2/B3 data rides inside existing `CompoundTag` payloads `SetAiPacket`, `SetStatsPacket`, and `SetAdvancedPacket` with lossless legacy NBT defaults).

---

## Wave B1 — Universal NPC Movement Abstraction & Core Slice

### Pure-JVM Core (Zero MC/NeoForge imports)
- `npc/movement/NpcMovementCore.kt`:
  - `NpcMovementService` universal high-level movement contract (shared by AI, Scripts, Combat, Roles, Jobs, and future freeze hooks).
  - `MovementMedia` (`GROUND`, `FLYING`, `SWIMMING`), `MovementPatterns` (`STANDING`, `WANDERING`, `PATROL_PATH`).
  - `StandingPolicy` 4-mode idle stance policy (`ROTATE_BODY`, `FIXED_FACING`, `STALKING`, `HEAD_ONLY`).
  - `SpeedProfile` fractional `[0, 100]` speed conversion to `MOVEMENT_SPEED` (`units / 20`), `FLYING_SPEED` (`units / 10`), and NeoForge `NeoForgeMod.SWIM_SPEED` multiplier (`units / 5`, `1.0` at default speed `5.0`).
  - `PatrolPathConfig` (up to 64 finite waypoints, `Once`/`Loop`/`PingPong`, `0..600` pause ticks).
  - `NpcInteractPolicy` usable-item priority rule (`shouldYieldToItemUse`).
- `npc/movement/ReturnHomeStateMachine.kt`:
  - Smooth return-home state machine (`IDLE` → `PATHING` → `FINAL_APPROACH` → `ARRIVED`), damped `MoveControl` steering inside 1.5 blocks, near-home retry tolerance (3.0 blocks), configurable timeout snap, wide-mob waypoint offset, standing-look deferral, and clean reset on AI/medium rebuild or script claim.

### MC 1.21.1 Adapters & Goals
- `npc/movement/MovementRegistries.kt`: extensible `MovementMediumRegistry` (`MovementMediumAdapter`) and `MovementPatternRegistry` (`MovementPatternStrategy`).
- `npc/movement/McMovementAdapters.kt`: `GroundMovementMedium` (dual-side land mount jump w/ 10t cooldown), `FlyingMovementMedium` (`GlbFlyingNavigation` + `FlyingMoveControl` + 3D jump/sneak flight steering), `SwimmingMovementMedium` (`WaterBoundPathNavigation` + `SmoothSwimmingMoveControl` + `NeoForgeMod.SWIM_SPEED`), unloaded-chunk-safe `SurfaceProjection.projectGroundY`, and mixin-free `MountInputReader`.
- `npc/ai/GlbNpcNavigation.kt`: slab/furniture `WalkNodeEvaluator.getStart()` & `getTempMobPos()` fix + wide-mob return waypoint alignment.
- `npc/ai/LocomotionGoals.kt` & `LookGoals.kt`: `GlbPatrolPathGoal` (reusing N1 `RouteCursor`), smooth `GlbReturnHomeGoal`, `GlbStandingOrientationGoal`, and 4-mode `GlbLookPlayerGoal`/`GlbRandomLookGoal`.
- `npc/component/NpcMovementComponent.kt` & `NpcInteractionComponent.kt`: implements `NpcMovementService`, live medium hot-swapping, and `NpcInteractPolicy`.

### Phase 5 Editor UI
- `GlbMovementSubScreen.kt`: Medium, Pattern, Standing Policy, Orientation, Range, Fractional Speed, Smooth Return, Timeout, and Patrol Path builder (`+ NPC`, `+ My Pos`, `Clear`, mode, pause ticks).
- `GlbAiTab.kt`: `Item priority` toggle + `Wander`/Pattern sync.

---

## Wave B2 — Universal Combat, Damage, Hitbox & Respawn Framework

### Pure-JVM Core (Zero MC/NeoForge imports)
- `npc/combat/NpcCombatCore.kt`:
  - `TacticalTypes` + `TacticalMath` (Dodge lateral zigzag & Orbit ±15° geometry).
  - `NpcThreatTracker` (damage-weighted threat table, 10t re-eval, 40t idle combat reset).
  - `NpcPursuitPolicy` (3D pursuit radius cap + 60t disengage anti-reaggro lockout + forced return).
  - `NpcSightPolicy` (finite-coord & 128m sight pre-guard).
  - `SignedKnockbackMath` (`[-10, 10]`: positive pushes with vertical lift, negative pulls inward).
  - `HitboxSpec` & `ResolvedHitbox` (MC 1.21.1 rectangular `L × W × H` + `Normal`/`None`/`Solid` + `requiredEntityRadius`).
  - `RestingCorpsePolicy`, `RespawnClockMath`, `LootModes` (`Normal`, `At Feet`, `Spread`, `Burst`).
- `npc/combat/DamageResistanceTable.kt`:
  - All **47** vanilla MC 1.21.1 `DamageType` keys (including `wind_charge`, `campfire`, `spit`), percentage overrides `[-1000%, +1000%]`, bidirectional coarse-group mapping (`melee`, `arrow`, `explosion`).

### MC 1.21.1 Adapters
- `npc/combat/NpcTacticalRegistries.kt`: extensible `TacticalStrategyRegistry` (`Default`, `Dodge`, `Orbit`, + addons).
- `npc/combat/NpcRespawnClock.kt`: per-dimension `SavedData.Factory<NpcRespawnClock>` ticked on `LevelTickEvent.Post` (survives chunk unload & `doDaylightCycle=false`).
- `npc/combat/McArmorCalculator.kt`: MC 1.21.1 `ItemStack.forEachModifier(EquipmentSlot, ...)` + 5-arg `CombatRules.getDamageAfterAbsorb` (honors Breach).
- `npc/GlbNpc.kt`: MC 1.21.1 final-record 5-arg `EntityDimensions` + `makeBoundingBox()` + `increaseMaxEntityRadius` (instance-local, zero WeakHashMap client/server race), `isPickable()`/`isPushable()` for `HitboxSpec.STATE_NONE` and resting corpses, unloaded-chunk-safe `hasLineOfSight`, real `didDamage` HP/absorption verification in `doHurtTarget`.
- `GlbRenderContent.kt`: `LevelTickEvent.Post` clock tick + `LivingChangeTargetEvent` (`LOWEST`) enforcing `Untargetable` and `PursuitLimit`.

### Phase 5 Editor UI
- `GlbStatsSubScreen.kt`:
  - `Respawn`: corpse ghost toggle, hide delay ticks, loot mode cycle.
  - `Melee`: signed knockback `[-10, 10]`.
  - `Resistance`: real armor toggle + per-type resistance % editor across MC 1.21.1 damage types.
  - `Combat AI & Hitbox` (`SECTION_COMBAT_AI`, launched from `GlbAiTab`): Tactic (from `TacticalStrategyRegistry`), tactic radius, pursuit limit/radius, untargetable, hitbox mode & W/L/H axes.

---

## Wave B3 — Pluggable Role & Job Core Framework + 1 Role + 1 Job

### Core Framework
- `npc/rolejob/RoleJobCore.kt` (zero-MC rules & schemas for `FollowerRole` & `HealerJob`).
- `npc/rolejob/RoleJobFramework.kt`: `NpcRole`, `NpcJob`, `NpcRoleDescriptor`, `NpcJobDescriptor`, `NpcRoleRegistry`, `NpcJobRegistry`.
- `npc/component/NpcRoleJobComponent.kt`: 7th standard `NpcComponent` mounted on `GlbNpc`; hot-swaps Role/Job on `NpcDataDomain.SOCIAL` sync, persists runtime state (`GlbRoleState`/`GlbJobState`) separately from editor config (`GlbNpcAdvanced.roleConfig`/`jobConfig`), forwards ticks/combat/death/interaction.

### Initial Vertical Slice
- **Role — `FollowerRole`** (`npc/rolejob/FollowerRole.kt`): item-currency hiring (or free when cost = 0), global per-player follower cap across all dimensions, Follow/Wait toggle, currency contract extension, B1 `NpcMovementService` following + same-dimension forced teleport, B2-aware owner defense + friendly-fire guard, LOS-free chat feedback.
- **Job — `HealerJob`** (`npc/rolejob/HealerJob.kt`): periodic AoE aura (`Allies`/`Enemies`/`All`), owner & faction filtering, MC 1.21.1 `BuiltInRegistries.MOB_EFFECT.getHolder(...)` (`Holder<MobEffect>`) + optional direct heal.

### Phase 5 Editor UI
- `GlbAdvancedTab.kt`: live `Role` and `Job` cycles + `Edit` launchers backed by `NpcRoleRegistry` / `NpcJobRegistry`.
- `GlbRoleJobSubScreen.kt` + extensible `RoleJobEditorRegistry`: pluggable form sections registered per Role/Job id (`FollowerRoleEditor`, `HealerJobEditor`), bound in `NpcEditorRegistry` under `builtin:advanced:role` and `builtin:advanced:job`.

---

## Verification

Run `.\gradlew.bat build behaviorSelfTest npcSelfTest stageSelfTest netSelfTest uiSelfTest scriptSelfTest sceneSelfTest refactorE2eTest layoutSelfTest glSelfTest renderEngineSelfTest assetPoseSelfTest :glb-core:entitySelfTest`.
- `behaviorSelfTest`: 11/11 suites (including static zero-MC purity checks across all 6 pure-JVM behavior core files).
