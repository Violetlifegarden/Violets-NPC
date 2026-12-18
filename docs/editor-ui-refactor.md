# Phase 5: 编辑器 UI 与可插拔 Tab / 子面板框架重构规格（U0–U4）

## 1. 背景与目标

前四个重构阶段已将渲染管线（R0–R4）、NPC 实体核心（N0–N4）、演出/脚本域（S0–S4）与网络/桥接/编辑会话层（P0–P4）完成了清晰的分层解耦。当前编辑器 UI 层（`GlbNpcEditorScreen` + `client/npc/editor/` 下 30 个文件）仍存在以下结构性痛点：

1. **上帝屏幕（God Screen）与脆性状态重建**：`GlbNpcEditorScreen`（441 行）同时承担容器宿主、20+ 个草稿字段、6 路发包逻辑、14 个子屏硬编码路由和 Tab 栏绘制；每次进出子屏都重建全新的 `GlbNpcEditorScreen`，导致：
   - 返回后激活 Tab 永远重置回 `Display`；
   - `Movement` 子屏返回漏传 `advanced` 草稿，`Display`/`AI`/`Inventory` 的未回包修改也会闪回旧值；
   - 若子屏期间 NPC 被移除返回 `null`，`keepMenuOnClose` 抑制过一次 `removed()` 后未主动关闭服务端菜单会话。
2. **零扩展性**：6 个内置 Tab 与 13 个子屏/预览路由全部硬编码在 `GlbNpcEditorScreen` 与 `GlbEditorContext` 的整型常量中，后续新增业务 Tab 或子面板（如演出/任务/扩展模块）必须修改核心壳。
3. **高重复面板样板**：`GlbNpcEditorScreen`、5 个子屏基类/独立子屏各自重复了面板配色常量、四边框绘制、居中坐标计算、私有 `Label` 列表、`Done` 按钮和 `returnTo` 关闭逻辑；`GlbEditorTab` 亦重复了 3 套 `stepper`/`toggle`/`cycle` 封装。
4. **缓存与事件未真正响应式接入 UI**：
   - 4 个 `GlbWorld*SubScreen` 与 3 个读取世界数据的 Advanced 子屏只在构造时拷贝快照，服务端推送新 `SyncWorldDataPacket` 时无法实时刷新；
   - `GlbClientBridge` 反向硬编码了 `if (screen is GlbScriptConsoleScreen ...)` 耦合具体 UI 类；
   - `GlbInventoryTab` 存在掉落率编辑双发 `SetConfigPacket` 问题；主 Tab 文本框未启用失焦提交，切 Tab 易丢草稿。

Phase 5 的目标是构建 **U0–U4 五层可插拔编辑器 UI 框架**，保持现有 CNPC 面板布局、配色、控件外观和 100% 既有功能无视觉回归，同时根治全部已知体验 Bug 并提供纯 JVM 无头自测覆盖。

---

## 2. 分层架构（U0–U4）与红线边界

