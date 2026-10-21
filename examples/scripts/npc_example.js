// 每 NPC 脚本示例：粘贴到某只 NPC 的「Advanced → Script」页并启用。
// 它只对这只 NPC 运行；config/glbrender/scripts/ 里的世界脚本仍会对所有 NPC 运行。
// 事件函数只有定义了才会被调用：init(event) 启用后执行一次，tick(event) 每服务器 tick，interact(event) 玩家右键。
// event.getNpc()    -> getUuid / getDisplayName / isAlive / getX / getY / getZ / say(text)
//                      动作：walkTo(x,y,z[,speed]) / walkToPlayer(player[,speed]) / stopMoving
//                            releaseMovement / lookAt(x,y,z) / lookAtPlayer(player) / teleport(x,y,z)
//                            playClip(name) / clearClip
// event.getPlayer() -> 仅 interact 事件：getUuid / getName / getX / getY / getZ / sendMessage(text)
//
// 移动类动作由脚本接管：AI 的漫游/跟随/战斗会暂停，直到 releaseMovement()。
// walkTo 每条路线只需调用一次，走到后自动停下；坐标不可达时每 20 tick 重试一次。
// 全部动作只在服务端执行（位置/朝向/动作都会同步给客户端）。

var talks = 0;

function init(event) {
    event.getNpc().say("（我的脚本已加载）");
}

function interact(event) {
    var npc = event.getNpc();
    var player = event.getPlayer();
    talks = talks + 1;
    npc.lookAtPlayer(player);
    player.sendMessage("[" + npc.getDisplayName() + "] 你好，" + player.getName() + "！");
    if (talks === 3) npc.say("今天已经聊了三次了。");
}

// 走位 / 动作 / 传送示例（按需取消注释）：
// function interact(event) {
//     var npc = event.getNpc();
//     var player = event.getPlayer();
//     npc.playClip("Wave");                                  // 强制一个动画片段（名字不区分大小写）
//     npc.walkToPlayer(player);                              // 走到玩家那里（默认速度 1.0）
//     // npc.walkTo(player.getX(), player.getY(), player.getZ(), 1.5); // 或显式坐标 + 速度
//     // npc.lookAt(npc.getX(), npc.getY() + 1.6, npc.getZ() + 5);
//     // npc.teleport(0, 70, 0);
//     // npc.stopMoving();
//     // npc.releaseMovement();                              // 交还控制给 AI
// }

// 只有需要每 tick 的逻辑才定义它（tick 每 1/20 秒调用一次，注意开销）。
// function tick(event) {
//     var npc = event.getNpc();
//     if (npc.getX() > 100) npc.say("我走远了。");
// }
