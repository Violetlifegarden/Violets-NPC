var s = p.state;
var answer = "沙湾";
if (s.round !== 1 || s.diamonds !== 6 || s.hint !== "雪原") throw new Error("Expected purchased hint");
p.close(1, 1.4, 0, -1, 40);
p.line(1, "爸老说，过了雪地就是海……", 70);
p.after(85, function () {
    p.line(1, answer + "！", 40);
});
p.after(135, function () {
    var route = s.stops.slice().reverse();
    var start = route.indexOf("灯塔");
    if (start < 0 || route[start + 2] !== answer) throw new Error("Wrong return stop");
    p.close(0, -1.4, 0, 1, 42);
    p.line(0, route.slice(start, start + 3).join(" → ") + "。答对！", 65);
});
p.after(205, function () {
    s.round = 2;
    s.diamonds *= 2;
    s.tickets = Math.floor(s.diamonds / s.fare);
    if (s.tickets !== 2) throw new Error("Not enough for both fares");
    p.trace("score", { round: s.round, diamonds: s.diamonds, tickets: s.tickets, reason: "return" });
    p.twoShot(0, 5, 1.4, 50, 0);
    p.line(0, "翻倍！" + s.diamonds + "钻，正好" + s.tickets + "张票。", 65);
});
p.after(275, function () {
    p.close(1, 1.4, 0, -1, 42);
    p.line(1, "爸，箱子给我。咱俩一起回家。", 75);
});
