// 双人决斗剧本：右键 114514 或 1919810 开打。
//
// 准备：
//   1. 两只 GLB NPC，Display 页的显示名分别设为 114514 / 1919810（cast 按显示名找人，名字要唯一）。
//   2. 模型最好带 attack / dance / jump / leap / dash_leap / land 片段（arms.glb 全都有）；缺片段时脚本仍执行，
//      该动作会回退到自动状态机，并在游戏内/日志提示一次可用清单。
//   3. 把本文件放进 config/glbrender/scripts/，执行 /glbrender script reload。
//
// 流程：走近 → 开场对白 → 每 1.5 秒一回合、先后手轮换（后手 0.7 秒后反击，每拳 25% 落空）→
//       出拳和挨打都会随机播一个动作 → 一方被打死才结束 → 赢家跳舞 5 秒。
// 输家会真的死亡（掉落按 Inventory 页设置），赢家跳完舞后把控制交还 AI。
// 台词和动作池改成你自己的即可；其余状态由脚本维护，同一时间只允许一场。

var NAME_A = "114514";
var NAME_B = "1919810";

var MISS_CHANCE = 0.25;   // 每拳落空概率，胜负因此不固定
var ROUND_TICKS = 30;     // 每回合 1.5 秒
var COUNTER_TICKS = 14;   // 后手在回合开始约 0.7 秒后反击
var DANCE_TICKS = 100;    // 赢家跳 5 秒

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

// 出拳后随机播的动作（同一个名字写两次 = 权重翻倍）；片段名必须存在于模型里。
var ATTACK_CLIPS = ["attack", "attack", "jump", "leap", "dash_leap", "dance"];
// 挨打后的随机反应。
var HURT_CLIPS = ["jump", "land", "leap", "dash_leap"];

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
    if (!a.isAlive() || !b.isAlive() || a.getHealth() <= 0 || b.getHealth() <= 0) {
        player.sendMessage("[duel] 有演员已经倒下（" + Math.round(a.getHealth()) + " / " + Math.round(b.getHealth()) + "），换一只 NPC 再来。");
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

    // 回合：先后手轮换，先手立刻出拳，后手 COUNTER_TICKS 后反击；聊天栏实时播报
    scene.every(ROUND_TICKS, function () {
        if (d.over) return;
        if (distance(d.a, d.b) > 3) {
            closeIn(d);
            return;
        }
        d.round = d.round + 1;
        var first = (d.round % 2 === 1) ? d.a : d.b;
        var second = (first === d.a) ? d.b : d.a;
        faceEachOther(d);
        strike(d, first, second);
        if (checkDeath(d)) return;
        scene.after(COUNTER_TICKS, function () {
            if (d.over) return;
            if (distance(d.a, d.b) > 3) return;
            faceEachOther(d);
            strike(d, second, first);
            checkDeath(d);
        });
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

function pick(clips) {
    return clips[Math.floor(Math.random() * clips.length)];
}

// 一拳：出拳方随机播一个动作；命中则挨打方随机播一个反应动作。
function strike(d, attacker, defender) {
    if (!attacker.isAlive() || !defender.isAlive()) return;
    attacker.playClip(pick(ATTACK_CLIPS), "once");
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
    if (defender.isAlive()) {
        defender.playClip(pick(HURT_CLIPS), "once");
        clearClipLater(d, defender);
    }
    d.player.sendMessage("[duel] 第 " + d.round + " 回合：" + attacker.getDisplayName() + " 命中 -" + Math.round(lost) + "（对手剩 " + Math.round(Math.max(0, defender.getHealth())) + "）");
}

// 播完一次动作就回到自动状态机，免得"once"停在最后一帧。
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

// 结束判定：一方死亡才结束。返回 true 表示这场已经结束（调用方要立即停手）。
function checkDeath(d) {
    if (d.over) return true;
    var aDown = !d.a.isAlive() || d.a.getHealth() <= 0;
    var bDown = !d.b.isAlive() || d.b.getHealth() <= 0;
    if (!aDown && !bDown) return false;

    d.over = true;
    d.scene.stop();

    var winner;
    if (aDown && bDown) {
        // 理论上不会同时倒下；真出现了就判最后命中一方赢
        winner = d.lastHit !== null ? d.lastHit : d.a;
    } else {
        winner = aDown ? d.b : d.a;
    }
    var loser = winner === d.a ? d.b : d.a;

    winner.stopMoving();
    winner.clearClip();
    winner.playClip("dance");
    winner.say(winner.getDisplayName() + "：胜负已分。");
    loser.say(loser.getDisplayName() + "：……这笔账记下了。");
    d.player.sendMessage("[duel] 胜者：" + winner.getDisplayName() + "，" + loser.getDisplayName() + " 已倒下，赢家跳舞 " + (DANCE_TICKS / 20) + " 秒。");

    var outro = stage.scene();
    outro.after(DANCE_TICKS, function () {
        if (winner.isAlive()) {
            winner.clearClip();
            winner.releaseMovement();
        }
        d.done = true;
        if (duel === d) duel = null;
        d.player.sendMessage("[duel] 演出结束，输家已经倒下；换两只 NPC 可以再来一场。");
    });
    return true;
}
