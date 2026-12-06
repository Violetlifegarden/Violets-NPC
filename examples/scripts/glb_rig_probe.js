var rigProbeClips = [
    { name: "idle", label: "待机", seconds: 6 },
    { name: "cross", label: "直拳", seconds: 2 },
    { name: "walk", label: "走路", seconds: 6 },
    { name: "run", label: "跑步", seconds: 5 },
    { name: "sit", label: "落座", seconds: 6 },
    { name: "wave", label: "挥手", seconds: 5 },
    { name: "jump", label: "跳跃", seconds: 4 },
    { name: "roundhouse", label: "回旋踢", seconds: 2.6 },
    { name: "tackle_face_down", label: "向前扑倒", seconds: 4 },
    { name: "tackled_on_back", label: "仰面倒地", seconds: 4 },
    { name: "cafe_invite", label: "邀请入座", seconds: 3 },
    { name: "cafe_explain", label: "坐姿解释", seconds: 4 },
    { name: "cafe_question", label: "坐姿提问", seconds: 3 },
    { name: "cafe_push_list", label: "推清单", seconds: 5 },
    { name: "cafe_read_list", label: "看清单", seconds: 3 }
];
var sceneShow = {
    id: "glb_rig_probe",
    title: "祥子 · 固定适配多动作样片",
    prefix: "[骨架样片]",
    roles: [
        { label: "祥子", names: ["丰川祥子", "豊川祥子"] },
        { label: "参照演员", names: ["千早爱音", "千早愛音"] }
    ],
    preflight: function (actors, entry) {
        if (!entry.rehearsal) throw new Error("技术样片只允许排练模式。");
        if (String(actors[0].getModelId()) !== "saki_correction_probe") {
            throw new Error("祥子必须使用独立模型 saki_correction_probe；未改动演员与视角。");
        }
    },
    prepare: function (p) {
        p.player.sendMessage("[范围] 依次播放十五种动作，约78秒；聊天显示序号、预期动作名和片段名。没有椅子或物件，不验真实推纸或椅面支撑；走跑位移来自片段。再次右键停排，结束后交还视角。");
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
                p.trace("rig-probe", { index: ordinal, label: clip.label, clip: clip.name, model: "saki_correction_probe", visualAcceptance: "pending" });
            }
        };
    }(rigProbeClips[probeIndex], probeIndex + 1));
}
