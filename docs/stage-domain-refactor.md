# 演出与业务领域接口层架构规格（S0–S4）

> 目标：将原本揉合在 `GlbScriptApi.kt`（925 行）、`GlbNpcScripts.kt`（315 行）、`GlbCameraController.kt`（425 行）、`GlbNpcEffects.kt`（99 行）中的演出/业务领域逻辑彻底从 Nashorn 脚本包装类与 Minecraft 客户端渲染对象中解耦，抽离为独立可复用、可无头自测的 **S0–S4 五层演出领域框架**，同时保持既有 JS 脚本 API、网络线协议与外部工具链 100% 向后兼容。

---

## 1. 现状问题清单

1. **业务领域能力焊死在 JS 包装类 `GlbScriptApi.kt`（925 行）**：
   - `GlbScriptNpc`（650 行）同时承担感知查询、瞬态特效发包与粒子告警去重、路径/朝向/跟随/攻击动作、强制动画与演播时钟、渲染外观意图与计时器 6 类职责，直接操作 `PacketDistributor`、`BuiltInRegistries`、`GlbNpcWorldData` 和旧兼容壳 `GlbNpcConfig` / `GlbNpcBehavior`。
   - `GlbScriptPlayer`（206 行）直接进行镜头参数校验并构造 `ScriptCameraPacket` / `ScriptCameraLensPacket` 发包。
   - 非脚本调用方（未来指令、数据驱动演出播放器、编辑器预览、第三方扩展）无法复用这些能力；且真实业务校验代码无法在无 Minecraft 环境下测试（`ScriptSelfTest` 只能用 500 行 `FakeNpc`/`FakePlayer` 模拟）。
2. **客户端镜头与特效状态机与 MC 全局单例强耦合**：
   - `GlbCameraController`（425 行）把平滑切镜、跨 ±180° 插值、attach 实体消失退回、reset 无缝接管、FOV/Roll 独立生命周期、障碍快进慢出阻尼全部和 `Minecraft.getInstance()` / `System.nanoTime()` / `ClipContext` 揉在一起。
   - `GlbNpcEffects`（99 行）把 Flash 颜色混合线性淡出、Bubble 尾段淡出状态机和 `Minecraft.getInstance().level`、`Component`、`System.nanoTime()` 耦合在一起。
3. **演出基础设施归属倒置**：
   - `GlbCameraMath` 放在 `npc/script/`，导致 `client/npc/GlbCameraController` 反向依赖脚本包。
   - 演员名册（`GlbScriptCast`）与演出时钟（`GlbScriptStage`）、实体计时器（`GlbScriptTimers`）都私有挂在 `GlbNpcScripts` 中，且脚本 `reload()` 会误清活跃演员表。
4. **脚本引擎与全局服务缺乏扩展抽象**：
   - `GlbScriptEngines` 直接返回原始 `javax.script.ScriptEngine`，未抽象引擎适配器接口；`GlbNpcScripts` 的全局绑定硬编码为 `cast`，缺乏外部领域服务的注册扩展点。

---

## 2. 已拍板的 4 项架构决策（全方案 A）

| 决策项 | 拍板结论 |
|---|---|
| 1. 包结构与分层 | 新建独立领域包 `com.huashanlunjian.glbrender.stage/{model,runtime,service}`（S0–S2），将 `npc/script/` 收敛为纯 JS 适配壳（S3），并将 `client/npc/` 相机与特效状态机抽离为纯 JVM 可测内核（S4） |
| 2. 本轮重构范围 | 聚焦演出/业务领域接口层 S0–S4 + `stageSelfTest`，保持既有网络线协议（`ScriptCamera*`/`ScriptEffect*`/`*ScriptConsole*`）与 `GlbNpcClientHooks` 不变（S2C 总线留到下一轮） |
| 3. 扩展点与能力边界 | 保持现有 JS API 与游戏行为 100% 等价，不凭空新增未落地的演出功能；清晰抽象领域子服务接口、脚本引擎接口 `ScriptRuntimeEngine`/`ScriptEngineProvider` 与全局绑定注册点 |
| 4. 演员表生命周期 | 将 `StageCastRegistry` 提升为 `StageWorld` 拥有的独立领域服务，直接订阅 `NpcEventBus` 维护活跃 NPC，与 `GlbNpcScripts.reload()` 解耦（对外 `cast.named`/`byUuid`/`size` 100% 兼容） |

---

## 3. 五层架构总览（S0–S4）

