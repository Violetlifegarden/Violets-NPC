# NPC 实体逻辑层架构规格（N0–N4）

> 目标：将原本揉合在 `GlbNpc`（805 行）、`GlbNpcConfig`（566 行）、`GlbNpcBehavior`（617 行）、`GlbNpcGoals`（782 行）中的实体逻辑拆分为高内聚、可插拔、可无头自测的 **N0–N4 五层架构**，彻底消除跨类 `SynchedEntityData.defineId` 告警与实体对脚本/UI 的反向硬耦合，同时保持旧存档 NBT 与既有网络包/编辑器/脚本 API 100% 向后兼容。

---

## 1. 现状问题清单

1. **上帝实体 `GlbNpc`（805 行）**：混合了配置防雷初始化、属性同步、战斗被动/抗性/射箭/回血/日光自燃、阵营联防、掉落与昼夜复活、台词与语音、骑乘控制、交互分发共 9 类正交职责。
2. **扁平割裂的 `GlbNpcConfig`（566 行）**：
   - 全实体累计注册 **32 个 `SynchedEntityData` 槽位**，且跨 3 个类（`GlbNpc` / `GlbNpcConfig` / `GlbNpcActions`）调用 `SynchedEntityData.defineId(GlbNpc::class.java, ...)`，在启动日志中稳定刷出 29 条 vanilla WARN 并依赖 `ensureAccessorsRegistered()` 补丁。
   - 域归属混乱：`wander/followOwner/sit/lookPlayer/profession/onAttack` 散在顶层；动画控制横跨 `GlbNpcConfig` / `GlbNpcActions` / `GlbNpc` 三处；`dialogs` / `dropChances` 以 `|` 拼接字符串编码数组。
   - 范围校验在 `GlbNpcConfig` / `SetConfigPacket` / `GlbScriptApi` 三处重复且边界不一；配置写入后需要调用方手动补调 `applyMaxHealth()` / `applyStats()` / `applyAi()` / `GlbNpcScripts.onConfigChanged()`。
3. **行为控制器 `GlbNpcBehavior`（617 行）**：将路线/跟随、头部注视、身体朝向平滑插值、一次性表演动作揉在同一类中，仅靠单一布尔 `movementClaimed` 与 `actionRooted` 处理控制权，无法平滑扩展多源抢占（对话/过场/脚本/骑乘）。
4. **单文件巨型 `GlbNpcGoals`（782 行）**：17 个 Goal + 2 个 TargetGoal 全部在 `GlbNpc.registerGoals()` 静态硬编码；`GlbIndoorShelterGoal` 与 `GlbSunShelterGoal` 复制了相同的庇护点搜索逻辑；阵营判定分散在实体与 Goal 两处。
5. **双向耦合与零自动化测试**：`GlbNpc` 直接反向调用 `GlbNpcScripts`、`GlbNpcClientHooks`、`GlbNpcEditing`；`GlbScriptApi` 直接写 `npc.entityData` 并复制了 16 格广播；NPC 核心逻辑缺少不依赖 Minecraft 运行世界的 headless 自测。

---

## 2. 已拍板的 4 项架构决策（全方案 A）

| 决策项 | 拍板结论 |
|---|---|
| 1. 本轮重构范围 | 聚焦 NPC 实体内核（N0–N4）；`GlbNpcPayloads`、30 个编辑器屏幕、`GlbScriptApi`、渲染层 R4b 通过薄兼容层平滑衔接，本轮不重写脚本引擎和编辑器 UI |
| 2. `SynchedEntityData` 收敛 | 收敛为 **6 个配置 `CompoundTag` 槽位 + 5 个高频运行时标量槽位 = 11 槽位**，全部集中在 `GlbNpc` 伴生对象定义（零跨类 `defineId` WARN）；旧世界 NBT 100% 向后兼容无损迁移 |
| 3. 行为控制权模型 | 拆为 4 个正交控制器 + 分通道优先级占用仲裁器（`AI < DIALOG < ACTION_ROOT < SCRIPT < RIDE`），对外保持现有脚本行为 100% 等价 |
| 4. 代码组织位置 | 留在主模块 `src/main/.../npc/` 下按子包分层，保持 `:glb-core` 纯粹作为渲染子项目；纯逻辑状态机与规则类零 MC 运行态依赖，配套 `npcSelfTest` 纳入 Gradle 验证 |

---

## 3. 五层架构总览（N0–N4）

