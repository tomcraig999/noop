"""The human figure as a list of drawing primitives. This file is the reference the Kotlin port is checked against."""
import math
# prims: ('under',pts,k,width) ('muscle',pts,k,state,ax,ay,fibres) ('skin',pts,k,lx,ly,cx,cy,r,softs)
#        ('ink',path,width,alpha) ('patch',path,kind) ('dot',x,y,r,kind)
# path = [x0,y0,[c1x,c1y,c2x,c2y,x,y],...]
OFF,ALSO,MAIN=0,1,2
def state(names,main,also):
    return MAIN if any(n in main for n in names) else ALSO if any(n in also for n in names) else OFF
def frame(a,b):
    dx,dy=b[0]-a[0],b[1]-a[1]; L=math.hypot(dx,dy) or 1.0; d=(dx/L,dy/L); f=(d[1],-d[0])
    return (lambda u,v:(a[0]+d[0]*u*L+f[0]*v,a[1]+d[1]*u*L+f[1]*v)), f
SIDE={
 'thigh':[(('Glutes',),[(-.2,-6),(-.14,-26),(.1,-32),(.32,-23),(.26,-8),(.05,-1)]),
          (('Hamstrings',),[(.2,-6),(.34,-21),(.62,-18),(.9,-10),(.98,-3),(.55,-1)]),
          (('Quads',),[(0,3),(.16,19),(.48,22),(.82,14),(.98,8),(.96,0),(.5,1)])],
 'shin':[(('Calves',),[(.03,-3),(.18,-18),(.42,-17),(.75,-7),(.97,-5),(.9,0),(.4,0)]),
         (('Shins',),[(.04,1),(.2,9),(.6,7),(.96,5),(.95,0),(.4,0)])],
 'torso':[(('Traps',),[(-.1,-3),(-.02,-15),(.14,-19),(.15,-4)]),
          (('Lats','Upper back'),[(.15,-4),(.2,-24),(.44,-23),(.63,-14),(.6,-2),(.3,-1)]),
          (('Lower back',),[(.63,-3),(.66,-17),(.86,-19),(1.0,-12),(.97,-2)]),
          (('Obliques',),[(.44,-1),(.5,8),(.8,9),(.97,5),(.97,-1),(.7,-2)]),
          (('Chest',),[(.04,2),(.12,24),(.28,29),(.43,22),(.41,5),(.2,1)]),
          (('Abs',),[(.45,9),(.47,22),(.7,23),(.93,18),(.99,8),(.7,9)])],
 'upper':[(('Triceps',),[(.3,-2),(.5,-12),(.8,-9),(.98,-4),(.9,0)]),
          (('Biceps',),[(.34,1),(.5,12),(.8,10),(.98,5),(.9,0)]),
          (('Shoulders',),[(-.12,0),(-.06,14),(.2,15),(.44,5),(.4,-7),(.15,-15),(-.1,-11)])],
 'fore':[(('Forearms',),[(0,7),(.25,11),(.7,7),(1,4.5),(1,-4.5),(.7,-6),(.25,-10),(0,-7)])],
 # seen from the front: +v is the outside of the limb
 'thighF':[(('Adductors',),[(.03,-9),(.2,-17),(.5,-14),(.75,-8),(.6,-9),(.3,-10)]),
           (('Quads',),[(.04,-1),(.15,4),(.5,4),(.9,2),(.92,-5),(.5,-8),(.15,-7)]),
           (('Quads',),[(.02,6),(.15,17),(.5,18),(.85,12),(.95,7),(.9,4),(.5,6)])],
 'shinF':[(('Shins',),[(.03,0),(.2,-8),(.5,-8),(.95,-4),(.95,-1),(.5,0)]),
          (('Calves',),[(.03,2),(.2,11),(.5,10),(.95,4),(.95,1),(.5,2)])],
}
def bone(out,a,b,name,main,also,flip=1.0,dim=False):
    T,f=frame(a,b)
    shapes=[]
    for names,pts in SIDE[name]:
        st=state(names,main,also)
        if dim and st==MAIN: st=ALSO
        shapes.append(([T(u,v*flip) for u,v in pts],st))
    for pts,_ in shapes: out.append(('under',pts,6.0,7.0))
    for pts,st in shapes: out.append(('muscle',pts,6.0,st,f[0],f[1],True))
