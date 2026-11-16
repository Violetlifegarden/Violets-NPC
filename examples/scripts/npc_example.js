// 每 NPC 脚本示例：粘贴到某只 NPC 的「Advanced → Script」页并启用。
// 它只对这只 NPC 运行；config/glbrender/scripts/ 里的世界脚本仍会对所有 NPC 运行。
// 事件函数只有定义了才会被调用，每个 NPC 各有一份脚本状态：
//   init(event)     启用后执行一次
//   tick(event)     每服务器 tick
//   interact(event) 玩家右键
//   damaged(event)  受到伤害时（伤害生效前触发，不能取消伤害）
//   death(event)    死亡时（此时还能说话/动作；死亡会清掉本 NPC 的定时器）
//   timer(event)    定时器到点时（id 见 event.getId()）
// event.getNpc()    -> getUuid / getDisplayName / isAlive / getHealth / getMaxHealth / getX / getY / getZ / say(text)
//                      动作：walkTo(x,y,z[,speed[,radius]]) / walkToPlayer(player[,speed]) / followPlayer(player[,speed])
//                            walkToActor(other[,speed[,radius]]) / followActor(other[,speed]) / setFollowDistance(格)
//                            walkPath([[x,y,z],…][,speed[,mode[,radius]]]) 多点路线，mode = once/loop/pingpong
//                            stopPath() 放弃剩余路线就地站住 / getPathIndex() 当前走到第几个点（无路线 = -1）
//                            walkForward(格[,speed]) 沿身体朝向前进 / walkRelative(dx,dy,dz[,speed[,radius]]) 相对位移
//                            jump() 真跳一下（空中动画自动选，不用 perform("jump")；离地时返回 false）
//                            stopMoving / releaseMovement / isMoving / lookAt(x,y,z) / lookAtPlayer(player)
//                            getMoveState() / getMoveError()（走位状态与残差，见下方「移动类动作」说明）
//                            朝向：face(yaw[,ticks]) / facePoint(x,z[,ticks]) / faceActor(other[,ticks])
//                                  facePlayer(player[,ticks]) / clearFace() / getYaw()
//                                  lookAt 只转头，face 转整个身体（「两个演员面对面」要用 face）。
//                                  yaw 用原版约定：0=南(+Z)、90=西(-X)、180=北、270=东；ticks 是转身时长，0=瞬间。
//                                  faceActor/facePlayer 会持续跟着对方转；朝向与移动互不干扰，可以边走边保持朝向。
//                                  同时用了 lookAt 时头归 lookAt、身体归 face（身体朝观众、头追对手）。
//                            attack(target[,range])（默认 3 格；原版近战路径，同阵营队友之间打不中）
//                            teleport(x,y,z) / playClip(name[,mode]) / clearClip
//                            片段名必须是模型里真实存在的 clip（不区分大小写）；写错会回退到自动状态机，
//                            并在游戏内/日志提示一次可用清单。看清单：AI 页 Animation 控件循环，或 Display·Model Preview。
//                            setClipSpeed(speed) / syncClip(phase)
//                            演出时钟：setAnimPaused(bool) 定格/恢复所有 clip（不只是 forced 的那个）
//                                  setAnimSpeed(0.05..8) 全局慢放/快放，叠在 setClipSpeed 之上
//                                  两者都是运行时状态：不存档、编辑器里也不显示，所以脚本中途挂掉不会把 NPC 永久冻住。
//                                  只管 clip 播放，不管实际移动速度（慢放时脚会滑）；挥手叠层与转头照常响应。
//                      表演动作：perform(name) 演一个一次性动作，演完自动回到走路/待机状态机（返回是否启动成功）
//                            内置 attack / dance / leap / dash_leap / jump / land；其它名字＝播同名 clip 一次，
//                            所以新烘出来的动作不用改代码就能演。dance 会把 NPC 钉在原地直到演完，其余不影响移动。
//                            cancelAction() 提前结束 / getAction() 当前动作名（""＝没有在演）
//                            与 playClip 的区别：perform 是运行时状态，不进存档、不显示在编辑器里、会自己到期；
//                            playClip 写的是持久配置，一旦播 "once" 就停在最后一帧直到 clearClip。
//                      感知：getHealthFraction() / getFactionId() / getFactionName() / getTarget()
//                            getDistanceTo(other) / canSee(other) / getDimension() / getDayTime()
//                            isDaytime() / isRaining() / nearbyActors([range]) / nearbyPlayers([range])
//                            nearby* 返回数组（用 .length 和 [i]，最近的排在前面，默认 16 格，最多 64 格）
//                      外观：setVisible(bool) / setTint(0xRRGGBB) / clearTint / setGlow(bool)
//                            setShading("pbr"|"vanilla"|"unlit") / setScale(n) / clearScale
//                            setYawOffset(度) / setGroundOffset(格) / clearOffsets()
//                            偏移叠加在模型描述符之上，用来救「模型背对镜头」「脚陷进地面」，不必改 JSON。
//                      定时器：startTimer(id,ticks[,repeat]) / stopTimer(id) / isTimerRunning(id)
//                      演出特效：flash(0xRRGGBB[,ticks]) 模型闪色后自动褪回（受击闪白/闪红，默认 8 tick）
//                            bubble(text[,ticks]) 头顶气泡说话（默认 60 tick = 3 秒）
//                            particles(name[,count,spread,speed]) 原版粒子（"flame" / "minecraft:heart"；
//                            未知名字会在聊天栏提示一次，不会静默失败）
// event.getPlayer() -> 仅 interact 事件：getUuid / getName / getHealth / getHealthFraction / getX / getY / getZ / sendMessage(text)
//                      镜头（只影响这一位玩家）：cameraTo(x,y,z, lookX,lookY,lookZ[,ticks]) 滑到机位并看向一点
//                            cameraTrack(actor[,ticks]) 看向会移动的 actor（眼睛位置不动，配 cameraTo 用）
//                            cameraFov(fov[,ticks]) 变焦（10..170，默认 70 = 原版；可单独用，不需要机位）
//                            cameraRoll(degrees[,ticks]) 横滚/荷兰角（±180，0 = 水平）
//                            cameraClip(bool) 防穿墙：机位与眼睛之间挡着方块时自动顶到墙前
//                            cameraReset([ticks]) 滑回玩家自己的视角，并同时还原焦距/横滚/防穿墙；
//                            场景结束一定要调，否则视角会一直钉在机位上
//                            ticks 是滑动时长（20 tick = 1 秒，默认 20，0 = 瞬间切换，最大 200）
// damaged/death 事件：getSource()（伤害类型，如 mob_attack/fall）/ getAmount() / getAttackerName() / getAttacker()
// timer 事件：getId()
//
// 移动类动作由脚本接管：AI 的漫游/跟随/战斗会暂停，直到 releaseMovement()。
// walkTo 每条路线只需调用一次。第 5 个参数 radius 是「多近算走到」（默认 1.5 格，舞台标记点可传 0.3）。
// 一条腿有两种结局，都会自己结束、不会永远卡住：
//   arrived  走到了半径内，或者路线跑完了（寻路只停在方块中心，所以 radius 是请求不是保证）
//   blocked  根本找不到路（重试 3 次、每次隔 20 tick 之后放弃）
// getMoveState() 返回 ai / hold / walk / arrived / blocked / follow，读到的值会保持到下一条移动指令。
// getMoveError() 是腿结束时离目标点还差几格（跑动中为 0）；要精确站位就据此再 teleport 补掉残差。
// 「走到位再演下一拍」用 stage.until 等，不要猜 tick 数：
//   npc.walkTo(x, y, z, 1.0, 0.3);
//   stage.until(function () { var s = npc.getMoveState(); return s === "arrived" || s === "blocked"; },
//               function () { npc.perform("bow"); }, 100, function () { npc.say("走位超时"); });
// walkPath 是同一套机制的多点版：每段到位自动接下一段，getMoveState() 只在整条路线走完时才报 arrived。
//   loop / pingpong 永不结束，所以别等 arrived，用 stopPath() 或 stopMoving() 收场。
//   某一段找不到路会报 blocked 并放弃整条路线，不会一直重试。
// followPlayer 会持续跟着玩家（约 3 格内停下，可用 setFollowDistance 改），玩家离开/死亡后原地待命。
// isMoving 反映是否还有目的地（腿已结束或 stopMoving 后为 false）。
// 定时器只在运行期存在（不存档），脚本被修改/停用、NPC 死亡、/glbrender script reload 时都会清空。
// 全部动作只在服务端执行（位置/朝向/动作都会同步给客户端）。
// stage 是这段脚本自己的时间线（每个脚本一份，每服务器 tick 推进一次，不随 NPC 数量重复触发）：
//   stage.after(ticks, fn) / stage.every(ticks, fn) / stage.cancel(handle) / stage.now() / stage.clear()
//   stage.until(条件fn, 到位fn[, 超时ticks, 超时fn])  每 tick 查一次条件，第一次成立就执行并自动移除；
//                     超时 ticks 后改执行超时 fn（省略或 0 = 无限等，那就用 scene.until 好让 scene.stop 收得掉）
//   20 tick = 1 秒；闭包会捕获调度时的 NPC，天然就是「每个演员各自的走位表」。
// cast 是全世界已加载 NPC 的登记表（世界脚本和 NPC 脚本里都能用），用来让一场戏指挥别的演员：
//   cast.named("Alice")  按 Display·Name 查（不区分大小写、忽略首尾空格），没有这只 NPC 时返回 null
//   cast.byUuid(uuid)    按 getUuid() 精确查；cast.size() 当前可见演员数
//   名字要唯一：多只同名时取先登记的那只；cast 是全服范围，不同维度同名也会混。
// stage.scene() 是这段脚本里一场戏自己的时间线组，单独停止不会影响 stage 上的其他任务：
//   var scene = stage.scene(); scene.after(40, fn); scene.every(20, fn); scene.until(条件fn, fn);
//   scene.stop()         只丢掉这场戏还没触发的节拍（stage.after / 其他 scene 不受影响）
//   scene.isPlaying()    还有节拍没触发？          scene.now() 与 stage.now() 同一个时钟
//   世界脚本的 init/tick 会对每只 NPC 各触发一次，所以一场戏要从 interact 这类「只触发一次」的事件里开始。

