// 每 NPC 脚本示例：粘贴到某只 NPC 的「Advanced → Script」页并启用。
// 它只对这只 NPC 运行；config/glbrender/scripts/ 里的世界脚本仍会对所有 NPC 运行。
// 事件函数只有定义了才会被调用：init(event) 启用后执行一次，tick(event) 每服务器 tick，interact(event) 玩家右键。
// event.getNpc()    -> getUuid / getDisplayName / isAlive / getX / getY / getZ / say(text)
// event.getPlayer() -> 仅 interact 事件：getUuid / getName / sendMessage(text)

var talks = 0;

function init(event) {
    event.getNpc().say("（我的脚本已加载）");
}

function interact(event) {
    var npc = event.getNpc();
    var player = event.getPlayer();
    talks = talks + 1;
    player.sendMessage("[" + npc.getDisplayName() + "] 你好，" + player.getName() + "！");
    if (talks === 3) npc.say("今天已经聊了三次了。");
}

// 只有需要每 tick 的逻辑才定义它（tick 每 1/20 秒调用一次，注意开销）。
// function tick(event) {
//     var npc = event.getNpc();
//     if (npc.getX() > 100) npc.say("我走远了。");
// }
