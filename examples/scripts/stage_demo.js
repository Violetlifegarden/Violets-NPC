// Example NPC script for glbrender.
//
// Drop any number of .js files into config/glbrender/scripts/ and run /glbrender script reload (or restart).
// Each file gets its own engine and is evaluated once, on the first event any NPC receives.
// Every function below is optional -- undefined event functions are skipped silently.
//
// The script runs on the server thread only; the client never executes scripts.
// No Java interop is available (Java.type / Packages are disabled), so only the event API is usable.
//
// Events:
//   init(event)     once per NPC after the scripts load
//   tick(event)     every server tick, per NPC
//   interact(event) a player right-clicks the NPC (not while sneaking -- that opens the editor)
//   damaged(event)  the NPC takes damage (fired before the hit lands; cannot cancel it)
//   death(event)    the NPC dies (fires before vanilla death handling)
//   timer(event)    a timer started with npc.startTimer(id, ticks[, repeat]) elapsed
//
// event.getNpc()    -> getUuid(), getDisplayName(), isAlive(), getHealth(), getMaxHealth(), getX(), getY(), getZ(),
//                      say(text), startTimer(id, ticks[, repeat]), stopTimer(id), isTimerRunning(id)
// event.getPlayer() -> interact only: getUuid(), getName(), getHealth(), getX(), getY(), getZ(), sendMessage(text)
// damaged/death     -> getSource(), getAmount(), getAttackerName(), getAttacker()
// timer             -> getId()
// say() sends chat text to players within 16 blocks; sendMessage() targets one player.

var ticks = {};

function init(event) {
    print("init " + event.getNpc().getDisplayName());
}

function tick(event) {
    var npc = event.getNpc();
    var id = npc.getUuid();
    var count = (ticks[id] || 0) + 1;
    ticks[id] = count;
    if (count % 100 === 0) {
        print(npc.getDisplayName() + " at " + Math.round(npc.getX()) + ", " + Math.round(npc.getZ()) + " (" + count + " ticks)");
    }
}

function interact(event) {
    var npc = event.getNpc();
    var player = event.getPlayer();
    npc.say(npc.getDisplayName() + ": 你好，" + player.getName() + "！");
    player.sendMessage("[demo] interact fired for " + npc.getUuid());
    print(player.getName() + " -> " + npc.getDisplayName());
}

function damaged(event) {
    print(event.getNpc().getDisplayName() + " took " + event.getAmount() + " (" + event.getSource() + ")");
}

// Scene timeline: every script gets one `stage` clock, advanced once per server tick and shared by every NPC the
// script drives. Use it instead of counting in tick(), which fires once per NPC and would repeat a beat N times.
//   stage.after(ticks, fn)    run once, after `ticks` ticks (20 ticks = 1 second); returns a handle
//   stage.every(ticks, fn)    run every `ticks` ticks; returns a handle
//   stage.cancel(handle)      stop one scheduled task
//   stage.now()               ticks since the script was loaded
//   stage.clear()             drop every task (end the scene)
// Closures capture the NPC of the event that scheduled them, so each actor gets its own part:
// function init(event) {
//     var npc = event.getNpc();
//     stage.after(40, function () { npc.playClip("dance", "once"); });   // 片段名必须存在于模型
//     stage.after(60, function () { npc.walkTo(0, 64, 0); });
// }
// A callback that throws is dropped and stops the script, like a failing event handler.
