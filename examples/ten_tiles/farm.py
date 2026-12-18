"""Drive Hazel through the normal Violet NPC socket. No editor, console or world-write API."""
import argparse
import json
import math
import sys
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parents[2] / 'tools'))
from npc_remote import Npc


def require(ok, detail):
    if not ok:
        raise RuntimeError(detail)


def farm(bot, journal):
    call = bot.call
    profile = Path(__file__).stem
    state = bot.bind(name_id='hazel', script_id=profile)
    require(state['worldScriptId'] == 'dawn.js' and state['modelId'] in ('ai_claude_adult', 'hazel_sample'), state)
    require({'till', 'cue'} <= set(call('capabilities')['methods']), 'Upgrade Violet NPC')
    p = state['entity']['position']
    origin = math.floor(p['x']), round(p['y']), math.floor(p['z']) - 3

    def at(x, y, z):
        return [a+b for a, b in zip(origin, (x, y, z))]

    def beat(event, **data):
        row = dict(tick=call('state')['tick'], event=event, **data)
        print('FARM', row, flush=True)
        print(json.dumps(row), file=journal, flush=True)

    def wait(ticks):
        call('waitForTicks', ticks=ticks, wait_seconds=25)

    def shot(name):
        require(call('cue', id=name) == name, name)

    def walk(x, z, speed=1.0):
        call('walkTo', point=at(x, 0, z), speed=speed, radius=.26, wait=True, timeoutTicks=140)
        wait(3)

    def look(x, y, z):
        call('lookAt', point=at(x, y, z))

    def check(point, expected):
        actual = call('blockAt', point=point, extraInfos=False)['name']
        require(actual == expected, (point, expected, actual))

    def make(item, batches, expected, table=None):
        recipes = call('recipesFor', itemType=item, craftingTable=table is not None)
        recipe = next(r for r in recipes if r['id'] == 'minecraft:' + item)
        result = call('craft', recipe=recipe['id'], count=batches, craftingTable=table)
        require(result['result']['name'] == item and result['total'] == expected, result)
        beat('craft', item=item, count=expected)

    require(not any(call('inventory')['slots']), 'The challenge must start empty-handed')
    plot = [(x, 2) for x in range(10, 15)] + [(x, 1) for x in range(14, 9, -1)]
    for x, z in plot:
        check(at(x, -1, z), 'grass_block')
    table = at(7, 0, 1)
    check(table, 'air')
    beat('start', origin=origin, uuid=state['uuid'], grass=10)
    shot('slate'); wait(105)  # settle chunks, animation library and shaders before the opening
    shot('morning'); wait(60)
    shot('portrait'); wait(38)
    shot('approach'); walk(1.36, 1.5, .84); look(2.5, 1.48, 1.5); wait(7)
    for h, angle in [(1, 'upper'), (0, 'lower')]:
        log = at(2, h, 1)
        check(log, 'oak_log')
        shot(angle); look(2.5, h+.5, 1.5); wait(5)
        beat('chop', block=log)
        call('dig', block=log)
        check(log, 'air'); beat('broken', block=log); wait(8)
    shot('gather'); walk(2.5, 1.5, .86); wait(12)
    # The logs may merge, so count actual items rather than item entities.
    gathered = 0
    for _ in range(3):
        drops = call('entities', name='item', maxDistance=5).values()
        drop = next((d for d in drops if d['item']['name'] == 'oak_log'), None)
        if drop:
            pos = drop['position']
            if math.hypot(pos['x']-origin[0]-2.5, pos['z']-origin[2]-1.5) > 1.3:
                walk(pos['x']-origin[0], pos['z']-origin[2])
            result = call('pickup', entity=drop)
            gathered += result['count']
            beat('pickup', count=result['count'], total=gathered)
        if gathered == 2:
            break
        wait(4)
    require(gathered == 2, 'Missing oak drops')
    call('equip', item='oak_log'); wait(12)
    shot('carry'); walk(6.16, 1.5, .95); look(7.5, .5, 1.5); wait(6)
    shot('planks'); call('unequip'); make('oak_planks', 2, 8)
    call('equip', item='oak_planks'); wait(27); call('unequip')
    shot('bench'); make('crafting_table', 1, 1); call('equip', item='crafting_table'); wait(16)
    call('placeBlock', referenceBlock=at(7, -1, 1), faceVector='up')
    check(table, 'crafting_table'); beat('placed', point=table); wait(19)
    shot('sticks'); call('swingArm'); make('stick', 1, 4); call('equip', item='stick'); wait(27)
    shot('hoe'); call('unequip'); call('swingArm'); wait(9)
    make('wooden_hoe', 1, 1, table)
    tool = call('equip', item='wooden_hoe')
    require(tool['damage'] == 0, tool); wait(16)
    look(6, 1.49, 6); shot('reveal'); wait(41)
    shot('path'); walk(6.1, 3.5); walk(10.5, 3.5); wait(3)

    # Approach the two rows from their outside paths, never jumping on a finished tile.
    for index, (x, z) in enumerate(plot, 1):
        if index == 6:
            shot('turn'); walk(15.5, 3.5); walk(15.5, .5); walk(14.5, .5)
        elif index != 1:
            walk(x+.5, 3.5 if z == 2 else .5, 1.08)
        if index in (1, 2, 6, 10):
            shot({1:'first', 2:'east', 6:'west', 10:'last'}[index])
        target = at(x, -1, z)
        look(x+.5, 0, z+.5)
        check(target, 'grass_block'); wait(9 if index in (1, 10) else 3)
        result = call('till', point=target)
        require(result['name'] == 'farmland', result)
        check(target, 'farmland')
        wear = call('heldItem')['damage']
        require(wear == index, (index, wear))
        beat('tilled', count=index, block=target, wear=wear)
        wait(14 if index in (1, 10) else 6)

    shot('survey')
    for x, z in plot:
        check(at(x, -1, z), 'farmland')
    beat('verified', unique_farmland=len(set(plot)), tool=call('heldItem')['name'], damage=wear)
    wait(31); look(10.5, 1.58, 6)
    shot('smile'); wait(37)
    shot('finish'); wait(68)
    bot.call('release')


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--port', type=int, default=25563)
    args = parser.parse_args()
    with Npc(args.port) as npc:
        farm(npc, sys.stdout)
