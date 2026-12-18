if (!p.state.trainArrived) throw new Error("The signal has not arrived");
p.twoShot(0, 5, 1.4, 50, 0);
p.line(0, "Just one. I'm the conductor.", 50);
p.after(54, function () {
    p.line(1, "Then lead the way.", 40);
});
