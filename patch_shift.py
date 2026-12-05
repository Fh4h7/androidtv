import sys
p='src/core/iptv.c'; s=open(p,encoding='utf-8').read()
if 'commShift", 0, 0, 120000' in s: print('iptv.c: already patched'); sys.exit(0)
reps=[('num("commShift", 0, 0, 60000)','num("commShift", 0, 0, 120000)'),
      ('if (ms > 60000) ms = 60000;','if (ms > 120000) ms = 120000;')]
for a,b in reps:
    if s.count(a)!=1: print('iptv.c: LINE NOT FOUND, send me this file:',a); sys.exit(1)
    s=s.replace(a,b,1)
open(p,'w',encoding='utf-8').write(s); print('iptv.c: patched (shift up to 120 s)')
