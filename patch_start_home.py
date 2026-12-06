import sys

def patch(path, reps, marker):
    s = open(path, encoding='utf-8').read()
    if marker in s:
        print(path + ': already patched'); return True, None
    ok = True
    for a, b in reps:
        c = s.count(a)
        if c != 1:
            print('NOT FOUND / not unique (%d) in %s: %s' % (c, path, a[:70])); ok = False
        else:
            s = s.replace(a, b, 1)
    return ok, s

app_reps = [
 ('Scr SCR = SCR_IPTVTAB;', 'Scr SCR = SCR_HOME;'),
 ('TopNav topNav = { .idx = NAV_IPTV };', 'TopNav topNav = { .idx = NAV_HOME };'),
 ('if (topNav.active) { if (SCR != SCR_IPTVTAB) { nav_slide(NAV_IPTV >= ci ? 1 : -1); topNav.idx = NAV_IPTV; app_go(SCR_IPTVTAB, NULL, 1);',
  'if (topNav.active) { if (SCR != SCR_HOME) { nav_slide(NAV_HOME >= ci ? 1 : -1); topNav.idx = NAV_HOME; app_go(SCR_HOME, NULL, 1);'),
 ('if (SCR != SCR_IPTVTAB) { navf.kind = NAV_BACKZ; navf.x = SB_W / 2; navf.y = SB_H / 2; topNav.idx = NAV_IPTV; app_go(SCR_IPTVTAB, NULL, 1); return; }',
  'if (SCR != SCR_HOME) { navf.kind = NAV_BACKZ; navf.x = SB_W / 2; navf.y = SB_H / 2; topNav.idx = NAV_HOME; app_go(SCR_HOME, NULL, 1); return; }'),
]
main_reps = [
 ('if (iptv_configured() || getenv("SB_SKIP_LOGIN")) { topNav.idx = NAV_IPTV; app_go(SCR_IPTVTAB, NULL, 1); splash_start(1, 0); }',
  'if (iptv_configured() || getenv("SB_SKIP_LOGIN")) { topNav.idx = NAV_HOME; app_go(SCR_HOME, NULL, 1); splash_start(1, 0); }'),
]

ok1, s1 = patch('src/core/app.c', app_reps, 'Scr SCR = SCR_HOME;')
ok2, s2 = patch('src/main.c', main_reps, 'topNav.idx = NAV_HOME; app_go(SCR_HOME, NULL, 1); splash_start(1, 0);')
if not (ok1 and ok2):
    print('NOTHING written, send me the files named above'); sys.exit(1)
if s1 is not None: open('src/core/app.c', 'w', encoding='utf-8').write(s1)
if s2 is not None: open('src/main.c', 'w', encoding='utf-8').write(s2)
print('Home is the start screen (app.c and main.c patched)')