```
com.huashanlunjian.glbrender.npc
├── data/        N0 分域数据模型、单一真相校验、NBT v2 + 旧存档迁移、NpcDataStore
│   ├── NpcAppearanceData.kt     model/scale/yaw/ground/visible/glowing/tint/materialMode
│   ├── NpcClipData.kt           forced clip / mode / speed / phase / epoch
│   ├── NpcCombatData.kt         maxHealth / GlbNpcStats / NpcLootProfile (9 格强类型概率)
│   ├── NpcAiData.kt             wander/follow/sit/look/profession/onAttack + GlbNpcAi
│   ├── NpcSocialData.kt         dialogs + GlbNpcAdvanced
│   ├── NpcScriptData.kt         scriptSource / scriptEnabled（独立槽位，避免拖累高频同步）
│   └── NpcDataStore.kt          NpcSyncedSlots + NpcDataDomain + tag-identity 缓存 + 相等性短路 + 变更通知
├── control/     N1 行为控制层
│   ├── ControlLease.kt          ControlChannel / ControlPriority / ControlArbitrator（纯 JVM）
│   ├── LocomotionController.kt  RouteMode / Waypoint / RouteCursor / LocomotionHost / LocomotionController
│   ├── LookController.kt        头部注视控制器
│   ├── FacingController.kt      FacingMath + FacingController（纯 JVM 角度步进）
│   ├── ActionController.kt      ActionHost + ActionController（纯 JVM 计时与定身链）
│   └── NpcControlHub.kt         聚合 4 控制器与仲裁器
├── component/   N2 实体组件层
│   ├── NpcComponent.kt          组件协议 + NpcComponentHost
│   ├── NpcMovementComponent.kt  控制权 tick、homePos、水路 malus、骑乘控制、移动/注视/环境 Goal
│   ├── NpcCombatComponent.kt    属性同步、被动免疫、抗性/击退、命中特效、射箭、回血、日光自燃、守卫/逃跑 Goal
│   ├── NpcLifecycleComponent.kt 战利品掉落、storage 持久化、尸体隐藏、昼夜复活、自然刷新
│   ├── NpcFactionComponent.kt   FactionRules（纯 JVM）+ 友伤免疫 + 警报联防 + 阵营 Goal
│   ├── NpcDialogueVoiceComponent.kt DialogueLinePicker（纯 JVM）+ 环境台词 + 16 格广播 + 语音音效
│   └── NpcInteractionComponent.kt   主手交互分发（编辑菜单 / 对话 / 事件）
├── ai/          N3 模块化 AI Goal 包
│   ├── NpcGoalRegistrar.kt      NpcGoalPriority + NpcGoalRegistrar
│   ├── GlbNpcNavigation.kt      门/栅栏门寻路
│   ├── LocomotionGoals.kt       Wander / FollowPlayer / Sit / ReturnHome
│   ├── LookGoals.kt             LookPlayer / RandomLook
│   ├── CombatGoals.kt           GuardTarget / GuardAttack / RangedAttack / Leap / Flee / Panic
│   ├── FactionGoals.kt          FactionTarget / FactionAttack
│   └── EnvironmentGoals.kt      Door / RestrictSun / GlbShelterGoalBase（Indoor + Sun 去重）
├── event/       N4 领域事件总线
│   └── NpcEventBus.kt           NpcEventListener（tick/interact/damaged/death/configChanged）
├── GlbNpc.kt                    瘦身后的 PathfinderMob 宿主壳（集中 defineId + 转发组件与事件）
├── GlbNpcConfig.kt              薄兼容外观（全部委托给 npc.data，供既有编辑器与网络包无缝使用）
├── GlbNpcBehavior.kt            薄兼容外观（全部委托给 npc.controls，供既有脚本 API 无缝使用）
└── GlbNpcAction.kt              纯动作词表注册表（移除 SynchedEntityData）
```

---

## 4. `SynchedEntityData` 槽位收敛表（32 → 11）

全部 11 个 `EntityDataAccessor` 集中在 `GlbNpc` 伴生对象声明（编译期归入 `GlbNpc.<clinit>`），彻底消灭 `defineId called for: class GlbNpc from class ...` 告警：

