var s = p.state;
p.twoShot(0, 5, 1.4, 50, 0);
p.line(0, "末班车！一张票" + s.fare + "钻，你只有" + s.diamonds + "钻。", 65);
p.after(70, function () {
    p.close(1, 1.4, 0, -1, 42);
    p.line(1, "我爸在站台等我。得买两张。", 70);
});
p.after(150, function () {
    p.close(0, -1.4, 0, 1, 42);
    p.line(0, "两道记忆题。答对翻倍，答错清零。", 85);
});
