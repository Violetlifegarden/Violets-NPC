var sceneShow = (function () {
    var plan = PERFORMANCE_PLAN;
    var actorIds = ["soyo", "anon"];
    var shots = { 10: "two", 21: "anon", 23: "soyo", 26: "two", 27: "soyo", 33: "two" };
    var opening = { sf01_b01: "two", sf01_b02: "two", sf01_b03: "two", sf01_b04: "soyo", sf01_b05: "two" };
    function camera(p, mode, record) {
        p.camera();
        if (mode === "two") {
            p.player.cameraTo(p.x(0, 4.2), p.ground + 1.0, p.z(0, 4.2), p.x(0, 0), p.ground + 0.85, p.z(0, 0), 0);
            p.player.cameraFov(48, 0);
        } else {
            var forward = mode === "soyo" ? -0.85 : 0.85;
            var facing = mode === "soyo" ? 1 : -1;
            p.player.cameraTo(p.x(forward + facing * 1.6, 2.6), p.ground + 1.05,
                p.z(forward + facing * 1.6, 2.6), p.x(forward, 0), p.ground + 1.0, p.z(forward, 0), 0);
            p.player.cameraFov(42, 0);
        }
        p.player.cameraRoll(0, 0);
        p.player.cameraClip(false);
        if (record) p.trace("shot", { mode: mode, bodyRehearsal: true });
    }
    function message(row) {
        var labels = { soyo: "素世：", anon: "爱音：", n: "[旁白] ", choice: "[已选回应] ", anon_in: "[内心·爱音] " };
        return labels[row.channel] + row.text;
    }
    function seated(p, index) {
        p.cue(p.actors[index], "soyo_seated_probe", 1.0, "loop");
    }
    var parts = {};
    for (var i = 0; i < plan.beats.length; i++) (function (beat) {
        parts[beat.id] = {
            duration: beat.duration_ticks,
            play: function (p) {
                p.trace("block", { beat: beat.id, sourceSha256: plan.source_sha256 });
                for (var j = 0; j < beat.rows.length; j++) (function (row) {
                    p.after(row.at, function () {
                        if (row.page === 1 && shots[row.line]) camera(p, shots[row.line], true);
                        if (row.channel === "soyo" || row.channel === "anon") {
                            p.actors[row.channel === "soyo" ? 0 : 1].bubble(row.text, row.ticks);
                        }
                        p.player.sendMessage(message(row));
                        p.trace("text", { sourceLine: row.line, channel: row.channel, text: row.text,
                            page: row.page, pages: row.pages, ticks: row.ticks, message: message(row) });
                    });
                    p.after(row.at + row.ticks, function () { p.trace("textEnd", { sourceLine: row.line, page: row.page }); });
                }(beat.rows[j]));
                for (var k = 0; k < beat.body.length; k++) (function (cue) {
                    var index = actorIds.indexOf(cue.actor);
                    p.after(cue.at, function () {
                        p.cue(p.actors[index], cue.clip, 1.0, "once");
                        p.trace("body", { actor: cue.actor, asset: cue.asset, clip: cue.clip, sourceLine: cue.line });
                    });
                    p.after(cue.at + cue.duration_ticks, function () {
                        seated(p, index);
                        p.trace("bodyEnd", { actor: cue.actor, asset: cue.asset });
                    });
                }(beat.body[k]));
                for (var e = 0; e < beat.expressions.length; e++) (function (cue) {
                    p.after(cue.at, function () {
                        p.trace("expression", { actor: cue.actor, expression: cue.expression, rendered: false });
                    });
                }(beat.expressions[e]));
                for (var g = 0; g < beat.gaze.length; g++) (function (cue) {
                    p.after(cue.at, function () {
                        p.trace("gaze", { actor: cue.actor, target: cue.target, rendered: false });
                    });
                }(beat.gaze[g]));
                if (beat.id === "sf01_b03") p.player.sendMessage("[缺项] 这里只播推清单的身体候选；没有纸张、桌面或手纸同步，不能算推清单完成。");
            }
        };
    }(plan.beats[i]));
    return {
        id: "soyo_cafe",
        title: "素世咖啡店 · 批量身体排练候选",
        prefix: "[咖啡店]",
        roles: [
            { label: "素世", names: ["长崎素世", "長崎そよ", "素世"] },
            { label: "爱音", names: ["千早爱音", "千早愛音"] }
        ],
        preflight: function (actors, entry) {
            if (!entry.rehearsal) throw new Error("身体候选尚未完成画面与互动验收，只允许排练。");
            var models = ["soyo_cafe_batch", "anon_cafe_batch"];
            for (var i = 0; i < actors.length; i++) {
                if (String(actors[i].getModelId()) !== models[i]) throw new Error("请使用批次测试模型 " + models[i]);
            }
        },
        prepare: function (p, first) {
            p.player.sendMessage("[范围] 身体批次候选；没有椅子、桌纸与面部表情，不证明接触或完整咖啡店表演。停排交还动画控制，不演起身。");
            p.place(-0.85, 0, 0.85, 0, 0);
            p.actors[0].stopMoving();
            p.actors[1].stopMoving();
            seated(p, 0);
            if (first !== "sf01_b01") seated(p, 1);
            camera(p, opening[first], false);
        },
        parts: parts
    };
}());
