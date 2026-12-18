"""Original plucked-string miniature and Foley for Ten Tiles. No desktop audio or sample packs."""
import math
import wave
import numpy as np
from scipy.signal import butter, sosfilt


def soundtrack(path, rows, actions):
    rate = 48000
    duration = len(rows)/30
    rng = np.random.default_rng(231)
    mix = np.zeros((len(rows)*1600, 2), dtype=np.float32)

    def put(start, samples, level, pan=0):
        k = max(0, round(start*rate))
        n = min(len(samples),len(mix)-k)
        if n > 0:
            mix[k:k+n,0] += samples[:n]*level*math.sqrt(1-pan)
            mix[k:k+n,1] += samples[:n]*level*math.sqrt(1+pan)

    def time(d):
        return np.arange(round(rate*d))/rate

    def noise(t, lo, hi):
        a = sosfilt(butter(2,[lo, hi],fs=rate,btype='band',output='sos'),rng.standard_normal(len(t)))
        return a/(np.std(a)+1e-8)

    def pluck(start, note, amp, length, pan, bright=False):
        f = 440*2**((note-69)/12)
        t = time(length)
        p = 2*np.pi*f*(t+.000023*np.sin(30*t))
        a = (1-np.exp(-500*t))*np.minimum(1,(length-t)*15)
        tone = np.sin(p)+.14*np.sin(1.002*p+.1)
        tone += (.22*np.sin(2.001*p)+.12*np.sin(3.002*p))*np.exp(-4*t)
        if bright:
            tone += .22*np.sin(p*4.01)*np.exp(-12*t)+.09*np.sin(6.12*p)*np.exp(-18*t)
        tone *= a*np.exp(-(2.45 if bright else 3.5)*t)
        put(start,tone,amp,pan)
        put(start+.143,tone,amp*.095,-pan)
        put(start+.277,tone,amp*.047,pan)

    # Each phrase changes the voicing, not just the bass. Last line resolves over the pullback.
    changes = [(38,57,62,66,76),(45,57,61,64,71),(47,59,62,66,73),(43,55,59,62,69),
               (38,54,57,62,69),(42,57,61,64,69),(43,55,59,62,71),(45,57,62,64,73),
               (47,54,59,62,66),(43,55,59,62,69),(38,57,62,66,69),(45,57,61,64,71),
               (40,55,59,64,71),(43,59,62,66,74),(38,57,62,66,76),(45,57,61,64,73),
               (43,55,59,62,71),(45,57,61,64,69),(42,54,57,61,69),(47,54,59,62,66),
               (40,55,59,64,71),(45,57,62,64,73),(38,54,57,62,69),(38,57,62,66,76)]
    tune = [[(0,74),(3,76),(4,78),(6,81)],[(0,76),(4,73)],[(2,71),(4,74),(7,73)],[(0,71),(4,69)],
            [(1,69),(3,74),(6,78)],[(0,76),(5,73)],[(0,71),(4,74),(6,78)],[(2,76),(5,73)],
            [(0,74),(3,73),(4,71)],[(2,67),(4,69),(5,71)],[(0,69),(2,66),(5,74)],[(0,73),(4,69)],
            [(1,71),(3,74),(4,76)],[(1,78),(4,79),(6,78)],[(0,76),(2,74),(5,69)],[(0,73),(3,76)],
            [(0,79),(3,78),(4,74)],[(0,76),(4,73),(7,69)],[(0,66),(4,69),(6,73)],[(0,74),(4,71)],
            [(0,71),(4,76),(6,79)],[(0,76),(3,73),(4,69)],[(0,74),(3,76),(4,78),(6,81)],[(0,74)]]
    beat=(duration-.35)/96
    for b,chord in enumerate(changes):
        s=.12+4*b*beat
        pluck(s,chord[0],.119,1.6,0)
        pattern = (1,2,3,2,4,3,2,3) if b%2==0 else (1,3,2,4,3,2,1,2)
        if b==23: pattern=(1,2,3,4)
        for j,idx in enumerate(pattern):
            if b<4 and j in (2,5): continue
            at=s+j*beat*(.17 if b==23 else .5)+.012*(j%2)+rng.uniform(0,.007)
            pluck(at,chord[idx],.052 if j%2 else .066,1.03,-.34 if idx%2 else .28)
        for j,n in tune[b]:
            pluck(s+j*beat/2+.022,n,.068,1.8,.15,True)
        if 3<b<22:
            for j in [1,3]:
                t=time(.13)
                put(s+j*beat,noise(t,4100,9700)*np.sin(np.pi*t/.13)**2,.006,-.35)
    for pan in [-.65,.65]:
        t=time(duration)
        put(0,noise(t,290,1800)*(.6+.2*np.sin(1.3*t+pan)+.16*np.sin(.49*t)),.0045,pan)
    for s in (.51,2.8,5.5,15.1,31.4,44.15,duration-4.2):
        pan=rng.uniform(-.68,.68)
        for j in range(3):
            t=time(.14); freq=2310+140*j+rng.uniform(-200,150)
            put(s+j*.154,np.sin(np.pi*t/.14)**2*np.sin(2*np.pi*(freq*t+2800*t*t+5*np.sin(37*t))),.013,pan)

    def knock(s, freq, amp):
        t=time(.17)
        y=np.sin(2*np.pi*freq*t)+.42*np.sin(5.31*np.pi*freq*t)+.23*noise(t,600,2600)
        put(s,y*np.exp(-29*t)*(1-np.exp(-1700*t)),amp,-.1)

    def scrape(s, amp):
        t=time(.29)
        y=noise(t,180,950)+.55*noise(t,2500,6300)
        put(s,y*(1-np.exp(-550*t))*np.exp(-12*t)*(.8+.2*np.cos(t*257)),amp,.18)

    # Time the effects to observed changes, not to the musical grid.
    stride=0
    for i,(prev,row) in enumerate(zip(rows,rows[1:]),1):
        s=i/30
        stride+=math.hypot(float(row['x'])-float(prev['x']),float(row['z'])-float(prev['z']))
        if stride>.74:
            stride-=.74
            knock(s,104+rng.integers(0,32),.058); scrape(s,.019)
        if prev['logsLeft']!=row['logsLeft']:
            for j in range(12): knock(s-2.94+j*.25,182+rng.integers(-20,17),.082)
            scrape(s,.099); knock(s,129,.156); knock(s+.098,201,.061)
        if prev['placed']!=row['placed']:
            knock(s,92,.16); knock(s+.043,184,.11)
        if prev['mask']!=row['mask']:
            n=int(row['farmland'])
            scrape(s,.085); scrape(s+.088,.034); knock(s,102,.12)
            pluck(s+.07,[74,76,78,81,83,81,78,76,73,86][n-1],.051,.72,.18,True)
    for action in actions:
        if action['event'] not in ('craft','pickup'): continue
        s=next(i/30 for i,r in enumerate(rows) if int(r['tick'])>=action['tick'])
        knock(s,407,.075)
        for j,n in enumerate([74,81,86] if action.get('item')=='wooden_hoe' else [69,76]):
            pluck(s+.078*j,n,.081,.65,-.12,True)
    mix[:12000]*=np.linspace(0,1,12000)[:,None]
    mix[-43200:]*=np.linspace(1,0,43200)[:,None]
    mix=np.tanh(1.7*mix)
    with wave.open(str(path),'wb') as w:
        w.setparams((2,2,rate,0,'NONE','not compressed'))
        w.writeframes((mix*30000).astype('<i2').tobytes())
