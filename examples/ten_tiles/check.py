"""Reject incomplete captures. Correlate decoded frames with live server ticks, not wall-time guesses."""
import csv
import json
import subprocess
import sys
from pathlib import Path


def records(folder):
    def read(name):
        with (folder / name).open(encoding='utf8') as f:
            return list(csv.DictReader(f))
    return read('world.csv'), read('frames.csv'), [json.loads(s) for s in (folder/'actions.jsonl').read_text().splitlines()]


def verify(folder):
    world, frames, actions = records(folder)
    assert (folder/'verified.txt').is_file() and (folder/'encoded.txt').is_file()
    assert all(int(r['tick']) == i for i, r in enumerate(world))
    assert world[0]['grass'] == '10' and world[0]['logsLeft'] == '2' and world[0]['placed'] == '0'
    assert world[0]['hand'] == 'air' and all(world[0][k]=='0' for k in ['oak','planks','bench','sticks','hoes'])
    assert sum(a['count'] for a in actions if a['event']=='pickup') == 2
    assert [(a['item'],a['count']) for a in actions if a['event']=='craft'] == [
        ('oak_planks',8), ('crafting_table',1), ('stick',4), ('wooden_hoe',1)]
    assert any(r['oak']=='2' for r in world) and any(r['planks']=='8' for r in world)
    assert any(r['bench']=='1' for r in world) and any(r['sticks']=='4' for r in world)
    assert any(r['hoes']=='1' and r['placed']=='1' for r in world)
    changes = [a for a in actions if a['event']=='tilled']
    assert len(changes) == len({tuple(a['block']) for a in changes}) == 10
    assert actions[-1]['event']=='verified' and world[-1]['mask']=='1023' and world[-1]['damage']=='10'
    mask=0
    for row in world:
        now=int(row['mask'])
        assert now.bit_count()==int(row['farmland'])==10-int(row['grass'])
        if now!=mask:
            i=now.bit_count(); action=changes[i-1]
            assert now & mask == mask and (mask ^ now).bit_count()==1
            dx,dy,dz=[a-b for a,b in zip(action['block'],actions[0]['origin'])]
            assert dy==-1 and (1 << ((dz-1)*5+dx-10))==now^mask
            assert row['hand']=='wooden_hoe' and int(row['damage'])==i==action['wear']
            assert abs(int(row['tick'])-action['tick'])<9
            mask=now
    probe = subprocess.check_output(['ffprobe','-v','error','-select_streams','v:0','-show_entries',
                                   'stream=width,height,nb_frames','-of','json',str(folder/'rush.mp4')])
    video=json.loads(probe)['streams'][0]
    assert int(video['nb_frames'])==len(frames) and all(int(f['frame'])==i for i,f in enumerate(frames))
    assert set(range(11)) == {int(world[int(f['tick'])]['farmland']) for f in frames}
    assert all(0<=int(b['tick'])-int(a['tick'])<12 for a,b in zip(frames,frames[1:]))
    print('PASS: empty start / 2 gathered logs / 4 recipes / placed table / 10 unique cells / 10 uses')
    print(video, 'ticks:',len(world))
    prev=''
    for i,f in enumerate(frames):
        r=world[int(f['tick'])]
        if r['shot']!=prev:
            print('%-12s tick %4s  frame %4d  time %5.2f' % (r['shot'],r['tick'],i,i/30))
            prev=r['shot']
    return world,frames,actions


if __name__=='__main__':
    verify(Path(sys.argv[1]))
