var sceneShow = {
    id: "soyo_seat_sample",
    title: "素世线 · 落座技术样片",
    prefix: "[落座样片]",
    roles: [
        { label: "素世", names: ["长崎素世", "長崎そよ", "素世"] },
        { label: "爱音", names: ["千早爱音", "千早愛音"] }
    ],
    preflight: function (actors, entry) {
        if (!entry.rehearsal) throw new Error("落座技术样片只允许排练模式。");
        var models = ["soyo_seat_probe", "anon_seat_probe"];
        for (var i = 0; i < actors.length; i++) {
            if (String(actors[i].getModelId()) !== models[i]) {
                throw new Error(actors[i].getDisplayName() + "需要独立测试模型 " + models[i] + "；未改动演员与视角。");
            }
        }
    },
    prepare: function (p) {
        p.player.sendMessage("[范围] 仅验证身体动作：素世已坐，爱音落座后保持八秒。没有椅子、桌子或纸张，不证明椅面支撑、裙摆碰撞、表情或完整咖啡店表演。停排后交还动画控制，不演起身。");
        p.place(-0.85, 0, 0.85, 0, 0);
        p.actors[0].stopMoving();
        p.actors[1].stopMoving();
        p.camera();
        p.player.cameraTo(p.x(0, 4.5), p.ground + 1.2, p.z(0, 4.5),
            p.x(0, 0), p.ground + 0.75, p.z(0, 0), 0);
        p.player.cameraFov(48, 0);
        p.player.cameraRoll(0, 0);
        p.player.cameraClip(false);
    },
    parts: {
        seat: {
            duration: 280,
            play: function (p) {
                p.cue(p.actors[0], "soyo_seated_probe", 1.0, "loop");
                p.cue(p.actors[1], "soyo_sit_probe", 1.0, "once");
                p.trace("seat", { phase: "sit", clips: ["soyo_seated_probe", "soyo_sit_probe"], chair: false });
                p.after(120, function () {
                    p.cue(p.actors[1], "soyo_seated_probe", 1.0, "loop");
                    p.trace("seat", { phase: "seated", clips: ["soyo_seated_probe", "soyo_seated_probe"], chair: false });
                    p.player.sendMessage("[落座样片] 已进入坐姿循环；接下来保持八秒，检查脚部、裙摆和坐姿是否连续。");
                });
            }
        }
    }
};
