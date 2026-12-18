"""Finish a certified single take without reordering, speeding up or replacing gameplay frames."""
import argparse
import csv
import subprocess as sp
import sys
from functools import lru_cache
from pathlib import Path
from PIL import Image, ImageDraw, ImageFont

sys.path.insert(0, str(Path(__file__).resolve().parent))
from check import verify
from score import soundtrack

W,H=1600,900
CREAM='#fff8e5'
GOLD='#ffce79'
MINT='#a5e5bc'
INK=(12,35,31,230)


@lru_cache(None)
def font(face,size):
    return ImageFont.truetype(str(Path('C:/Windows/Fonts') / (face+'.ttf')),size)


def spaced(draw,x,y,text,size=17,spacing=2,fill=GOLD):
    f=font('segoeuib',size)
    for letter in text:
        draw.text((round(x),y),letter,anchor='ls',font=f,fill=fill)
        x+=f.getlength(letter)+spacing
    return x


def sprig(draw,x,y,k=1):
    # Paired grains along a leaning stem.
    def pt(u,v): return (x+round((u-.24*v)*k),y+round((v+.24*u)*k))
    draw.line([pt(0,24),pt(0,-21)],width=max(2,round(2*k)),fill=GOLD)
    for i in [-7,3,13]:
        for d in [-1,1]:
            draw.polygon([pt(0,i),pt(8*d,i-4),pt(11*d,i-13),pt(4*d,i-10)],fill=GOLD)
    draw.polygon([pt(0,-13),pt(-4,-22),pt(0,-30),pt(4,-22)],fill=GOLD)


@lru_cache(None)
def heading(closing):
    h=358 if not closing else 226
    a=Image.new('RGBA',(W,h)); d=ImageDraw.Draw(a)
    for y in range(h):
        d.line((0,y,W,y),fill=(7,25,24,round(231*(y/h)**1.16)))
    if not closing:
        sprig(d,90,106,.86)
        e=spaced(d,120,115,'VIOLET’S NPC',22,4)
        d.line((e+15,106,e+99,106),fill=GOLD,width=2)
        d.text((71,238),'Ten Tiles',font=font('georgia',128),fill=CREAM,anchor='ls',stroke_width=1,stroke_fill=CREAM)
        d.text((79,296),'One wooden hoe. Ten blocks of grass.',font=font('georgiai',34),fill=CREAM,anchor='ls')
    else:
        sprig(d,90,113,.88)
        spaced(d,121,120,'10 OF 10  /  FARMLAND',22,3)
        d.text((74,181),'Python  /  Hazel’s actions      ·      JavaScript  /  Camera',font=font('georgia',32),fill=CREAM,anchor='ls')
    return a


@lru_cache(None)
def ticket(kind,detail):
    size=32
    face=font('georgia',size)
    width=max(261,round(face.getlength(detail))+105,round(font('segoeuib',16).getlength(kind))+2*len(kind)+106)
    a=Image.new('RGBA',(width,94));d=ImageDraw.Draw(a)
    d.rounded_rectangle((0,0,width-1,93),12,fill=INK,outline=(254,235,188,86),width=1)
    sprig(d,33,49,.87)
    d.line((63,21,63,73),fill=(225,210,169,124))
    spaced(d,83,32,kind,16,2)
    d.text((81,72),detail,anchor='ls',font=face,fill=CREAM)
    return a