def line(p0,*segs): return [p0[0],p0[1]]+[[c1[0],c1[1],c2[0],c2[1],e[0],e[1]] for c1,c2,e in segs]

def side_head(out,neck,head):
    nx,ny=neck; hx,hy=head
    ux,uy=hx-nx,hy-ny; L=math.hypot(ux,uy) or 1.0; ux/=L; uy/=L; fx,fy=-uy,ux
    H=lambda a,b:(hx+fx*a+ux*b,hy+fy*a+uy*b)
    N=lambda a,b:(nx+fx*a+ux*b,ny+fy*a+uy*b)
    neckp=[H(-13,-9),H(4,-15),N(10,1),N(-12,2)]
    out.append(('under',neckp,6.0,4.0)); out.append(('muscle',neckp,6.0,OFF,fx,fy,True))
    out.append(('muscle',[H(-7,-7),H(-2,-9),N(9,3),N(4,1)],6.0,OFF,fx,fy,True))
    prof=[H(a,b) for a,b in ((-12,-14),(-18,-4),(-17.5,8),(-10,18),(1,21.5),(10.5,18),(15.5,11),(17.6,5.5),(16.6,2.6),(19.5,-1),(22.6,-4),(21,-5.6),(18.2,-6),(19.3,-8.4),(17.6,-9.8),(18.8,-12),(16.8,-14.2),(17.4,-17.6),(14,-20.5),(8,-19.5),(2,-15.5),(-4,-13))]
    out.append(('under',prof,9.0,4.0))
    softs=[H(13,3.2)+(5.0,.55),H(8,-6)+(8.0,.22),H(6,-19)+(9.0,.4),H(15,-13.5)+(3.0,.3),H(-16,-8)+(10.0,.3)]
    l=H(4,8); c0=H(0,2)
    out.append(('skin',prof,9.0,l[0],l[1],c0[0],c0[1],27.0,softs))
    out.append(('ink',line(H(9.5,6.2),(H(12,7.6),H(15,7.4),H(17,6))),1.7,.85))
    out.append(('patch',line(H(10.8,3.4),(H(12.5,5.2),H(14.6,4.8),H(15.6,3.4)),(H(14,2.4),H(12.4,2.4),H(10.8,3.4))),'eye'))
    i=H(14,3.6); out.append(('dot',i[0],i[1],1.15,'iris'))
    out.append(('ink',line(H(10.6,3.5),(H(12.5,5.4),H(14.8,5),H(15.8,3.5))),1.0,.85))
    out.append(('ink',line(H(18.4,-3.2),(H(17,-3.4),H(16.6,-5),H(18,-5.6))),.9,.7))
    out.append(('ink',line(H(17.6,-9.8),(H(16,-9.4),H(14.5,-9.7),H(13.4,-10.3))),1.0,.85))
    out.append(('ink',line(H(-2.5,-7.5),(H(-1,-13),H(5,-17),H(12,-19.5))),.9,.45))
    out.append(('ink',line(H(9,-1),(H(8,-5),H(9,-9),H(11,-12))),.8,.3))
    ear=[H(a,b) for a,b in ((-5.5,3.5),(-2.5,5),(-.2,3),(-.6,-2),(-2.4,-6.5),(-4.6,-5.5),(-5.4,-1))]
    out.append(('muscle',ear,6.0,OFF,fx,fy,False))
    out.append(('ink',line(H(-4,2.4),(H(-1.6,3.2),H(-1.6,-1.5),H(-3.4,-3.6))),.7,.6))

