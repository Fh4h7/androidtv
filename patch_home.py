cd /workspaces/androidtv
git add -A && git commit -m "backup before home"
python3 patch_home.py
./build-linux.shimport sys
p = 'src/core/app.c'
s = open(p, encoding='utf-8').read()
if 'i == NAV_SET || i == NAV_IPTV || i == NAV_HOME' in s:
    print('app.c: already patched'); sys.exit(0)

reps = [
 # 1. Home is a tab that shows
 ('static int navVis(int i) { return i == NAV_SET || i == NAV_IPTV; }',
  'static int navVis(int i) { return i == NAV_SET || i == NAV_IPTV || i == NAV_HOME; }'),

 # 2. the bar lays out every tab that shows (Home, Live TV), the others keep no width
 ('  int f = chipFocused(NAV_IPTV) || chipCur(NAV_IPTV); float w = text_width(chipLabel(NAV_IPTV), 32, f ? 700 : 400, 0) + 80, x = SB_W / 2 - w / 2;\n'
  '  for (int i = NAV_DISC; i <= NAV_LIB; i++) { topNav.chipX[i] = x; topNav.chipW[i] = 0; }\n'
  '  topNav.chipX[NAV_IPTV] = x; topNav.chipW[NAV_IPTV] = w;\n',
  '  float w[4], tot = 0; /* the tabs that show (Home, Live TV); Discover and Library keep no width */\n'
  '  for (int i = 0; i < 4; i++) { int ci = NAV_DISC + i; if (!navVis(ci)) { w[i] = 0; continue; } int f = chipFocused(ci) || chipCur(ci); w[i] = text_width(chipLabel(ci), 32, f ? 700 : 400, 0) + 80; tot += w[i] + 18; }\n'
  '  float x = SB_W / 2 - (tot - 18) / 2;\n'
  '  for (int i = 0; i < 4; i++) { int ci = app_rtl() ? NAV_DISC + 3 - i : NAV_DISC + i; topNav.chipX[ci] = x; topNav.chipW[ci] = w[ci - NAV_DISC]; if (w[ci - NAV_DISC] > 0) x += w[ci - NAV_DISC] + 18; }\n'),

 # 3. the bar draws every tab that shows
 ('if (i != NAV_IPTV) continue; /* (the other tabs are hidden in this fork) */',
  'if (!navVis(i)) continue; /* (Discover and Library stay hidden in this fork) */'),
]
ok = True
for a, b in reps:
    c = s.count(a)
    if c != 1:
        print('NOT FOUND / not unique (%d): %s' % (c, a[:70].replace('\n', ' '))); ok = False
    else:
        s = s.replace(a, b, 1)
if not ok:
    print('app.c NOT patched, send me this file'); sys.exit(1)
open(p, 'w', encoding='utf-8').write(s)
print('app.c: patched (the Home tab is back beside Live TV)')
