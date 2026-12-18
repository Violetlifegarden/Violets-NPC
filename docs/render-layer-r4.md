# 渲染层 R4：Minecraft 适配层（定稿草案 v1）

> 定位：R0–R3 已经在 `:glb-core` 里把「GL / 资产 / 姿态」做成了零 MC 依赖的底座。R4 是**最后一层薄适配**：
> 把 Minecraft 的实体、物品、字体、事件总线接到底座上，并且**只在这里**允许出现 `net.minecraft.*`。
>
> 本文件是施工前的边界与接口定稿。确认后再改代码。

---

## 0. 现状盘点（R4 要解决的问题）

| 位置 | 行数 | 问题 |
|---|---|---|
| `client/GlbrenderClient.kt` | 676 | 混了 5 件事：按键、玩家模型替换、第一人称手臂、开发捕获/自动进世界/看门狗、`-Dglbrender.*` 解析。 |
| `client/npc/GlbNpcModels.kt` | 238 | 与 `GlbrenderClient` **重复**一整套：取实例 → 建 `PoseContext` → 求姿态 → 组身体矩阵 → 提队 → 手持物。 |
| `client/npc/GlbNpcRenderer.kt` | 218 | 标记行/气泡/名牌抬高/阴影半径/视锥剔除，各自重算 `modelTopHeight`。 |
| `client/npc/GlbNpcEffects.kt` | 81 | 闪白/气泡状态与绘制耦合，没有「外观修饰器」这一层。 |
| `mixin/MinecraftUpdateTitleMixin.java` | 78 | 只做启动冒烟测试，却占着 mixin 配置；生产 mixin 已经有三条，不需要它来证明通道。 |

重复的具体代码（逐行对比 `GlbNpcModels.renderHeldItem` 与 `GlbrenderClient.renderHeldItem`）：
socket 解析、`itemLocalMatrix` 组装、pose/normal 矩阵写入、`itemRenderer.renderStatic` 调用**完全同构**，只有
「缩放/偏移/旋转从哪来」和「给哪个实体」不同。

**结论：R4 的核心价值不是再包一层，而是把「实体 → 一帧绘制」这条主干收成一份实现，让 NPC / 玩家 / 未来的任意 GLB 实体都只是配置差异。**

---

## 1. 依赖规则

```
R1 engine ─┐
R2 asset  ─┼─→ R4a 通用实体编排（:glb-core, render.entity, 零 MC）
R3 pose   ─┘         │
                     ▼
              R4b Minecraft 适配（主模块，client/render/entity）
```

- **R4a 零 MC**，与 R0–R3 同规则：`glb-core/src` 下继续禁止 `net.minecraft` / `com.mojang` / `net.neoforged`。
- **R4b 唯一允许**触碰 Minecraft 的渲染层；除 R4a 外不得反向依赖 R3 以下的具体实现细节（只用公开 API）。
- R4 不放任何业务语义（NPC 配置、脚本、编辑器状态）；这些通过适配器由消费方注入。
- R4a 不允许出现 `PoseStack` / `BufferSource` / `Font` / `ItemRenderer`；附件里「画」的部分全部留在 R4b。

---

## 2. R4a：通用实体渲染编排（`:glb-core` / `com.huashanlunjian.glbrender.render.entity`）

### 2.1 外观与修饰器 `EntityAppearance.kt`

```kotlin
/** 一帧内某个实体的最终外观参数（已过视觉修饰器链）。纯值，无 GL/MC 依赖。 */
data class EntityAppearance(
    val visible: Boolean = true,
    val tint: RgbaColor = ModelRenderRequest.WHITE_TINT,
    val materialMode: Int = MaterialMode.DEFAULT,
    val light: Int = 0,                         // packedLight
    val overlay: Int = GlbOverlay.NO_OVERLAY,   // hurt/death 闪红
    val depthTest: Boolean = true,
)

/** 可组合的外观修饰器：受击闪白、脚本染色、隐身、发光、调试高亮…… */
fun interface VisualModifier<T> {
    fun apply(entity: T, appearance: EntityAppearance): EntityAppearance
}

/** 按注册顺序链式应用；空列表为恒等。 */
object VisualModifiers {
    fun <T> stack(vararg modifiers: VisualModifier<T>): VisualModifier<T>
}
```