var talks = 0;
var ACTIONS = ["attack", "dance", "leap", "dash_leap", "jump", "land"];
var walkHandle = 0;

function init(event) {
    event.getNpc().say("（我的脚本已加载）");
}

function interact(event) {
    var npc = event.getNpc();
    var player = event.getPlayer();
    talks = talks + 1;
    var action = ACTIONS[(talks - 1) % ACTIONS.length];
    npc.lookAtPlayer(player);
    player.sendMessage("[" + npc.getDisplayName() + "] 你好，" + player.getName() + "！");
    if (talks === 3) npc.say("今天已经聊了三次了。");

    // 先走到玩家面前 2 格的标记点，到位之后再演下一个动作 —— 不猜 tick 数。
    // 再次右键会取消上一次还没到位的等待，免得两条走位叠在一起。
    if (walkHandle !== 0) stage.cancel(walkHandle);
    npc.walkTo(player.getX(), player.getY(), player.getZ() + 2, 1.0, 0.3);
    walkHandle = stage.until(
        function () { var s = npc.getMoveState(); return s === "arrived" || s === "blocked"; },
        function () {
            walkHandle = 0;
            // 演完自动回到走路/待机状态机，不用 clearClip。dance 会钉在原地演完（212 tick），其余不接管移动。
            npc.perform(action);
            if (npc.getMoveState() === "blocked") npc.say("（走不过去，就地演了）");
        },
        100,
        function () { walkHandle = 0; npc.say("（走位超时）"); npc.perform(action); }
    );
}

