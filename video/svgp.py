import re, skia
def parse(d):
    t=re.findall(r'[MmLlHhVvCcSsQqTtZz]|-?(?:\d+\.?\d*|\.\d+)(?:[eE][-+]?\d+)?', d)
    p=skia.Path(); i=0; cmd='M'; x=y=sx=sy=lx=ly=0.0; prev=' '
    def num():
        nonlocal i; v=float(t[i]); i+=1; return v
    while i<len(t):
        if t[i][0].isalpha():
            cmd=t[i][0]; i+=1
            if cmd in 'Zz': p.close(); x,y=sx,sy; prev=cmd; continue
        rel=cmd.islower(); ox=x if rel else 0; oy=y if rel else 0; C=cmd.upper()
        if C=='M': x=ox+num(); y=oy+num(); p.moveTo(x,y); sx,sy=x,y; cmd='l' if rel else 'L'
        elif C=='L': x=ox+num(); y=oy+num(); p.lineTo(x,y)
        elif C=='H': x=ox+num(); p.lineTo(x,y)
        elif C=='V': y=oy+num(); p.lineTo(x,y)
        elif C=='C':
            x1=ox+num();y1=oy+num();x2=ox+num();y2=oy+num();x=ox+num();y=oy+num();p.cubicTo(x1,y1,x2,y2,x,y);lx,ly=x2,y2
        elif C=='S':
            r=prev.upper() in 'CS'; x1=2*x-lx if r else x; y1=2*y-ly if r else y
            x2=ox+num();y2=oy+num();x=ox+num();y=oy+num();p.cubicTo(x1,y1,x2,y2,x,y);lx,ly=x2,y2
        else: i+=1
        prev=cmd
    return p