@lru_cache(None)
def counter(mask):
    a=Image.new('RGBA',(286,100));d=ImageDraw.Draw(a)
    d.rounded_rectangle((0,0,285,99),12,fill=INK,outline=(254,235,188,86),width=1)
    for n in range(10):
        x=21+(n%5)*25; y=26+(n//5)*26
        on=mask & (1<<n)
        d.rounded_rectangle((x,y,x+20,y+21),3,fill=GOLD if on else '#3d6051',outline='#ffdf9a' if on else '#749585')
        if on:
            for v in (7,14): d.line((x+v,y+4,x+v,y+17),fill='#b67639',width=2)
    spaced(d,167,34,'TILLED',16,2,MINT if mask==1023 else GOLD)
    d.text((164,76),str(mask.bit_count()).zfill(2),font=font('georgia',41),anchor='ls',fill=CREAM)
    d.text((219,76),'/ 10',font=font('georgia',24),anchor='ls',fill=CREAM)
    return a


def over(pic,layer,x,y,alpha=1):
    if alpha<.002: return
    m=layer.getchannel('A')
    if alpha<1: m=m.point(lambda c: round(c*alpha))
    pic.paste(layer,(x,y),m)


def main():
    cli=argparse.ArgumentParser(description=__doc__)
    cli.add_argument('folder',type=Path)
    cli.add_argument('movie',type=Path)
    opt=cli.parse_args()
    root=opt.folder
    world,frames,actions=verify(root)
    start=next(i for i,f in enumerate(frames) if world[int(f['tick'])]['shot']=='morning')
    stop=len(frames)-8
    rows=[world[int(frames[i-2]['tick'])] for i in range(start,stop)]  # client-side mesh delay
    n=len(rows)
    assert n>1500 and rows[-1]['mask']=='1023'
    # Retain the raw-to-final link for every frame and build captions from actual changes.
    with (root/'edit.csv').open('w',newline='') as log:
        writer=csv.writer(log);writer.writerow(['frame','source','time','tick','shot','damage','farmland','mask'])
        for i,r in enumerate(rows): writer.writerow([i,start+i,round(i/30,3),*[r[k] for k in ['tick','shot','damage','farmland','mask']]])
    def first(k,v): return next(i for i,r in enumerate(rows) if r[k]==str(v))
    def shot(name): return first('shot',name)
    captions=[(shot('portrait'),'HAZEL','Empty inventory'),(shot('approach'),'01   /   GATHER','Oak logs'),
              (first('logsLeft',1),'01   /   GATHER','1 of 2 cut'),(first('logsLeft',0),'01   /   GATHER','Collect drops'),
              (first('oak',2),'COLLECTED','2 oak logs'),(first('planks',8),'02   /   CRAFT','8 oak planks'),
              (first('bench',1),'CRAFTED','Crafting table'),(first('placed',1),'PLACED','Crafting table'),
              (first('sticks',4),'CRAFTED','4 sticks'),(shot('hoe'),'AT THE TABLE','2 planks + 2 sticks'),
              (first('hoes',1),'CRAFTED','Wooden hoe'),(shot('path'),'03   /   TILL','Two rows of five')]
    audio=root/'music.wav'
    soundtrack(audio,rows,actions)
    print('Finishing',n,'consecutive frames at 30 fps',flush=True)
    decode=['ffmpeg','-v','error','-i',str(root/'rush.mp4'),'-vf',
            f'trim=start_frame={start}:end_frame={stop},eq=brightness=0.019:contrast=1.045:saturation=1.08,colorbalance=rh=.032:gm=.01:bm=-.014',
            '-pix_fmt','rgb24','-f','rawvideo','-']
    encode=['ffmpeg','-v','error','-n','-f','rawvideo','-s',f'{W}x{H}','-framerate','30','-pix_fmt','rgb24','-i','-',
            '-i',str(audio),'-c:a','aac','-b:a','192k','-af','loudnorm=I=-17:TP=-1.5:LRA=9,aresample=48000',
            '-vf',f'fade=in:s=0:n=9,fade=out:s={n-18}:n=17,scale=out_color_matrix=bt709,format=yuv420p',
            '-colorspace','bt709','-color_primaries','bt709','-color_trc','bt709','-c:v','libx264','-crf','16','-preset','fast',
            '-movflags','+faststart','-metadata','title=Ten Tiles | Violet’s NPC','-metadata','comment=Single live capture. Actor: Python / Camera: JavaScript. Score and counters added in post.',str(opt.movie)]
    field=shot('first'); close=shot('finish'); smile=shot('smile'); intro=shot('portrait')
    with sp.Popen(decode,stdout=sp.PIPE) as src, sp.Popen(encode,stdin=sp.PIPE) as dest:
        try:
            for i,row in enumerate(rows):
                frame=src.stdout.read(W*H*3)
                if len(frame)!=W*H*3: raise ValueError('Truncated capture')
                pic=Image.frombytes('RGB',(W,H),frame)
                if i<intro:
                    a=min(1,i/13,(intro-i)/9)
                    over(pic,heading(False),0,H-heading(False).height+round(12*(1-a)),a)
                elif i<field:
                    k,kind,title=next(c for c in reversed(captions) if c[0]<=i)
                    flag=ticket(kind,title)
                    # Let the close-ups and the table stay in full view.
                    over(pic,flag,48,43,min(1,(i-intro)/7,(field-i)/7))
                elif i<smile:
                    over(pic,counter(int(row['mask'])),W-334,43,min(1,(i-field)/5,(smile-i)/7))
                elif i>=close:
                    over(pic,heading(True),0,H-heading(True).height,min(1,(i-close)/12))
                dest.stdin.write(pic.tobytes())
        finally:
            dest.stdin.close();src.stdout.close()
        if src.wait() or dest.wait(): raise RuntimeError('Video processing failed')
    print('Finished',opt.movie)


if __name__=='__main__':
    main()