要点：修饰器**只改外观，不改几何/姿态**；`visible=false` 的语义由消费方适配器先决定（NPC 的 `config.visible`
走 `shouldRender`，不进修饰器）。

### 2.2 放置与解析结果 `EntityPlacement.kt`

```kotlin
/** 模型级放置参数（来源：模型描述符 + 每实体覆盖值）。 */
data class EntityPlacement(
    val scale: Float = 1f,
    val yawOffsetDeg: Float = 0f,
    val groundOffsetY: Float = 0f,
)

/**
 * 一帧内解析出的绘制几何，全部「相机相对」。
 * 由 [EntityRenderer] 复用同一个实例（每实体一份），只在回调期间有效。
 */
class EntityRenderPose {
    val bodyMatrix: Matrix4f       // 直接作为 ModelRenderRequest.modelMatrix
    var yawRadians: Float
    var scale: Float
    var groundOffsetY: Float
    var modelTopHeight: Float      // scale * (groundOffsetY + bodyHeight)
    var baseClipDriven: Boolean
}
```

`modelTopHeight` 是本层唯一的「世界高度」概念：名牌抬高、标记行、气泡、阴影半径全部用它，不再各自重算。

### 2.3 适配器契约 `EntityRenderAdapter.kt`

```kotlin
/** 消费方（NPC / 玩家 / 未来的 GLB 实体）向编排器提供的最小信息集。全部同步、无副作用。 */
interface EntityRenderAdapter<T> {
    fun keyOf(entity: T): Any
    fun modelIdOf(entity: T): String?
    fun placementOf(entity: T, modelId: String): EntityPlacement

    fun poseOf(entity: T, gameTick: Long, partialTick: Float): PoseContext
    fun pipelineOf(entity: T): PosePipeline

    fun appearanceOf(entity: T, packedLight: Int): EntityAppearance

    /** 朝向：在姿态求值之后决定（是否改用头部朝向由消费方规则决定）。asset/pose 可能为 null。 */
    fun facingYawDegreesOf(entity: T, partialTick: Float, asset: ModelAsset?, pose: PoseEvalResult?): Float

    fun bodyOf(entity: T, partialTick: Float, out: EntityBody): EntityBody
    fun isRemoved(entity: T): Boolean = false
}

/** 未缩放的包围盒（vanilla bbWidth/bbHeight）+ 插值位置。 */
class EntityBody(var x: Double = 0.0, var y: Double = 0.0, var z: Double = 0.0,
                 var width: Float = 0.6f, var height: Float = 1.8f)
```

`T` 在 R4a 里**不做上界约束**（`T : Any`）：一切实体知识都从适配器来，测试可以用纯 data class 当假实体。
主模块再提供 `L : LivingEntity` 的适配器基类。

### 2.4 编排器 `EntityRenderer.kt`

```kotlin
/** 一次提交期间传给附件渲染器的上下文（只在回调内有效）。 */
class EntityRenderContext<T>(
    val entity: T,
    val asset: ModelAsset,
    val instance: ModelInstance,
    val pose: EntityRenderPose,
    val appearance: EntityAppearance,
    val partialTick: Float,
    val packedLight: Int,
)

class EntityRenderer<T>(
    private val assets: ModelAssetManager,
    private val adapter: EntityRenderAdapter<T>,
    private val engine: GlbRenderEngine,
    private val queue: RenderQueue = RenderQueue.WORLD_BATCHED,
    private val modifier: VisualModifier<T> = VisualModifier { _, appearance -> appearance },
) {
    /**
     * 解析 → 求姿态 → 组矩阵 → 提交到 [queue]。
     * 模型未加载返回 null；成功时返回本帧几何，并在 [onPresented] 里给出附件上下文。
     */
    fun submit(
        entity: T,
        gameTick: Long,
        partialTick: Float,
        packedLight: Int,
        camera: Vector3d,
        onPresented: ((EntityRenderContext<T>) -> Unit)? = null,
    ): EntityRenderPose?

    /** 只算几何、不评估姿态、不提交（视锥剔除 / 名牌 / 阴影用）。模型未注册返回 null。 */
    fun placementOf(entity: T, partialTick: Float, camera: Vector3d): EntityRenderPose?

    /** 姿态求值但立即绘制（第一人称等特殊路径复用）。 */
    fun drawImmediate(entity: T, gameTick: Long, partialTick: Float, surface: RenderSurface): EntityRenderPose?

    fun pruneIf(predicate: (T) -> Boolean)
    fun remove(key: Any)
    fun clear()
    val size: Int
}
```

