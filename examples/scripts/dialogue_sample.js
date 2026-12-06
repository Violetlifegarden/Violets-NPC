var sceneShow = {
    id: "dialogue_sample",
    title: "借一下排练场",
    prefix: "[对白]",
    roles: [
        { label: "爱音", names: ["千早爱音", "千早愛音"] },
        { label: "祥子", names: ["丰川祥子", "豊川祥子"] }
    ],
    prepare: function (p) { p.place(-3.6, 0, 1.6, 0, 0); },
    parts: {
        dialogue: {
            duration: 60,
            play: function (p) {
                var a = p.actors[0];
                p.twoShot(0, 5, 1.4, 50, 0);
                a.walkTo(p.x(-1.6, 0), p.ground, p.z(-1.6, 0), 1.0, 0.3);
                p.waitMove(a, 20, 0.3, function () {
                    p.close(0, -1.6, 0, 1, 42);
                    p.after(3, function () { p.line(0, "今天借一下排练场。", 28); });
                });
                p.after(30, function () { p.close(1, 1.6, 0, -1, 42); });
                p.after(34, function () { p.line(1, "拍完记得收场。", 25); });
            }
        }
    }
};
