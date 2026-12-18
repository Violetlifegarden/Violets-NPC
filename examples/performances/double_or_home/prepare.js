p.place(-1.4, 0, 1.4, 0, 0);
p.state.stops = ["松林", "沙湾", "雪原", "灯塔", "山城"];
p.state.diamonds = 4;
p.state.fare = 6;
p.state.hintCost = 2;
if (first === "choice") {
    p.state.diamonds = 8;
    p.state.round = 1;
} else {
    p.state.round = 0;
}