内部职责（全部来自现有两份实现的合并）：
1. `ModelInstancePool<Any, State>`，`State = (entity, PoseRuntimeState, EntityRenderPose, camera-relative scratch)`；
2. `handle.acquire(modelId) { _, _ -> state.pose.reset() }`，热重载/换模型时自动重建；
3. `posePipeline.evaluate(...)`，随后由 `facingYawDegreesOf` 决定偏航，组
   `translate(pos-camera) · rotateY(180 - yaw + yawOffset) · scale(scale) · translate(0, groundOffsetY, 0)`；
4. 应用 [modifier] 得到最终 `EntityAppearance`，`enqueue` 一个 `ModelRenderRequest`（`depthTest` 来自 appearance）；
5. 提交前后不分配新对象（每实体复用 `EntityRenderPose`/`EntityBody`/`Matrix4f`）。

### 2.5 附件几何 `EntityAttachments.kt`（只算矩阵，不画）

```kotlin
/** 手持物槽位：解剖学左右手 → 显示上下文 + 挂点。 */
enum class HandSlot { MAIN_HAND, OFF_HAND }

/** 手持物摆放参数（纯值，替代散落的 -Dglbrender.heldItem.*）。 */
data class HeldItemPlacement(
    val scale: Float = DefaultRigSocketResolver.HAND_ITEM_SCALE,
    val offsetX: Float = 0f, val offsetY: Float = 0f, val offsetZ: Float = 0f,
    val rotXDeg: Float = 0f, val rotYDeg: Float = 0f, val rotZDeg: Float = 0f,
    val mirrorLeftOffset: Boolean = true,
) {
    /** socket 解析成功返回 true，并把「相机相对」的物品矩阵写入 [out]。 */
    fun writeMatrix(
        ctx: EntityRenderContext<*>, resolver: RigSocketResolver,
        socket: RigSocket, leftHanded: Boolean, out: Matrix4f,
    ): Boolean
}

/** 相机朝向的广告牌锚点：模型顶部 + gap，供标记行/气泡/名字行共用。 */
object BillboardAnchor {
    fun write(modelTopHeight: Float, gap: Float, cameraOrientation: Quaternionf, out: Matrix4f)
}
```

### 2.6 测试任务 `entitySelfTest`

新增 `:glb-core:entitySelfTest`（JavaExec，和现有四个自测同构），覆盖：
1. 假实体 + 假适配器：放置矩阵（缩放/贴地/偏航）、`modelTopHeight`；
2. 修饰器链顺序与 `visible/tint/light` 传递；
3. 实例池：同 key 复用、换 modelId 重建 + `PoseRuntimeState` 归零、`remove/clear` 后 `scene.referenceCount == 0`；
4. `pruneIf` 回收离开的实体；
5. 真实 GLB + `OffscreenRenderSurface`：假实体提交 → flush → 读像素证明画到了。
6. `HeldItemPlacement.writeMatrix` 用真实 GLB 的 hand socket 验证三轴尺度。

---

## 3. R4b：Minecraft 适配（主模块 `client/render/entity`）

### 3.1 适配器