def side(j,main,also):
    """j: hip, neck, head, legs [(hip,knee,ankle,toe)...] back to front, arm (shoulder,elbow,wrist)."""
    out=[]
    def leg(l,dim):
        hp,kn,an,toe=l
        bone(out,hp,kn,'thigh',main,also,1.0,dim); bone(out,kn,an,'shin',main,also,1.0,dim)
        out.append(('dot',kn[0],kn[1],8.5,'joint'))
        dx,dy=toe[0]-an[0],toe[1]-an[1]; L=math.hypot(dx,dy) or 1.0; d=(dx/L,dy/L); n=(-d[1],d[0])
        foot=[(an[0]-d[0]*11+n[0]*9,an[1]-d[1]*11+n[1]*9),(an[0]-d[0]*8-n[0]*6,an[1]-d[1]*8-n[1]*6),(an[0]+d[0]*8-n[0]*7,an[1]+d[1]*8-n[1]*7),(toe[0]+d[0]*5+n[0]*2,toe[1]+d[1]*5+n[1]*2),(toe[0]+d[0]*5+n[0]*9,toe[1]+d[1]*5+n[1]*9)]
        out.append(('under',foot,6.0,4.0)); out.append(('muscle',foot,6.0,OFF,0.0,1.0,False))
    legs=j['legs']
    if len(legs)>1: leg(legs[0],True)
    T,f=frame(j['neck'],j['hip'])
    torso=[([T(u,v) for u,v in pts],state(n,main,also)) for n,pts in SIDE['torso']]
    for pts,_ in torso: out.append(('under',pts,6.0,7.0))
    side_head(out,j['neck'],j['head'])
    for pts,st in torso: out.append(('muscle',pts,6.0,st,f[0],f[1],True))
    leg(legs[-1],False)
    s,e,w=j['arm']
    bone(out,s,e,'upper',main,also); bone(out,e,w,'fore',main,also)
    out.append(('dot',w[0],w[1],7.0,'hand'))
    return out

