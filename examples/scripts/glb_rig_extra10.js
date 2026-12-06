var rigProbeClips = [
    { name: "palm_up", label: "仰掌", seconds: 3 },
    { name: "palm_out", label: "前挡", seconds: 3 },
    { name: "palm_down", label: "下压", seconds: 3 },
    { name: "arm_split", label: "异侧举臂", seconds: 4 },
    { name: "torso_twist", label: "扭腰", seconds: 4 },
    { name: "side_bend", label: "侧屈", seconds: 4 },
    { name: "squat_rise", label: "蹲起", seconds: 4 },
    { name: "side_step", label: "左侧步", seconds: 3 },
    { name: "quarter_turn", label: "右转", seconds: 4 },
    { name: "arm_reach", label: "上伸", seconds: 4 }
];
var sceneShow = {
    id: "glb_rig_extra10",
    title: "祥子 · 十个新动作实测",
    prefix: "[新动作实测]",
    roles: [
        { label: "祥子", names: ["丰川祥子", "豊川祥子"] },
        { label: "参照演员", names: ["千早爱音", "千早愛音"] }
    ],
    preflight: function (actors, entry) {
        if (!entry.rehearsal) throw new Error("技术样片只允许排练模式。");
        if (String(actors[0].getModelId()) !== "saki_correction_extra10") {
            throw new Error("祥子必须使用独立模型 saki_correction_extra10；未改动演员与视角。");
        }
    },
    prepare: function (p) {
        p.player.sendMessage("[范围] 依次播放十个新动作，约46秒；聊天显示序号、预期动作名和片段名。扭腰、蹲起和侧步仍有脚部接触告警，不能视为锁脚通过；侧移来自片段。再次右键停排，结束后交还视角。");
        p.place(0, 0, -3, -3, 0);
        p.actors[0].stopMoving();
        p.actors[1].stopMoving();
        p.camera();
        p.player.cameraTo(p.x(-0.5, 5.0), p.ground + 1.15, p.z(-0.5, 5.0),
            p.x(0, 0), p.ground + 0.8, p.z(0, 0), 0);
        p.player.cameraFov(46, 0);
        p.player.cameraRoll(0, 0);
        p.player.cameraClip(false);
    },
    parts: {}
};
for (var probeIndex = 0; probeIndex < rigProbeClips.length; probeIndex++) {
    (function (clip, ordinal) {
        sceneShow.parts[clip.name] = {
            duration: Math.ceil(clip.seconds * 20) + 20,
            play: function (p) {
                p.cue(p.actors[0], clip.name, 1.0, "once");
                p.player.sendMessage("[" + ordinal + "/" + rigProbeClips.length + "] " + clip.label + " · " + clip.name + "（" + clip.seconds + "秒）");
                p.trace("rig-probe", { index: ordinal, label: clip.label, clip: clip.name, model: "saki_correction_extra10", visualAcceptance: "pending" });
            }
        };
    }(rigProbeClips[probeIndex], probeIndex + 1));
}
