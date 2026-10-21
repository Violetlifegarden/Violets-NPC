// 演出特效演示：右键任意 NPC —— 模型闪色、头顶气泡、原版粒子。
// 三种特效都是"这一刻"的视觉：flash/bubble 由看见该 NPC 的客户端在本地计时，不写存档；粒子走原版粒子系统。
function interact(event) {
    var npc = event.getNpc();
    var player = event.getPlayer();
    player.sendMessage("[effects] 看 NPC：闪色 / 气泡 / 粒子。");

    npc.bubble("哼，就是你按的我？", 60);   // 头顶气泡 3 秒
    npc.flash(0xFFFFFF, 8);                // 白光一闪（0.4 秒）
    npc.particles("minecraft:flame", 24, 0.6, 0.05);

    var scene = stage.scene();
    scene.after(20, function () { npc.flash(0xFF4040, 8); });                    // 红闪
    scene.after(40, function () {
        npc.flash(0x40A0FF, 8);                                                 // 蓝闪
        npc.bubble("再看就把你丢出去。", 40);
    });
    scene.after(80, function () { npc.particles("minecraft:heart", 6, 0.4); });  // 省略 count 等参数的写法
}
