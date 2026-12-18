// 《七人擂台：动作对练》(ai_brawl)
//
// 七个「有骨骼 + 能借共享动作库」的模型在你面前贴身打群架，**全程纯动作扮演、零伤害**：
//   本剧本从不调用 attack() / doHurtTarget()，不扣血、不触发死亡事件、不掉落。
//   “被打倒”只是播放 death 剪辑并在 2 秒后自己爬起来（stagger → fight_stance）。
//
// 七位演员（都已在 config/glbrender/models/ 注册，实机日志里都绑定到共享库的 25 段剪辑）：
//   千早爱音 (anon1) / 丰川祥子 (saki) / 长崎素世 (soyo) / 若叶睦 (mutsumi) /
//   DeepSeek V7 / DeepSeek 4K / 大肥鱼 (ai_dafeiyu)
//   前两位是本剧的“发起人”（角色位）：右键其中任意一位开演，再右键停排。
//   一键布景：/glbrender stage spawn_brawl         清理：/glbrender stage clear_brawl
//
// 一场群架的规则：
//   1. **随机开打**：每 ATTACK_INTERVAL tick 在“空闲且站着”的人里随机抽一个当攻击者，
//      再随机抽一个别人当目标；多对可以同时进行（所以经常两三处一起动手）。
//   2. **必须先冲过去**：攻击者先播 run 冲过去，每 CHARGE_POLL tick 重新朝目标修正一次走位；
//      **只有水平距离收缩到 STRIKE_RANGE 以内才真正出招**，追不上（CHARGE_TIMEOUT）就放弃这次。
//   3. **攻速两倍**：出招剪辑以 ATTACK_CLIP_SPEED（2.0）倍速播放，命中帧也同步减半。
//   4. **防守或倒地**：命中瞬间目标掷骰，DEFEND_CHANCE 概率切防（block / dodge）；
//      否则播 death 倒地，躺 DEATH_HOLD（40 tick = 2 秒）后自己爬起来继续打。
//   5. 血量只读不写——没有任何一处会减少血量。
//
// 舞台很近：圆环中心在玩家正前方 4.5 格（RING_CENTER_FORWARD = -3.5 相对剧本原点），
// 半径 RING_RADIUS = 2.0 格，相邻两人约 1.7 格，所以“冲过去”就是一次短促的突进。
//
// 随机数用固定种子的线性同余发生器，保证离线 sceneCheck 每次跑出完全相同的编排；
// 想换一套编排，改 BRAWL_SEED 即可（0 以外的任意整数）。

