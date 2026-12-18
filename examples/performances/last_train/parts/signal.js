var cue = p.state.code;
if (!cue) throw new Error("Missing whistle code");
p.close(0, -1.4, 0, 1, 42);
p.line(0, "There! I heard " + cue + ".", 55);
p.after(60, function () {
    p.close(1, 1.4, 0, -1, 42);
    p.line(1, "That's our train. Did you bring both tickets?", 55);
    p.state.trainArrived = true;
});
