# Phase 4: 网络通信、客户端事件总线与编辑会话层重构（P0–P4）

## 1. 背景与重构目标

在完成渲染内核（`R0`–`R4`）、NPC 实体核心（`N0`–`N4`）与演出业务领域层（`S0`–`S4`）三轮重构后，横跨服务端与客户端的通信和桥接基础设施仍存在四类结构性痛点：

1. **单播回调垃圾桶 `GlbNpcClientHooks`**：7 个可写 `var` 槽位仅支持单订阅、后写静默覆盖，且把 S2C 网络包到达（镜头、镜片、特效、世界快照、脚本控制台）与实体本地交互 UI（打开对话/选择器）混杂在同一全局静态对象中。
2. **闭集硬编码注册与散落的 `PacketDistributor`**：全部 13 个 `CustomPacketPayload` 写死在 `GlbNpcPayloads.kt` 尾部的 `GlbRenderNetwork.register()` 中；`PacketDistributor.sendTo*` 散落在 6 个模块（`StageTransport`、`GlbNpcWorldEvents`、`GlbScriptConsolePackets`、`GlbNpcEditorScreen`、`GlbWorldSubScreen`、`GlbScriptConsoleScreen`），既无法扩展新协议模块，也无法做无头端到端收发拦截与单测。
3. **重复的 C2S 鉴权样板与会话清理漏洞**：7 个编辑/控制台 C2S Handler 重复手写 `enqueueWork -> ServerPlayer -> GlbNpc -> GlbNpcEditing.canEdit` 模板代码；`GlbNpcEditing` 仅靠 `GlbNpcMenu.removed` 清理会话，在玩家异常断线或切换维度时缺少自动清理，且难以无头测试。
4. **客户端世界缓存无响应式变更通知**：`GlbNpcWorldCache` 在收到 `SyncWorldDataPacket` 后只静默覆盖内存，缺乏版本号与变更订阅能力，限制了后续编辑器框架（Phase 5）的实时同步刷新。

本次重构建立独立的网络与客户端桥接包 `com.huashanlunjian.glbrender.net`，按 **P0–P4** 分层，在 **100% 保持全部 13 个既有线协议（ResourceLocation、StreamCodec 字节格式与 protocol version `"1"`）不变** 的前提下，为整个模组提供统一、可扩展、可无头测试的通信与桥接底座。

---

## 2. 分层架构（P0–P4）

```
P0  net/core/        (Pure JVM: zero MC / NeoForge / npc / stage / client)
    ├── TypedEventBus.kt        强类型事件总线、Subscription、优先级与异常隔离
    ├── EditSessionRegistry.kt  纯 JVM 编辑会话状态机、结构化 EditAuthResult、断线/切维/实体移除清理
    └── VersionedChangeNotifier.kt 版本化变更订阅通知器

P1  net/bridge/      (Common bridge contract: zero net.minecraft.client)
    ├── ClientBridgeEvent.kt    开放接口 ClientBridgeEvent + 密封 ClientNetEvent / ClientUiEvent
    └── ClientEventDispatcher.kt 全局强类型客户端事件分发总线（服务端安全 no-op）

P2  net/transport/   (Common transport & guards: zero net.minecraft.client)
    ├── NetworkGateway.kt       NetworkTransport 抽象、NeoForgeNetworkTransport（唯一 PacketDistributor 出口）、GlbNetwork
    ├── PayloadRegistry.kt      可插拔声明式 GlbPayloadRegistry（防 ID 冲突、模块幂等注册、NeoForge 绑定）
    └── ServerPacketGuards.kt   NpcEditSessions 实体适配 + ServerPacketGuards 统一 C2S 鉴权与 S2C 入队分发

P3  npc/net/ & 既有调用点迁移（100% 兼容既有线协议与公开类名）
    ├── GlbNpcPayloads.kt / GlbScriptConsolePackets.kt / GlbWorldPayloads.kt / GlbCameraPackets.kt / GlbEffectPackets.kt
    ├── GlbNpcClientHooks.kt    保留极薄 @Deprecated 兼容转发壳（自动代理到 ClientEventDispatcher）
    ├── GlbNpcEditing.kt        保留极薄 @Deprecated 兼容转发壳（委托给 NpcEditSessions）
    ├── StageTransport.kt / GlbNpcWorldEvents.kt / GlbNpcEditorScreen.kt / GlbWorldSubScreen.kt / GlbScriptConsoleScreen.kt
    └── GlbRenderContent.kt / NpcInteractionComponent.kt / GlbNpcMenu.kt（补齐登出/切维会话清理）

P4  client/npc/      (Client adapter layer)
    ├── GlbClientBridge.kt      集中管理所有客户端默认订阅（幂等 install / uninstall）
    ├── GlbNpcClient.kt         接入 GlbClientBridge + 在 sessionResetHook 中清理镜头/特效/世界缓存
    └── world/GlbNpcWorldCache.kt 接入 VersionedChangeNotifier，暴露 version() / subscribe() / clear()
```