var sceneShow = (function () {
    var FIGHTER_NAMES = [
        "千早爱音", "丰川祥子", "长崎素世", "若叶睦",
        "DeepSeek V7", "DeepSeek 4K", "大肥鱼"
    ];

    // 共享库里真正的攻击动作（arms.glb 25 段中的 8 段）
    var ATTACK_CLIPS = ["jab", "cross", "hook", "uppercut", "roundhouse", "spin_kick", "knee", "attack"];
    var ATTACK_CLIP_SPEED = 2.0;   // 攻速提高一倍
    var DEFEND_CHANCE = 0.55;
    var DODGE_SHARE = 0.3;

    var RING_CENTER_FORWARD = -3.5; // 相对剧本原点：即玩家正前方 4.5 格
    var RING_RADIUS = 2.0;
    var CAMERA_FORWARD = -12.6; // 相机退到玩家身后 4.6 格（剧本原点在玩家前方 8 格）
    var CAMERA_SIDE = 1.2;      // 稍稍偏一侧，别让玩家自己挡在画面正中
    var CAMERA_HEIGHT = 7.6;    // 抬到高处俯视，七个人加地面一起进画面
    var CAMERA_AIM_HEIGHT = 0.9;

    var ROUNDS = 40;
    var ATTACK_INTERVAL = 13;
    var FIRST_ROUND_DELAY = 14;

    var STRIKE_RANGE = 1.35;   // 够近才出招
    var CHARGE_RADIUS = 0.9;   // walkTo 的到达半径
    var CHARGE_SPEED = 1.9;
    var CHARGE_POLL = 3;       // 每 3 tick 修正一次走位
    var CHARGE_TIMEOUT = 70;   // 追不上就放弃

    var DEATH_SPEED = 1.7;     // death 片段 61 tick / 1.7 ≈ 36 tick
    var DEATH_HOLD = 40;       // 倒地 2 秒后恢复
    var RISE_TICKS = 6;
    var GUARD_RETURN = 8;

    var BRAWL_SEED = 20260607;

    function sameName(a, b) {
        return String(a).trim().toLowerCase() === String(b).trim().toLowerCase();
    }

    /** 先看本剧的两个角色位，再问 cast；都找不到就返回 null（缺席的演员优雅跳过）。 */
    function findFighter(p, name) {
        for (var i = 0; i < p.actors.length; i++) {
            if (sameName(p.actors[i].getDisplayName(), name)) return p.actors[i];
        }
        if (typeof cast === "undefined" || cast === null) return null;
        var actor = cast.named(name);
        if (actor !== null && actor.isAlive()) return actor;
        return null;
    }

    /** 固定种子的 LCG，避免 Nashorn 的 Math.imul 依赖（纯 double 运算，值域安全）。 */
    function makeRng(seed) {
        var state = (seed % 4294967296 + 4294967296) % 4294967296;
        return function () {
            state = (state * 1664525 + 1013904223) % 4294967296;
            return state / 4294967296;
        };
    }

    function collectFighters(p) {
        var fighters = [];
        var seen = {};
        for (var i = 0; i < FIGHTER_NAMES.length; i++) {
            var actor = findFighter(p, FIGHTER_NAMES[i]);
            if (actor === null) continue;
            var uuid = actor.getUuid();
            if (seen[uuid]) continue;
            seen[uuid] = true;
            fighters.push(actor);
        }
        return fighters;
    }

    function flatDistance(a, b) {
        var dx = a.getX() - b.getX();
        var dz = a.getZ() - b.getZ();
        return Math.sqrt(dx * dx + dz * dz);
    }

    /** 圆环贴身布位（圆心在玩家正前方 4.5 格）+ 对准圆心。 */
    function placeFighters(p) {
        var fighters = p._brawl.fighters;
        var centerX = p.x(RING_CENTER_FORWARD, 0);
        var centerZ = p.z(RING_CENTER_FORWARD, 0);
        for (var i = 0; i < fighters.length; i++) {
            var angle = (2 * Math.PI * i) / fighters.length;
            var forward = RING_CENTER_FORWARD + Math.cos(angle) * RING_RADIUS;
            var side = Math.sin(angle) * RING_RADIUS;
            p.move(fighters[i]);
            fighters[i].teleport(p.x(forward, side), p.ground, p.z(forward, side));
            fighters[i].facePoint(centerX, centerZ, 0);
        }
    }

    function establishCamera(p, fov) {
        p.camera();
        p.player.cameraTo(
            p.x(CAMERA_FORWARD, CAMERA_SIDE), p.ground + CAMERA_HEIGHT, p.z(CAMERA_FORWARD, CAMERA_SIDE),
            p.x(RING_CENTER_FORWARD, 0), p.ground + CAMERA_AIM_HEIGHT, p.z(RING_CENTER_FORWARD, 0), 0
        );
        p.player.cameraFov(fov, 0);
        p.player.cameraRoll(0, 0);
        p.trace("shot", { actor: "ring", style: "wide", fov: fov });
    }

    function stanceAll(p) {
        var fighters = p._brawl.fighters;
        for (var i = 0; i < fighters.length; i++) {
            fighters[i].stopMoving();
            p._brawl.down[fighters[i].getUuid()] = false;
            p._brawl.busy[fighters[i].getUuid()] = false;
            p.cue(fighters[i], "fight_stance", 1.0, "loop");
        }
    }

    /** 攻击动作命中帧：不同招式抬手不同，命中时刻也不一样（1.0 倍速下的 tick 数）。 */
    function hitDelay(clip) {
        if (clip === "roundhouse") return 26;
        if (clip === "spin_kick") return 30;
        if (clip === "hook" || clip === "uppercut") return 22;
        if (clip === "attack") return 16;
        return 12; // jab / cross / knee
    }

    function playRound(p, index) {
        var b = p._brawl;
        var up = [];
        for (var i = 0; i < b.fighters.length; i++) {
            if (!b.down[b.fighters[i].getUuid()]) up.push(b.fighters[i]);
        }
        if (up.length < 2) return;

        // 随机挑一个当前空闲的攻击者（多对可以同时进行）
        var free = [];
        for (var j = 0; j < up.length; j++) {
            if (!b.busy[up[j].getUuid()]) free.push(up[j]);
        }
        if (free.length === 0) return;
        var attacker = free[Math.floor(b.rng() * free.length)];

        var targets = [];
        for (var k = 0; k < up.length; k++) {
            if (up[k].getUuid() !== attacker.getUuid()) targets.push(up[k]);
        }
        if (targets.length === 0) return;
        var defender = targets[Math.floor(b.rng() * targets.length)];

        var attackClip = ATTACK_CLIPS[Math.floor(b.rng() * ATTACK_CLIPS.length)];
        var surgeSpeed = 1.0 + b.rng() * 0.2;

        b.rounds = b.rounds + 1;
        b.busy[attacker.getUuid()] = true;
        attacker.faceActor(defender, 3);
        p.trace("charge", {
            n: b.rounds,
            attacker: attacker.getDisplayName(),
            defender: defender.getDisplayName(),
            attack: attackClip,
            distance: flatDistance(attacker, defender)
        });

        charge(p, attacker, defender, attackClip, surgeSpeed);
    }

    /**
     * 冲过去 → 够近才出招。
     * 每 CHARGE_POLL tick 重新朝目标的当前位置修正走位，距离收缩到 STRIKE_RANGE 以内才落地这一击；
     * 目标跑远/自己被打倒/超时都会放弃，并把 busy 标记还回去，绝不让演出卡死。
     */
    function charge(p, attacker, defender, attackClip, surgeSpeed) {
        var b = p._brawl;
        var waited = 0;
        var released = false;

        function release() {
            if (released) return;
            released = true;
            b.busy[attacker.getUuid()] = false;
        }

        function strikeNow(distance) {
            attacker.stopMoving();
            var delay = Math.max(3, Math.round(hitDelay(attackClip) / ATTACK_CLIP_SPEED));
            p.cue(attacker, attackClip, ATTACK_CLIP_SPEED * surgeSpeed, "once");
            p.trace("round", {
                n: b.rounds,
                attacker: attacker.getDisplayName(),
                defender: defender.getDisplayName(),
                attack: attackClip,
                distance: distance,
                speed: ATTACK_CLIP_SPEED * surgeSpeed
            });
            p.after(delay, function () {
                if (!p.active()) return;
                resolveHit(p, defender);
            });
            p.after(delay + GUARD_RETURN, function () {
                if (!p.active()) return;
                if (b.down[attacker.getUuid()]) return;
                p.cue(attacker, "fight_stance", 1.0, "loop");
            });
            release();
        }

        function step() {
            if (!p.active()) {
                release();
                return;
            }
            if (b.down[attacker.getUuid()]) {
                attacker.stopMoving();
                p.trace("charge_abort", {
                    n: b.rounds,
                    attacker: attacker.getDisplayName(),
                    reason: "downed"
                });
                release();
                return;
            }
            var distance = flatDistance(attacker, defender);
            if (distance <= STRIKE_RANGE) {
                strikeNow(distance);
                return;
            }
            waited += CHARGE_POLL;
            if (waited > CHARGE_TIMEOUT) {
                attacker.stopMoving();
                p.cue(attacker, "fight_stance", 1.0, "loop");
                p.trace("charge_abort", {
                    n: b.rounds,
                    attacker: attacker.getDisplayName(),
                    distance: distance
                });
                release();
                return;
            }
            attacker.faceActor(defender, 2);
            attacker.walkTo(defender.getX(), defender.getY(), defender.getZ(), CHARGE_SPEED, CHARGE_RADIUS);
            p.after(CHARGE_POLL, step);
        }

        p.cue(attacker, "run", 1.0, "loop");
        step();
    }

    function resolveHit(p, defender) {
        var b = p._brawl;
        if (b.down[defender.getUuid()]) return;
        var roll = b.rng();

        if (roll < DEFEND_CHANCE) {
            var clip = (b.rng() < DODGE_SHARE) ? "dodge" : "block";
            p.cue(defender, clip, 1.0, "once");
            defender.flash(0x9FE8FF, 3);
            defender.particles("crit", 4, 0.32, 0.04);
            b.defended = b.defended + 1;
            p.trace("defense", { actor: defender.getDisplayName(), clip: clip });
            p.after(14, function () {
                if (!p.active()) return;
                if (b.down[defender.getUuid()]) return;
                p.cue(defender, "fight_stance", 1.0, "loop");
            });
            return;
        }

        // 没来得及切防守姿态 —— 只播「死亡」动作，一滴血都不掉
        b.down[defender.getUuid()] = true;
        b.knocked = b.knocked + 1;
        defender.stopMoving();
        p.cue(defender, "death", DEATH_SPEED, "once");
        defender.flash(0xFFFFFF, 4);
        defender.particles("crit", 10, 0.5, 0.08);
        p.trace("knockdown", { actor: defender.getDisplayName(), clip: "death" });
        p.after(DEATH_HOLD, function () {
            if (!p.active()) return;
            revive(p, defender);
        });
    }

    function revive(p, actor) {
        var b = p._brawl;
        if (!b.down[actor.getUuid()]) return;
        p.cue(actor, "stagger", 1.0, "once");
        actor.flash(0xFFD166, 5);
        actor.particles("end_rod", 8, 0.4, 0.05);
        p.trace("revive", { actor: actor.getDisplayName(), clip: "stagger" });
        p.after(RISE_TICKS, function () {
            if (!p.active()) return;
            p.cue(actor, "fight_stance", 1.0, "loop");
            b.down[actor.getUuid()] = false;
            p.trace("recovered", { actor: actor.getDisplayName(), clip: "fight_stance" });
        });
    }

    function scheduleRounds(p, index) {
        if (!p.active()) return;
        if (index >= ROUNDS) return;
        p.after(index === 0 ? FIRST_ROUND_DELAY : ATTACK_INTERVAL, function () {
            if (!p.active()) return;
            playRound(p, index);
            scheduleRounds(p, index + 1);
        });
    }

    /**
     * 收尾钩子：`p.finish` 只会清理两个角色位，擂台上的其余演员要在这里统一归还
     * （剪辑、速度、发光、染色、朝向、移动租约），否则停排后会留着别人的动作。
     */
    function installCleanupHook(p) {
        if (p._brawlCleanupInstalled) return;
        p._brawlCleanupInstalled = true;
        var originalFinish = p.finish;
        p.finish = function (reason, detail) {
            var fighters = (p._brawl && p._brawl.fighters) ? p._brawl.fighters : [];
            for (var i = 0; i < fighters.length; i++) {
                var actor = fighters[i];
                try { actor.cancelAction(); } catch (ignored) {}
                try { actor.setAnimPaused(false); } catch (ignored) {}
                try { actor.setAnimSpeed(1.0); } catch (ignored) {}
                try { actor.setClipSpeed(1.0); } catch (ignored) {}
                try { actor.clearClip(); } catch (ignored) {}
                try { actor.setGlow(false); } catch (ignored) {}
                try { actor.clearTint(); } catch (ignored) {}
                try { actor.setShading("default"); } catch (ignored) {}
                try { actor.setSprint(false); } catch (ignored) {}
                try { actor.clearFace(); } catch (ignored) {}
                try { actor.releaseMovement(); } catch (ignored) {}
            }
            originalFinish(reason, detail);
        };
    }

    return {
        id: "ai_brawl",
        title: "七人擂台：动作对练",
        prefix: "[擂台]",
        roles: [
            { label: "爱音", names: ["千早爱音", "千早愛音"] },
            { label: "祥子", names: ["丰川祥子", "豊川祥子"] }
        ],
        // 人数不足时不要开演，直接告诉导演怎么布景
        preflight: function (actors, entry) {
            var present = 0;
            for (var i = 0; i < FIGHTER_NAMES.length; i++) {
                for (var j = 0; j < actors.length; j++) {
                    if (sameName(actors[j].getDisplayName(), FIGHTER_NAMES[i])) present++;
                }
                if (typeof cast !== "undefined" && cast !== null) {
                    var found = cast.named(FIGHTER_NAMES[i]);
                    if (found !== null && found.isAlive()) present++;
                }
            }
            if (present < 2) {
                throw new Error("擂台上至少要有 2 位演员（先执行 /glbrender stage spawn_brawl）");
            }
        },
        prepare: function (p, first) {
            installCleanupHook(p);
            p._brawl = {
                fighters: collectFighters(p),
                rng: makeRng(BRAWL_SEED),
                down: {},
                busy: {},
                rounds: 0,
                defended: 0,
                knocked: 0,
                seed: BRAWL_SEED
            };
            p.place(1.2, 0, -1.2, 0, 0);
            var names = [];
            for (var i = 0; i < p._brawl.fighters.length; i++) names.push(p._brawl.fighters[i].getDisplayName());
            p.player.sendMessage(p.prefix + " 上场 " + p._brawl.fighters.length + " 位：" + names.join("、") +
                "（贴身群架，纯动作、零伤害）");
        },
        parts: {
            // 第一幕：列阵对峙（fight_stance 入场 + 近距离广角）
            opening: {
                duration: 90,
                play: function (p) {
                    establishCamera(p, 52);
                    placeFighters(p);
                    p.after(2, function () {
                        if (!p.active()) return;
                        stanceAll(p);
                    });
                    p.after(8, function () {
                        if (!p.active()) return;
                        p.line(0, "嘿嘿嘿嘿嘿嘿嘿嘿嘿", 46);
                    });
                    p.after(44, function () {
                        if (!p.active()) return;
                        p.line(1, "啊哈哈哈哈哈哈哈", 46);
                        var fighters = p._brawl.fighters;
                        for (var i = 0; i < fighters.length; i++) {
                            fighters[i].flash(0x88CCFF, 5);
                            fighters[i].particles("end_rod", 5, 0.4, 0.03);
                        }
                    });
                    p.after(74, function () {
                        if (!p.active()) return;
                        p.player.cameraFov(46, 12);
                    });
                }
            },

            // 第二幕：群架本体（随机配对 + 突进 + 两倍攻速 + 防/倒）
            brawl: {
                duration: 660,
                play: function (p) {
                    var b = p._brawl;
                    establishCamera(p, 50);
                    stanceAll(p);
                    scheduleRounds(p, 0);

                    p.after(140, function () {
                        if (!p.active()) return;
                        p.line(0, "已经放倒 " + b.knocked + " 次", 44);
                    });
                    p.after(330, function () {
                        if (!p.active()) return;
                        p.line(1, "格挡 " + b.defended + " 次、倒地 " + b.knocked + " 次", 44);
                        p.player.cameraFov(44, 10);
                    });
                    p.after(392, function () {
                        if (!p.active()) return;
                        p.player.cameraFov(50, 10);
                    });
                    p.after(520, function () {
                        if (!p.active()) return;
                        p.line(0, "哈哈哈哈哈", 40);
                    });
                }
            },

            // 第三幕：全员起立谢幕（fight_stance → dance）
            finale: {
                duration: 130,
                play: function (p) {
                    var b = p._brawl;
                    establishCamera(p, 54);
                    p.after(2, function () {
                        if (!p.active()) return;
                        stanceAll(p);
                    });
                    p.after(16, function () {
                        if (!p.active()) return;
                        p.line(1, "" + b.rounds + " 次突进，格挡 " + b.defended +
                            " 次，倒地 " + b.knocked + " 次", 46);
                    });
                    p.after(50, function () {
                        if (!p.active()) return;
                        var fighters = b.fighters;
                        for (var i = 0; i < fighters.length; i++) {
                            p.cue(fighters[i], "dance", 0.9, "loop");
                            fighters[i].flash(0xFFD166, 8);
                            fighters[i].particles("happy_villager", 6, 0.5, 0.04);
                        }
                        p.line(0, "嘿嘿嘿嘿嘿嘿嘿嘿嘿嘿嘿嘿嘿嘿嘿嘿嘿嘿嘿嘿嘿嘿嘿嘿嘿嘿嘿嘿嘿嘿嘿嘿嘿嘿嘿嘿嘿嘿嘿嘿嘿嘿嘿嘿嘿嘿嘿嘿嘿嘿嘿嘿嘿嘿嘿嘿嘿嘿嘿嘿嘿嘿嘿嘿嘿嘿嘿嘿嘿嘿嘿嘿嘿嘿嘿嘿嘿嘿嘿嘿嘿", 40);
                    });
                    p.after(112, function () {
                        if (!p.active()) return;
                        p.player.cameraFov(58, 10);
                    });
                }
            }
        }
    };
}());