// 走位 / 动作 / 传送示例（按需取消注释）：
// 感知示例：按条件分支（谁血少打谁、看到玩家才说话）。
// function tick(event) {
//     var npc = event.getNpc();
//     if (npc.isMoving()) return;
//     var actors = npc.nearbyActors(12);                     // Array，最近的在前
//     for (var i = 0; i < actors.length; i++) {
//         var other = actors[i];
//         if (other.getHealthFraction() < 0.5 && npc.canSee(other)) npc.attack(other);
//     }
//     if (npc.nearbyPlayers(8).length > 0) npc.say("有人来了。");
// }
//
// function interact(event) {
//     var npc = event.getNpc();
//     var player = event.getPlayer();
//     npc.playClip("dance");                                 // 强制一个动画片段（arms.glb: attack/dance/idle/walk/run/…）
//     npc.walkToPlayer(player);                              // 走到玩家那里（默认速度 1.0）
//     // var other = cast.named("1919810");                  // 按显示名找另一只 NPC（完整双人剧本见 duel_demo.js）
//     // if (other !== null) npc.attack(other);              // 近战一下：走原版伤害路径（护甲/抗性/受伤事件都生效）
//     // npc.walkTo(player.getX(), player.getY(), player.getZ(), 1.5); // 或显式坐标 + 速度
//     // npc.lookAt(npc.getX(), npc.getY() + 1.6, npc.getZ() + 5);
//     // npc.teleport(0, 70, 0);
//     // npc.stopMoving();
//     // npc.releaseMovement();                              // 交还控制给 AI
// }
//
// 巡逻示例：三个标记点来回走，玩家靠近就停下打招呼，走开继续巡逻。
// var patrol = [[0, 64, 0], [6, 64, 0], [6, 64, 6]];
// function init(event) {
//     event.getNpc().walkPath(patrol, 1.0, "pingpong", 0.4);
// }
// function tick(event) {
//     var npc = event.getNpc();
//     var near = npc.nearbyPlayers(4);
//     if (near.length > 0 && npc.getMoveState() !== "hold") {
//         npc.stopPath();                                  // 就地站住，脚本仍持有移动权
//         npc.facePlayer(near[0], 10);
//         npc.bubble("你好。", 40);
//     } else if (near.length === 0 && npc.getMoveState() === "hold") {
//         npc.clearFace();
//         npc.walkPath(patrol, 1.0, "pingpong", 0.4);      // 重新起一条路线
//     }
// }
//
// 朝向示例：两个演员先面对面，再一起转向观众。
// function interact(event) {
//     var npc = event.getNpc();
//     var other = cast.named("1919810");
//     if (other === null) return;
//     npc.faceActor(other, 15);                              // 15 tick 内转向对方，之后持续跟着转
//     other.faceActor(npc, 15);
//     stage.after(60, function () {
//         npc.face(0, 20);                                   // 一起转向南（观众方向），20 tick 转完
//         other.face(0, 20);
//     });
//     stage.after(120, function () { npc.clearFace(); other.clearFace(); });
// }
//
// 镜头示例（完整版见 camera_demo.js）：机位放在 NPC 侧前方，演员走开时镜头只转向、不跟着平移。
// function interact(event) {
//     var npc = event.getNpc();
//     var player = event.getPlayer();
//     var scene = stage.scene();
//     player.cameraTo(npc.getX() + 3, npc.getY() + 2, npc.getZ() + 3,
//                     npc.getX(), npc.getY() + 1.2, npc.getZ(), 30);  // 1.5 秒滑过去
//     player.cameraFov(45, 30);                                      // 长焦收紧
//     player.cameraRoll(-6, 30);                                     // 轻微斜角
//     player.cameraClip(true);                                       // 机位别穿墙
//     scene.after(60, function () { npc.walkToPlayer(player); player.cameraTrack(npc, 10); });
//     scene.after(120, function () { player.cameraReset(20); });      // 收尾：把视角交还玩家
// }

