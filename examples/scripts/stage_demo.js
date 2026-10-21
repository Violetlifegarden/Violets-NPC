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
//
// event.getNpc()    -> getUuid(), getDisplayName(), isAlive(), getX(), getY(), getZ()
// event.getPlayer() -> interact only: getUuid(), getName()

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
    print(event.getPlayer().getName() + " -> " + event.getNpc().getDisplayName());
}