```
com.huashanlunjian.glbrender
├── stage/
│   ├── model/       S0 纯 JVM 领域值对象、数学与单一真相校验（零 MC / 零 npc / 零 client）
│   │   ├── StageMath.kt         StageVec3 + lookAngles / lookPoint / forwardStep / easeSmoothstep / wrapDegrees / blendRgb
│   │   ├── StageSpecs.kt        Perception / Move / Path / Attack / Appearance / ClipMode / Timer 规范与校验
│   │   ├── CameraIntent.kt      CameraShot 密封意图模型 + CameraLensIntent + CameraIntentFactory
│   │   └── StageEffect.kt       StageEffectCommand 密封命令模型 + StageEffectFactory
│   ├── runtime/     S1 纯 JVM 演出运行时内核（零 MC / 零 npc / 零 client）
│   │   ├── StageTimeline.kt     StageCondition / StageTimeline / StageCueGroup（通用演出时间轴与场景任务组）
│   │   ├── ActorTimerTable.kt   通用实体计时器表
│   │   ├── StageCastRegistry.kt 泛型弱引用演员名册
│   │   ├── CameraRigState.kt    纯 JVM 镜头与光学镜片状态机（可注入时钟与世界视图）
│   │   └── StageEffectState.kt  纯 JVM Flash / Bubble 淡出与颜色混合状态机（可注入时钟）
│   └── service/     S2 服务端演出领域门面与传输层（对接 N0–N2 内核，零 npc.script 依赖）
│       ├── StageTransport.kt    StageTransport 抽象 + MinecraftStageTransport + Packet 双向映射 + 诊断去重器
│       ├── StageActor.kt        StageActor + 5 领域子服务（ActorPerception / ActorMovement / ActorPerformance / ActorAppearance / ActorEffects）
│       ├── StageAudience.kt     StageAudience + CameraDirector
│       └── StageWorld.kt        全局演员表、计时器表、NpcEventBus 监听器、演员/观众门面工厂
├── npc/script/      S3 纯脚本运行时适配层（瘦身，100% 保持 JS 兼容）
│   ├── ScriptRuntimeEngine.kt   ScriptRuntimeEngine / ScriptEngineProvider 抽象与 JSR-223 适配器
│   ├── GlbScriptEngines.kt      可扩展引擎注册表（默认注册 Nashorn 沙箱提供者）
│   ├── GlbScriptHost.kt         基于 ScriptRuntimeEngine 的脚本宿主（保留 ScriptEngine 兼容构造）
│   ├── GlbScriptApi.kt          薄 JS 适配层（委托 StageActor / StageAudience，零直接发包/注册表访问）
│   ├── GlbNpcScripts.kt         脚本生命周期、错误熔断、控制台快照 + registerGlobalBinding 扩展点
│   ├── GlbCameraMath.kt         薄兼容委托 -> StageMath
│   ├── GlbScriptStage.kt        薄兼容委托 -> StageTimeline / StageCueGroup
│   ├── GlbScriptTimers.kt       薄兼容委托 -> ActorTimerTable
│   └── GlbScriptCast.kt         薄兼容委托 -> StageWorld.cast
└── client/npc/      S4 客户端薄适配壳（零 npc.script 依赖）
    ├── GlbCameraController.kt   Minecraft CameraWorldView 适配 + 委托 CameraRigState
    └── GlbNpcEffects.kt         UUID/Component 适配 + 委托 StageEffectState
```

---

## 4. 静态依赖红线

| 模块 | 允许依赖 | 严禁依赖 |
|---|---|---|
| `stage/model/` | Kotlin stdlib + JDK | `net.minecraft.*`, `net.neoforged.*`, `npc.*`, `client.*` |
| `stage/runtime/` | `stage/model/` + Kotlin stdlib + JDK | `net.minecraft.*`, `net.neoforged.*`, `npc.*`, `client.*` |
| `stage/service/` | `stage/{model,runtime}/`, `npc.*`（N0–N4）, `npc.world.*`, `npc.net.*` | `npc.script.*`, `client.*` |
| `npc/script/GlbScriptApi.kt` | `stage/*`, `npc.GlbNpc` 等薄类型 | `PacketDistributor`, `BuiltInRegistries`, `GlbNpcWorldData` |
| `client/npc/GlbCameraController.kt` | `stage/{model,runtime}/`, `npc.net.*`, MC client | `npc.script.*` |

---

## 5. 向后兼容契约

1. **JS 脚本 API 零破坏**：`GlbScriptNpc`、`GlbScriptPlayer`、`GlbScriptEvent*`、`GlbScriptStage`、`GlbScriptScene`、`GlbScriptCast` 的所有公开方法名、`@JvmOverloads` 重载形态、返回值类型（含 `Array<GlbScriptNpc>`、`Array<GlbScriptPlayer>`、小写 `moveState` 字符串）与默认参数 100% 保留。
2. **网络线协议零变化**：`ScriptCameraPacket`、`ScriptCameraLensPacket`、`ScriptEffectPacket`、`RequestScriptConsolePacket`、`SyncScriptConsolePacket` 的包 ID 与 `StreamCodec` 编码格式完全不变。
3. **事件顺序契约**：`GlbRenderContent` 中 `StageWorld.npcEventListener` 先于 `GlbNpcScripts.listener` 注册在 `NpcEventBus` 上，保证任何脚本回调执行前演员已注册在 `StageWorld.cast` 中；NPC 死亡时清理其计时器。

