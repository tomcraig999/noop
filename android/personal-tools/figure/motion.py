import json, math, subprocess
from PIL import Image
TORSO=110.0; NECK=14.0; HEAD_R=19.0; UARM=62.0; FARM=56.0; THIGH=92.0; SHIN=90.0; FOOT=26.0; SH_HALF=38.0; HIP_HALF=20.0
MAIN="#FF6B3D"; ALSO="#8A4A38"; OFF="#474E5A"; BASE="#2C313A"
def lerp(a,b,t): return a+(b-a)*t
def lerpv(a,b,t):
    if isinstance(a,list): return [lerp(x,y,t) for x,y in zip(a,b)]
    return lerp(a,b,t)
def pose(m,p):
    ks=m['keys']
    for a,b in zip(ks,ks[1:]):
        if p<=b['t'] or b is ks[-1]:
            t=0 if b['t']==a['t'] else max(0,min(1,(p-a['t'])/(b['t']-a['t'])))
            return {k:lerpv(a[k],b[k],t) for k in a if k!='t'}
def polar(o,ang,l): r=math.radians(ang); return (o[0]+l*math.cos(r),o[1]+l*math.sin(r))
def ik(a,c,l1,l2,hint):
    dx,dy=c[0]-a[0],c[1]-a[1]; d=math.hypot(dx,dy) or 1e-6
    d2=min(d,l1+l2-1e-3); ux,uy=dx/d,dy/d
    x=(l1*l1-l2*l2+d2*d2)/(2*d2); h=math.sqrt(max(0,l1*l1-x*x))
    px,py=-uy,ux
    c1=(a[0]+ux*x+px*h,a[1]+uy*x+py*h); c2=(a[0]+ux*x-px*h,a[1]+uy*x-py*h)
    s1=(c1[0]-a[0])*hint[0]+(c1[1]-a[1])*hint[1]; s2=(c2[0]-a[0])*hint[0]+(c2[1]-a[1])*hint[1]
    j=c1 if s1>=s2 else c2
    end=c if d<=l1+l2 else (a[0]+ux*(l1+l2),a[1]+uy*(l1+l2))
    return j,end
def solve(m,p):
    q=pose(m,p); hip=tuple(q['hip']); neck=polar(hip,q['spine'],TORSO); head=polar(hip,q['spine'],TORSO+NECK+HEAD_R)
    limbs=[]
    front=m['view']=='front'
    sides=[('L',-1),('R',1)] if front else [('',0)]
    out={'hip':hip,'neck':neck,'head':head,'arms':[],'legs':[],'turn':q.get('turn',0.0)}
    for s,sign in sides:
        sh=(neck[0]+sign*SH_HALF,neck[1]+4) if front else neck
        hp=(hip[0]+sign*HIP_HALF,hip[1]) if front else hip
        if 'elbowAt'+s in q:
            el=tuple(q['elbowAt'+s]); wr=tuple(q['hand'+s])
        elif 'hand'+s in q:
            el,wr=ik(sh,q['hand'+s],UARM,FARM,q.get('elbow'+s,[sign or -1,0]))
        else:
            u,f=q['arm'+s]; el=polar(sh,u,UARM); wr=polar(el,f,FARM)
        if 'ankle2' in q and not front:
            kn2,an2=ik(hp,q['ankle2'],THIGH,SHIN,q.get('knee2',[1,0]))
            out['legs'].append(('2',hp,kn2,an2,polar(an2,q.get('foot2',0),FOOT)))
        kn,an=ik(hp,q['ankle'+s],THIGH,SHIN,[sign,0] if front else [1,0])
        toe=polar(an,q.get('foot',0 if not front else 90),FOOT if not front else 8)
        out['arms'].append((s,sh,el,wr)); out['legs'].append((s,hp,kn,an,toe))
    return out
