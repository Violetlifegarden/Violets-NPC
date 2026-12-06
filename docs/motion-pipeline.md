# AI 动作：生成 → 烘焙 → 跨骨架适配 → 验收

这套流程在 2026-11-22 的 chase_168 武打戏里跑通并踩完了坑。目标是**不碰 Blender、不做逐模型动画**：
生成一次动作，所有 NPC 模型（Mixamo GLB、MMD、PMX）都能播。

```
Kimodo 文本 → SOMA somaskel77 npz → 重定向烘焙成 Mixamo 骨架的 clip 库（arms.glb）
                                              ↓
                        原生 arms 骨架：直接播 / 其他骨架：运行时借库重定向
```

相关文件：`tools/kimodo_retarget.py`（离线烘焙）、
`src/main/kotlin/top/fifthlight/blazerod/render/runtime/animation/{ClipRetarget,RetargetPlan}.kt`（运行时借库）、
`D:/kimodo/kimodo/gen_fight.py`（批量生成）、`D:/kimodo/kimodo/fight_probe.py`（数值探针）。

---

## 1. 生成端（Kimodo）

- 一条 prompt 一个动作，**2 秒左右**一条最稳；生成成本 ~16–20 s/条（4060），文本 embedding 有缓存，同批次重复生成很便宜。
- 站立类动作的 prompt 要写明双脚扎地、不要腾空；生成器不懂"武打片节奏"，节奏靠后面的剪辑和速度。
- 生成结果（`posed_joints (T,77,3)`、`global_rot_mats`）先跑 **数值探针** 再烘焙：
  - 躯干朝向：胸部法线的 y 分量与动作类型匹配；站立招式不能大幅仰面/俯冲。
  - 站立动作：脚趾末端最低点 ≈ 0，`hips.y` 的变化范围合理；位移上限按动作类型设定。
  - 肢体主导性：用旋转量做软评分，不要用“手/脚离髋最远”判动作类型——站姿脚本来就有约 0.95m。
  - 峰值帧：拳看手速、腿看脚速、膝撞看膝/脚高度；离髋距离只能辅助。
- 已知坏例：`front_kick` 的髋部 XZ 位移达 0.95m、胸部法线 y 达 −0.54..+0.51，是突进后仰而非站稳正蹬，直接丢掉。
  **生成失败是常态，先筛再烘；阈值必须按动作类型配置，不能所有招式一刀切。**

本项目已量好的峰值（30 fps，烘焙后不变）：

| clip | 命中峰值 | 备注 |
|---|---|---|
| jab | 0.40 s | 手速峰 0.30 s |
| cross | 0.60 s | 手速峰 0.57 s |
| hook | 1.47 s | 手速峰 1.43 s；剧本 1.15× 播放收紧 |
| uppercut | 0.43 s | 手速峰 0.37 s |
| roundhouse | 1.43–1.67 s | 脚速峰 1.50 s |
| spin_kick | 0.77–1.03 s | 脚速峰 0.97–1.07 s |
| knee | ~0.97 s | 人工选点；脚速峰 0.77 s，距离探针会误报 0/1.60 s |
| block | 保持姿态 | 烘焙后旋转仅约 4°，0.83 s 是距离噪声，不是命中节拍 |

位移缩放（`--clip name=npz@0.4` 只缩 XZ，Y 落地高度不缩）：
roundhouse 0.7、spin_kick 0.4、knee 0.8、dodge 0.4、stagger 0.4，其余 1.0。

---

## 2. 烘焙重定向（离线，帧 0 参照）

工具：`kimodo_retarget.py --glb <base.glb> --clip name=<npz>[@travel] --out <glb>`

数学（`G` 为列向量约定的世界旋转矩阵）：

```
F = [side, up, forward]          side = leftArm - rightArm
                                 up   = head - hips（对 side 正交化）
                                 forward = side × up
A = F_target · F_source^T        # 解剖系对齐

参考姿态（帧 0，swing-only）：
  wanted = A · source_dir(0)
  desired_world = swing(rest_dir → wanted) · parent_world · rest_local
  local = parent_world^T · desired

后续每帧（保留绕骨轴扭转，仰面/面朝下才分得开）：
  desired = A · (G_src(t) · G_src(0)^T) · A^T · ref_world[bone]
  local   = parent_world^T · desired
```

### 两个必须记住的坑

1. **世界旋转必须经父骨坐标转换。** `local = swing_world · local_rest` 看起来对，实际是把世界旋转
   应用在**父骨坐标系**里，只有父骨≈单位旋转时才成立。直腿站姿的扑倒 clip 碰巧没暴露；
   屈膝拳架的武打 clip 全部折腿、脚离地 0.3–0.6 m——这就是"双方都在踢腿"的根因。
   正确写法就是上面那句 `parent_world^T · desired`，和逐帧循环保持同一形式。
2. **根位移要落地。** hips 平移是相对帧 0 的，源角色开场的下蹲不会被携带；目标用自己的站立髋高
   去套蹲姿腿长，脚就悬空。做法：
   - 先把整条 clip 下移，使帧 0 的最低脚趾 = 目标 bind 脚趾高度；
   - 每帧若最低脚趾低于 bind 高度，再把髋抬回（只上不下，避免切换剪辑时陷地）。

### 通用规则

- hips 单独走 translation 通道；缩放 = 目标/源 头到髋长度比（arms.glb ≈ 0.78）。
- 根骨用**全量旋转增量**，四肢用 swing-only：根的 roll 会顺层级传给全身，四肢的 authored roll 不被覆盖。
- `@travel` 缩放只作用于 XZ 后移量；Y 是落地高度，永远不缩。
- 同一个 clip 名只烘一次；重烘从 `build/scratch/arms.pre-fight.glb`（14 clips 基线）确定性重建，别在成品上追加以免重复。
- `GlbClipLibrary` 首次加载后缓存 GLB：**换完二进制必须重启客户端**，`/glbrender script reload` 只重读脚本。
- 客户端开着时 `arms.glb` 被 Windows 锁住，写入会 `Permission denied`；先退游戏。

