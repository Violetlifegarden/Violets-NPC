var sceneShow = {
    id: "chase_168",
    title: "168 亿",
    prefix: "[168]",
    roles: [
        { label: "爱音", names: ["千早爱音", "千早愛音"] },
        { label: "祥子", names: ["丰川祥子", "豊川祥子"] }
    ],
    prepare: function (p, first) {
        if (first === "opening" || first === "dialogue") p.place(-1.6, 0, 1.6, 0, 0);
    },
    parts: {
        opening: {
            duration: 86,
            play: function (p) {
                p.twoShot(0, 5.6, 1.35, 50, 0);
                p.after(12, function () { p.line(1, "168 亿，还我。", 50); });
                p.after(50, function () { p.twoShot(0, 4.3, 1.3, 45, 25); });
                p.after(62, function () { p.line(0, "没有。", 30); });
            }
        },
        dialogue: {
            duration: 98,
            play: function (p) {
                p.close(0, -1.6, 0, 1, 40);
                p.after(6, function () { p.line(0, "要钱没有，要命一条。", 50); });
                p.after(60, function () { p.close(1, 1.6, 0, -1, 40); });
                p.after(64, function () { p.line(1, "那就拿命来。", 33); });
            }
        },
        chase: {
            duration: 56,
            play: function (p) {
                var a = p.actors[0], b = p.actors[1];
                p.twoShot(-5, 5.5, 1.8, 50, 0);
                a.clearFace();
                a.setSprint(true);
                a.walkTo(p.x(-10.6, 0), p.ground, p.z(-10.6, 0), 3.4, 0.8);
                p.after(6, function () {
                    b.clearFace();
                    b.setSprint(true);
                    b.walkTo(p.x(-7.8, 0), p.ground, p.z(-7.8, 0), 3.6, 1.0);
                });
            }
        },
        fight: {
            duration: 428,
            play: function (p) {
                var a = p.actors[0], b = p.actors[1], player = p.player;
                function camera(distance, fov) { p.twoShot(-9.2, distance, 1.3, fov, 0); }
                function close(actor, other, gap, speed) { actor.walkToActor(other, speed, gap); }
                function clearAt(tick) { p.after(tick, function () { p.clear(); }); }
                p.resetPlayback();
                a.stopMoving();
                b.stopMoving();
                a.setSprint(false);
                b.setSprint(false);
                p.place(-10.6, 0, -7.8, 0, 4);
                camera(5.2, 54);
                p.after(4, function () {
                    p.cue(a, "fight_stance", 1.0, "loop");
                    p.cue(b, "fight_stance", 1.0, "loop");
                });
                p.after(12, function () { p.line(1, "不跑了？", 26); });
                p.after(22, function () { p.clear(); });

                p.after(16, function () {
                    b.clearClip();
                    close(b, a, 1.1, 2.8);
                });
                p.after(24, function () { p.cue(a, "block", 1.0); });
                p.after(34, function () { p.cue(b, "jab", 1.0); });
                p.after(42, function () {
                    a.flash(0xFFFFFF, 2);
                    a.particles("crit", 4, 0.3, 0.05);
                    a.walkRelative(-p.fx * 0.15, 0, -p.fz * 0.15, 2.0, 0.4);
                });
                clearAt(56);

                p.after(60, function () { close(b, a, 1.1, 2.8); });
                p.after(66, function () { p.cue(a, "dodge", 1.0); });
                p.after(68, function () { p.cue(b, "cross", 1.0); });
                p.after(78, function () { a.walkRelative(-p.fx * 0.55, 0, -p.fz * 0.55, 2.6, 0.5); });
                p.after(84, function () { b.walkRelative(-p.fx * 0.2, 0, -p.fz * 0.2, 2.2, 0.4); });
                clearAt(96);

                p.after(98, function () { camera(4.4, 48); });
                p.after(100, function () { close(a, b, 1.0, 2.8); });
                p.after(108, function () { p.cue(b, "stagger", 1.0); });
                p.after(110, function () {
                    p.cue(a, "cross", 1.0);
                    p.after(12, function () {
                        if (a.attack(b)) {
                            b.flash(0xFFFFFF, 3);
                            b.particles("crit", 6, 0.4, 0.1);
                        }
                        b.walkRelative(p.fx * 0.5, 0, p.fz * 0.5, 2.4, 0.5);
                    });
                });
                p.after(130, function () { p.line(0, "换我了。", 26); });
                clearAt(144);

                p.after(148, function () { camera(5.8, 58); });
                p.after(152, function () { close(b, a, 1.35, 2.6); });
                p.after(160, function () { p.cue(a, "block", 1.0); });
                p.after(164, function () {
                    p.cue(b, "roundhouse", 1.0);
                    p.after(29, function () {
                        b.attack(a);
                        a.flash(0xFFFFFF, 5);
                        a.particles("crit", 12, 0.6, 0.15);
                        a.particles("smoke", 8, 0.5, 0.05);
                        a.walkRelative(-p.fx * 0.7, 0, -p.fz * 0.7, 2.8, 0.5);
                        player.cameraFov(50, 5);
                        player.cameraRoll(2.5, 2);
                    });
                });
                p.after(203, function () { player.cameraRoll(0, 8); });
                clearAt(212);

                p.after(216, function () { camera(4.3, 46); });
                p.after(214, function () { close(a, b, 1.0, 2.8); });
                p.after(222, function () { p.cue(b, "stagger", 1.0); });
                p.after(228, function () {
                    p.cue(a, "uppercut", 1.0);
                    p.after(9, function () {
                        if (a.attack(b)) {
                            b.flash(0xFFFFFF, 3);
                            b.particles("crit", 6, 0.4, 0.1);
                        }
                        b.walkRelative(p.fx * 0.5, 0, p.fz * 0.5, 2.4, 0.5);
                    });
                });
                clearAt(252);

                p.after(256, function () { camera(6.0, 60); });
                p.after(260, function () { close(b, a, 1.35, 2.6); });
                p.after(268, function () { p.cue(a, "dodge", 1.0); });
                p.after(270, function () { p.cue(b, "spin_kick", 1.0); });
                p.after(288, function () { a.walkRelative(-p.fx * 0.7, 0, -p.fz * 0.7, 2.8, 0.5); });
                p.after(298, function () { p.line(1, "有两下子。", 28); });
                clearAt(302);

                p.after(306, function () { camera(5.2, 54); });
                p.after(304, function () { close(a, b, 0.95, 2.8); });
                p.after(326, function () { p.cue(b, "stagger", 1.0); });
                p.after(320, function () {
                    p.cue(a, "knee", 1.0);
                    p.after(19, function () {
                        if (a.attack(b)) {
                            b.flash(0xFFFFFF, 3);
                            b.particles("crit", 7, 0.4, 0.1);
                        }
                        b.walkRelative(p.fx * 0.45, 0, p.fz * 0.45, 2.6, 0.5);
                    });
                });
                clearAt(356);

                p.after(346, function () {
                    b.clearClip();
                    close(b, a, 1.0, 2.8);
                });
                p.after(360, function () { p.cue(b, "hook", 1.15); });
                p.after(362, function () { p.cue(a, "dodge", 1.0); });
                p.after(383, function () { a.walkRelative(-p.fx * 0.55, 0, -p.fz * 0.55, 2.6, 0.5); });
                p.after(389, function () { b.walkRelative(-p.fx * 0.3, 0, -p.fz * 0.3, 2.2, 0.4); });
                clearAt(400);

                p.after(406, function () {
                    b.perform("dash_leap");
                    b.walkToActor(a, 3.4, 0.9);
                });
                p.after(410, function () { a.walkRelative(p.sx * 0.9, 0, p.sz * 0.9, 2.8, 0.5); });
            }
        },
        tackle: {
            duration: 136,
            play: function (p) {
                var a = p.actors[0], b = p.actors[1], player = p.player;
                var x = p.x(-9.2, 0), z = p.z(-9.2, 0);
                a.stopMoving();
                b.stopMoving();
                a.setSprint(false);
                b.setSprint(false);
                p.place(-9.95, 0, -9.2, 0, 0);
                p.camera();
                player.cameraTo(x + p.sx * 4.0, p.ground + 0.95, z + p.sz * 4.0, x, p.ground + 0.55, z, 0);
                player.cameraFov(44, 0);
                player.cameraRoll(0, 0);
                p.trace("shot", { actor: "both", style: "custom" });
                p.pair("tackle_face_down", "tackled_on_back", 0.9, 0);
                p.line(0, "要钱？下辈子吧！", 40);
                p.after(33, function () {
                    a.flash(0xFFFFFF, 4);
                    b.flash(0xFFFFFF, 8);
                    a.particles("crit", 16, 0.6, 0.1);
                    b.particles("crit", 12, 0.7, 0.1);
                    b.particles("smoke", 20, 0.9, 0.05);
                    p.offset(a, 0.2);
                    player.cameraRoll(2.0, 2);
                    player.cameraFov(40, 4);
                    p.line(1, "不——！", 30);
                });
                p.after(43, function () { p.offset(a, 0.34); });
                p.after(76, function () {
                    a.setAnimPaused(true);
                    b.setAnimPaused(true);
                    a.setAnimSpeed(1.0);
                    b.setAnimSpeed(1.0);
                    player.cameraTo(x + p.sx * 2.9, p.ground + 2.3, z + p.sz * 2.9, x, p.ground + 0.3, z, 16);
                    player.cameraFov(46, 16);
                    player.cameraRoll(0, 16);
                });
                p.after(92, function () { p.line(1, "……", 30); });
                p.after(112, function () {
                    player.cameraTo(x + p.sx * 5.2, p.ground + 3.2, z + p.sz * 5.2, x, p.ground + 0.3, z, 22);
                    player.cameraFov(52, 22);
                });
            }
        }
    }
};
