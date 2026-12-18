"""Run a fresh isolated recording, no mouse, keystrokes or screen capture required."""
import argparse
import re
import socket
import subprocess
import time
from pathlib import Path
from farm import Npc, farm

here = Path(__file__).resolve().parent
project = here.parents[1]
parser = argparse.ArgumentParser(description=__doc__)
parser.add_argument('take', help='Fresh lowercase take ID, for example orchard01')
parser.add_argument('--original-cast', action='store_true', help='Use the local rigged model and animation library')
args = parser.parse_args()
take = args.take
if not re.fullmatch('[a-z][a-z0-9]{1,20}', take):
    raise ValueError('Use a new lowercase take ID')
out = project / 'build' / 'takes' / take
if out.exists():
    raise FileExistsError(out)
with socket.socket() as s:
    s.bind(('127.0.0.1', 0))
    port = s.getsockname()[1]
cmd = [str(project / 'gradlew.bat'), '--offline', '--console=plain', '-I', str(here / 'shoot.gradle'),
       '-Ptake=' + take, '-PoriginalCast=' + str(args.original_cast).lower(), f'-Dglbrender.npc.port={port}', 'runClient']
with subprocess.Popen(cmd, cwd=project) as game:
    try:
        until = time.monotonic() + 155
        while time.monotonic() < until and game.poll() is None:
            try:
                client = Npc(port)
                break
            except ConnectionRefusedError:
                time.sleep(.25)
        else:
            raise RuntimeError('Game did not start')
        with client:
            while time.monotonic() < until:
                eligible = client.list_npcs(script_id='farm')
                if len(eligible) == 1 and eligible[0]['nameId'] == 'hazel' and eligible[0]['available']:
                    break
                time.sleep(.2)
            else:
                raise RuntimeError('Hazel was not ready')
            with (out / 'actions.jsonl').open('x', encoding='utf8') as journal:
                farm(client, journal)
        if game.wait(timeout=60):
            raise RuntimeError('Client failed to certify its take')
    except BaseException:
        if out.is_dir() and game.poll() is None:
            (out / 'abort').touch()
        raise
