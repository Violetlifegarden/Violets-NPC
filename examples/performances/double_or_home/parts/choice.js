var s = p.state;
if (s.round !== 1 || s.diamonds !== 8) throw new Error("Missing first result");
p.close(1, 1.4, 0, -1, 42);
p.line(1, "我一个人回去，谁帮他提那两大箱子？", 85);
p.after(90, function () {
    p.close(0, -1.4, 0, 1, 42);
    p.line(0, "末题：原路返回，离开灯塔后第二站？", 95);
});
p.after(190, function () {
    p.line(0, "不买提示答对得" + (2 * s.diamonds) + "钻。看下一站扣" + s.hintCost + "钻。", 85);
});
p.after(280, function () {
    p.close(1, 1.4, 0, -1, 42);
    p.line(1, "剩六钻，翻倍刚好两张。买！", 70);
});
p.after(355, function () {
    s.diamonds -= s.hintCost;
    s.hint = s.stops[s.stops.indexOf("灯塔") - 1];
    p.trace("score", { round: s.round, diamonds: s.diamonds, reason: "hint" });
    p.twoShot(0, 5, 1.4, 50, 0);
    p.line(0, "还剩" + s.diamonds + "钻。灯塔 → " + s.hint + " → ？", 105);
});
