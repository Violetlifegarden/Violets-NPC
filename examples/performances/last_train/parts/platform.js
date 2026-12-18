var cue = "two short, one long";
p.twoShot(0, 5, 1.4, 50, 0);
p.line(0, "The station clock stopped at midnight.", 50);
p.after(56, function () {
    p.state.code = cue;
    p.close(1, 1.4, 0, -1, 42);
    p.line(1, "Forget the clock. Listen for " + cue + ".", 60);
});
