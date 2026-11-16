// 走位模块验收剧本（世界脚本）：右键任意一只 GLB NPC 触发，不需要预先设置显示名。
// 每一拍都往聊天栏报一句，所以卡在哪一步、状态是什么，直接看得见（日志在游戏里是看不到的）。
// 其余 demo 都已改名 .disabled：它们全挂在 interact 上，会抢同一只 NPC、同一台相机、同一条走位。
// 验完可以直接删掉本文件，再 /glbrender script reload。

var running = false;
var activeScene = null;
var activeUuid = "";

function interact(event) {
    var npc = event.getNpc();
    var player = event.getPlayer();
    if (running) {
        player.sendMessage("[move] 上一场还没演完，忽略这次右键。");
        return;
    }
    running = true;
    activeUuid = npc.getUuid();

    var scene = stage.scene();
    activeScene = scene;

    function say(text) { player.sendMessage("[move] " + text); }
    function round(v) { return Math.round(v * 100) / 100; }
    function legOver() { var s = npc.getMoveState(); return s === "arrived" || s === "blocked"; }
    function finish(text) {
        npc.setAnimPaused(false);
        npc.setAnimSpeed(1.0);
        npc.clearFace();
        npc.releaseMovement();
        scene.stop();
        running = false;
        activeScene = null;
        say(text);
    }

    var sx = npc.getX(), sy = npc.getY(), sz = npc.getZ();
    say("开始 " + npc.getDisplayName() + " @ " + round(sx) + " " + round(sy) + " " + round(sz));

    // 1) 转身：face 转整个身体（lookAt 只转头）。15 tick 转完，客户端也应该看得到。
    npc.facePlayer(player, 15);
    say("1/6 转身面向你（15 tick），转身前 yaw=" + round(npc.getYaw()));

    // 2) 走到「玩家与 NPC 连线上、离玩家 3 格」那一点，到位之后再演下一拍 —— 不猜 tick 数。
    scene.after(20, function () {
        var px = player.getX(), py = player.getY(), pz = player.getZ();
        var dx = sx - px, dz = sz - pz;
        var len = Math.sqrt(dx * dx + dz * dz);
        if (len < 0.001) { dx = 0; dz = 1; len = 1; }
        npc.walkTo(px + dx / len * 3, py, pz + dz / len * 3, 1.0, 0.3);
        say("2/6 走向标记点（radius 0.3，最多等 200 tick）");
        scene.until(legOver, function () {
            say("    腿结束 state=" + npc.getMoveState() + " 残差=" + round(npc.getMoveError()) + " 格");
            npc.perform("attack");
            beat3();
        }, 200, function () {
            say("    走位超时，直接进下一拍");
            npc.perform("attack");
            beat3();
        });
    });

    // 3) 三角路线：每段到位自动接下一段，整条走完才报 arrived。
    function beat3() {
        scene.after(40, function () {
            var x = npc.getX(), y = npc.getY(), z = npc.getZ();
            npc.walkPath([[x + 3, y, z], [x + 3, y, z + 3], [x, y, z]], 1.0, "once", 0.5);
            say("3/6 走三角路线（3 段，once，radius 0.5）");
            scene.until(legOver, function () {
                say("    路线结束 state=" + npc.getMoveState() + " 段号=" + npc.getPathIndex());
                beat4();
            }, 600, function () {
                say("    路线超时，直接进下一拍");
                beat4();
            });
        });
    }

    // 4) 真跳一下：空中动画由状态机自动选，不需要 perform("jump")。
    function beat4() {
        scene.after(20, function () {
            npc.stopMoving();
            say("4/6 jump() = " + npc.jump() + "（false = 当时不在地面）");
            beat5();
        });
    }

    // 5) 慢放 + 定格：全局演出时钟，作用于所有 clip，不只是 forced 的那个。
    function beat5() {
        scene.after(30, function () {
            npc.setAnimSpeed(0.3);
            npc.perform("dance");
            say("5/6 慢放 0.3× 演 dance，40 tick 后定格");
            scene.after(40, function () {
                npc.setAnimPaused(true);
                say("    定格（clip 停住，转头/挥手叠层仍响应）");
                scene.after(40, function () {
                    npc.setAnimPaused(false);
                    npc.setAnimSpeed(1.0);
                    npc.cancelAction();
                    say("    恢复 1.0×");
                    scene.after(20, function () { finish("6/6 收场，移动交还 AI。"); });
                });
            });
        });
    }
}

// 演员中途死掉的话把守卫放开，否则 running 会永远卡住、后续右键全被忽略（看起来又像"没效果"）。
function death(event) {
    if (running && event.getNpc().getUuid() === activeUuid) {
        if (activeScene !== null) activeScene.stop();
        running = false;
        activeScene = null;
    }
}