---

## 3. 线协议 100% 兼容性清单

Protocol version 保持 `"1"`，以下全部 13 个 `CustomPacketPayload` 的 `ResourceLocation` 与二进制 Codec 字节格式保持逐字节一致：

| 方向 | Payload 类 | ResourceLocation | 鉴权 / 分发方式 |
|---|---|---|---|
| C2S | `SetModelPacket` | `glbrender:set_model` | `ServerPacketGuards.withEditSession` (`WARN`) |
| C2S | `SetConfigPacket` | `glbrender:set_config` | `ServerPacketGuards.withEditSession` (`WARN`) |
| C2S | `SetStatsPacket` | `glbrender:set_stats` | `ServerPacketGuards.withEditSession` (`WARN`) |
| C2S | `SetAiPacket` | `glbrender:set_ai` | `ServerPacketGuards.withEditSession` (`WARN`) |
| C2S | `SetAdvancedPacket` | `glbrender:set_advanced` | `ServerPacketGuards.withEditSession` (`WARN`) |
| C2S | `SetScriptPacket` | `glbrender:set_script` | `ServerPacketGuards.withEditSession` (`WARN`) |
| C2S | `RequestScriptConsolePacket` | `glbrender:request_script_console` | `ServerPacketGuards.withEditSession` (`DEBUG`) |
| C2S | `SetWorldSectionPacket` | `glbrender:set_world_section` | `ServerPacketGuards.withOpPermission(level = 2)` |
| S2C | `SyncScriptConsolePacket` | `glbrender:sync_script_console` | `ServerPacketGuards.dispatchClient(ClientNetEvent.ScriptConsoleSynced)` |
| S2C | `SyncWorldDataPacket` | `glbrender:sync_world_data` | `ServerPacketGuards.dispatchClient(ClientNetEvent.WorldDataSynced)` |
| S2C | `ScriptCameraPacket` | `glbrender:script_camera` | 有限值/模式前置校验 -> `ClientNetEvent.CameraShotReceived` |
| S2C | `ScriptCameraLensPacket` | `glbrender:script_camera_lens` | 有限值前置校验 -> `ClientNetEvent.CameraLensReceived` |
| S2C | `ScriptEffectPacket` | `glbrender:script_effect` | 种类/文本前置校验 -> `ClientNetEvent.StageEffectReceived` |

---

## 4. 静态依赖红线（纳入 `netSelfTest` 自动强制校验）

1. **`net/core/` 纯 JVM 边界**：禁止导入 `net.minecraft.*`、`net.neoforged.*`、`com.huashanlunjian.glbrender.npc.*`、`com.huashanlunjian.glbrender.stage.*`、`com.huashanlunjian.glbrender.client.*`。
2. **`net/bridge/` 与 `net/transport/` 双端安全边界**：禁止导入 `net.minecraft.client.*` 与 `com.huashanlunjian.glbrender.client.*`。
3. **唯一 `PacketDistributor` 出口**：除 `net/transport/NetworkGateway.kt`（及测试文件 `tools/`）外，全工程源码禁止直接导入 `net.neoforged.neoforge.network.PacketDistributor`。
4. **旧静态钩子清零**：除兼容壳 `npc/GlbNpcClientHooks.kt` 本身（及测试文件 `tools/`）外，全工程源码禁止导入 `com.huashanlunjian.glbrender.npc.GlbNpcClientHooks`。

---

## 5. 可扩展插槽

- **协议模块扩展**：任意新子系统调用 `GlbPayloadRegistry.registerModule("my_module") { ... }` 即可注册 C2S/S2C Payload，无需修改 `GlbNpcPayloads.kt` 或 `GlbRenderNetwork`。
- **客户端事件扩展**：任意新模块可实现 `ClientBridgeEvent` 并通过 `ClientEventDispatcher.subscribe` / `publish` 解耦双端事件，支持多订阅者、优先级排序与异常隔离。
- **传输后端替换**：通过 `GlbNetwork.transport` 可在测试或代理环境下替换 `NeoForgeNetworkTransport`，支持全链路报文录制与回放。
- **世界缓存响应式订阅**：UI 界面（含后续 Phase 5 编辑器）通过 `GlbNpcWorldCache.subscribe { data, version -> ... }` 订阅世界快照变更，并在关闭界面时 `Subscription.unsubscribe()` 自动释放。

