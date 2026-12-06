# 云端拆分与本地保留功能清点

日期：2026-11-28。状态：已准备云端 Skill 文件包并收窄本地岗位入口；尚未部署服务器、安装 CLI、接通 Codex／API 或进行 Linux 验证。

## 1. 本次拆分

作者指定的本地交付目录为 `C:/Users/Rain/Desktop/Cloud_server`。整个目录连同隐藏的 `.qoder/skills` 和包内 `docs` 是可迁移单元；它不是已经连接的服务器目录。

| 去向 | 职责 |
|---|---|
| 云端 `produce-story-master` | 复用 Inkos 接单、整理或生成作者授权的通用故事依据，核验真实文件；不是另一个编剧系统 |
| 云端 `produce-minecraft-show` | Minecraft 制作统筹与云本地任务交接 |
| 云端 `direct-minecraft-show` | 空间、走位、镜头、cue、交接与排练规格 |
| 云端已有建筑 Skill | 代替本项目原建筑 Skill；实际名称／格式与授权须在服务器上确认 |
| 云端 `design-minecraft-props` | 道具规格、复用资产及已有工具能产出的隔离候选 |
| 云端 `assemble-minecraft-show` | 手写执行源、镜头源模板、资产引用与交付；可选检查需另备 mod 和 Linux 环境 |
| 云端 `fix-minecraft-staging` | 作者授权后的非动作机位／布景／道具修复 |
| 本地 `arrange-performance` | 动作／目光／表情编排、去重、接触需求、生成请求 |
| 本地 `integrate-minecraft-show` | 实际动作工具、GLB、生成稿编译、最终检查、隔离包及获授权部署 |
| 本地 `fix-performance` | 作者报告后的源动作、演员、转换、接触与运行时纠错；现场镜头证据可在本地定位后交云端改源 |

本地原统筹／导演／建筑／道具的 `SKILL.md` 保留短交接入口，不再独立制作，不复制两份导演或建筑设计。旧已保存 Agent 仍可找到原路径；本次没有再次修改 App 指令、模型、权限或运行引擎，也未删除原项目资产。

## 2. 故事上游不再绑定 Minecraft

共同依据是 Inkos 或作者确认的人物、事件、因果、对白、关系／情绪、时序和必要分支。已有稿直接引用，不为了通用化重生；Minecraft、Galgame、漫画和小说各自适配自己的表现形式，不把格坐标、骨架、JS、RPY 或漫画分格写回母稿。

本次云端故事 Skill 只是薄接单与交接层，没有新增统一母稿导出、格式转换或四种成品生产器。Inkos 内部模型与文件状态继续由 Inkos 管理；RPY 已由外部方式转换，仍当现成输入。

## 3. 本地已实现而保留的功能

| 功能 | 当前证据 | 范围与限制 |
|---|---|---|
| NPC／GLB／片段控制 | [演员 API](../src/main/kotlin/com/huashanlunjian/glbrender/npc/script/GlbScriptApi.kt)、模型注册器与动画层 | 可走位、看向、朝向、气泡与片段控制；不等于任意模型或脸部支持 |
| 批量计划和去重 | [performance_batch.py](../tools/performance_batch.py)、[咖啡店清单](../examples/performances/soyo_cafe.json) | 校验源版本、台词分页、cue 重叠和段状态；不新造剧本格式 |
| Kimodo 缺失生成／缓存 | [kimodo_generate_batch.py](../tools/kimodo_generate_batch.py) | 同批加载和指纹缓存；不会证明新动作语义通过，Kimodo 不生成脸 |
| 候选转换与审计 | [kimodo_candidate.py](../tools/kimodo_candidate.py)、[kimodo_audit.py](../tools/kimodo_audit.py) | 隔离候选与输入／输出身份，拒收保留；不等于通用接触求解 |
| 固定源／演员标定 | [kimodo_rig.py](../tools/kimodo_rig.py) 及候选固定标定路径 | 复用实际档案直烘到受支持演员；不是所有模型认证，后续阶段见纠错计划 |
| 真实加载／绑定采样 | [OffscreenRender.kt](../src/main/kotlin/com/huashanlunjian/glbrender/tools/OffscreenRender.kt) | GL／GLFW 环境、姿势与朝向数据、PNG；不是真实世界物理或完整状态机 |
| 咖啡店组合整链 | [performance_run.py](../tools/performance_run.py) | 只支持已声明坐姿上身组合；含 Windows JDK 路径、`gradlew.bat`、本机 Kimodo 路径，不原样迁 Linux |
| 单一 JS 与命名段 | [SceneArtifacts.kt](../src/main/kotlin/com/huashanlunjian/glbrender/tools/SceneArtifacts.kt)、[scene.js](../examples/scripts/shared/scene.js) | 单段／连续段／整场、入口白名单与收场；当前模板仍强制双人、固定段长和临时玩家舞台 |
| 离线脚本检查 | [SceneHarness.kt](../src/main/kotlin/com/huashanlunjian/glbrender/tools/SceneHarness.kt) | 真实 JS 宿主和调度器、模拟演员／相机；不证明动画、构图、寻路或接触 |
| 受保护部署 | `SceneArtifacts`、[SceneCheck.kt](../src/main/kotlin/com/huashanlunjian/glbrender/tools/SceneCheck.kt) | 显式目标、检查身份、归属、锁、上一版与原子替换；保护的是脚本，不是统一模型／世界发布器 |
| 作者反馈后局部纠错 | [fix-performance](../.qoder/skills/fix-performance/SKILL.md) | 具体问题及授权后才分析修复，默认一轮，不自动重生整批 |