| 层级 | 包路径 | 依赖红线 | 核心职责 |
|---|---|---|---|
| **U0 纯 JVM 内核** | `client/ui/core/` | **严禁导入** `net.minecraft.*`、`net.neoforged.*`、`com.mojang.*`、`org.lwjgl.*`、`npc.*`、`stage.*` | 开放 `EditorRoute` 路由协议、`UiNavigationStack<R>` 导航栈与 Tab 记忆、`EditorTabRegistry<C>` 声明式 Tab 注册表、`SubScreenRegistry<R, C, S>` 声明式子屏工厂表、`PagedListState` 分页状态机、`UiFormatters` 颜色/数值/坐标解析格式化 |
| **U1 主题、面板与表单基建** | `client/ui/kit/` | 允许 `net.minecraft.client.gui.*`、`net.minecraft.network.chat.*`、U0、`net/core/Subscription`；**禁止直接依赖具体 `npc/editor` 业务屏幕**（仅复用通用基础控件） | `UiTheme`（配色/尺寸/面板/槽位/滚动条绘制原语）、`PanelScreen`（非容器编辑子屏统一基类 + `Subscription` 自动生命周期管理）、`FormBuilder`（统一声明式表单构建器，含脏值去重提交） |
| **U2 会话与注册中心** | `client/npc/editor/session/` | U0 + U1 + `npc` + `net/transport` + `client/npc/world` | `NpcEditorSession`（单次编辑会话单一事实源：全量草稿、6 路 `commit*`、`UiNavigationStack`、记忆 `activeTabId`、目标失效关闭服务端菜单、兼容实现 `GlbEditorContext`）；`NpcEditorRegistry`（内置 6 Tab + 全部子屏/预览路由幂等注册，对外开放扩展） |
| **U3 壳、Tab 与子屏适配** | `client/npc/GlbNpcEditorScreen.kt`、`client/npc/editor/`、`client/npc/preview/GlbPreviewScreen.kt` | U0–U2 | 瘦身 `GlbNpcEditorScreen` 为纯容器宿主壳；保留 8 个通用控件原包路径并增强 `GlbCommitField` 支持脏值去重与失焦提交；迁移 6 Tab 与 13 子屏到 `FormBuilder` / `PanelScreen` / `NpcEditorSession`；世界数据相关子屏订阅 `GlbNpcWorldCache` 自动刷新；`GlbScriptConsoleScreen` 自主订阅 `ClientNetEvent.ScriptConsoleSynced`，解除 `GlbClientBridge` 耦合；`GlbPreviewScreen` 轻接入 `UiTheme` 与会话导航（零 3D 渲染改动） |
| **U4 无头验证套件** | `tools/UiSelfTest.kt` | Gradle `uiSelfTest` | 纯 JVM 验证 U0 全组件、表单/格式边界、导航/会话/分页状态机、注册表冲突回滚，以及全工程 UI 分层静态边界审计 |

---

## 3. 核心机制设计

### 3.1 会话与导航生命周期（根治 4 项 Bug）

- 打开 `GlbNpcEditorScreen` 时仅在根打开创建一次 `NpcEditorSession`；进入任意子屏或预览屏均共享同一 `NpcEditorSession` 实例。
- `NpcEditorSession` 内部持有 `UiNavigationStack<EditorRoute>` 与 `activeTabId`：
  - `navigate(route)`：主容器屏幕挂起一次菜单关闭（`suspendMenuClose()`），由 `NpcEditorRegistry.createSubScreen(route, session)` 生成子屏并切换；
  - `pop()`：弹出当前路由。若栈非空且目标路由仍有效，直接打开上一级子屏；若返回根且 `session.isTargetValid()` 为真，用**同一个 `NpcEditorSession`** 重新托管 `GlbNpcEditorScreen`（自动恢复原 `activeTabId` 与完整草稿）；若 NPC 已被移除，调用 `session.closeSession()` 主动触发 `player.closeContainer()` 并回到游戏界面。
- `PanelScreen.track(subscription)` 收集本屏注册的所有 `Subscription`（如 `GlbNpcWorldCache.subscribe`、`ClientEventDispatcher.subscribe`），在 `removed()` 时无条件全部退订并清空，杜绝窗口关闭后内存/回调泄漏。

### 3.2 脏值去重与统一失焦提交

- `GlbCommitField` 新增 `lastCommitted` 追踪与 `commitIfDirty()`：
  - 按 Enter 或失焦（`commitOnBlur = true`）时仅在当前文本与 `lastCommitted` 不同时触发 `onCommit` 并更新 `lastCommitted`；
  - 切换 Tab 或跳转子屏前，`GlbNpcEditorScreen` 自动清焦当前焦点控件，确保编辑中的 Name/Tint/Dialog/Drop 等文本无损提交且绝不产生冗余空包。

### 3.3 响应式世界缓存与去耦合事件流

- `GlbWorldSubScreen` 在 `init()` 中通过 `track(GlbNpcWorldCache.subscribe { data, _ -> ... })` 订阅服务端权威快照：收到新快照后调用子类 `syncFromWorldCache(data)` 同步最新列表并按 `PagedListState` 保持安全页码后重建控件（若当前无焦点文本输入冲突则实时刷新，确保多 OP 同步与非 OP 被拒校正）。
- `GlbFactionSubScreen`、`GlbNpcDialogsSubScreen`、`GlbLinkedNpcSubScreen` 同样订阅 `GlbNpcWorldCache`，世界侧改名/增删即时体现在选项列表中。
- `GlbScriptConsoleScreen` 在 `init()` 中通过 `track(ClientEventDispatcher.subscribe<ClientNetEvent.ScriptConsoleSynced> { ... })` 自行过滤 `entityId` 接收快照；`GlbClientBridge` 不再导入或感知 `GlbScriptConsoleScreen`。

