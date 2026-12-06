import sys
p='src/screens/livehub.c'; s=open(p,encoding='utf-8').read()
if 'favAt' in s: print('livehub.c: already patched'); sys.exit(0)
reps=[
 ('} SQ = { -1, -1, 0, 0, "", { 0 } };', '} SQ = { -1, -1, 0, 0, "", { 0 } }; static int favAt = -1; /* the Favorites tab\'s place (beside Search); -1: none */'),
 ('Tab *t = tab_new(name, l->n); if (!t) return; t->own = malloc(sizeof(LiveCh) * (size_t)l->n);',
  'Tab *t = tab_new(name, l->n > 0 ? l->n : 1); if (!t) return; t->own = malloc(sizeof(LiveCh) * (size_t)(l->n > 0 ? l->n : 1));'),
 ('  ItemList p; if (live_pins(&p)) tab_items(T("Favorites"), &p); itemlist_clear(&p);\n', ''),
 ('  Tab *all = tab_new(T("All channels"), tot);',
  '  favAt = -1; { ItemList fp; int np = live_pins(&fp); if (tot > 0 || np > 0) { int before = H.ntab; tab_items(T("Favorites"), &fp); if (H.ntab > before) favAt = before; } itemlist_clear(&fp); } /* Favorites: beside Search, always there (empty, it says how to add one) */\n  Tab *all = tab_new(T("All channels"), tot);'),
 ('H.cur = SQ.at == 0 && H.ntab > 1 ? 1 : 0;', 'H.cur = allAt >= 0 ? allAt : SQ.at == 0 && H.ntab > 1 ? 1 : 0;'),
 ('    if (empty && isSearch) {', '    if (empty && favAt >= 0 && H.cur == favAt) { text_draw(T("No favorites yet: press the green key on a channel"), SB_W / 2, GRID_TOP + 70, 27, 600, WHITE_A(170), 0, SB_W - 240, ALIGN_CENTER); xl.cur[0] = xl.old[0] = 0; }\n    else if (empty && isSearch) {'),
 ('sound_play(SND_TOGGLE); build(); } return 1; }', 'sound_play(SND_TOGGLE); build(); { const Tab *ct = cur_tab(); if (!ct || !ct->n) H.zone = 1; } } return 1; }'),
]
ok=True
for a,b in reps:
    c=s.count(a)
    if c!=1: print('NOT FOUND / not unique (%d): %s'%(c,a[:70])); ok=False
    else: s=s.replace(a,b,1)
if not ok: print('livehub.c NOT patched, send me this file'); sys.exit(1)
open(p,'w',encoding='utf-8').write(s); print('livehub.c: patched (Favorites tab beside Search)')
