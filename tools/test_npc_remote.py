"""Run the real WebSocket client against the opt-in dedicated GameTest fixtures."""

import json
import math
from pathlib import Path
import socket
import subprocess
import sys
import tempfile
import time
import unittest

from websockets.exceptions import InvalidHandshake
from websockets.sync.client import connect

if __package__:
    from .npc_remote import Npc, NpcError, assignment_table
else:
    from npc_remote import Npc, NpcError, assignment_table


class Integration(unittest.TestCase):
    def check_error(self, bot, code, method, **args):
        with self.assertRaises(NpcError) as failure:
            bot.call(method, **args)
        self.assertEqual(failure.exception.code, code)

    def test_python_control(self):
        with socket.socket() as reservation:
            reservation.bind(('127.0.0.1', 0))
            port = reservation.getsockname()[1]
        root = Path(__file__).resolve().parents[1]
        wrapper = 'gradlew.bat' if sys.platform == 'win32' else 'gradlew'
        # Use isolated, uniquely named hosts in the dedicated GameTest directory only.
        script_dir = root / 'build/builder-gametest/config/glbrender/scripts'
        script_dir.mkdir(parents=True, exist_ok=True)
        self.assertTrue(script_dir.resolve().is_relative_to(root / 'build'))

        def world_host():
            with tempfile.NamedTemporaryFile(mode='w', dir=script_dir, suffix='.js', delete=False) as host:
                path = Path(host.name).resolve()
                self.assertEqual(path.parent, script_dir.resolve())
                self.addCleanup(path.unlink, missing_ok=True)
                host.write('''
                    var seen = {};
                    function init(e) { print('init:' + e.getNpc().getNameId()); }
                    function cue(e) { print(e.getId() + ':' + e.getNpc().getNameId()); }
                    function tick(e) {
                        var id = e.getNpc().getNameId();
                        if (id && !seen[id]) { seen[id] = true; print('tick:' + id); }
                    }
                ''')
                return path.name

        selected, excluded = world_host(), world_host()
        cmd = [str(root / wrapper), '--offline', '--console=plain', f'-Dglbrender.npc.port={port}',
               f'-Dglbrender.npc.test.selected={selected}', f'-Dglbrender.npc.test.excluded={excluded}',
               '-Dglbrender.npc.test=true', 'runBuilderGameTest']
        with subprocess.Popen(cmd, cwd=root) as server:
            deadline = time.monotonic() + 150
            while True:
                if server.poll() is not None or time.monotonic() >= deadline:
                    self.fail('GameTest server ended early or failed to start')
                try:
                    first = Npc(port)
                    break
                except ConnectionRefusedError:
                    time.sleep(0.25)
            with first, Npc(port) as second:
                with self.assertRaises(InvalidHandshake):
                    connect(f'ws://127.0.0.1:{port}', origin='https://example.invalid')
                caps = first.call('capabilities')
                self.assertEqual(caps['profile'], 'glbrender:npc/v1')
                self.assertIn('walkTo', caps['methods'])
                self.assertTrue({'cue', 'till'} <= set(caps['methods']))
                self.assertNotIn('quit', caps['methods'])
                print('NPC capabilities', len(caps['methods']), caps['methods'], flush=True)
                self.check_error(first, 'UNSUPPORTED', 'quit')
                self.check_error(first, 'ACTION_FAILED', 'state')
                self.check_error(first, 'ACTION_FAILED', 'cue', id='unbound')
                while time.monotonic() < deadline:
                    listing = first.list_npcs()
                    actors = {a['nameId']: a for a in listing}
                    clones = [a for a in listing if a['nameId'] == 'duplicate']
                    if {'quarry_01', 'quarry_02'} <= actors.keys() and len(clones) == 2:
                        break
                a, b = actors['quarry_01'], actors['quarry_02']
                self.assertEqual(a['name'], b['name'])
                self.assertEqual(a['worldScriptId'], selected)
                self.assertTrue(a['jsEnabled'] and a['hasJsSource'])
                self.assertNotIn('source', a)
                self.assertIsNone(a['activePythonScriptId'])
                self.assertTrue(all(c['nameIdAmbiguous'] for c in clones))
                self.assertFalse(a['nameIdAmbiguous'])
                miners = first.list_npcs(script_id='miner', page_size=1)
                self.assertEqual(sorted(c['nameId'] for c in miners), ['duplicate', 'quarry_01'])
                clone = next(c for c in miners if c['nameId'] == 'duplicate')
                self.assertTrue(clone['nameIdAmbiguous'])
                self.check_error(first, 'AMBIGUOUS_NAME_ID', 'bind', nameId='duplicate', scriptId='miner')
                self.check_error(first, 'INVALID_ARGUMENT', 'bind', uuid=a['uuid'], nameId='quarry_01')
                self.check_error(first, 'INVALID_ARGUMENT', 'bind', nameId='')
                self.check_error(first, 'INVALID_ARGUMENT', 'bind', scriptId='miner')
                self.check_error(first, 'INVALID_ARGUMENT', 'bind', uuid=a['uuid'], scriptId='../miner.py')
                self.check_error(first, 'ACTION_FAILED', 'bind', nameId='Quarry_01', scriptId='miner')
                self.check_error(first, 'SCRIPT_MISMATCH', 'bind', uuid=a['uuid'])
                self.check_error(first, 'SCRIPT_MISMATCH', 'bind', nameId='quarry_01', scriptId='guide')
                first.bind(clone['uuid'], script_id='miner')
                self.check_error(second, 'AMBIGUOUS_NAME_ID', 'bind', nameId='duplicate', scriptId='guide')
                first.subscribe(['controlLost'])
                first.call('setControlState', control='sneak', state=True)  # fixture changes its assignment
                for _ in range(10):
                    retired = first.list_npcs(script_id='retired')
                    if retired and first.events:
                        break
                self.assertEqual(first.events.pop()['event'], 'controlLost')
                self.assertIsNone(retired[0]['activePythonScriptId'])
                self.check_error(first, 'SCRIPT_MISMATCH', 'bind', uuid=clone['uuid'], scriptId='miner')
                self.assertEqual(first.bind(clone['uuid'], script_id='retired')['uuid'], clone['uuid'])
                first.call('release')
                self.assertIsNone(first.list_npcs(script_id='retired')[0]['activePythonScriptId'])
                bound = first.bind(name_id='quarry_01', script_id='miner')
                self.assertEqual(bound['uuid'], a['uuid'])
                self.assertEqual(bound['activePythonScriptId'], 'miner')
                self.assertEqual(first.call('state')['pythonScriptId'], 'miner')
                for bad_id in ['', 'invalid cue', 'a' * 65]:
                    self.check_error(first, 'INVALID_ARGUMENT', 'cue', id=bad_id)
                self.assertEqual(first.call('cue', id='take_01'), 'take_01')
                self.assertEqual(second.list_npcs(script_id='miner')[0]['activePythonScriptId'], 'miner')
                start = bound['entity']['position']
                self.check_error(second, 'BUSY', 'bind', uuid=a['uuid'], scriptId='miner')
                self.assertEqual(second.bind(b['uuid'])['activePythonScriptId'], '')
                table = assignment_table(first.list_npcs())
                self.assertEqual(table.count('duplicate (!)'), 2)
                self.assertIn('(anonymous)', table)
                self.assertIn(a['uuid'], table)
                self.assertEqual(next(line for line in table.splitlines() if a['uuid'] in line).split()[:5],
                                 ['quarry_01', selected, 'on', 'miner', 'miner'])
                print('NPC assignment, ambiguity, pagination, script matching, reassignment and release passed', flush=True)
                first.subscribe(['move', 'health', 'heldItemChanged', 'physicsTick'])
                self.check_error(first, 'INVALID_ARGUMENT', 'setControlState', control='jump', state='false')
                self.check_error(first, 'INVALID_ARGUMENT', 'look', yaw=0, pitch=3)
                first.call('look', yaw=math.pi, pitch=0, force=True)
                first.call('setControlState', control='forward', state=True)
                first.call('waitForTicks', ticks=4)
                first.call('clearControlStates')
                moved = first.call('state')
                self.assertGreater(moved['entity']['position']['z'], start['z'] + 0.1)
                self.assertTrue(any(e['event'] == 'move' for e in first.events))
                self.assertEqual(second.call('state')['entity']['uuid'], b['uuid'])
                self.assertFalse(second.events)
                second.subscribe(['controlLost'])
                second.call('setControlState', control='sneak', state=True)
                for _ in range(10):
                    second.call('listNpcs')
                    if second.events:
                        break
                self.assertEqual(second.events[-1]['event'], 'controlLost')
                self.check_error(second, 'BUSY', 'bind', uuid=b['uuid'])
                second.call('release')
                first.call('walkTo', point=start, wait=True, radius=0.45, timeoutTicks=120)
                first.call('lookAt', point=[start['x'] + 2, start['y'], start['z']])
                self.assertAlmostEqual(first.call('entity')['yaw'], 1.5 * math.pi, delta=0.3)
                first.call('perform', action='dance')
                self.assertEqual(first.call('state')['action'], 'dance')
                first.call('stop')
                self.assertIsNone(first.call('state')['action'])
                # Exercise a pending request and stop on the same connection.
                for rid, method, args in [('wait', 'waitForTicks', {'ticks': 200}), ('stop', 'stop', {})]:
                    first.socket.send(json.dumps(dict(type='mineflayer', request_id=rid, method=method, args=args)))
                replies = {}
                while len(replies) < 2:
                    frame = json.loads(first.socket.recv(timeout=5))
                    if frame.get('request_id') in ('wait', 'stop'):
                        replies[frame['request_id']] = frame
                self.assertEqual(replies['wait']['code'], 'CANCELLED')
                self.assertTrue(replies['stop']['ok'])
                first.call('setControlState', control='sneak', state=True)
                self.assertTrue(first.call('entity')['isSneaking'])
                first.socket.close()  # deliberately omit release
                first._bound = False
                for _ in range(10):
                    if any(x['uuid'] == a['uuid'] and x['available'] for x in second.call('listNpcs')['items']):
                        break
                self.assertIsNone(second.list_npcs(script_id='miner')[0]['activePythonScriptId'])
                self.assertFalse(second.bind(a['uuid'], script_id='miner')['entity']['isSneaking'])
                support = [math.floor(start['x']) + 2, math.floor(start['y']) - 1, math.floor(start['z'])]
                self.assertEqual(second.call('blockAt', point=support)['name'], 'stone')
                self.assertIsNotNone(second.call('findBlock', matching='stone'))
                self.assertIn(b['uuid'], {x['uuid'] for x in second.call('entities').values()})
                self.check_error(second, 'INVALID_ARGUMENT', 'findBlocks', matching='stone', maxDistance=128)
                slots = second.call('inventory')['slots']
                self.assertEqual(len(slots), 16)
                log = [support[0] - 2, support[1] + 1, support[2] - 2]
                table = [support[0] - 4, support[1] + 1, support[2]]
                second.call('equip', item='wooden_axe')
                self.assertTrue(second.call('canDigBlock', block=log))
                self.assertGreater(second.call('digTime', block=log), 50)
                self.check_error(second, 'TIMEOUT', 'dig', block=log, timeoutTicks=1)
                self.assertEqual(second.call('blockAt', point=log)['name'], 'oak_log')
                self.assertEqual(second.call('heldItem')['damage'], 0)
                second.call('dig', block=log)
                self.assertEqual(second.call('heldItem')['damage'], 1)
                self.assertEqual(second.call('blockAt', point=log)['name'], 'air')
                second.call('waitForTicks', ticks=15)
                drop = next(e for e in second.call('entities', name='item', maxDistance=5).values()
                            if e['item']['name'] == 'oak_log')
                second.call('walkTo', point=drop, radius=0.85, wait=True, timeoutTicks=100)
                self.assertEqual(second.call('pickup', entity=drop)['name'], 'oak_log')
                self.check_error(second, 'ACTION_FAILED', 'pickup', entity=drop)
                second.call('walkTo', point=start, radius=0.45, wait=True, timeoutTicks=100)
                second.call('moveSlotItem', sourceSlot=4, destSlot=9)
                planks = second.call('recipesFor', itemType='oak_planks', minResultCount=8)[0]
                self.check_error(second, 'ACTION_FAILED', 'craft', recipe=planks, count=3)
                self.assertEqual(second.call('inventory')['slots'][10]['count'], 2)
                self.assertEqual(second.call('craft', recipe=planks, count=2)['total'], 8)
                self.assertEqual(second.call('craft', recipe='minecraft:stick')['total'], 4)
                self.check_error(second, 'INVALID_ARGUMENT', 'craft', recipe='minecraft:wooden_pickaxe')
                pick = second.call('recipesFor', itemType='wooden_pickaxe', craftingTable=True)[0]
                self.assertEqual(second.call('craft', recipe=pick, craftingTable=table)['result']['name'], 'wooden_pickaxe')
                grass = [support[0] - 2, support[1], support[2] + 1]
                self.check_error(second, 'ACTION_FAILED', 'till', point=grass)
                second.call('craft', recipe='minecraft:wooden_hoe', craftingTable=table)
                self.assertEqual(second.call('equip', item='wooden_hoe')['damage'], 0)
                self.check_error(second, 'INVALID_ARGUMENT', 'till', point=grass, extra=True)
                self.assertEqual(second.call('blockAt', point=grass)['name'], 'grass_block')
                self.assertEqual(second.call('till', point=grass)['name'], 'farmland')
                self.check_error(second, 'ACTION_FAILED', 'till', point=grass)
                self.assertEqual(second.call('heldItem')['damage'], 1)
                second.call('unequip')
                self.assertEqual(second.call('equip', item=slots[7])['count'], 3)
                # Free slot 8 for the fixture's completion condition if a recipe used it.
                if second.call('inventory')['slots'][8]:
                    second.call('moveSlotItem', sourceSlot=8, destSlot=15)
                self.check_error(second, 'INVALID_ARGUMENT', 'moveSlotItem', sourceSlot=4, destSlot=5)
                self.check_error(second, 'ACTION_FAILED', 'placeBlock', referenceBlock=support, faceVector='down')
                self.assertEqual(second.call('heldItem')['count'], 3)
                second.call('placeBlock', referenceBlock=support, faceVector='up')
                self.assertEqual(second.call('heldItem')['count'], 2)
                second.call('moveSlotItem', sourceSlot=4, destSlot=8)
                second.call('release')
                print('Python NPC movement, ownership, events, world and inventory checks passed', flush=True)
            self.assertEqual(server.wait(timeout=240), 0)


if __name__ == '__main__':
    unittest.main()
