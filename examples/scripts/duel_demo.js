// 双人决斗剧本：右键 114514 或 1919810 开打。
//
// 准备：
//   1. 两只 GLB NPC，Display 页的显示名分别设为 114514 / 1919810（cast 按显示名找人，名字要唯一）。
//   2. 模型最好带 attack / dance 片段（arms.glb 有）；没有的话脚本仍会执行，只是动作会回退并提示一次。
//   3. 把本文件放进 config/glbrender/scripts/，执行 /glbrender script reload。
//
// 流程：走近 → 开场对白 → 每 1.5 秒互相出拳（25% 落空）→ 任一方血量 ≤ 5 时停手 → 赢家跳舞 5 秒。
// 不打死对方：血量见底就收手，输家留在原地，右键可以再打一场。
// 台词改成你自己的即可；其余状态都由脚本维护，同一时间只允许一场。

var NAME_A = "114514";
var NAME_B = "1919810";

var FINISH_HP = 5;       // 任一方血量降到这个值就结束（不打死）
var MISS_CHANCE = 0.25;  // 每拳落空概率，胜负因此不固定
var ROUND_TICKS = 30;    // 每回合 1.5 秒
var DANCE_TICKS = 100;   // 赢家跳 5 秒

var LINES_A = [
    "114514：今天就让你的名字变成我的战绩。",
    "114514：力气不错，可惜不够。",
    "114514：倒下了记得认输。"
];
var LINES_B = [
    "1919810：口气不小，先接我一拳。",
    "1919810：这才像样。",
    "1919810：别急，还没结束。"
];

var duel = null;

function interact(event) {
    var npc = event.getNpc();
    var name = npc.getDisplayName();
    if (name !== NAME_A && name !== NAME_B) return;

    var player = event.getPlayer();
    var a = cast.named(NAME_A);
    var b = cast.named(NAME_B);
    if (a === null || b === null) {
        player.sendMessage("[duel] 找不到演员：需要显示名为 " + NAME_A + " / " + NAME_B + " 的 NPC（cast 里共 " + cast.size() + " 只）");
        return;
    }
    if (duel !== null && !duel.done) {
        player.sendMessage("[duel] 上一场还没演完，等它结束。");
        return;
    }
    if (a.getHealth() <= FINISH_HP || b.getHealth() <= FINISH_HP) {
        player.sendMessage("[duel] 有演员血量太低（" + Math.round(a.getHealth()) + " / " + Math.round(b.getHealth()) + "），先让他们回复。");
        return;
    }

    var scene = stage.scene();
    var d = { scene: scene, a: a, b: b, player: player, round: 0, over: false, done: false, lastHit: null };
    duel = d;

    a.stopMoving();
    b.stopMoving();
    faceEachOther(d);

    // 开场：对白 + 站位
    scene.after(10, function () {
        if (d.over) return;
        d.a.say(LINES_A[0]);
        d.b.say(LINES_B[0]);
        d.player.sendMessage("[duel] " + NAME_A + " vs " + NAME_B + "，开始！");
    });

    // 走近：每半秒朝对方当前位置补一次走位，进入攻击距离后交给回合逻辑
    scene.every(10, function () {
        if (d.over) return;
        if (distance(d.a, d.b) <= 3) return;
        closeIn(d);
    });

    // 回合：每 1.5 秒双方各出一拳，命中情况实时播报
    scene.every(ROUND_TICKS, function () {
        if (d.over) return;
        if (distance(d.a, d.b) > 3) {
            closeIn(d);
            return;
        }
        d.round = d.round + 1;
        faceEachOther(d);
        exchange(d, d.a, d.b);
        if (checkFinish(d)) return;
        exchange(d, d.b, d.a);
        if (checkFinish(d)) return;
        taunt(d);
    });

    player.sendMessage("[duel] 演员就位，走近中……");
}

// ---- 剧本内部 ----

function closeIn(d) {
    d.a.walkTo(d.b.getX(), d.b.getY(), d.b.getZ(), 1.3);
    d.b.walkTo(d.a.getX(), d.a.getY(), d.a.getZ(), 1.3);
}

function faceEachOther(d) {
    d.a.lookAt(d.b.getX(), d.b.getY() + 1.6, d.b.getZ());
    d.b.lookAt(d.a.getX(), d.a.getY() + 1.6, d.a.getZ());
}

function distance(a, b) {
    var dx = a.getX() - b.getX();
    var dy = a.getY() - b.getY();
    var dz = a.getZ() - b.getZ();
    return Math.sqrt(dx * dx + dy * dy + dz * dz);
}

function exchange(d, attacker, defender) {
    if (!attacker.isAlive() || !defender.isAlive()) return;
    attacker.playClip("attack", "once");
    clearClipLater(d, attacker);

    if (Math.random() < MISS_CHANCE) {
        d.player.sendMessage("[duel] 第 " + d.round + " 回合：" + attacker.getDisplayName() + " 落空");
        return;
    }
    var before = defender.getHealth();
    var hit = attacker.attack(defender);
    var lost = before - defender.getHealth();
    if (!hit) {
        d.player.sendMessage("[duel] 第 " + d.round + " 回合：" + attacker.getDisplayName() + " 没够到对手");
        return;
    }
    d.lastHit = attacker;
    d.player.sendMessage("[duel] 第 " + d.round + " 回合：" + attacker.getDisplayName() + " 命中 -" + Math.round(lost) + "（对手剩 " + Math.round(defender.getHealth()) + "）");
}

function clearClipLater(d, actor) {
    d.scene.after(12, function () {
        if (actor.isAlive()) actor.clearClip();
    });
}

function taunt(d) {
    if (d.round === 2) d.a.say(LINES_A[1]);
    if (d.round === 3) d.b.say(LINES_B[1]);
    if (d.round === 5) d.a.say(LINES_A[2]);
    if (d.round === 6) d.b.say(LINES_B[2]);
}

// 结束判定；返回 true 表示这场已经结束（调用方要立即停手）。
function checkFinish(d) {
    if (d.over) return true;
    var aDown = !d.a.isAlive() || d.a.getHealth() <= FINISH_HP;
    var bDown = !d.b.isAlive() || d.b.getHealth() <= FINISH_HP;
    if (!aDown && !bDown) return false;

    d.over = true;
    d.scene.stop();

    var winner;
    if (aDown && bDown) {
        // 双方同时见底：算最后命中一方赢；一拳都没打中过就判 A 赢，避免无人跳舞
        winner = d.lastHit !== null ? d.lastHit : d.a;
    } else {
        winner = aDown ? d.b : d.a;
    }
    var loser = winner === d.a ? d.b : d.a;

    loser.stopMoving();
    loser.clearClip();
    winner.stopMoving();
    winner.clearClip();
    winner.playClip("dance");
    winner.say(winner.getDisplayName() + "：胜负已分。");
    if (loser.isAlive()) loser.say(loser.getDisplayName() + "：……这笔账记下了。");
    d.player.sendMessage("[duel] 胜者：" + winner.getDisplayName() + "，跳舞 " + (DANCE_TICKS / 20) + " 秒。");

    var outro = stage.scene();
    outro.after(DANCE_TICKS, function () {
        if (winner.isAlive()) {
            winner.clearClip();
            winner.releaseMovement();
        }
        if (loser.isAlive()) loser.releaseMovement();
        d.done = true;
        if (duel === d) duel = null;
        d.player.sendMessage("[duel] 演出结束，右键 " + NAME_A + " 或 " + NAME_B + " 可以再打一场。");
    });
    return true;
}