# ── standing, front and back ──
def mir(pts): return [(200-x,y) for x,y in pts]
def legx(pts): return [(x+(y-186)*0.11,y) for x,y in pts]
def armx(pts): return [(x+(y-75)*0.07,y) for x,y in pts]
TORSO_F=[
 (('Neck',),[(101,51),(108,49),(111,63),(103,73)],1,0),
 (('Traps',),[(109,56),(122,66),(139,70),(122,76),(105,75)],0,1),
 (('Chest',),[(101,78),(120,75),(138,84),(145,99),(133,113),(112,116),(101,112)],0,1),
 (('Obliques',),[(117,118),(131,115),(132,123),(118,127)],0,1),
 (('Obliques',),[(118,129),(132,126),(131,134),(118,138)],0,1),
 (('Obliques',),[(118,140),(130,137),(129,146),(118,149)],0,1),
 (('Obliques',),[(116,151),(129,149),(128,172),(118,186)],1,0),
 (('Abs',),[(101,118),(114,119),(114,130),(101,130)],0,1),
 (('Abs',),[(101,133),(114,133),(114,145),(101,145)],0,1),
 (('Abs',),[(101,148),(114,148),(113,161),(101,161)],0,1),
 (('Abs',),[(101,164),(113,164),(108,186),(101,192)],0,1),
 (('Hips',),[(110,190),(120,186),(130,176),(131,190),(120,198)],0,1),
]
LIMBS_F=[
 (('Shoulders',),[(138,69),(153,73),(161,88),(158,107),(149,103),(140,88)],1,0),
 (('Biceps',),armx([(146,103),(156,106),(160,128),(156,146),(148,146),(144,126)]),1,0),
 (('Forearms',),armx([(147,148),(159,148),(164,170),(160,196),(153,198),(148,173)]),1,0),
 (('Adductors',),legx([(100,198),(110,201),(110,250),(104,264)]),1,0),
 (('Quads',),legx([(112,202),(122,199),(126,240),(122,278),(115,270),(111,236)]),1,0),
 (('Quads',),legx([(124,196),(136,196),(140,240),(134,279),(126,281),(128,236)]),1,0),
 (('Quads',),legx([(106,262),(113,268),(115,284),(108,285),(104,274)]),1,0),
 (('Shins',),legx([(104,306),(113,304),(114,350),(112,385),(106,385),(102,340)]),1,0),
 (('Calves',),legx([(116,304),(129,311),(130,350),(122,385),(116,385),(116,340)]),1,0),
]
BACK=[
 (('Neck',),[(101,50),(108,50),(110,62),(101,66)],1,0),
 (('Traps',),[(101,58),(110,61),(126,68),(139,71),(124,80),(111,96),(101,114)],1,0),
 (('Shoulders',),[(138,69),(153,73),(161,88),(158,107),(149,103),(140,88)],1,0),
 (('Upper back',),[(113,98),(126,83),(138,85),(142,100),(128,109)],0,1),
 (('Lats',),[(103,118),(113,102),(128,112),(143,104),(139,130),(127,158),(106,170)],1,0),
 (('Lower back',),[(101,174),(112,171),(126,162),(128,180),(116,190),(101,194)],0,1),
 (('Triceps',),armx([(146,103),(156,106),(160,128),(156,146),(148,146),(144,126)]),1,0),
 (('Forearms',),armx([(147,148),(159,148),(164,170),(160,196),(153,198),(148,173)]),1,0),
 (('Glutes',),[(101,197),(118,192),(134,198),(138,216),(130,233),(112,238),(101,230)],0,1),
 (('Hamstrings',),legx([(104,243),(114,241),(118,262),(116,286),(109,286),(105,264)]),1,0),
 (('Hamstrings',),legx([(119,241),(132,238),(137,258),(133,285),(123,286),(122,262)]),1,0),
 (('Calves',),legx([(104,301),(115,299),(117,326),(114,353),(107,353),(103,326)]),1,0),
 (('Calves',),legx([(118,299),(130,301),(132,326),(126,353),(119,353),(118,326)]),1,0),
 (('Heel',),legx([(108,357),(124,357),(121,387),(111,387)]),1,0),
]
HEAD=[(100,10.5),(108.5,12.5),(114.5,19),(116.6,29),(116,38),(113.6,47),(108.5,55),(103.5,59.3),(100,60),(96.5,59.3),(91.5,55),(86.4,47),(84,38),(83.4,29),(85.5,19),(91.5,12.5)]
HANDS=armx([(152,201),(161,200),(165,214),(160,227),(153,222)])
KNEE=legx([(108,287),(122,284),(125,294),(121,303),(110,303),(105,294)])
FOOT=legx([(100,388),(120,388),(127,400),(112,404),(98,402)])
BODY=[(100,74),(138,78),(134,170),(128,194),(100,204),(72,194),(66,170),(62,78)]
def head_front(out,dx,dy,face=True):
    P=lambda x,y:(x+dx,y+dy)
    head=[P(x,y) for x,y in HEAD]
    for sg in (-1.0,1.0):
        ear=[P(100+sg*a,b) for a,b in ((16.4,31),(19,31.5),(19.4,37),(17.6,43),(16,41))]
        out.append(('under',ear,6.0,3.0)); out.append(('muscle',ear,6.0,OFF,1.0,0.0,False))
    out.append(('under',head,6.0,5.0))
    softs=[]
    if face:
        for sg in (-1.0,1.0):
            softs+=[P(100+sg*7,33.6)+(5.2,.5),P(100+sg*12.5,45)+(6.5,.3),P(100+sg*3.2,45.4)+(2.6,.35)]
        softs+=[P(100,54.6)+(4.0,.3)]
    softs+=[P(100,64)+(9.0,.5)]
    l=P(100,24) if face else P(100,30); c0=P(100,32)
    out.append(('skin',head,7.0,l[0],l[1],c0[0],c0[1],31.0,softs))
    if not face:
        out.append(('ink',line(P(100,14),(P(100,26),P(100,40),P(100,56))),.8,.25))
        return
    for sg in (-1.0,1.0):
        X=lambda v,y:P(100+sg*v,y)
        out.append(('ink',line(X(3.2,30.6),(X(6,28.9),X(10.5,28.7),X(13,31))),1.8,.85))
        out.append(('patch',line(X(3.8,34),(X(6,31.9),X(9.4,31.9),X(11.2,33.8)),(X(9.2,35.5),X(6,35.6),X(3.8,34))),'eye'))
        i=X(7.4,33.8); out.append(('dot',i[0],i[1],1.45,'iris'))
        out.append(('ink',line(X(3.6,34),(X(6,31.7),X(9.5,31.7),X(11.4,33.7))),1.1,.85))
        out.append(('ink',line(X(2.2,34.5),(X(1.6,38),X(2,41),X(3.4,43.6))),.8,.4))
        out.append(('ink',line(X(3.6,43.4),(X(4.6,44.6),X(3.6,46.2),X(1.6,45.6))),.9,.75))
        out.append(('ink',line(X(4.6,46.5),(X(6.4,48.5),X(7,50.5),X(6.6,52.5))),.7,.28))
        out.append(('ink',line(X(14.6,39),(X(13.6,45),X(11.5,50),X(8,55))),.8,.3))
    out.append(('ink',line(P(98.4,45.8),(P(99.4,46.6),P(100.6,46.6),P(101.6,45.8))),.9,.7))
    lips=[P(x,y) for x,y in ((94.6,50.4),(98,49.3),(100,49.9),(102,49.3),(105.4,50.4),(103,52.9),(100,53.5),(97,52.9))]
    out.append(('lips',lips,6.0))
    out.append(('ink',line(P(94.4,50.6),(P(97.5,50.9),P(102.5,50.9),P(105.6,50.6))),1.0,.85))
