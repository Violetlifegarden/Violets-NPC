// 168 亿追杀 —— 一场完整的演出本（世界脚本，不是单 NPC 脚本）。
//
// 触发：站在平坦开阔地，右键任意 GLB NPC。
// 选角：两只 NPC 的 Display·Name 设为「千早爱音」「丰川祥子」时按名字跨 NPC 选角；
//       两只都没设名字时，退化为「右键的这只 = 爱音，最近的一只 = 祥子」。
//
// 舞台准备（编辑器里设，脚本改不了）：
//   Stats·Melee Strength = 0   —— 打不死（0 伤害仍会触发受击闪红与音效）
//   Stats·Knockback      = 2.0 —— 打斗位移由脚本编排（推搡/突进），关掉原版击退免得起冲突
//   Advanced·Script 关掉       —— 不让单 NPC 脚本插手
//
// 分镜（tick = 1/20 秒；总长约 28 秒）：
//   第 1 场 0–55     侧向全景（形心对焦），祥子从 16 格远处冲刺追到爱音面前 2.2 格
//   第 2 场 55–230   爱音视角（cameraAttach 附身），对白三句
//   第 3 场 230–285  切远处固定机位（形心对焦），爱音向右侧逃跑 2 秒，祥子追
//   第 4 场 285–475  侧向主镜位（形心对焦）两人推搡互殴：祥子 11 tick 一拳、爱音 22 tick 一拳，
//                    每 16 tick 一方压上另一方后撤，36 tick 处祥子一次 dash_leap 突进；
//                    70 tick 后切回爱音视角，挨打时镜头横滚抖动，对白两句
//   第 5 场 475–555  扑倒：切侧向低机位，爱音与祥子卡到 0.75 格面对面，两人同步播放
//                    tackle_face_down / tackled_on_back；0.7 秒处撞击特效、爱音被抬到祥子身上、
//                    祥子「WTF！NO！」；2.4 秒时两人已经倒地，定格
//   第 6 场 555–605  侧俯机位拍叠住的两具身体，交还视角与移动
//
// 跑速 3.5 是按 arms.glb 的 run clip 地面速度反推的；若看起来打滑就调小，走起来太慢就调大。
//
// 扑倒的两个动作由 Kimodo（somaskel77）生成，tools/kimodo_retarget.py 以动作第 0 帧为参照
// swing + 全量旋转增量重定向进 arms.glb；受害者的后移量烘成 30%，这样爱音从 0.75 格起手
// 扑过去正好压在她身上。借库的 NPC 模型（PMX/GLB）会自动从 arms.glb 重定向这两个 clip，
// 落地高度和髋部翻滚也一并带过去。

var running = false;
var activeScene = null;
var director = null;
var anon = null;
var sakiko = null;
var actorUuids = [];

function interact(event) {
    var npc = event.getNpc();
    var player = event.getPlayer();
    if (running) {
        player.sendMessage("[168] 上一场还在演，等它收场。");
        return;
    }
    if (!resolveCast(npc, player)) return;
    if (!anon.isAlive() || !sakiko.isAlive()) {
        player.sendMessage("[168] 两位演员都得活着。");
        return;
    }
    running = true;
    director = player;
    actorUuids = [anon.getUuid(), sakiko.getUuid()];
    play(player);
}

function resolveCast(clicked, player) {
    var a = cast.named("千早爱音");
    var k = cast.named("丰川祥子");
    if (a !== null && k !== null) {
        anon = a;
        sakiko = k;
        return true;
    }
    if (a === null && k === null) {
        anon = clicked;
        sakiko = null;
        var others = clicked.nearbyActors(48);
        for (var i = 0; i < others.length; i++) {
            if (others[i].getUuid() !== clicked.getUuid()) {
                sakiko = others[i];
                break;
            }
        }
        if (sakiko === null) {
            player.sendMessage("[168] 附近找不到第二只 NPC。");
            return false;
        }
        player.sendMessage("[168] 未设 Display·Name：右键的演爱音，最近的演祥子。");
        return true;
    }
    player.sendMessage("[168] cast 里只找到「" + (a === null ? "千早爱音" : "丰川祥子") +
        "」。名字要和 Display·Name 完全一致，或者两只都别设。已载入 " + cast.size() + " 只。");
    return false;
}

