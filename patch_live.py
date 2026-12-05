import re,sys
ok=True
p='src/platform/androidtv/video_atv.c'; s=open(p,encoding='utf-8').read()
old='void video_set_live(int on) { liveSrc = on; }'
if 'commentLive' in s: print('video_atv.c: already patched')
elif old in s:
    s=s.replace(old,'void video_set_live(int on) { liveSrc = on; vcall_i("commentLive", on ? 1 : 0); }   /* (the commentary is told: the live mark comes after the load) */',1)
    open(p,'w',encoding='utf-8').write(s); print('video_atv.c: patched')
else: print('video_atv.c: LINE NOT FOUND, send me this file'); ok=False
p='androidtv/app/src/main/java/app/stremioorigin/tv/VideoPlane.java'; s=open(p,encoding='utf-8').read()
key='    public static int commentState()'
if 'commentLive' in s: print('VideoPlane.java: already patched')
elif key in s:
    s=s.replace(key,'    public static void commentLive(int on) { Commentary.onLive(on != 0); }\n'+key,1)
    open(p,'w',encoding='utf-8').write(s); print('VideoPlane.java: patched')
else: print('VideoPlane.java: LINE NOT FOUND, send me this file'); ok=False
sys.exit(0 if ok else 1)