### 3.4 可插拔扩展点

新增业务模块无需修改任何编辑器内核类，只需在客户端初始化阶段调用：

```kotlin
NpcEditorRegistry.registerTab(
    moduleId = "my_module",
    descriptor = EditorTabDescriptor(
        id = "stage_director",
        title = "Stage",
        order = 600,
        factory = { session -> MyStageTab(session) },
    ),
)
NpcEditorRegistry.registerSubScreen(
    moduleId = "my_module",
    routeType = MyCustomRoute::class.java,
    factory = { route, session -> MyCustomSubScreen(route, session) },
)
```

---

## 4. 文件变更计划

- **新增 U0（`client/ui/core/`）**：`EditorRoute.kt`、`UiNavigationStack.kt`、`EditorTabRegistry.kt`、`SubScreenRegistry.kt`、`PagedListState.kt`、`UiFormatters.kt`
- **新增 U1（`client/ui/kit/`）**：`UiTheme.kt`、`PanelScreen.kt`、`FormBuilder.kt`
- **新增 U2（`client/npc/editor/session/`）**：`NpcEditorSession.kt`、`NpcEditorRegistry.kt`
- **改造 U3**：`GlbNpcEditorScreen.kt`、`GlbClientBridge.kt`、`GlbNpcClient.kt`、`GlbCommitField.kt`、`GlbEditorContext.kt`、`GlbEditorTab.kt`、6 个 Tab、13 个子屏、`GlbPreviewScreen.kt`
- **新增 U4**：`tools/UiSelfTest.kt` + `build.gradle` `uiSelfTest` 任务

---

## 5. 验收红线

1. `client/ui/core/` 对 MC / NeoForge / Mojang / LWJGL / `npc.*` / `stage.*` 导入数为 **0**。
2. `client/ui/kit/` 对 `GlbNpcEditorScreen`、具体 `Glb*Tab`、具体 `Glb*SubScreen` 导入数为 **0**。
3. `GlbClientBridge.kt` 对 `client/npc/editor/` 导入数为 **0**。
4. `GlbNpcEditorScreen.kt` 不直接导入具体子屏实现类（除通过 `NpcEditorRegistry` / `NpcEditorSession`）。
5. 全部子屏共用 `UiTheme` / `PanelScreen`，消除重复的 `PANEL_BG` / `PANEL_BORDER` / 4 边 `g.fill` 样板。
6. 全量构建 `build` 零编译告警，所有自测任务（含新增 `uiSelfTest`）100% 通过。

---

## 6. 实测验证结果

### 6.1 分层体量与瘦身对比

| 层级 / 文件 | 指标 | 说明 |
|---|---|---|
| **U0 `client/ui/core/`** | 6 文件 / 526 行 | 纯 JVM 零 MC 依赖（`EditorRoute`, `UiNavigationStack`, `EditorTabRegistry`, `SubScreenRegistry`, `PagedListState`, `UiFormatters`） |
| **U1 `client/ui/kit/`** | 3 文件 / 408 行 | `UiTheme`、`PanelScreen`、`FormBuilder`（集中面板绘制、表单 DSL、订阅生命周期自动回收） |
| **U2 `client/npc/editor/session/`** | 2 文件 / 507 行 | `NpcEditorSession`（统一草稿/导航/发包/目标失效关闭会话）+ `NpcEditorRegistry`（6 内置 Tab + 15 条子屏路由，可插拔扩展） |
| **U3 壳与核心子屏瘦身** | `GlbNpcEditorScreen` 441→184 行 (-58%)<br>`GlbEditorTab` 263→183 行 (-30%)<br>`GlbStatsSubScreen` 230→150 行 (-35%)<br>`GlbMovementSubScreen` 118→39 行 (-67%)<br>`GlbAdvancedSubScreen` 106→50 行 (-53%)<br>`GlbScriptSubScreen` 90→40 行 (-56%)<br>`GlbWorldSubScreen` 163→127 行 (-22%)<br>`GlbClientBridge` 77→70 行 | 全部子屏迁至 `PanelScreen` / `UiTheme` / `FormBuilder`；4 个世界子屏与 3 个引用世界数据的 Advanced 子屏响应式订阅 `GlbNpcWorldCache`；`GlbScriptConsoleScreen` 自主订阅 `ClientNetEvent.ScriptConsoleSynced`，彻底解除 `GlbClientBridge` 对具体编辑器屏的依赖；`GlbPreviewScreen` 轻接入 `UiTheme` 与会话导航，零 3D 渲染管线改动 |
| **U4 `tools/UiSelfTest.kt`** | 1 文件 / 475 行 | 7 组无头单测 + 静态架构红线审计，接入 Gradle `uiSelfTest` |