当前代码中的演员标定进展以 [纠错层计划](glb-correction-plan.md) 的实际实施记录为准，本次没有改动或重新验收其算法。既有候选、动作库、游戏活动脚本和存档继续留本地；不能以文件迁移声称身体样片已通过视觉验收。

## 4. 仍然缺少，不能当成本地已完成功能

- **脸部表演后端**：保留表情需求，不以身体动作代替。咖啡店模板的表情／目光事件仍是 `rendered: false`，头部看向基础 API 不等于该轨已接通。
- **手物和双人接触／支撑求解**：桌纸、椅面和具体接触仍需资产、锚点及执行后端；生成动作和同时播放不证明互动完成。
- **通用建筑／道具制作与导入**：本地没有因 Skill 存在而出现建筑生成器；云端已有建筑工具的输出格式、世界放置方式仍需实际核对。
- **完整生产运行结构**：目标规范中的任意多人、稳定地点锚点、条件／混合完成、跨场镜头与物件状态未因拆分自动实现。现有 `waitMove` 不延长固定段 `duration`。
- **跨机自动派工／发布**：没有 SSH 队列、API 桥、自动拉取执行、跨机模型路由或自动部署。文件交接先行，不为迁移另造框架。
- **自动艺术验收**：脚本回归、数值检查与离屏采样均不等于作者已确认自然表演、构图和全场节奏。

## 5. 具体交接

云端给本地：已确认剧本／路线版本、相关原文锚点、导演单、角色 ID、实际场景／道具尺寸与局部接点、场／段／镜头／cue、手写源或模板修改、允许改动范围及缺项。

本地给云端：可复用片段、实际 clip ID／时长、演员测量摘要与配置版本、生成／适配候选和报告、运行限制、问题与最短复验段。通常只交测量摘要，不默认上传演员 GLB、存档或整份本机环境。

二进制和传输文件附 SHA-256，用于确认同一份字节，不是艺术质量评分。用包内相对路径记录交付，原始报告中的本机绝对路径保留为来源；接收路径单列，不手改报告伪造当地执行。

云端默认写导演／建筑／道具和手写执行源，本地写表演字段及生成产物；共享模板变动前指定唯一写入者。咖啡店生成 JS 仍由本地 `performance_batch.py` 编译，云端改源模板，不手改生成稿。

`.scene-owner.json` 绑定目标目录，不作为跨机授权文件。接收端对最终源／资产重新检查，在作者明确授权后通过当地部署工具建立归属，不能直接复制隔离包的所有权记录到游戏。

## 6. 本地可继续使用的检查入口

从 anon-glbmod 项目根执行，以下命令不启动 Minecraft，也不触发 Kimodo 模型生成。Python 使用已有带 NumPy 的环境，Gradle 使用 JDK 21；`--offline` 仅限依赖已缓存时。

```bash
PYTHONUTF8=1 'D:/kimodo/venv/Scripts/python.exe' -B -m unittest discover -s tools -p test_performance_batch.py
PYTHONUTF8=1 'D:/kimodo/venv/Scripts/python.exe' -B -m unittest discover -s tools -p test_kimodo_generate_batch.py
export JAVA_HOME='C:/Program Files/BellSoft/LibericaJDK-21'
./gradlew sceneCheck -Pshow=soyo_cafe -Ppart=sf01_b01
./gradlew sceneCheck -Pshow=soyo_cafe -Ppart=sf01_b01,sf01_b02
./gradlew sceneCheck -Pshow=soyo_cafe -Ppart=all
```

后面三条是现有入口用法，不表示本次全部重新跑过。实际本轮验证见云端包的 `verification.json`，历史验收见 [制作流程方案](scene-production-plan.md)。涉及实际动作算法改动时再按受影响范围跑对应回归，不因改 Skill 重生成动作。

真实部署必须先确认演出已收场并取得授权，再选择明确的脚本目录执行 `sceneDeploy`；本次不运行部署。进入游戏、重载、右键与画面观察由作者手工完成，禁止 GUI 键鼠自动化。

## 7. 模型与平台

[.env.models.example](../.env.models.example) 七岗字段保持不变；本地只需按实际任务分配表演、工具集成和纠错模型。该接口尚无消费方，填值不改变当前模型，不自动触发 API／Codex／Qoder，也不存 key。

App 团队继续暂缓。服务器 Qoder CLI、Codex、直接 API Agent 可以承载不同岗位，但不会自动共享工具、授权或上下文；Inkos 内部模型与已有建筑 Skill 配置仍各自管理。

## 8. 本次明确未做

没有删除项目文件、复制演员／动作权重、改动作算法或宿主运行码、覆盖游戏活动脚本、改存档、操作 GUI、安装软件、连接／恢复服务器、配置 SSH／端口、调用付费生成、配置 App 团队或实际模型路由。Linux 兼容、已有建筑 Skill 与 mod 格式接入、Codex 自动发现及真实画面仍须在对应环境验证。