| 槽位 | 类型 | 域 / 用途 | 持久化 |
|---|---|---|---|
| `DATA_APPEARANCE` | `CompoundTag` | `NpcAppearanceData` | NBT v2 `NpcAppearance`（兼容 `GlbModelId` 等） |
| `DATA_CLIP` | `CompoundTag` | `NpcClipData` | NBT v2 `NpcClip`（兼容 `GlbClip*`） |
| `DATA_COMBAT` | `CompoundTag` | `NpcCombatData` | NBT v2 `NpcCombat`（兼容 `GlbMaxHealth`/`GlbStats`/`GlbDropChances`） |
| `DATA_AI` | `CompoundTag` | `NpcAiData` | NBT v2 `NpcAi`（兼容 `GlbWander` 等 + `GlbAi`） |
| `DATA_SOCIAL` | `CompoundTag` | `NpcSocialData` | NBT v2 `NpcSocial`（兼容 `GlbDialogs`/`GlbAdvanced`） |
| `DATA_SCRIPT` | `CompoundTag` | `NpcScriptData` | NBT v2 `NpcScript`（兼容 `GlbScriptSource`/`GlbScriptEnabled`） |
| `DATA_FACING` | `Float` | 运行时身体朝向（`NaN` = vanilla 控制） | 否 |
| `DATA_ACTION` | `String` | 运行时一次性动作 id | 否 |
| `DATA_ACTION_EPOCH` | `Int` | 运行时动作重播计数 | 否 |
| `DATA_ANIM_PAUSED` | `Boolean` | 运行时演播时钟暂停 | 否 |
| `DATA_ANIM_SPEED` | `Float` | 运行时演播时钟倍率 | 否 |

---

## 5. 关键生命周期与顺序契约

1. **构造与 Goal 注册**：
   - `super(type, level)` 中的 `registerGoals()` 保持空实现；在 `GlbNpc` `init` 完成 `data` / `controls` / `components` 装配后，于服务端注册 `FloatGoal` 及各组件声明的 Goal，消除构造期访问未初始化字段的隐患。
2. **首次 Tick 与运行期同步**：
   - `readAdditionalSaveData` 仅恢复域数据与组件持久状态，不提前修改属性（避免覆盖存档血量）；
   - 首个 server tick（`!initialApplied`）统一调用 `components.syncConfig(null)`；
   - 运行期（`initialApplied == true`）任一域数据经 `NpcDataStore` 写入且值实际变化时，自动触发 `components.syncConfig(domain)` 与 `NpcEventBus.fireConfigChanged(this, domain)`。
3. **伤害与死亡事件顺序**：
   - `hurt`: 抗性缩放 → `NpcEventBus.fireDamaged`（扣血前，NPC 存活）→ `super.hurt` → `onAfterHurt`（阵营联防）。
   - `die`: `controls.release()` → `NpcEventBus.fireDeath` → 各组件 `onDie`（被杀台词/掉落/隐藏尸体）→ `super.die`。
4. **控制权仲裁规则**：
   - 4 个独立通道：`MOVEMENT`、`LOOK`、`FACING`、`ACTION`；
   - 优先级：`AI(0) < DIALOG(10) < ACTION_ROOT(20) < SCRIPT(30) < RIDE(40)`；
   - 链式动作（`dance -> attack`）在整条动作链结束前持续持有 `MOVEMENT@ACTION_ROOT`；释放 `ACTION_ROOT` 时不影响更高优先级的 `SCRIPT` 占用。

---

## 6. 自动化验证计划（`npcSelfTest`）

在 `src/test/kotlin/com/huashanlunjian/glbrender/npc/NpcSelfTest.kt` 建立 headless 验证套件，通过 Gradle `npcSelfTest` 任务执行：
1. **N0 数据模型与校验**：6 域默认值、越界/NaN/Infinity clamp、`NpcLootProfile` 9 格规范化、`NpcClipData` epoch/phase 递增与归零、`GlbNpcAdvanced` 结构相等。
2. **N0 NBT v2 往返与旧存档迁移**：构造覆盖全部旧 `Glb*` 键（含更老的 `GlbPbr=false`）的 `CompoundTag`，验证无损迁移为 v2 六域，再验证 v2 往返完全相等。
3. **N1 控制权仲裁**：多优先级叠加/释放不误伤更高层、`ACTION_ROOT` 链式释放、`headClaimed = LOOK || FACING`。
4. **N1 路线与单点移动状态机**：`ONCE`/`LOOP`/`PINGPONG` 路线推进、半径到达与 `arriveError`、导航被 AI 误停后自动重发、连续 3 次寻路失败进入 `BLOCKED`、跟随停步与丢失目标保持占用。
5. **N1 朝向与动作控制器**：`FacingMath` 角度归一化/最短路径步进/0-tick snap、动作计时归零、重复动作 epoch 递增、rooted 动作占/释 `ACTION_ROOT`、死亡取消。
6. **N2 纯规则**：`FactionRules` 友方/敌方/无阵营判定、`DialogueLinePicker` 顺序游标与 `@target` 替换、`GlbNpcStats` 伤害抗性倍率。
7. **静态边界审计**：确认 `GlbNpc` 及 `npc/component/**` 零 `npc.script.*` 硬依赖，确认全项目仅 `GlbNpc.kt` 调用 `SynchedEntityData.defineId`。

