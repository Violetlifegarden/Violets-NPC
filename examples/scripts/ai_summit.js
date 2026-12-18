// 《AI 娘茶话会：全员检阅》 (ai_summit)
//
// 综合验收剧目：全面验证 R0-R4 渲染与12段动画、N0-N4 实体控制租约、S0-S4 演出时间轴/镜头/特效、
// 以及 P0-P4 网络广播与自动清理。
//
// 主演：克妹 (ai_kemei, 12 clips) & 小柴 (ai_xiaochai, 12 clips)
// 动态嘉宾联动：自动探测周边在场的 14 位 AI 模型（DeepSeek 4K / 大肥鱼 / ChatGPT成年 / Claude成年 / AI娘10人），
// 在场时触发点名聚焦、闪光、发光与粒子欢呼；未到场时优雅跳过，保证 2 人排练与 16 人同屏均可完整运行。

var sceneShow = (function () {
    var GUEST_NAMES = [
        "DeepSeek 4K", "大肥鱼", "ChatGPT成年", "Claude成年",
        "DeepSeek V7", "Claude V3", "GPT V2", "Gemini V2",
        "GLM V1", "Grok V1", "Qwen V1", "Kimi V1", "MiniMax V2", "豆包 V2"
    ];

    // 仅对含骨骼的嘉宾（借用共享动画库 arms.glb 的 3 位）播放动作，避免对 11 位无骨骼静态模型刷 clip ignored 提示
    var RIGGED_GUEST_NAMES = ["DeepSeek 4K", "DeepSeek V7", "大肥鱼"];

    function findGuest(name) {
        if (typeof cast === "undefined" || cast === null) return null;
        var g = cast.named(name);
        if (g !== null && g.isAlive()) return g;
        return null;
    }

    function collectGuests() {
        var list = [];
        for (var i = 0; i < GUEST_NAMES.length; i++) {
            var g = findGuest(GUEST_NAMES[i]);
            if (g !== null) list.push(g);
        }
        return list;
    }

    function cueRiggedGuests(clip, mode) {
        for (var i = 0; i < RIGGED_GUEST_NAMES.length; i++) {
            var g = findGuest(RIGGED_GUEST_NAMES[i]);
            if (g !== null) g.playClip(clip, mode || "loop");
        }
    }

    function restoreActorVisuals(actor) {
        if (actor === null) return;
        actor.setGlow(false);
        actor.clearTint();
        actor.setShading("default");
    }

    function restoreAllVisuals(p) {
        for (var i = 0; i < p.actors.length; i++) {
            restoreActorVisuals(p.actors[i]);
        }
        var guests = collectGuests();
        for (var j = 0; j < guests.length; j++) {
            restoreActorVisuals(guests[j]);
        }
        for (var k = 0; k < RIGGED_GUEST_NAMES.length; k++) {
            var rg = findGuest(RIGGED_GUEST_NAMES[k]);
            if (rg !== null) rg.clearClip();
        }
    }

    function installCleanupHook(p) {
        if (p._aiSummitCleanupInstalled) return;
        p._aiSummitCleanupInstalled = true;
        var originalFinish = p.finish;
        p.finish = function (reason, detail) {
            try { restoreAllVisuals(p); } catch (ignored) {}
            originalFinish(reason, detail);
        };
    }

    function celebrateGuests(color, ticks, particleName) {
        var guests = collectGuests();
        for (var i = 0; i < guests.length; i++) {
            guests[i].flash(color, ticks);
            guests[i].particles(particleName, 6, 0.5, 0.05);
        }
        return guests.length;
    }

    return {
        id: "ai_summit",
        title: "AI 娘茶话会：全员检阅",
        prefix: "[茶话会]",
        roles: [
            { label: "克妹", names: ["克妹", "Kemei", "ai_kemei"] },
            { label: "小柴", names: ["小柴", "Xiaochai", "ai_xiaochai"] }
        ],
        prepare: function (p, first) {
            installCleanupHook(p);
            restoreAllVisuals(p);
            p.place(-1.2, 0, 1.2, 0, 0);
        },
        parts: {
            // 第一幕：开场迎宾（waving / happy / idle + 广角推镜 + 嘉宾清点）
            opening: {
                duration: 110,
                play: function (p) {
                    var a = p.actors[0], b = p.actors[1];
                    p.twoShot(0, 5.2, 1.35, 50, 0);
                    p.cue(a, "waving", 1.0, "loop");
                    p.cue(b, "happy", 1.0, "loop");

                    p.after(10, function () {
                        var guestCount = collectGuests().length;
                        var total = guestCount + 2;
                        var greeting = guestCount > 0
                            ? "欢迎来到 AI 娘茶话会！今天全员 " + total + " 位模型已就位！"
                            : "欢迎来到 AI 娘茶话会！今天由我和小柴带大家检阅重构成果！";
                        p.line(0, greeting, 42);
                        a.particles("happy_villager", 10, 0.6, 0.04);
                        celebrateGuests(0xFFE082, 8, "happy_villager");
                        cueRiggedGuests("dance", "loop");
                    });

                    p.after(48, function () {
                        p.twoShot(0, 3.8, 1.15, 44, 24);
                        p.cue(a, "idle", 1.0, "loop");
                        p.cue(b, "waving", 1.0, "loop");
                    });

                    p.after(58, function () {
                        p.line(1, "十二段动作、新实体内核、新演出舞台，全链路实机开演！", 46);
                        b.flash(0xDCEBFF, 6);
                        b.particles("end_rod", 10, 0.5, 0.03);
                    });
                }
            },

            // 第二幕：巡场走位（walking / look_around / thinking / shaking_head_no + waitMove + 租约仲裁）
            stroll: {
                duration: 150,
                play: function (p) {
                    var a = p.actors[0], b = p.actors[1];
                    p.place(-1.2, 0, 1.2, 0, 0);
                    p.twoShot(0, 5.6, 1.5, 52, 0);

                    p.after(4, function () {
                        a.clearFace();
                        b.clearFace();
                        p.cue(a, "walking", 1.1, "loop");
                        p.cue(b, "walking", 1.1, "loop");
                        a.walkTo(p.x(-2.8, 0.7), p.ground, p.z(-2.8, 0.7), 1.35, 0.6);
                        b.walkTo(p.x(2.8, 0.7), p.ground, p.z(2.8, 0.7), 1.35, 0.6);
                        p.waitMove(a, 60, 0.85, function () {
                            a.faceActor(b, 8);
                            p.cue(a, "look_around", 1.0, "loop");
                        });
                        p.waitMove(b, 60, 0.85, function () {
                            b.faceActor(a, 8);
                            p.cue(b, "thinking", 1.0, "loop");
                        });
                    });

                    p.after(42, function () {
                        p.twoShot(0, 4.4, 1.25, 46, 20);
                        p.line(0, "走位精准落点，AI 漫游一点都没跟导演脚本抢控制权！", 44);
                    });

                    p.after(90, function () {
                        p.cue(b, "shaking_head_no", 1.0, "loop");
                        p.line(1, "那当然，N1 控制租约仲裁上锁了，谁也别想打断走位。", 48);
                        b.particles("crit", 6, 0.4, 0.04);
                    });

                    p.after(140, function () {
                        p.clear();
                    });
                }
            },

            // 第三幕：4K 压力与特效运镜检阅（sad_idle / talking / head_nod_yes + Track/Attach/FOV/Roll + 发光染色）
            showcase: {
                duration: 160,
                play: function (p) {
                    var a = p.actors[0], b = p.actors[1], player = p.player;
                    p.resetPlayback();
                    p.place(-1.2, 0, 1.2, 0, 0);
                    p.twoShot(0, 4.2, 1.2, 46, 0);

                    p.after(4, function () {
                        p.cue(b, "sad_idle", 1.0, "loop");
                        p.cue(a, "idle", 1.0, "loop");
                        p.line(1, "可是后面还站着 160MB 的 4K 大模型和双骨骼大肥鱼，显存顶得住吗？", 46);
                    });

                    p.after(52, function () {
                        p.camera();
                        player.cameraTrack(a, 16);
                        player.cameraFov(38, 16);
                        player.cameraRoll(2.5, 10);
                        p.cue(a, "talking", 1.0, "loop");
                        p.cue(b, "head_nod_yes", 1.0, "loop");
                        a.setGlow(true);
                        a.flash(0xFFCC66, 10);
                        a.particles("flame", 10, 0.5, 0.03);
                        p.line(0, "R2 异步加载加 WORLD_BATCHED 合批，十六人同屏照样稳稳当当！", 48);

                        var ds4k = findGuest("DeepSeek 4K");
                        if (ds4k !== null) {
                            ds4k.setGlow(true);
                            ds4k.playClip("fight_stance", "loop");
                            ds4k.flash(0x33AAFF, 16);
                            ds4k.particles("end_rod", 16, 0.7, 0.05);
                            ds4k.bubble("4K 二十八张贴图，异步就绪！", 48);
                        }
                        var fish = findGuest("大肥鱼");
                        if (fish !== null) {
                            fish.setGlow(true);
                            fish.playClip("dance", "loop");
                            fish.flash(0x4DD0E1, 16);
                            fish.particles("happy_villager", 12, 0.6, 0.04);
                            fish.bubble("双骨骼头发飘逸上线！", 48);
                        }
                    });

                    p.after(104, function () {
                        p.camera();
                        player.cameraAttach(b, 14);
                        player.cameraFov(52, 12);
                        player.cameraRoll(-2.0, 10);
                        b.setTint(0xFFD6F6);
                        b.setGlow(true);
                        b.flash(0xE0B0FF, 8);
                        b.particles("heart", 8, 0.5, 0.03);
                        p.line(1, "哇，连镜头附身、染色和网络事件桥接都顺滑得像电影一样！", 44);
                    });

                    p.after(146, function () {
                        restoreAllVisuals(p);
                        p.twoShot(0, 4.3, 1.2, 46, 12);
                        player.cameraRoll(0, 10);
                    });
                }
            },

            // 第四幕：落座茶话正反打（sitting_idle / thankful + 严格 validateDialogue 镜头对准合约）
            dialogue: {
                duration: 130,
                play: function (p) {
                    var a = p.actors[0], b = p.actors[1];
                    p.resetPlayback();
                    p.place(-1.2, 0, 1.2, 0, 0);
                    p.cue(a, "sitting_idle", 1.0, "loop");
                    p.cue(b, "sitting_idle", 1.0, "loop");

                    p.close(0, -1.2, 0, 1, 40);
                    p.after(6, function () {
                        p.line(0, "歇会儿喝口茶——现在改剧本不用重进游戏，离线校验一秒出结果。", 46);
                    });

                    p.after(58, function () {
                        p.close(1, 1.2, 0, -1, 40);
                    });
                    p.after(62, function () {
                        p.line(1, "脚本热重载也不会弄丢演员表，退档切维还自动清理镜头状态。", 44);
                    });

                    p.after(108, function () {
                        p.twoShot(0, 4.0, 1.15, 44, 16);
                        p.cue(a, "thankful", 1.0, "once");
                        p.cue(b, "thankful", 1.0, "once");
                    });
                }
            },

            // 第五幕：同步齐舞谢幕（pair 同相位校验 + 慢动作定格 + 嘉宾齐闪）
            finale: {
                duration: 110,
                play: function (p) {
                    var a = p.actors[0], b = p.actors[1];
                    p.resetPlayback();
                    p.place(-1.05, 0, 1.05, 0, 0);
                    p.twoShot(0, 4.8, 1.3, 48, 0);

                    p.pair("happy", "happy", 1.0, 0.0);
                    p.after(10, function () {
                        p.line(0, "感谢各位检阅，全员同步谢幕！", 36);
                        a.particles("heart", 10, 0.6, 0.05);
                        b.particles("heart", 10, 0.6, 0.05);
                        celebrateGuests(0xFFFFFF, 10, "end_rod");
                        cueRiggedGuests("dance", "loop");
                    });

                    p.after(52, function () {
                        p.twoShot(0, 3.6, 1.1, 42, 24);
                        p.pair("waving", "waving", 0.65, 0.25);
                        p.line(1, "下一次演出，随时右键我们再开演哦！", 44);
                        a.flash(0xFFF3C4, 8);
                        b.flash(0xE1F5FE, 8);
                    });
                }
            }
        }
    };
}());