| 文件 | 内容 |
|---|---|
| `LivingEntityRenderAdapter.kt` | `abstract class LivingEntityRenderAdapter<L : LivingEntity> : EntityRenderAdapter<L>`：把 `walkAnimation`/`onClimbable`/`yBodyRot`/`hurtTime` 等一次性映射成 `PoseContext`（复用 `MinecraftPoseAdapters.buildPoseContext`），提供 `bodyOf`/`isRemoved`/`positionOf` 默认实现。 |
| `NpcRenderAdapter.kt` | 读 `GlbNpc.config`：`effectiveScale/effectiveYawOffset/effectiveGroundOffsetY`、`glowing→FULL_BRIGHT`、`tint`、`materialMode`、`clip/clipMode/clipSpeed/clipPhase/clipEpoch`、`actionId/actionEpoch`、`animPaused/animSpeed`、`hasHeadBone ? bodyRot : headRot`。 |
| `PlayerRenderAdapter.kt` | `-Dglbrender.model` 专用绑定（决策 2 仍推迟）：固定 `__player__`，白 tint、默认材质，`baseClipDriven && !hasHeadBone ? headYaw : bodyYaw`。 |

两者都只是「配置读取 + 规则」，不含任何矩阵/姿态数学。

### 3.2 附件渲染器

| 文件 | 内容 |
|---|---|
| `MinecraftEntityAttachments.kt` | `interface MinecraftEntityAttachment<L : LivingEntity> { val id; fun render(ctx, frame) }`、`MinecraftAttachmentFrame(poseStack, bufferSource, cameraOrientation, modelView?)`、`MinecraftEntityRenderSession<L>`（持有附件列表并按 `id` 顺序执行）。 |
| `HeldItemAttachment.kt` | 从 `LivingEntity` 取双手物品 + `mainArm`，用 `HeldItemPlacement.writeMatrix` 算矩阵，`ItemRenderer.renderStatic` 画两次；玩家路径传 `modelView` 走 `MinecraftGlbRenderHost.withModelView` + `endBatch()`。 |
| `GlyphRowAttachment.kt` | 通用「相机朝向字符行」：来源 `(entity) -> List<GlyphSpec>`，`Font.drawInBatch`，`NORMAL` 显示模式（受遮挡）。NPC 的 `GlbNpcMark` 只是其中一种来源。 |
| `SpeechBubbleAttachment.kt` | 通用「相机朝向文本块」：来源 `(entity) -> BubbleContent?(text, alpha)`，带半透明底板与淡出。 |

「标记行」「气泡」从此与 `GlbNpc` 解耦：换成别的实体只要给来源函数。

### 3.3 第一人称手臂 `GlbFirstPersonArmRenderer.kt`

从 `GlbrenderClient.drawFirstPersonArm` 抽出：`ArmMaskPoseLayer.canMask` → `FirstPersonArmPlacement.compute`（R3）
→ `RenderArmEvent` 的 `modelView` 反解 → `engine.drawImmediate`。只保留 MC 事件搬运，姿态/挂点全部复用 R3。

### 3.4 开发捕获台 `client/dev/`

| 文件 | 内容 |
|---|---|
| `GlbRenderTuning.kt` | 一次性读齐所有 `-Dglbrender.*`（capture/autoJoin/ignoreDepth/replacePlayer/yawOffset/heartbeat/clips/thirdPerson/fp/heldItem/smokeTest），产出纯值对象；其它类不再各自 `System.getProperty`。 |
| `DevCaptureHarness.kt` | 自动建世界、看门狗、`AFTER_SKY` 起帧、读回颜色、与基线逐像素 diff、写 PNG、退出；以及 `MinecraftUpdateTitleMixin` 原本的两项冒烟检查（GL 上下文可驱动 + 着色器资源可读），改为 `-Dglbrender.smokeTest=true` 时在首个 `AFTER_SKY` 执行一次。 |
| `ProbeModelRenderer.kt` | 原 `replacePlayer=false` 时「在玩家旁边画一个测试模型」的探针路径（`ModelInstanceHandle` + `ClockAnimationContext` + `drawImmediate`），仅开发用。 |

### 3.5 收敛后的入口

- `GlbrenderClient.kt`：676 → **约 120 行**。只剩按键、tick、事件注册、把 `NpcRenderAdapter`/`PlayerRenderAdapter`
  和 `EntityRenderer` 组装起来、把附件列表交给渲染会话。