function play(player) {
    var scene = stage.scene();
    activeScene = scene;

    // ---- 舞台摆位：以观众的位置和朝向为基准，保证每次右键都是同一个构图 ----
    var px = player.getX(), pz = player.getZ();
    var yaw = player.getYaw() * Math.PI / 180;
    var fx = -Math.sin(yaw), fz = Math.cos(yaw);   // 观众正前方
    var rx = fz, rz = -fx;                          // 观众右手边
    var gy = anon.getY();                           // 舞台地面高度

    var ax = px + fx * 7, az = pz + fz * 7;         // 爱音：正前方 7 格
    var kx = px + fx * 16, kz = pz + fz * 16;       // 祥子：正前方 16 格（画外）
    anon.teleport(ax, gy, az);
    sakiko.teleport(kx, gy, kz);
    anon.faceActor(sakiko, 0);
    sakiko.faceActor(anon, 0);

    var midX = ax + fx * 4.5, midZ = az + fz * 4.5; // 两人中点（约 11.5 格前）

    function line(who, text, ticks) {
        who.say(text);
        who.bubble(text, ticks);
    }

    function legOver(who) {
        var s = who.getMoveState();
        return s === "arrived" || s === "blocked";
    }

    function round(v) {
        return Math.round(v * 100) / 100;
    }

    function finish(text) {
        if (!running) return;
        if (activeScene !== null) activeScene.stop();
        anon.setAnimPaused(false);
        sakiko.setAnimPaused(false);
        anon.clearClip();
        sakiko.clearClip();
        anon.setGroundOffset(0);
        anon.clearFace();
        sakiko.clearFace();
        anon.releaseMovement();
        sakiko.releaseMovement();
        player.cameraReset(20);
        running = false;
        activeScene = null;
        director = null;
        player.sendMessage("[168] " + text);
    }

    // ---- 第 1 场：侧向全景，祥子冲刺追上来 ----
    player.sendMessage("[168] 第 1 场：祥子从远处追上来。");
    player.cameraFrame(midX - rx * 10, gy + 4, midZ - rz * 10, [anon, sakiko], 15);
    player.cameraFov(80, 15);
    player.cameraClip(true);

    sakiko.setSprint(true);
    sakiko.walkTo(ax, gy, az, 3.5, 2.2);
    scene.until(function () { return legOver(sakiko); }, arrival, 220, function () {
        sakiko.stopMoving();
        arrival();
    });

    // ---- 第 2 场：爱音视角，三句对白 ----
    function arrival() {
        sakiko.setSprint(false);
        player.sendMessage("[168] 第 1 场结束：祥子 state=" + sakiko.getMoveState() +
            " 残差=" + round(sakiko.getMoveError()) + " 格");
        anon.faceActor(sakiko, 10);
        sakiko.faceActor(anon, 10);
        player.cameraAttach(anon, 8);
        player.cameraFov(62, 8);
        line(sakiko, "爱音，还我168亿美刀！", 55);
        scene.after(55, function () {
            line(anon, "I no money I no money, no kill me no kill me", 65);
        });
        scene.after(125, function () {
            line(sakiko, "I will kill you", 45);
        });
        scene.after(175, escape);
    }

    // ---- 第 3 场：远处固定机位，爱音逃跑 2 秒 ----
    function escape() {
        // 终点放远（14 格）：停跑由 40 tick 的剧本节拍决定，不靠"走到终点"提前结束。
        var ex = anon.getX() + rx * 14, ez = anon.getZ() + rz * 14;
        var sx = anon.getX(), sz = anon.getZ();
        var cx = (anon.getX() + ex) / 2, cz = (anon.getZ() + ez) / 2;
        player.cameraFrame(cx - rx * 11, gy + 5, cz - rz * 11, [anon, sakiko], 10);
        player.cameraFov(95, 10);
        line(anon, "oh no 丰川祥子要追上来啦，我们快逃逸", 50);
        anon.setSprint(true);
        anon.walkTo(ex, gy, ez, 3.5, 0.8);
        scene.after(40, function () {
            // 剧本：2 秒后停止逃跑；stopMoving 顺带把疾跑标志清掉
            var dx = anon.getX() - sx, dz = anon.getZ() - sz;
            player.sendMessage("[168] 第 3 场结束：爱音跑了 " + round(Math.sqrt(dx * dx + dz * dz)) +
                " 格，state=" + anon.getMoveState());
            anon.stopMoving();
            anon.faceActor(sakiko, 6);
            sakiko.setSprint(true);
            sakiko.walkTo(anon.getX(), anon.getY(), anon.getZ(), 3.5, 2.2);
            scene.until(function () { return legOver(sakiko); }, fight, 200, fight);
        });
    }

    // ---- 第 4 场：侧向主镜位开打 → 爱音视角 ----
    function fight() {
        sakiko.setSprint(false);
        anon.faceActor(sakiko, 4);
        sakiko.faceActor(anon, 4);

        var ax = anon.getX(), ay = anon.getY(), az = anon.getZ();
        var kx = sakiko.getX(), kz = sakiko.getZ();
        var mx = (ax + kx) / 2, mz = (az + kz) / 2;
        player.cameraFrame(mx - rx * 11, ay + 3.0, mz - rz * 11, [anon, sakiko], 8);
        player.cameraFov(85, 8);
        player.cameraRoll(0, 8);
        player.sendMessage("[168] 第 4 场：开打（侧向主镜位，形心对焦）。");

        var pov = false;
        var rollSign = 1;
        var sakikoSwings = 0, sakikoHits = 0, anonSwings = 0, anonHits = 0;

        // 祥子 11 tick 一拳（再快就会被 20 tick 受击无敌帧吃掉），爱音 22 tick 一拳 —— 正好快一倍
        var sakikoBeat = scene.every(11, function () {
            if (!running) return;
            sakikoSwings++;
            if (sakiko.attack(anon)) {
                sakikoHits++;
                anon.particles("crit", 6, 0.4, 0.08);
                anon.flash(0xFF9090, 4);
                if (pov) {
                    player.cameraRoll(3.5 * rollSign, 2);
                    rollSign = -rollSign;
                }
            }
        });
        var anonBeat = scene.every(22, function () {
            if (!running) return;
            anonSwings++;
            if (anon.attack(sakiko)) {
                anonHits++;
                sakiko.particles("crit", 5, 0.4, 0.08);
                sakiko.flash(0xFFFFFF, 3);
            }
        });

        // 推搡：每 16 tick 一方压上、另一方后撤，48 tick 换方向 —— 打斗一直在移动，但不会跑出主镜位
        var push = 1;
        var pushBeat = scene.every(16, function () {
            if (!running) return;
            var dx = anon.getX() - sakiko.getX(), dz = anon.getZ() - sakiko.getZ();
            var d = Math.sqrt(dx * dx + dz * dz);
            if (d < 0.001) return;
            var ux = dx / d, uz = dz / d;
            if (push > 0) {
                sakiko.walkTo(anon.getX() - ux * 1.4, anon.getY(), anon.getZ() - uz * 1.4, 3.2, 0.9);
                anon.walkRelative(ux * 0.7, 0, uz * 0.7, 2.4, 0.4);
            } else {
                anon.walkTo(sakiko.getX() + ux * 1.4, sakiko.getY(), sakiko.getZ() + uz * 1.4, 2.6, 0.9);
                sakiko.walkRelative(-ux * 0.7, 0, -uz * 0.7, 2.4, 0.4);
            }
        });
        var pushFlip = scene.every(48, function () {
            push = -push;
        });

        // 一次全身突进：dash_leap + 逼近 + 爱音被打退
        scene.after(36, function () {
            if (!running) return;
            sakiko.perform("dash_leap");
            sakiko.walkTo(anon.getX(), anon.getY(), anon.getZ(), 3.4, 1.1);
            var dx = anon.getX() - sakiko.getX(), dz = anon.getZ() - sakiko.getZ();
            var d = Math.sqrt(dx * dx + dz * dz) || 1;
            anon.walkRelative(dx / d * 1.4, 0, dz / d * 1.4, 3.0, 0.5);
            anon.flash(0xFFFFFF, 6);
            anon.particles("crit", 14, 0.5, 0.18);
        });

        // 70 tick 后切回爱音视角：附身 + 对白，挨拳时镜头跟着抖
        scene.after(70, function () {
            if (!running) return;
            pov = true;
            player.cameraAttach(anon, 6);
            player.cameraFov(70, 6);
            player.cameraRoll(-5, 6);
            line(anon, "Oh no 丰川祥子你不要开挂呀！ no！", 55);
        });
        scene.after(90, function () {
            if (!running) return;
            line(sakiko, "come here，loser！", 45);
        });

        scene.after(190, function () {
            scene.cancel(sakikoBeat);
            scene.cancel(anonBeat);
            scene.cancel(pushBeat);
            scene.cancel(pushFlip);
            player.sendMessage("[168] 交手（命中/出手）：祥子 " + sakikoHits + "/" + sakikoSwings +
                "，爱音 " + anonHits + "/" + anonSwings);
            tackle();
        });
    }

    // ---- 第 5 场：扑倒 —— 爱音把祥子按倒在地 ----
    function tackle() {
        // 卡位：祥子留在原地，爱音站到她正前方 0.75 格，两人面对面。
        var dx = anon.getX() - sakiko.getX(), dz = anon.getZ() - sakiko.getZ();
        var d = Math.sqrt(dx * dx + dz * dz);
        if (d < 0.05) { dx = fx; dz = fz; d = 1; }
        var ux = dx / d, uz = dz / d;
        var sx = sakiko.getX(), sz = sakiko.getZ(), ty = sakiko.getY();
        var ax = sx + ux * 0.75, az = sz + uz * 0.75;
        anon.teleport(ax, ty, az);
        anon.stopMoving();
        sakiko.stopMoving();
        anon.setSprint(false);
        sakiko.setSprint(false);
        anon.faceActor(sakiko, 0);
        sakiko.faceActor(anon, 0);

        var cx = (ax + sx) / 2, cz = (az + sz) / 2;
        player.cameraFrame(cx - rx * 5.5, ty + 2.0, cz - rz * 5.5, [anon, sakiko], 12);
        player.cameraFov(82, 12);
        player.cameraRoll(-4, 12);
        player.sendMessage("[168] 第 5 场：扑倒（低机位，形心对焦）。");
        line(anon, "丰川祥子，你完蛋啦——看我扑倒你！", 50);

        // 两人同 tick 起播同一时刻，clip 自带根位移与倒地翻滚；祥子的落地高度由借库重定向带过去。
        anon.playClip("tackle_face_down", "once");
        sakiko.playClip("tackled_on_back", "once");
        anon.syncClip(0);
        sakiko.syncClip(0);

        // 约 0.7 秒后撞上：闪白、尘土、镜头一震，爱音被抬到祥子身上（只抬模型，不动实体）。
        scene.after(14, function () {
            if (!running) return;
            anon.flash(0xFFFFFF, 4);
            sakiko.flash(0xFFFFFF, 8);
            anon.particles("crit", 16, 0.6, 0.1);
            sakiko.particles("crit", 12, 0.7, 0.1);
            sakiko.particles("smoke", 24, 1.0, 0.05);
            anon.setGroundOffset(0.2);
            player.cameraRoll(3, 2);
            player.cameraFov(74, 4);
            line(sakiko, "WTF！NO！", 60);
        });
        scene.after(26, function () {
            if (!running) return;
            anon.setGroundOffset(0.34);
        });

        // 2.4 秒：两人已经倒地，定格，切到能从侧面看清叠住姿势的机位。
        scene.after(48, function () {
            if (!running) return;
            anon.setAnimPaused(true);
            sakiko.setAnimPaused(true);
            player.cameraTo(cx - rx * 4.5, ty + 2.6, cz - rz * 4.5, cx, ty + 0.5, cz, 18);
            player.cameraFov(72, 18);
            player.cameraRoll(0, 18);
            player.sendMessage("[168] 第 5 场结束：爱音压住祥子（tackle_face_down / tackled_on_back）。");
        });
        scene.after(78, function () {
            finish("完。视角与移动已交还。");
        });
    }
}

// 演员中途倒下：立即收场，别把观众锁在镜头里。
function death(event) {
    if (!running) return;
    if (actorUuids.indexOf(event.getNpc().getUuid()) < 0) return;
    if (activeScene !== null) activeScene.stop();
    anon.setAnimPaused(false);
    sakiko.setAnimPaused(false);
    anon.clearClip();
    sakiko.clearClip();
    anon.setGroundOffset(0);
    anon.releaseMovement();
    sakiko.releaseMovement();
    if (director !== null) {
        director.cameraReset(20);
        director.sendMessage("[168] 演员倒下，演出中止，视角已交还。");
    }
    running = false;
    activeScene = null;
    director = null;
}