def colour(names,main,also): return MAIN if any(n in main for n in names) else ALSO if any(n in also for n in names) else OFF
def svg(m,p,main,also,trail=None):
    j=solve(m,p); b=m['box']; o=[]
    L=lambda a,c,w,col: o.append(f'<line x1="{a[0]:.1f}" y1="{a[1]:.1f}" x2="{c[0]:.1f}" y2="{c[1]:.1f}" stroke="{col}" stroke-width="{w}" stroke-linecap="round"/>')
    C=lambda c,r,col: o.append(f'<circle cx="{c[0]:.1f}" cy="{c[1]:.1f}" r="{r}" fill="{col}"/>')
    def inner(a,c,w,col): L((lerp(a[0],c[0],.2),lerp(a[1],c[1],.2)),(lerp(a[0],c[0],.8),lerp(a[1],c[1],.8)),w,col)
    o.append(f'<line x1="{b[0]}" y1="402" x2="{b[2]}" y2="402" stroke="#3A404B" stroke-width="2"/>')
    if 'wall' in m: o.append(f'<line x1="{m["wall"]}" y1="{b[1]}" x2="{m["wall"]}" y2="402" stroke="#3A404B" stroke-width="4"/>')
    if trail: o.append('<polyline fill="none" stroke="#7C8492" stroke-width="1.8" stroke-dasharray="2 5" stroke-linecap="round" points="'+" ".join(f"{x:.1f},{y:.1f}" for x,y in trail)+'"/>')
    front=m['view']=='front'
    for s,hp,kn,an,toe in j['legs']:
        L(hp,kn,30,BASE); L(kn,an,22,BASE); L(an,toe,13,BASE)
        inner(hp,kn,17,colour(['Quads','Hamstrings'],main,also)); inner(kn,an,11,colour(['Calves'],main,also))
    tw=62 if front else 40
    L(j['hip'],j['neck'],tw,BASE)
    if front: L((j['neck'][0]-SH_HALF+8,j['neck'][1]+6),(j['neck'][0]+SH_HALF-8,j['neck'][1]+6),26,BASE)
    inner(j['hip'],j['neck'],tw-18,colour(['Abs','Lower back','Chest','Lats','Upper back','Traps'],main,also))
    for s,hp,kn,an,toe in j['legs']: C(hp,15 if not front else 12,colour(['Glutes'],main,also))
    C(j['head'],HEAD_R,BASE)
    for s,sh,el,wr in j['arms']:
        L(sh,el,20,BASE); L(el,wr,16,BASE)
        inner(sh,el,11,colour(['Biceps','Triceps'],main,also)); inner(el,wr,8,colour(['Forearms'],main,also))
        C(sh,13,colour(['Shoulders'],main,also))
        carries=(not front) or s=='R'
        if carries and m['implement']!='none':
            d=math.atan2(wr[1]-el[1],wr[0]-el[0])
            if m['implement']=='kettlebell':
                if front: c=(wr[0]+11,wr[1]+lerp(10,15,j['turn']))
                else: c=(wr[0]+math.cos(d)*17,wr[1]+math.sin(d)*17)
                C(c,12,"#8B93A1"); C((c[0]-3,c[1]-3),4,"#AEB5C0")
            elif m['implement']=='barbell':
                o.append(f'<circle cx="{wr[0]:.1f}" cy="{wr[1]:.1f}" r="{m.get('plate',36)}" fill="none" stroke="#8B93A1" stroke-width="5"/>'); C(wr,5,"#AEB5C0")
            else:
                o.append(f'<rect x="{wr[0]-13:.1f}" y="{wr[1]-6:.1f}" width="26" height="12" rx="4" fill="#8B93A1"/>')
        hw=lerp(3.2,7,j['turn']) if front and s=='R' else 6
        o.append(f'<ellipse cx="{wr[0]:.1f}" cy="{wr[1]:.1f}" rx="{hw:.1f}" ry="7.5" fill="#E9C3A4"/>')
    return f'<svg xmlns="http://www.w3.org/2000/svg" viewBox="{b[0]} {b[1]} {b[2]-b[0]} {b[3]-b[1]}">'+"".join(o)+'</svg>'
def trail(m):
    pts=[]
    for i in range(41):
        j=solve(m,i/40); a=j['arms'][-1]; pts.append(a[3])
    return pts if math.dist(pts[0],pts[-1])>20 else None
if __name__=='__main__':
    lib={e['id']:e for e in json.load(open('/home/claude/noop/android/app/src/main/assets/strength/exercises.json'))['exercises']}
    ms=json.load(open('motions.json'))['motions']
    rows=[]
    for m in ms[5:]:
        e=lib.get(m['ids'][0],{'muscles':['Quads'],'alsoWorks':['Glutes','Calves']}); tr=trail(m); ims=[]
        for k,p in enumerate((0,0.18,0.4,0.7,1.0)):
            open('mo/f.svg','w').write(svg(m,p,e['muscles'],e['alsoWorks'],tr))
            subprocess.run(['rsvg-convert','-h','300','-b','#181B21','-o','mo/f.png','mo/f.svg'],check=True)
            ims.append(Image.open('mo/f.png').convert('RGB'))
        row=Image.new('RGB',(sum(i.width for i in ims)+40,300),'#000'); x=0
        for i in ims: row.paste(i,(x,0)); x+=i.width+10
        rows.append(row); print(m['id'],e['muscles'],e['alsoWorks'])
    sheet=Image.new('RGB',(max(r.width for r in rows),sum(r.height for r in rows)+10*len(rows)),'#000'); y=0
    for r in rows: sheet.paste(r,(0,y)); y+=r.height+10
    sheet.save('mo/sheet.png'); print(sheet.size)