- `GlbNpcModels.kt`：238 → **约 60 行**。`val renderer = EntityRenderer(...)` + `submit` + `prune/clear` 转发。
- `GlbNpcRenderer.kt`：几何计算改为 `GlbNpcModels.placementOf(...)`；标记行/气泡改为附件；`shouldRender` 用
  `EntityBody + EntityPlacement` 组 AABB（现有逻辑保留，只是数据来源统一）。
- `GlbNpcEffects.kt`：保留存储，新增 `NpcFlashModifier : VisualModifier<GlbNpc>` 与 `NpcBubbleSource`。
- 删除 `mixin/MinecraftUpdateTitleMixin.java` 及 `glbrender.mixins.json` 里的条目。

---

## 4. 迁移映射

| 旧 | 新 |
|---|---|
| `GlbrenderClient.bodyHandle/fpHandle` + 手写 acquire | `EntityRenderer<Player>`（内部 `ModelInstancePool`） |
| `GlbNpcModels.pool/NpcState` | 同上 |
| 两份 `renderHeldItem(s)` | `HeldItemAttachment` + `HeldItemPlacement` |
| `GlbNpcRenderer.drawMarks/drawBubble` | `GlyphRowAttachment` / `SpeechBubbleAttachment` |
| `GlbNpcModels.draw` 里 12 行矩阵组装 | `EntityRenderer.submit` |
| `GlbNpcEffects.tint` 直接在 draw 里调用 | `NpcFlashModifier` 进修饰器链 |
| `GlbNpcRenderer.modelTopHeight/bubbleHeight` | `EntityRenderPose.modelTopHeight` + 附件 gap 常量 |
| `GlbrenderClient` 里的 `-D` 读取 | `GlbRenderTuning` |
| `GlbrenderClient` 捕获/自动进世界/看门狗 | `DevCaptureHarness` |
| `MinecraftUpdateTitleMixin` | `DevCaptureHarness.runSmokeTest`（`-Dglbrender.smokeTest`） |

---

## 5. 行为不变量（实现时必须保持）

1. **帧序**：`AFTER_SKY` = `beginFrame`；实体渲染器只在 `RenderLevelStageEvent`/`RenderPlayerEvent` 之间
   `enqueue(WORLD_BATCHED)`；`AFTER_ENTITIES` 统一 flush。R4 不得自己 flush 世界队列。
2. **RefCount**：任何路径都不手写 `increase/decreaseReferenceCount`；只经 `ModelInstanceHandle`。实体移除、
   切模型、热重载、退出世界四条路径都必须回到 0。
3. **可见性三态**：`config.visible=false` → 不画模型、不画名牌/标记/气泡、无阴影（走 `shouldRender`）；
   药水隐身 → 只跳过模型，名牌保留（现有行为）；死亡/受伤 → `overlay` 闪红，不影响绘制。
4. **姿态状态**：切模型或热重载时 `PoseRuntimeState.reset()`；`baseClipDriven` 必须回传给朝向规则。
5. **诊断去重**：强制 clip 缺失的日志/聊天提示仍由 `BaseClipPoseLayer` 去重，R4 不重复上报。
6. **零分配**：热路径（每帧每实体）除文档标注的 scratch 外不新建对象；`EntityRenderPose`/`EntityBody`/
   `Matrix4f` 每实体复用。
7. **边界**：`:glb-core` 零 MC；主模块 `client/**` 零 `blazerod.render.runtime` 直连。

---

## 6. 验证计划

```powershell
.\gradlew.bat --offline build layoutSelfTest glSelfTest renderEngineSelfTest assetPoseSelfTest `
  entitySelfTest scriptSelfTest sceneSelfTest glbDump offscreenRender