### 烘焙后的数值验收（低于阈值才算过）

| 检查 | 方法 | 本次修复后 |
|---|---|---|
| 帧 0 方向误差 | 目标世界骨向 vs `A·源骨向` | ≈4°（修复前 60–145°） |
| 支撑脚高度 | 两脚趾取 min，减目标 bind 脚趾高度 | 最小间隙 ≈0；踢腿时另一只脚自然抬起 |
| 髋部平滑度 | 逐帧 `Δhips.y` | ≤0.08 m（spin_kick 起跳帧） |
| 肢体主导性 | 烘焙后每关节最大旋转量分组 | 拳：arm/leg = 2.0–3.0；腿法要用指定脚/膝签名，spin_kick 不适用简单分组 |

---

## 3. 运行时借库（跨骨架）

`ClipRetarget.bind(目标 scene, clip, 源 scene)`：按 humanoid tag / Mixamo 骨名逐通道绑定（本项目 22/22 可绑），
MMD 骨架里零长度链（腰/下半身/上半身叠在同一关节）要跳过。

- **保留 translation**：`targetRest + scale · A · sourceParentWorld · (sample - sourceRest)`，
  再乘 `targetParentWorld^-1` 写回局部；scale = 目标/源 该骨骼 rest 段长比。
- **fullDelta 只给 HIPS**：`A · (srcWorld · srcRest^-1) · A^T · targetRestWorld`；
  其余骨 swing-only（`swing.rotationTo(targetAimRest, A · srcAim)`），局部 = `parentWorld^T · desired`。
- 借库是逐帧无状态的，没有帧 0 参照；但**烘焙资产本身坏了它救不回来**——先过烘焙验收。
- 不同骨架腿长差很多，蹲姿的脚部落点会有几厘米偏差（运行时不做逐帧贴地），目前接受。
- Rigify 控制 rig（`c_*`/`DEF_*`）绑不上（6/22），会渲染成 T-pose；要么用 deform-only 重导出，要么换模型。

---

## 4. 验收阶梯（从便宜到贵）

1. **数值探针**（秒级）：方向误差、脚高、髋步、肢体主导性。先跑这个，90% 的坏烘焙在这里就能定位。
2. **离屏渲染**（每张几秒）：`offscreenRender -Pglb=… -Pclip=… -Ptime=… -Pyaw=90 -Pscale=…`，
   侧面看轮廓，拼 montage 一次看完所有 clip。默认机位在模型背面，**必须给 `-Pyaw`**；MMD 模型要给真实缩放。
3. **无头自测**：`scriptSelfTest`，验证剧本动作/走位/台词/镜头调用，不起游戏。
4. **游戏内**：每次换 GLB 需要重启客户端，成本最高，最后做。看的是屏幕效果，日志看不到。

---

## 5. 症状 → 根因（诊断树）

| 症状 | 先怀疑 |
|---|---|
| 全身横着、脚离地 0.3–0.6 m | 参考姿态/落地（§2 坑 2） |
| 膝盖折反、脚抬到胸前、拳像踢腿 | 世界 swing 乘进了父坐标（§2 坑 1） |
| T-pose / 只有身体动 | 通道绑不上：名字/tag/控制 rig |
| 播完回 idle 腿埋进地里 | ABSOLUTE 槽残留 pose，`clearTransform()` 要复位 bind |
| 脚打滑 / 位移漂移 | 根位移没带，或 clip 速度与实体速度不匹配 |
| 所有招式看起来一样 | 先量肢体旋转幅度：源 clip 坏，不是编排问题 |
| 新 clip 名 `playClip` 无效 | 没重启客户端（clip 库缓存） |
| 空挥像隔空比划 | 走位用了绝对坐标，被击退后越打越远（见下） |

走位通用规则：击退是相对位移，每轮累积；**每次出手前用 `walkToActor(对手, 速度, gap)` 以对手当前位为锚贴脸**，
拳 1.0、腿 1.35、膝 0.95 格，提前 10–16 tick 下令，并先 `clearClip()` 让走路动画接管（否则带着受击姿势滑步）。

---

## 6. 新动作上线清单

- [ ] 生成 → 数值探针筛掉废片（腾空、倒地、直立异常）
- [ ] 定峰值帧与位移缩放
- [ ] 从基线 GLB 烘焙；跑帧 0 方向、支撑脚、髋步三项验收
- [ ] 离屏侧视 montage 逐条看轮廓（拳/腿/受击能一眼区分）
- [ ] 借库路径（soyo/saki 等）再离屏看一遍
- [ ] 退客户端 → 换 `run/models/arms.glb` → 启动（缓存）
- [ ] 剧本里按峰值排命中 tick；`setClipSpeed` 收场复位 1.0（它写 NBT）
- [ ] `scriptSelfTest` 补断言（clip 用全、近身 gap ≤ 1.4、速度复位）

## 7. 这次最省时间的三个习惯

1. **先数字后眼睛**：骨骼世界方向/脚高/髋步比看渲染快一个数量级，而且能直接指出是哪根骨。
2. **坏烘焙的代价 = 一次客户端重启**，所以离屏验收必须前置；同一个错误不要在游戏里试两次。
3. **保留基线 + 确定性重建**：`arms.pre-fight.glb` + 一条命令行可以重建 clip 库，二进制永远可回溯（`build/scratch/` 里有坏版本备份）。