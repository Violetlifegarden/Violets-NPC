// TEN TILES | ES5 world storyboard. Python owns the actor; this host owns only the lens.
// Every cut is a named marker, not a prediction about how long pathfinding will take.
var lens, ox, oy, oz, current;
function shot(x, y, z, a, b, c, fov, ticks) {
    lens.cameraTo(ox + x, oy + y, oz + z, ox + a, oy + b, oz + c, ticks || 0);
    lens.cameraFov(fov, ticks || 0);
}
function glide(ticks, x, y, z, a, b, c, fov) {
    var mark = current;
    stage.after(3, function () {
        if (current === mark) shot(x, y, z, a, b, c, fov, ticks);
    });
}
function cue(event) {
    var actor = event.getNpc(), id = String(event.getId());
    if (actor.getNameId() != 'hazel' || actor.getActivePythonScriptId() != 'farm') return;
    current = id;
    if (id === 'slate') {
        // The isolated set has one spectator. No synthetic player clicks or actor movement.
        var viewers = actor.nearbyPlayers(32);
        if (viewers.length !== 1) throw new Error('Expected one local camera');
        lens = viewers[0]; lens.cameraClip(false);
        ox = Math.floor(actor.getX()); oy = Math.round(actor.getY()); oz = Math.floor(actor.getZ()) - 3;
    }
    if (!lens) throw new Error('Slate missing');
    var x = actor.getX() - ox, z = actor.getZ() - oz;
    switch (id) {
        // I. A view of the empty garden, then a close-up and a turn toward the timber.
        case 'slate': shot(2, 2, 7, .5, .9, 3.5, 40); break;
        case 'morning':
            shot(14, 8.4, 13, 6.7, .3, 1, 48); glide(57, 10.8, 6.8, 11.8, 6.2, .45, 1.2, 46); break;
        case 'portrait':
            shot(1.55, 1.56, 6.3, .5, 1.25, 3.5, 31); glide(34, 1.0, 1.5, 6, .5, 1.32, 3.5, 28); break;
        case 'approach': shot(-2.6, 2.6, 5.9, 1.1, .75, 2.1, 42); break;
        case 'upper':
            shot(3.3, 1.95, 5.8, 1.8, .99, 1.5, 34); glide(58, 2.1, 1.4, 5.35, 1.82, .98, 1.5, 35); break;
        case 'lower':
            shot(.5, 1.52, 5.5, 1.87, .87, 1.5, 36); glide(58, 1.1, 1.06, 4.98, 1.89, .79, 1.5, 39); break;
        case 'gather': shot(4.7, .85, 4.8, 1.85, .72, 1.5, 37); break;
        // II. Travel, handcrafting and a low tool reveal.
        case 'carry': shot(5.4, 1.68, 6.6, 3.9, .98, 1.5, 38); break;
        case 'planks': shot(7.8, 2.3, 4.5, 6.12, .96, 1.5, 33); break;
        case 'bench': shot(8.9, 2.82, 5.35, 6.45, .67, 1.5, 37); break;
        case 'sticks': shot(6.4, 3.9, 3.9, 6.39, .58, 1.5, 34); break;
        case 'hoe': shot(6.96, 1.42, 4.7, 6.64, 1.02, 1.5, 37); break;
        case 'reveal':
            shot(4.7, 1.23, 4.7, 5.87, 1.06, 1.5, 33); glide(37, 6, 1.13, 4.43, 5.95, 1, 1.5, 35); break;
        case 'path':
            shot(6.8, 2.8, 8.75, 7.3, .55, 2.6, 43); glide(46, 10, 2.5, 8.1, 9.3, .62, 3, 42); break;
        // III. The first stroke in detail, lateral coverage, then the change of side in one wide.
        case 'first': shot(12.7, 1.88, .55, 10.54, .66, 3.04, 42); break;
        case 'east':
            shot(12.4, 3.9, -2, 12.23, .35, 2.65, 35); glide(108, 14.6, 3.3, -1.6, 13.3, .35, 2.65, 37); break;
        case 'turn': shot(17.65, 5.45, 4.9, 13.22, .37, 1.96, 45); break;
        case 'west':
            shot(12.9, 3.85, 6.75, 12.95, .3, 1.42, 34); glide(102, 10.9, 3.2, 6.1, 11.9, .4, 1.27, 37); break;
        case 'last': shot(8.41, 1.92, 3.78, 10.47, .56, 1, 41); break;
        case 'survey': shot(12.5, 8.4, 3.15, 12.5, 0, 1.64, 33); break;
        case 'smile': shot(x-.59, 1.51, z+3.25, x-.06, 1.17, z, 33); break;
        case 'finish':
            shot(13.7, 4.34, 7.08, 12.35, .45, 1.55, 39); glide(62, 14.8, 7.8, 9.9, 11.6, .56, 1.25, 43); break;
        default: return;
    }
    print('SHOT:' + id);
}