---

## 6. 实施与验证结果

### 6.1 模块体积与瘦身对比

- 新增 `stage/` 领域层（13 文件 / 1,754 行；JAR 产物打包 69 个 `stage/` class）：
  - **S0 `stage/model/`**（4 文件 / 364 行，纯 JVM）：`StageMath.kt`（106）、`CameraIntent.kt`（100）、`StageSpecs.kt`（97）、`StageEffect.kt`（61）
  - **S1 `stage/runtime/`**（5 文件 / 650 行，纯 JVM）：`CameraRigState.kt`（321）、`StageTimeline.kt`（155）、`StageEffectState.kt`（75）、`ActorTimerTable.kt`（50）、`StageCastRegistry.kt`（49）
  - **S2 `stage/service/`**（4 文件 / 740 行）：`StageActor.kt`（356）、`StageTransport.kt`（222）、`StageAudience.kt`（89）、`StageWorld.kt`（73）
- 既有脚本与客户端文件瘦身（PS `Measure-Object -Line`）：
  - `npc/script/GlbScriptApi.kt`：**925 → 246 行（-73%）**
  - `npc/script/GlbNpcScripts.kt`：**315 → 242 行（-23%）**（并新增 `registerGlobalBinding` 扩展点）
  - `npc/script/GlbScriptStage.kt`：**237 → 52 行（-78%）**
  - `npc/script/GlbScriptTimers.kt`：**66 → 18 行（-73%）**
  - `npc/script/GlbScriptCast.kt`：**63 → 20 行（-68%）**
  - `npc/script/GlbCameraMath.kt`：**40 → 18 行（-55%）**
  - `npc/script/ScriptRuntimeEngine.kt`：**新增 44 行**（`ScriptRuntimeEngine` / `ScriptEngineProvider` / `Jsr223ScriptRuntimeEngine`）
  - `client/npc/GlbCameraController.kt`：**425 → 102 行（-76%）**
  - `client/npc/GlbNpcEffects.kt`：**99 → 45 行（-55%）**
- 新增无头自测：`tools/StageSelfTest.kt`（504 行，Gradle 任务 `stageSelfTest`）。

### 6.2 全量构建、自测回归与边界审计

执行命令：
```powershell
.\gradlew.bat build layoutSelfTest glSelfTest renderEngineSelfTest assetPoseSelfTest entitySelfTest npcSelfTest stageSelfTest scriptSelfTest sceneSelfTest --console=plain
```

- **结果**：`BUILD SUCCESSFUL in 17s`，产物 `build/libs/glbrender-0.1.0.jar`（9.05 MB，含 69 个 `stage/` class）。
- **9 套自测全部通过**：
  - `stageSelfTest`：**7/7 suites PASS**（S0 数学与校验、S1 时间轴与计时器、S1 演员名册、S1 镜头状态机全模式与避障/切世界/死亡释放、S1 特效淡出状态机、S2/S3 协议双向映射/诊断去重/可插拔脚本引擎与全局绑定、静态架构边界）
  - `scriptSelfTest`：**PASS**（Nashorn 沙箱、`stage`/`scene`/`until`、全部示例脚本 `stage_demo`/`npc_example`/`duel_demo`/`camera_demo`/`effects_demo`/`move_demo`/`chase_168`）
  - `sceneSelfTest`：**PASS**（全部场景产物、合约与负向控制）
  - `npcSelfTest`：**7/7 suites PASS**
  - 渲染回归：`layoutSelfTest`（10/10）、`glSelfTest`（PASS）、`renderEngineSelfTest`（8/8）、`assetPoseSelfTest`（8/8）、`entitySelfTest`（7/7）全部通过。
- **静态边界审计**：
  - `stage/model/` 与 `stage/runtime/` 对 Minecraft / NeoForge / `npc.*` / `client.*` 的导入：**0**
  - `stage/service/` 对 `npc.script.*` 与 `client.*` 的导入：**0**
  - `client/` 对 `npc.script.GlbCameraMath` 的反向导入：**0**
  - `npc/script/GlbScriptApi.kt` 对 `PacketDistributor` / `BuiltInRegistries` / `GlbNpcWorldData` / `GlbNpcConfig` / `GlbNpcBehavior` 的直接导入：**0**