### 6.2 已修复的体验与同步问题

1. **子屏返回保留原激活 Tab 与完整草稿**：所有子屏共享同一个 `NpcEditorSession`，返回时按 `navigation.activeTabId` 恢复原 Tab 且不再因重建屏幕丢失 `advanced`（原 `Movement` 子屏漏传）或未回包的 `config`/`script` 草稿。
2. **修复 `GlbInventoryTab` 掉落率双发 `SetConfigPacket`**：消除 lambda 中多余的 `ctx.applyConfig()`。
3. **统一失焦自动提交 + 脏值去重 + 关屏前落盘时序**：`GlbCommitField` 追踪 `lastCommitted` 避免无修改发包；`GlbNpcEditorScreen.onClose()` 在 `AbstractContainerScreen.onClose()` 发送 `ServerboundContainerClosePacket` 之前刷出未提交编辑，杜绝尾包被服务端会话守卫拒绝。
4. **目标消失自动关闭服务端菜单会话**：若子屏期间目标 NPC 被移除，`NpcEditorSession.pop()` 主动调用 `closeSession()` 执行 `player.closeContainer()` 释放服务端会话。
5. **世界数据相关子屏实时响应同步**：`GlbWorldSubScreen` 通过差量比对仅在权威快照与本地存在实际差异时刷新界面（兼顾多 OP 同步/非 OP 回滚与零焦点抖动）；`GlbFactionSubScreen`、`GlbNpcDialogsSubScreen`、`GlbLinkedNpcSubScreen` 同步响应世界表更新。

### 6.3 全量构建与 12 套自测验证

命令：`.\gradlew.bat build layoutSelfTest glSelfTest renderEngineSelfTest assetPoseSelfTest :glb-core:entitySelfTest npcSelfTest stageSelfTest netSelfTest uiSelfTest scriptSelfTest sceneSelfTest refactorE2eTest --console=plain`

- 构建结果：**`BUILD SUCCESSFUL in 28s`**（零编译告警）
- **`uiSelfTest`：7/7 suites PASS**
  1. `U0 UiNavigationStack & open EditorRoute`
  2. `U0 EditorTabRegistry ordering, visibility & conflict rollback`
  3. `U0 SubScreenRegistry typed routing, predicates & extensions`
  4. `U0 PagedListState bounds, wrap-around & mutations`
  5. `U0 UiFormatters color hex, tint & coordinate parsing`
  6. `U2 NpcEditorRegistry built-in tabs/routes & plugin extensibility`
  7. `Static UI architecture boundary audit`（5 条红线全部 0 违规）
- **既有 11 套回归全部 PASS**：`layoutSelfTest` (10/10)、`glSelfTest` (PASS)、`renderEngineSelfTest` (8/8)、`assetPoseSelfTest` (9/9)、`:glb-core:entitySelfTest` (8/8)、`npcSelfTest` (7/7)、`stageSelfTest` (7/7)、`netSelfTest` (7/7)、`scriptSelfTest` (PASS)、`sceneSelfTest` (PASS)、`refactorE2eTest` (5/5)。
- **产物体检**：`Violets-NPC/build/libs/glbrender-0.1.0.jar`（9.30 MB，已打包 54 个新增 `client/ui/` 与 `client/npc/editor/session/` class）。
