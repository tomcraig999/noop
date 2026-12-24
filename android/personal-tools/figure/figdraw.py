import json, math, sys
import cairocffi as cairo
sys.path.insert(0,'/tmp/demo'); import motion, fig
BG=(0.055,0.06,0.075); UNDER=(0.17,0.18,0.21); LINE=(0.07,0.075,0.09)
SH={0:((0.50,0.52,0.56),(0.95,0.955,0.965)),1:((0.52,0.24,0.22),(0.93,0.62,0.56)),2:((0.62,0.06,0.06),(1.0,0.34,0.28))}
def smooth(c,pts,k):
    n=len(pts); c.new_path(); c.move_to(*pts[0])
    for i in range(n):
        p0,p1,p2,p3=pts[(i-1)%n],pts[i],pts[(i+1)%n],pts[(i+2)%n]
        c.curve_to(p1[0]+(p2[0]-p0[0])/k,p1[1]+(p2[1]-p0[1])/k,p2[0]-(p3[0]-p1[0])/k,p2[1]-(p3[1]-p1[1])/k,p2[0],p2[1])
    c.close_path()
def path(c,p):
    c.new_path(); c.move_to(p[0],p[1])
    for s in p[2:]: c.curve_to(*s)
def draw(c,prims):
    for p in prims:
        t=p[0]
        if t=='under':
            smooth(c,p[1],p[2]); c.set_source_rgb(*UNDER); c.set_line_width(p[3]); c.set_line_join(cairo.LINE_JOIN_ROUND); c.stroke_preserve(); c.fill()
        elif t=='muscle':
            pts,k,st,ax,ay,fib=p[1:]
            cx=sum(q[0] for q in pts)/len(pts); cy=sum(q[1] for q in pts)/len(pts)
            half=max(abs((q[0]-cx)*ax+(q[1]-cy)*ay) for q in pts)+0.5
            g=cairo.LinearGradient(cx-ax*half,cy-ay*half,cx+ax*half,cy+ay*half); e,m=SH[st]
            g.add_color_stop_rgb(0,*e); g.add_color_stop_rgb(.42,*m); g.add_color_stop_rgb(.62,*m); g.add_color_stop_rgb(1,*e)
            smooth(c,pts,k); c.set_source(g); c.fill()
            if fib:
                c.save(); smooth(c,pts,k); c.clip(); lx,ly=-ay,ax; ext=max(abs((q[0]-cx)*lx+(q[1]-cy)*ly) for q in pts)+2
                c.set_line_width(.6); c.set_source_rgba(.1,.1,.14,.16)
                for i in range(-3,4):
                    o=half*i/4.0; bow=half*.10*(1 if i>=0 else -1)
                    c.move_to(cx+ax*o*.55-lx*ext,cy+ay*o*.55-ly*ext)
                    c.curve_to(cx+ax*(o+bow)-lx*ext/2,cy+ay*(o+bow)-ly*ext/2,cx+ax*(o+bow)+lx*ext/2,cy+ay*(o+bow)+ly*ext/2,cx+ax*o*.55+lx*ext,cy+ay*o*.55+ly*ext); c.stroke()
                c.restore()
            smooth(c,pts,k); c.set_source_rgb(*LINE); c.set_line_width(1.1); c.stroke()
        elif t=='skin':
            pts,k,lx,ly,cx,cy,r,softs=p[1:]
            g=cairo.RadialGradient(lx,ly,2,cx,cy,r); g.add_color_stop_rgb(0,.97,.975,.98); g.add_color_stop_rgb(.55,.86,.87,.89); g.add_color_stop_rgb(1,.5,.52,.56)
            smooth(c,pts,k); c.set_source(g); c.fill(); c.save(); smooth(c,pts,k); c.clip()
            for sx,sy,sr,sa in softs:
                gg=cairo.RadialGradient(sx,sy,0,sx,sy,sr); gg.add_color_stop_rgba(0,.12,.13,.17,sa); gg.add_color_stop_rgba(1,.12,.13,.17,0); c.set_source(gg); c.arc(sx,sy,sr,0,7); c.fill()
            c.restore(); smooth(c,pts,k); c.set_source_rgb(*LINE); c.set_line_width(1.1); c.stroke()
        elif t=='ink':
            path(c,p[1]); c.set_source_rgba(.09,.09,.12,p[3]); c.set_line_width(p[2]); c.set_line_cap(cairo.LINE_CAP_ROUND); c.stroke()
        elif t=='patch':
            path(c,p[1]); c.set_source_rgb(.97,.97,.98); c.fill_preserve(); c.set_source_rgba(.09,.09,.12,.85); c.set_line_width(.6); c.stroke()
        elif t=='lips':
            smooth(c,p[1],p[2]); c.set_source_rgb(.74,.66,.66); c.fill()
        elif t=='dot':
            _,x,y,r,kind=p
            c.new_path(); c.arc(x,y,r,0,7)
            if kind=='iris': c.set_source_rgb(.13,.14,.18); c.fill()
            else:
                g=cairo.RadialGradient(x+r*.25,y-r*.25,r*.1,x,y,r); g.add_color_stop_rgb(0,.93,.94,.95); g.add_color_stop_rgb(1,.5,.52,.56); c.set_source(g); c.fill_preserve(); c.set_source_rgb(*LINE); c.set_line_width(1.1); c.stroke()
def pose(m,p):
    j=motion.solve(m,p)
    if m['view']=='front':
        return {'hip':j['hip'],'neck':j['neck'],'head':j['head'],'legs':[l[1:] for l in j['legs']],'arms':[a[1:] for a in j['arms']],'turn':j['turn']}
    return {'hip':j['hip'],'neck':j['neck'],'head':j['head'],'legs':[l[1:] for l in j['legs']],'arm':j['arms'][-1][1:]}
def prims(m,p,main,also):
    j=pose(m,p); return fig.front(j,main,also) if m['view']=='front' else fig.side(j,main,also)
if __name__=='__main__':
    lib={e['id']:e for f in ('exercises.json','extra_exercises.json') for e in json.load(open('/home/claude/noop/android/app/src/main/assets/strength/'+f))['exercises']}
    ms=json.load(open('/tmp/demo/motions.json'))['motions']
    cells=[]
    for m in ms:
        e=lib[m['ids'][0]]
        for p in (0,0.5,1): cells.append((m,p,e))
    W,H,cols=250,300,6
    rows=(len(cells)+cols-1)//cols+1
    s=cairo.ImageSurface(cairo.FORMAT_RGB24,W*cols,H*rows); c=cairo.Context(s); c.set_source_rgb(*BG); c.paint()
    for i,(m,p,e) in enumerate(cells):
        b=m['box']; sc=min((W-10)/(b[2]-b[0]),(H-10)/(b[3]-b[1]))
        c.save(); c.translate((i%cols)*W+5,(i//cols)*H+5); c.scale(sc,sc); c.translate(-b[0],-b[1])
        draw(c,prims(m,p,e['muscles'],e['alsoWorks'])); c.restore()
    y=(rows-1)*H
    for i,(main,also,back) in enumerate(((['Chest'],['Shoulders','Triceps'],False),(['Chest'],['Shoulders','Triceps'],True),(['Lats'],['Biceps','Upper back'],False),(['Lats'],['Biceps','Upper back'],True),(['Hamstrings','Glutes'],['Lower back','Calves','Traps'],True),(['Quads'],['Glutes','Calves'],False))):
        c.save(); c.translate(i*W+45,y+5); c.scale(.7,.7); draw(c,fig.standing(main,also,back)); c.restore()
    s.write_to_png('/tmp/demo/human/all.png')