```

- 新增 `:glb-core:entitySelfTest`（见 2.6）；
- 回归：既有 8 项全绿；
- 边界审计：`glb-core/src` 对 `net.minecraft|com.mojang|net.neoforged` 命中 0；`client/**` 对
  `blazerod.render.runtime|increaseReferenceCount|decreaseReferenceCount` 命中 0；
- JAR 打包核对：`render/entity` 类进入 `build/libs/glbrender-0.1.0.jar`。

> 游戏内目视验收（需人工）：NPC 移动/待机/攻击/受击闪白/脚本气泡/标记行/手持物、玩家第三人称替换、
> 第一人称手臂、放大模型的视锥剔除与名牌高度、`/reload` 热重载不闪。

---

## 7. 删除清单

- `src/main/java/com/huashanlunjian/glbrender/mixin/MinecraftUpdateTitleMixin.java`
- `glbrender.mixins.json` 的 `MinecraftUpdateTitleMixin` 条目
- `GlbNpcModels` 内联的手持物实现、`GlbrenderClient` 内联的手持物/第一人称几何/捕获代码
- `GlbNpcRenderer` 内联的标记/气泡绘制

---

## 8. 决策点（已确认）

1. **R4a 放哪**：放 `:glb-core` 的 `render.entity` 包（可无 MC 自测、编译期锁死边界）。✅
2. **`T` 的约束**：R4a 不约束（`T : Any`），实体知识全部来自适配器。✅
3. **启动冒烟测试**：折叠进 `DevCaptureHarness`（`-Dglbrender.smokeTest`，默认关）。✅
4. **标记行/气泡**：泛化为 `GlyphRowAttachment` / `SpeechBubbleAttachment`。✅

---

## 9. 非目标（本阶段不做）

- 不改 `-Dglbrender.model` 的归属（决策 2 仍推迟：玩家模型是否并入 NPC 模型表）。
- 不接资源包 / 第三方 `ModelSource`（决策 3 仍推迟）。
- 不动预览屏、编辑器 UI、脚本层、NPC 业务组件。
- 不做渲染排序/半透明分层的新策略（保持 `WORLD_BATCHED` 现状）。

---

## 10. 实施结果（v1 已落地）

### 10.1 新增文件

| 模块 | 文件 | 行数 | 内容 |
|---|---|---|---|
| `:glb-core` | `render/entity/EntityAppearance.kt` | 56 | `EntityAppearance`、`VisualModifier<T>`、`VisualModifiers` |
| `:glb-core` | `render/entity/EntityRenderAdapter.kt` | 62 | `EntityPlacement`、`EntityBody`、`EntityRenderAdapter<T>` |
| `:glb-core` | `render/entity/EntityRenderPose.kt` | 33 | 一帧几何（`bodyMatrix` / `modelTopHeight` / `baseClipDriven`） |
| `:glb-core` | `render/entity/EntityRenderer.kt` | 166 | 池 + 姿态 + 矩阵 + 修饰器 + 提交 + prune |
| `:glb-core` | `render/entity/EntityAttachments.kt` | 85 | `HeldItemPlacement`、`BillboardAnchor` |
| 主模块 | `client/render/GlbRenderTuning.kt` | 55 | 全部 `-Dglbrender.*` 的唯一读取点 |
| 主模块 | `client/render/entity/LivingEntityRenderAdapter.kt` | 46 | `LivingEntity -> PoseContext` 基类 |
| 主模块 | `client/render/entity/NpcRenderAdapter.kt` | 87 | NPC 配置读取 |
| 主模块 | `client/render/entity/PlayerRenderAdapter.kt` | 54 | 玩家替换探针 |
| 主模块 | `client/render/entity/MinecraftEntityAttachments.kt` | 49 | `MinecraftAttachmentFrame` / `MinecraftEntityAttachment` / `Session` |
| 主模块 | `client/render/entity/HeldItemAttachment.kt` | 102 | 手持物（两条路径共用） |
| 主模块 | `client/render/entity/GlyphRowAttachment.kt` | 62 | 相机朝向字符行 |
| 主模块 | `client/render/entity/SpeechBubbleAttachment.kt` | 56 | 相机朝向气泡 |
| 主模块 | `client/render/entity/GlbFirstPersonArmRenderer.kt` | 118 | 第一人称手臂 |
| 主模块 | `client/dev/DevCaptureHarness.kt` | 227 | 自动进世界 / 看门狗 / 像素 diff / 冒烟测试 |
| 主模块 | `client/dev/ProbeModelRenderer.kt` | 97 | `replacePlayer=false` 探针 |
| 主模块 | `client/npc/GlbNpcAttachments.kt` | 58 | NPC 的附件装配（手持物 / 标记 / 气泡来源） |
| `:glb-core` 测试 | `render/entity/EntityRenderSelfTest.kt` | 634 | 7 项自测 |

### 10.2 与草案的差异（实现时按实际收敛）

- `EntityRenderer` 的相机参数用 `Vector3d`（世界坐标双精度），调用方复用同一个 scratch，避免每帧分配；
  `gameTick` 显式传入，适配器不感知时间源。
- 附件不走 core 的接口：core 只提供 `submit(..., onPresented: (EntityRenderContext<T>) -> Unit)`，
  MC 侧 `MinecraftEntityRenderSession` 承载 `PoseStack` / `BufferSource`。这样 `:glb-core` 完全不出现
  `PoseStack`，而附件顺序仍由消费方显式列出。
- `HeldItemPlacement.writeMatrix` 直接吃 `EntityRenderPose + ModelAsset + ModelInstance`，不依赖上下文类型，
  便于单测。
- `MinecraftAttachmentFrame.endBatch()` 内部做 `MultiBufferSource.BufferSource` 判定：
  只有玩家路径（`AFTER_ENTITIES`）需要显式 flush，NPC 路径由实体渲染循环统一 flush。
- 玩家 `-Dglbrender.yawOffset`（默认 180）通过 `PlayerRenderAdapter.placementOf` 注入，
  保持原矩阵 `180 - yaw + yawOffset` 不变。
- 冒烟测试改为首个世界帧执行一次，失败最多重试 600 帧，不再依赖 mixin。

### 10.3 收敛后的体量

| 文件 | 之前 | 之后 |
|---|---|---|
| `client/GlbrenderClient.kt` | 676 | 258 |
| `client/npc/GlbNpcModels.kt` | 238 | 79 |
| `client/npc/GlbNpcRenderer.kt` | 218 | 112 |
| `java/mixin/MinecraftUpdateTitleMixin.java` | 78 | 已删除 |

两份重复的手持物实现、两份姿态/矩阵组装、`-D` 解析的四处散落，全部收敛到单一实现。

### 10.4 验证（离线全绿）

```powershell
.\gradlew.bat --offline build layoutSelfTest glSelfTest renderEngineSelfTest assetPoseSelfTest `
  entitySelfTest scriptSelfTest sceneSelfTest glbDump offscreenRender "-Pglb=test-models/deepseek-chan.glb" -Pout=<tmp>
```

| 任务 | 结果 |
|---|---|
| `:build`（含 `:glb-core:build`） | PASS，单 JAR `glbrender-0.1.0.jar` 含 `render/entity`（13 类）、`client/render/entity`（16 类）、`client/dev`（4 类） |
| `layoutSelfTest` | PASS 10/10 |
| `glSelfTest` | PASS |
| `renderEngineSelfTest` | PASS 8/8 |
| `assetPoseSelfTest` | PASS 8/8 |
| `entitySelfTest`（新增） | PASS 7/7 |
| `scriptSelfTest` / `sceneSelfTest` | PASS |
| `glbDump` / `offscreenRender` | PASS（`depth align matched=74/74, worstErr=0.000000`） |

边界审计：`glb-core/src` 的 MC import / 非注释限定名引用均为 **0**；主模块 `client/**` 对
`blazerod.render.runtime` / `increaseReferenceCount` / `decreaseReferenceCount` 的直接引用为 **0**。

### 10.5 仍需人工验收

游戏内目视：NPC 待机/移动/攻击/受击闪白/气泡/标记/手持物、玩家第三人称替换（含 `yawOffset`）、
第一人称手臂、放大模型的视锥剔除与名牌高度、`/reload` 热重载不闪、`-Dglbrender.smokeTest=true` 的启动日志。
