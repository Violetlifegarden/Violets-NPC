var s = p.state;
var answer = "山城";
if (s.round !== 0 || s.diamonds !== 4) throw new Error("Expected opening stake");
p.twoShot(0, 5, 1.4, 50, 0);
p.line(0, "去程站表，只报一次。你也记！", 65);
p.after(70, function () {
    p.line(0, s.stops.join(" → "), 110);
});
p.after(185, function () {
    p.close(0, -1.4, 0, 1, 42);
    p.line(0, "第一题，终点是哪站？", 60);
});
p.after(260, function () {
    p.close(1, 1.4, 0, -1, 42);
    p.line(1, answer + "。就是咱们脚下这站。", 70);
});
p.after(335, function () {
    if (answer !== s.stops[s.stops.length - 1]) throw new Error("Wrong terminal");
    s.diamonds *= 2;
    s.round = 1;
    p.trace("score", { round: s.round, diamonds: s.diamonds, reason: "terminal" });
    p.twoShot(0, 5, 1.4, 50, 0);
    p.line(0, "答对！现在" + s.diamonds + "钻，够一张。收手吗？", 80);
});