// 演出特效示例（完整版见 effects_demo.js）：
// function damaged(event) {
//     event.getNpc().flash(0xFF4040, 6);                  // 被打时红闪一下
// }
// function interact(event) {
//     var npc = event.getNpc();
//     npc.bubble("你好。", 60);                            // 头顶气泡 3 秒
//     npc.particles("minecraft:heart", 8, 0.5);           // 周围撒一圈爱心
// }

// 只有需要每 tick 的逻辑才定义它（tick 每 1/20 秒调用一次，注意开销）。
// function tick(event) {
//     var npc = event.getNpc();
//     if (npc.getX() > 100) npc.say("我走远了。");
// }

// 受伤 / 死亡示例：伤害不能取消，但可以说话、换动作、逃跑（先 releaseMovement 再让 AI 接手）。
// function damaged(event) {
//     var npc = event.getNpc();
//     if (event.getAttackerName() === null) return;          // 摔落/火焰等环境伤害没有攻击者
//     npc.say("好痛！(" + event.getAmount() + " / " + npc.getHealth() + ")");
//     npc.playClip("attack");
// }
//
// function death(event) {
//     event.getNpc().say("再见了……（" + event.getSource() + "）");
// }

// 定时器示例：定时器按 NPC 独立计时，20 tick = 1 秒。
// function timer(event) {
//     var npc = event.getNpc();
//     if (event.getId() === "beat") npc.say("第 " + (++beats) + " 拍");
// }
//
// var beats = 0;
// function init(event) {
//     event.getNpc().startTimer("intro", 40);        // 一次：40 tick 后触发 timer("intro")
//     event.getNpc().startTimer("beat", 20, true);   // 重复：每 20 tick 触发一次 timer("beat")
// }
// 停止：event.getNpc().stopTimer("beat");  查询：event.getNpc().isTimerRunning("beat")