---

## 7. 实施结果

### 7.1 核心旧文件瘦身对照（`Get-Content | Measure-Object -Line` 口径）

| 文件 | 重构前 | 重构后 | 变化 |
|---|---:|---:|---|
| `npc/GlbNpc.kt` | 718 | 339 | -53%，仅留 `PathfinderMob` 宿主壳 + 集中 11 槽 `defineId` + 钩子转发 |
| `npc/GlbNpcConfig.kt` | 505 | 144 | -71%，转为对 `NpcDataStore` 的薄兼容外观，零 `defineId` |
| `npc/GlbNpcBehavior.kt` | 542 | 65 | -88%，转为对 `NpcControlHub` 的薄兼容外观 |
| `npc/GlbNpcAction.kt` | 55 | 47 | 移除 `SynchedEntityData`，转为可扩展纯动作词表注册表 |
| `npc/GlbNpcGoals.kt` | 678 | 已删除 | 拆入 `npc/ai/` 5 个领域 Goal 文件 + 去重 `GlbShelterGoalBase` |
| `npc/GlbNpcNavigation.kt` | 45 | 已删除 | 迁至 `npc/ai/GlbNpcNavigation.kt` |
| `npc/net/GlbNpcPayloads.kt` | 396 | 387 | 消除重复 clamp 与手工 `applyMaxHealth/applyStats/applyAi` 样板 |

### 7.2 新增子包分布

| 层级与子包 | 文件数 | 行数 | 说明 |
|---|---:|---:|---|
| N0 `npc/data/` | 7 | 778 | 6 域不可变数据模型 + `NpcLootProfile` + `NpcProfileSnapshot`（v2 + v1 迁移）+ `NpcDataStore` |
| N1 `npc/control/` | 6 | 839 | `ControlArbitrator` + 4 个正交控制器（Locomotion/Look/Facing/Action）+ `NpcControlHub` |
| N2 `npc/component/` | 7 | 767 | `NpcComponent` / `NpcComponentHost` + 6 个标准组件 + 纯规则（`FactionRules` / `DialogueLinePicker` / `LifecycleRules`） |
| N3 `npc/ai/` | 7 | 671 | `NpcGoalPriority` / `NpcGoalRegistrar` + 5 领域 Goal 文件 + `GlbNpcNavigation` |
| N4 `npc/event/` | 1 | 54 | `NpcEventBus` / `NpcEventListener`（由 `GlbRenderContent` 注册 `GlbNpcScripts.listener`） |
| 自测 `tools/NpcSelfTest.kt` | 1 | 521 | 7 组 headless 回归自测 + 静态边界检查 |

### 7.3 实施过程中自测捕获并顺手修复的 2 个隐性缺陷

1. **`GlbNpcStats.<clinit>` 早期强引用 `MobEffects`**：原先伴生对象静态初始化即读取 `MobEffects.POISON` 等，导致任意离线/无 Bootstrap 环境构造 `GlbNpcStats` 即触发 `BuiltInRegistries` 崩溃；已改为按需 `effectHolderFor(index)` 延迟解析。
2. **`FacingMath.rotateTowards` 未做区间归一化**：连续多轮转向后 `yBodyRot` 会无界累积超出 `[-180, 180)`；已补齐 `wrapDegrees(...)` 包装，保证角度永不漂移且与 `Mth.rotLerp` 完全兼容。

### 7.4 全量验证与边界审计

| 检查项 | 结果 |
|---|---|
| `.\gradlew.bat build` | PASS（产物 `build/libs/glbrender-0.1.0.jar`，8.90 MB，含 122 个 N0–N4 class） |
| `npcSelfTest` | PASS（7/7 suites：N0 校验、NBT v2 往返 & v1 迁移、控制权仲裁、路线/移动状态机、朝向/动作、纯领域规则、静态边界） |
| `layoutSelfTest` / `glSelfTest` / `renderEngineSelfTest` / `assetPoseSelfTest` / `entitySelfTest` | 全部 PASS（10 + GL + 8 + 8 + 7 项零失败） |
| `scriptSelfTest` / `sceneSelfTest` | 全部 PASS |
| 静态边界：调用 `SynchedEntityData.defineId` 的文件 | **仅 `npc/GlbNpc.kt`**（11 槽，消除原有 29 条跨类 `defineId` WARN） |
| 静态边界：核心 `npc/` 对 `npc.script.*` 的反向依赖 | **0** |
| 静态边界：`:glb-core` 对 Minecraft / NeoForge 的导入 | **0** |