def standing(main,also,back=False):
    out=[]
    shapes=BACK if back else TORSO_F+LIMBS_F
    extra=[HANDS,KNEE,FOOT]
    for _,p,_,_ in shapes: out.append(('under',p,6.0,9.0)); out.append(('under',mir(p),6.0,9.0))
    for p in extra: out.append(('under',p,6.0,9.0)); out.append(('under',mir(p),6.0,9.0))
    out.append(('muscle',[(93,54),(107,54),(109,72),(91,72)],6.0,OFF,1.0,0.0,True))
    out.append(('under',BODY,6.0,4.0))
    for n,p,ax,ay in shapes:
        st=state(n,main,also)
        out.append(('muscle',p,6.0,st,float(ax),float(ay),True)); out.append(('muscle',mir(p),6.0,st,float(ax),float(ay),True))
    head_front(out,0.0,0.0,not back)
    for p in extra:
        out.append(('muscle',p,6.0,OFF,1.0,0.0,False)); out.append(('muscle',mir(p),6.0,OFF,1.0,0.0,False))
    return out

# ── moving, seen from the front ──
def front(j,main,also):
    """j: hip, neck, head, legs [(hip,knee,ankle,toe) left, right], arms [(shoulder,elbow,wrist) left, right], turn."""
    out=[]
    for (hp,kn,an,toe),sg in zip(j['legs'],(-1.0,1.0)):
        bone(out,hp,kn,'thighF',main,also,sg); bone(out,kn,an,'shinF',main,also,sg)
        out.append(('dot',kn[0],kn[1],8.0,'joint'))
        foot=[(an[0]-7,an[1]-2),(an[0]+7,an[1]-2),(an[0]+9+sg*2,an[1]+11),(an[0]-9+sg*2,an[1]+11)]
        out.append(('under',foot,6.0,4.0)); out.append(('muscle',foot,6.0,OFF,1.0,0.0,False))
    nx,ny=j['neck']; sy=(j['hip'][1]-ny)/118.0
    P=lambda p:(nx+(p[0]-100),ny+(p[1]-74)*sy)
    body=[P(p) for p in BODY]
    for _,p,_,_ in TORSO_F:
        out.append(('under',[P(q) for q in p],6.0,9.0)); out.append(('under',[P(q) for q in mir(p)],6.0,9.0))
    out.append(('muscle',[P(q) for q in ((93,54),(107,54),(109,72),(91,72))],6.0,OFF,1.0,0.0,True))
    out.append(('under',body,6.0,4.0))
    for n,p,ax,ay in TORSO_F:
        st=state(n,main,also)
        out.append(('muscle',[P(q) for q in p],6.0,st,float(ax),float(ay),True)); out.append(('muscle',[P(q) for q in mir(p)],6.0,st,float(ax),float(ay),True))
    head_front(out,nx-100,ny-74)
    for (s,e,w),sg in zip(j['arms'],(-1.0,1.0)):
        bone(out,s,e,'upper',main,also,-sg); bone(out,e,w,'fore',main,also,-sg)
        out.append(('dot',w[0],w[1],6.0 if sg<0 else 5.0+2.0*j['turn'],'hand'))
    return out

def checksum(prims):
    """Order-sensitive sum of every coordinate, for checking a port."""
    total=0.0; n=0
    def add(v):
        nonlocal total,n
        n+=1; total+=((n%17)+1)*v
    for p in prims:
        t=p[0]
        if t in('under','muscle','skin','lips'):
            for x,y in p[1]: add(x); add(y)
            if t=='skin':
                for q in p[3:8]: add(q)
                for sx,sy,sr,sa in p[8]: add(sx); add(sy); add(sr); add(sa)
            if t=='muscle': add(p[3]); add(p[4]); add(p[5])
        elif t in('ink','patch'):
            add(p[1][0]); add(p[1][1])
            for seg in p[1][2:]:
                for q in seg: add(q)
        elif t=='dot': add(p[1]); add(p[2]); add(p[3])
    return len(prims),n,total
