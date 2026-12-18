"""Synchronous Python client for Violet's NPC. Requires Python 3.10+ and websockets >= 14."""

import argparse
from collections import deque
import itertools
import json
import time

from websockets.sync.client import connect


class NpcError(RuntimeError):
    def __init__(self, method, frame):
        self.code = frame['code']
        super().__init__(f"{method} [{self.code}] {frame['error']}")


class Npc:
    """One connection and at most one bound NPC. Use one instance per actor."""

    def __init__(self, port=25563):
        self.socket = connect(f'ws://127.0.0.1:{int(port)}/', compression=None,
                              open_timeout=5, close_timeout=2, max_size=4 * 1024 * 1024)
        self.events = deque(maxlen=256)
        self._ids = itertools.count(1)
        self._bound = False

    def __enter__(self):
        return self

    def __exit__(self, exc_type, exc, tb):
        try:
            if self._bound and exc_type is None:
                self.call('release', wait_seconds=2)
        finally:
            self.socket.close()

    def call(self, method, *, wait_seconds=15, **args):
        """Wait for the matching reply. Preserve interleaved events for the caller."""
        request_id = str(next(self._ids))
        request = json.dumps(dict(type='mineflayer', request_id=request_id, method=method, args=args),
                             allow_nan=False, ensure_ascii=False)
        if len(request.encode()) > 16384:
            raise ValueError('Request exceeds 16 KiB')
        self.socket.send(request)
        deadline = time.monotonic() + wait_seconds
        while True:
            remaining = deadline - time.monotonic()
            if remaining <= 0:
                raise TimeoutError(method)
            frame = json.loads(self.socket.recv(timeout=remaining))
            if frame.get('type') == 'mineflayer_event':
                self.events.append(frame)
                if frame['event'] in ('death', 'controlLost'):
                    self._bound = False
            elif frame.get('type') == 'mineflayer_result' and frame.get('request_id') == request_id:
                if not frame['ok']:
                    raise NpcError(method, frame)
                if method in ('bind', 'release'):
                    self._bound = method == 'bind'
                return frame['result']

    def list_npcs(self, *, script_id=None, page_size=256):
        """List ticking actors, optionally restricted to one saved Python assignment."""
        args = {'limit': page_size}
        if script_id is not None:
            args['scriptId'] = script_id
        actors = []
        while True:
            page = self.call('listNpcs', **args)
            actors.extend(page['items'])
            cursor = page.get('nextAfterUuid')
            if not cursor:
                return actors
            args['afterUuid'] = cursor

    def bind(self, uuid=None, *, name_id=None, script_id=None):
        """Choose one actor, not a profile. Assigned actors require a matching script_id."""
        if (uuid is None) == (name_id is None):
            raise ValueError('Specify exactly one of uuid or name_id')
        args = {'uuid': str(uuid)} if uuid is not None else {'nameId': name_id}
        if script_id is not None:
            args['scriptId'] = script_id
        return self.call('bind', **args)

    def subscribe(self, events):
        return self.call('subscribe', events=list(events))


def assignment_table(actors):
    """One row per actor, with saved assignments distinct from the live controller."""
    rows = [('Name ID', 'World JS', 'Inline JS', 'Python assigned', 'Python live', 'UUID', 'Display name')]
    for actor in sorted(actors, key=lambda a: (a['nameId'], a['uuid'])):
        name_id = actor['nameId'] or '(none)'
        if actor['nameIdAmbiguous']:
            name_id += ' (!)'
        controller = actor['activePythonScriptId']
        inline = ('on' if actor['jsEnabled'] else 'off') if actor['hasJsSource'] else '-'
        rows.append((name_id, actor['worldScriptId'] or '(all)', inline, actor['pythonScriptId'] or '-',
                     '-' if controller is None else controller or '(anonymous)', actor['uuid'],
                     ' '.join(actor['name'].splitlines())))
    widths = [max(map(len, column)) for column in zip(*rows)]
    return '\n'.join('  '.join(value.ljust(width) for value, width in zip(row, widths)).rstrip() for row in rows)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--port', type=int, default=25563)
    target = parser.add_mutually_exclusive_group()
    target.add_argument('--uuid', help='Bind by UUID. Without a target, list NPCs instead.')
    target.add_argument('--name-id', help='Bind by unique Name ID (not display name).')
    parser.add_argument('--script-id', help='Declare a Python script ID when binding, or filter the listing by assignment.')
    parser.add_argument('--table', action='store_true', help='Read-only assignment table. (!) means duplicate Name ID.')
    parser.add_argument('--walk-to', nargs=3, type=float, metavar=('X', 'Y', 'Z'))
    args = parser.parse_args()
    listing = args.uuid is None and args.name_id is None
    if args.walk_to and listing:
        parser.error('--walk-to requires --uuid or --name-id')
    if args.table and not listing:
        parser.error('--table is read-only; omit --uuid and --name-id')
    with Npc(args.port) as bot:
        if listing:
            result = {'items': bot.list_npcs(script_id=args.script_id)}
        else:
            result = bot.bind(args.uuid, name_id=args.name_id, script_id=args.script_id)
            if args.walk_to:
                bot.call('walkTo', point=args.walk_to, wait=True, timeoutTicks=400, wait_seconds=30)
                result = bot.call('state')
        print(assignment_table(result['items']) if args.table else json.dumps(result, indent=2, ensure_ascii=False))


if __name__ == '__main__':
    main()