---

## 6. 实测指标与验证结果

### 6.1 模块规模

| 层级 | 包路径 | 文件 / 行数 | 核心产出 |
|---|---|---:|---|
| **P0 纯 JVM 内核** | `net/core/` | 3 文件 / 335 行 | `TypedEventBus.kt` (172)、`EditSessionRegistry.kt` (111)、`VersionedChangeNotifier.kt` (52) |
| **P1 客户端桥接协议** | `net/bridge/` | 2 文件 / 93 行 | `ClientBridgeEvent.kt` (47)、`ClientEventDispatcher.kt` (46) |
| **P2 传输与鉴权网关** | `net/transport/` | 3 文件 / 339 行 | `NetworkGateway.kt` (69)、`PayloadRegistry.kt` (132)、`ServerPacketGuards.kt` (138) |
| **P3 协议包与兼容层** | `npc/net/` + `npc/` | 7 文件 / 919 行 | 6 个既有协议文件全面接入 `ServerPacketGuards` / `GlbNetwork` / `GlbPayloadRegistry`；`GlbNpcEditing` (40→20) 与 `GlbNpcClientHooks` (100) 转为 `@Deprecated` 透明转发壳 |
| **P4 客户端适配层** | `client/npc/` | 3 文件 / 197 行 | 新增 `GlbClientBridge.kt` (77)；`GlbNpcClient.kt` (89→64)；`GlbNpcWorldCache.kt` (30→56，新增版本化变更订阅与 `clear()`) |
| **无头自测套件** | `tools/NetSelfTest.kt` | 1 文件 / 680 行 | 7 组测试（含全部 13 个 Payload 的真实 `RegistryFriendlyByteBuf` 字节级编解码往返与静态红线审计） |

### 6.2 全量验证结果

执行 `.\gradlew.bat build layoutSelfTest glSelfTest renderEngineSelfTest assetPoseSelfTest entitySelfTest npcSelfTest stageSelfTest netSelfTest scriptSelfTest sceneSelfTest --console=plain`（**零编译告警，`BUILD SUCCESSFUL in 18s`**）：

- **`netSelfTest`**：**7/7 suites PASS**
  1. `P0 TypedEventBus`（优先级 + 同优先级 FIFO、全局监听混合排序、回调内幂等退订、异常隔离）
  2. `P0 EditSessionRegistry`（全部 6 种 `EditAuthResult`、同玩家覆盖、`closeIfMatching` 防误关、断线清理、跨维清理、实体移除批量清理）
  3. `P0/P4 VersionedChangeNotifier & GlbNpcWorldCache`（单调版本号、异常隔离、`apply`/`clear` 实时订阅通知）
  4. `P1 ClientEventDispatcher & GlbNpcClientHooks`（开放自定义事件扩展 + 旧 7 槽位与新总线共存/替换无泄漏/置空退订）
  5. `P2 PayloadRegistry & GlbNetwork`（4 模块 / 13 个内建 Payload ID 与方向清单校验、协议版本 `"1"`、幂等模块注册与 ID 冲突回滚、可替换 `NetworkTransport` 网关）
  6. `P3 Wire codecs & S2C guards`（全部 13 个既有 Payload 真实 `RegistryFriendlyByteBuf` 编解码往返 + `Float.NaN`/越界钳位 + 非法 S2C 拦截）
  7. `Static architecture boundaries`（全部红线 0 违规）
- **既有全套回归**：`npcSelfTest` (7/7)、`stageSelfTest` (7/7)、`scriptSelfTest` (PASS)、`sceneSelfTest` (PASS)、`layoutSelfTest` (10/10)、`glSelfTest` (PASS)、`renderEngineSelfTest` (8/8)、`assetPoseSelfTest` (8/8)、`entitySelfTest` (7/7) 全部通过。
- **静态红线实测**：
  - `net/core/` 对 MC / NeoForge / `npc.*` / `stage.*` / `client.*` 的导入：**0**
  - `net/bridge/` 与 `net/transport/` 对 `net.minecraft.client.*` / `client.*` 的导入：**0**
  - 非 `net/transport/NetworkGateway.kt` 源码对 `PacketDistributor` 的直接导入：**0**
  - 非兼容壳源码对 `GlbNpcClientHooks` / `GlbNpcEditing` 的直接导入：**0**
- **产物校验**：`Violets-NPC/build/libs/glbrender-0.1.0.jar`（9.16 MB，包含 38 个 `net/` class）。