// 渲染示例（外观意图）：写入同步配置，所有在场客户端都会看到，不需要每 tick 调用。
// 动画：playClip(name, "once") 播一次停在最后一帧；不带 mode 则循环。
//       setClipSpeed(0.5) 半速；syncClip(0.25) 让多个 NPC 跳到同一段动作的 25% 处（开场齐舞）。
// function init(event) {
//     var npc = event.getNpc();
//     npc.playClip("dance", "once");
//     npc.setClipSpeed(1.5);
//     // npc.syncClip(0);                                  // 0..1，按片段长度取相位
//     // npc.clearClip();                                  // 回到自动的走路/待机状态机
// }
//
// function interact(event) {
//     var npc = event.getNpc();
//     npc.setTint(0xFF8000);                            // 橙色染色（乘算原色）
//     npc.setGlow(true);                                // 全亮（发光观感）
//     npc.setShading("unlit");                          // pbr / vanilla / unlit
//     npc.setScale(1.5);                                // 放大 1.5 倍
//     // npc.clearTint(); npc.clearScale();             // 恢复原样
//     // npc.setVisible(false);                         // 隐藏模型/影子/名牌（AI 与交互不受影响）
// }

// 表演动作示例：一次性动作，演完自己回到状态机，不用 clearClip，也不会写进存档。
// function interact(event) {
//     var npc = event.getNpc();
//     npc.perform("dance");                             // 钉在原地跳完 dance（arms.glb 实测 212 tick）
//     stage.after(220, function () { npc.say("跳完了"); });
//     // npc.perform("attack");                         // 35 tick，不接管移动，可以边走边演
//     // npc.perform("wave");                           // 模型里有 wave 这个 clip 就能演；没有会提示一次可用清单
//     // npc.cancelAction();                            // 提前结束，把移动交还给 AI
//     // npc.say(npc.getAction());                      // 当前动作名，""＝没有在演
// }

// 演出时钟示例：慢动作一击 → 定格半秒 → 恢复正常。
// function interact(event) {
//     var npc = event.getNpc();
//     var other = cast.named("1919810");
//     if (other === null) return;
//     npc.setAnimSpeed(0.3);                               // 全局慢放，两个演员一起慢
//     other.setAnimSpeed(0.3);
//     npc.perform("attack");
//     stage.after(30, function () {
//         npc.setAnimPaused(true);                         // 定格（clip 停住，转头/挥手叠层仍响应）
//         other.setAnimPaused(true);
//     });
//     stage.after(50, function () {
//         npc.setAnimPaused(false);
//         other.setAnimPaused(false);
//         npc.setAnimSpeed(1.0);                           // 记得恢复，否则后面整场戏都慢着
//         other.setAnimSpeed(1.0);
//     });
// }
//
// 时间线示例：stage 每服务器 tick 推进一次（20 tick = 1 秒），脚本停用/重载时自动清空。
// function interact(event) {
//     var npc = event.getNpc();
//     npc.playClip("dance", "once");
//     stage.after(20, function () { npc.setTint(0xFF8000); });
//     stage.after(40, function () { npc.say("一拍完了"); });
//     stage.every(20, function () { if (npc.isAlive()) npc.say("……"); });
// }
