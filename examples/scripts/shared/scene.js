var interact;
var death;

var Scene = (function () {
    function create(show, entry, event, actors) {
        var player = event.getPlayer();
        var started = stage.now();
        var partStarted = started;
        var group = null;
        var generation = 0;
        var active = true;
        var touched = [{}, {}];
        var cameraOwned = false;
        var yaw = player.getYaw() * Math.PI / 180;
        var p = {
            actors: actors,
            player: player,
            state: {},
            part: "",
            active: function () { return active; },
            originX: player.getX() - Math.sin(yaw) * 8,
            originZ: player.getZ() + Math.cos(yaw) * 8,
            ground: actors[0].getY(),
            fx: -Math.sin(yaw),
            fz: Math.cos(yaw),
            sx: -Math.cos(yaw),
            sz: -Math.sin(yaw)
        };

        function trace(kind, fields) {
            var data = { kind: kind, part: p.part, tick: stage.now() - started,
                local: stage.now() - partStarted };
            for (var key in fields) data[key] = fields[key];
            print("@scene " + JSON.stringify(data));
        }

        function actorIndex(actor) {
            return actor.getUuid() === actors[0].getUuid() ? 0 : 1;
        }

        function mark(actor, field) {
            touched[actorIndex(actor)][field] = true;
        }

        function guarded(fn) {
            if (!active) return;
            try {
                fn();
            } catch (error) {
                p.finish("error", String(error));
            }
        }

        p.trace = trace;
        p.x = function (forward, side) { return p.originX + p.fx * forward + p.sx * side; };
        p.z = function (forward, side) { return p.originZ + p.fz * forward + p.sz * side; };
        p.move = function (actor) { mark(actor, "movement"); mark(actor, "facing"); };
        p.place = function (forwardA, sideA, forwardB, sideB, turn) {
            p.move(actors[0]);
            p.move(actors[1]);
            actors[0].teleport(p.x(forwardA, sideA), p.ground, p.z(forwardA, sideA));
            actors[1].teleport(p.x(forwardB, sideB), p.ground, p.z(forwardB, sideB));
            actors[0].faceActor(actors[1], turn);
            actors[1].faceActor(actors[0], turn);
        };
        p.camera = function () { cameraOwned = true; };
        p.twoShot = function (forward, side, height, fov, ticks) {
            cameraOwned = true;
            player.cameraFrame(p.x(forward, side), p.ground + height, p.z(forward, side), actors, ticks);
            player.cameraFov(fov, ticks);
            player.cameraRoll(0, ticks);
            trace("shot", { actor: "both", style: "two" });
        };
        p.close = function (index, forward, side, facing, fov) {
            cameraOwned = true;
            player.cameraTo(p.x(forward + facing * 1.7, side + 2.6), p.ground + 1.5,
                p.z(forward + facing * 1.7, side + 2.6),
                p.x(forward, side), p.ground + 1.32, p.z(forward, side), 0);
            player.cameraFov(fov, 0);
            player.cameraRoll(0, 0);
            trace("shot", { actor: index === 0 ? "A" : "B", style: "close" });
        };
        p.line = function (index, text, ticks) {
            actors[index].bubble(text, ticks);
            player.sendMessage(show.roles[index].label + "：" + text);
            trace("line", { actor: index === 0 ? "A" : "B", text: text });
        };
        p.cue = function (actor, clip, speed, mode) {
            mark(actor, "clip");
            mark(actor, "clock");
            actor.setAnimPaused(false);
            actor.setAnimSpeed(1.0);
            actor.setClipSpeed(speed);
            actor.playClip(clip, mode || "once");
        };
        p.clear = function () {
            for (var i = 0; i < actors.length; i++) {
                mark(actors[i], "clip");
                actors[i].clearClip();
            }
        };
        p.resetPlayback = function () {
            for (var i = 0; i < actors.length; i++) {
                mark(actors[i], "clip");
                mark(actors[i], "clock");
                actors[i].cancelAction();
                actors[i].setAnimPaused(false);
                actors[i].setAnimSpeed(1.0);
                actors[i].setClipSpeed(1.0);
                actors[i].clearClip();
            }
        };
        p.pair = function (clipA, clipB, clock, phase) {
            var clips = [clipA, clipB];
            for (var i = 0; i < actors.length; i++) {
                mark(actors[i], "clip");
                mark(actors[i], "clock");
                actors[i].cancelAction();
                actors[i].setAnimPaused(false);
                actors[i].setClipSpeed(1.0);
                actors[i].setAnimSpeed(clock);
                actors[i].playClip(clips[i], "once");
                actors[i].syncClip(phase);
            }
            trace("pair", { clips: clips, clock: clock, phase: phase });
        };
        p.offset = function (actor, height) {
            mark(actor, "offset");
            actor.setGroundOffset(height);
        };
        p.after = function (delay, fn) {
            if (!active) return;
            if (delay === 0) {
                guarded(fn);
                return;
            }
            var token = generation;
            var handle = group.after(delay, function () {
                if (active && token === generation) guarded(fn);
            });
            if (handle === 0) throw new Error("本段待办过多");
        };
        p.waitMove = function (actor, timeout, maxError, onArrived) {
            if (!active) return;
            var token = generation;
            var handle = group.until(function () {
                if (!active || token !== generation) return false;
                try {
                    var state = actor.getMoveState();
                    return state === "arrived" || state === "blocked";
                } catch (error) {
                    p.finish("error", String(error));
                    return false;
                }
            }, function () {
                if (!active || token !== generation) return;
                if (actor.getMoveState() === "arrived") {
                    guarded(function () {
                        var error = actor.getMoveError();
                        if (!isFinite(error) || error > maxError) {
                            p.finish("error", "走位偏差：" + actor.getDisplayName() + "，残差 " + error + " 格，允许 " + maxError + " 格");
                            return;
                        }
                        trace("move", { actor: actorIndex(actor) === 0 ? "A" : "B", result: "arrived",
                            error: error, maxError: maxError });
                        onArrived();
                    });
                } else {
                    p.finish("error", "走位受阻：" + actor.getDisplayName());
                }
            }, timeout, function () {
                if (active && token === generation) p.finish("error", "走位超时：" + actor.getDisplayName());
            });
            if (handle === 0) throw new Error("本段待办过多");
        };
        p.finish = function (reason, detail) {
            if (!active) return;
            active = false;
            generation++;
            if (group !== null) group.stop();
            var failures = [];
            function restore(fn) {
                try { fn(); } catch (error) { failures.push(String(error)); }
            }
            for (var i = 0; i < actors.length; i++) {
                var actor = actors[i];
                var fields = touched[i];
                // Dead NPCs can respawn with their playback and offset state intact.
                if (fields.clock) restore(function () { actor.setAnimPaused(false); actor.setAnimSpeed(1.0); });
                if (fields.clip) restore(function () { actor.cancelAction(); actor.setClipSpeed(1.0); actor.clearClip(); });
                if (fields.offset) restore(function () { actor.setGroundOffset(0); });
                if (fields.facing) restore(function () { actor.clearFace(); });
                if (fields.movement) restore(function () { actor.setSprint(false); actor.releaseMovement(); });
            }
            if (cameraOwned) restore(function () { player.cameraReset(20); });
            if (failures.length > 0) {
                detail = (detail || "") + " 清理未完成：" + failures.join("; ");
                reason = "error";
            }
            trace("finish", { reason: reason, detail: detail || "" });
            if (reason === "complete") player.sendMessage(show.prefix + " 完。");
            else if (reason === "stopped") player.sendMessage(show.prefix + " 排练已停止，视角已交还。");
            else player.sendMessage(show.prefix + " [" + (p.part || "开场") + " +" +
                (stage.now() - partStarted) + "] " + (detail || "演员倒下，演出中止。"));
            if (failures.length > 0) player.sendMessage(show.prefix + " 请检查演员与视角后再排练。");
        };
        p.start = function () {
            guarded(function () {
                trace("start", { show: show.id, version: entry.version, parts: entry.parts });
                if (entry.rehearsal) player.sendMessage("[排练] " + show.title + " / " + entry.version.substring(0, 10) +
                    " / " + entry.parts.join(" → ") + " / " + actors[0].getDisplayName() + "、" + actors[1].getDisplayName() +
                    "；再次右键本场演员停排。");
                else player.sendMessage(show.prefix + " 《" + show.title + "》");
                p.resetPlayback();
                p.move(actors[0]);
                p.move(actors[1]);
                cameraOwned = true;
                player.cameraClip(true);
                function enter(index) {
                    if (!active) return;
                    if (group !== null) group.stop();
                    generation++;
                    group = stage.scene();
                    p.part = entry.parts[index];
                    partStarted = stage.now();
                    trace("enter", {});
                    var part = show.parts[p.part];
                    part.play(p);
                    if (!active) return;
                    p.after(part.duration, function () {
                        if (index + 1 < entry.parts.length) enter(index + 1);
                        else p.finish("complete");
                    });
                }
                if (show.prepare) show.prepare(p, entry.parts[0]);
                enter(0);
            });
        };
        return p;
    }

    function resolve(show, entry, clicked) {
        var candidates = [clicked];
        var nearby = clicked.nearbyActors(48);
        var seen = {};
        seen[clicked.getUuid()] = true;
        for (var i = 0; i < nearby.length; i++) {
            var actor = nearby[i];
            if (actor.isAlive() && !seen[actor.getUuid()]) {
                candidates.push(actor);
                seen[actor.getUuid()] = true;
            }
        }
        if (entry.castMode === "nearby") {
            if (!clicked.isAlive() || candidates.length < 2) throw new Error("附近缺少第二位存活演员");
            return [clicked, candidates[1]];
        }
        var selected = [];
        for (var role = 0; role < show.roles.length; role++) {
            var matches = [];
            for (var c = 0; c < candidates.length; c++) {
                var name = String(candidates[c].getDisplayName()).trim().toLowerCase();
                for (var n = 0; n < show.roles[role].names.length; n++) {
                    if (name === show.roles[role].names[n].toLowerCase()) {
                        matches.push(candidates[c]);
                        break;
                    }
                }
            }
            if (matches.length !== 1 || !matches[0].isAlive()) {
                throw new Error(show.roles[role].label + (matches.length > 1 ? "重名" : "缺席或未存活"));
            }
            selected.push(matches[0]);
        }
        if (selected[0].getUuid() === selected[1].getUuid()) throw new Error("两个角色不能由同一演员出演");
        return selected;
    }

    return {
        install: function (show, entry) {
            var performance = null;
            var director = "";
            var actors = [];
            interact = function (event) {
                var player = event.getPlayer();
                var clicked = event.getNpc();
                if (entry.triggerNames && entry.castMode === "named" &&
                    entry.triggerNames.indexOf(String(clicked.getDisplayName()).trim().toLowerCase()) === -1) return;
                if (performance !== null && performance.active()) {
                    var participating = actors[0].getUuid() === clicked.getUuid() || actors[1].getUuid() === clicked.getUuid();
                    if (entry.rehearsal && player.getUuid() === director && participating) performance.finish("stopped");
                    else player.sendMessage(show.prefix + " 上一场还在演。");
                    return;
                }
                try {
                    actors = resolve(show, entry, clicked);
                    if (show.preflight) show.preflight(actors, entry);
                } catch (error) {
                    player.sendMessage(show.prefix + " 无法开演：" + String(error));
                    return;
                }
                director = player.getUuid();
                performance = create(show, entry, event, actors);
                performance.start();
            };
            death = function (event) {
                if (performance === null || !performance.active()) return;
                var uuid = event.getNpc().getUuid();
                if (actors[0].getUuid() === uuid || actors[1].getUuid() === uuid) performance.finish("death");
            };
            return function () {
                if (performance !== null && performance.active()) performance.finish("stopped");
            };
        }
    };
}());
