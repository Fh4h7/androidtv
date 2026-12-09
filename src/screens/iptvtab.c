/* The IPTV tab, beside Home, Library and Discover: everything the IPTV account offers in one place. Three buttons choose
   what to browse (Live TV, Movies, Series); under them, one chip per catalog the account has of that kind (its categories,
   all of them, the row scrolls); under those, the chosen catalog as a grid. OK on a channel plays it (the line-up is the
   grid, so Up/Down zaps within the catalog); OK on a film or a series opens its title page as anywhere. The account's films
   and series are in no other list of the app (core/stremio.c keeps them off Home and Discover). */
#include "screens/board.h"
#include "screens/iptvtab.h"
#include "core/keys.h"
#include "core/i18n.h"
#include "core/iptv.h"
#include "ui/shared.h"
#include "ui/gfx.h"
#include "ui/text.h"
#include "ui/img.h"
#include "ui/widgets.h"
#include "ui/icon.h"
#include <SDL2/SDL.h>
#include <ctype.h>
#include "ui/sound.h"
#include "core/hit.h"
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <stdint.h>

#define NTYPE 1                       /* Live TV only: films and series are not offered in this fork */
#define MAXC 520                      /* a type's catalogs: the addon offers at most 500 and a "More" */
#define MAXTITLES 100000              /* titles asked of one catalog (the addon answers with all it has) */
#define TOP_Y 118.0f                  /* the type buttons */
#define BTN_H 72.0f
#define CHIP_Y 128.0f                 /* the catalog chips */
#define CHIP_H 60.0f
#define GRID_TOP 222.0f
#define MARGIN 62.0f
#define SBTN_W 330.0f                 /* the Search button, left of the chips */
#define CHIPS_X (48.0f + SBTN_W + 14.0f) /* where the chips row starts */
static const char *TY[NTYPE] = { "tv" };
static const char *TY_LB[NTYPE] = { "Live TV" };
static const char *TY_IC[NTYPE] __attribute__((unused)) = { "lib_all" };

/* the grid's shape per type: posters (films, series) or channel tiles */
typedef struct { int cols; float w, h, step, rowh; } Geo;
static const Geo GEO[NTYPE] = { { 6, 288, 176, 312, 232 } };

static struct {
  int built, type, zone;              /* zone: 0 the type buttons, 1 the catalog chips, 2 the grid, 3 the Search button */
  int bi, ci, idx;                    /* the focused button, chip, card */
  CatalogDef defs[NTYPE][MAXC]; int nd[NTYPE]; int sel[NTYPE]; /* each type's catalogs and the one chosen in it */
  ItemList items; int have;           /* the chosen catalog's titles (have: they are in) */
  unsigned gen; int loading, failed;  /* gen: the answer being waited for (an older one that comes late is dropped) */
  int ready;                          /* the account's addon was in at the last look (to notice it arriving or leaving) */
  Tween chipX, gridY; Timer1 gridIn; Nudge nudge;
  int pendType, pendCat; double pendAt;   /* a kind or a catalog picked with the keys: asked for once the keys rest (a panel is not asked at every press); -1 none */
  int layType, layN;                  /* what the chips were last laid out for (laid out again only when it changes) */
  int *view, nv, vcap; char q[48]; int kb, sMode, sPend; double sAt;   /* sMode: the grid shows the whole account's answer to the words typed (not one catalog); sPend: a search waiting for the typing to rest (at sAt) */
  /* Search: the channels whose name holds every word typed (view: their places in items), the typed words, the keyboard open */
  float cx[MAXC + 1];                 /* the chips' left edges and the row's width, as laid out for the type shown */
} Z;

static const Geo *geo(void) { return &GEO[Z.type]; }
static int ncat(void) { return Z.nd[Z.type]; }
#define NV (Z.nv)
#define VIT(i) (Z.items.items[Z.view[(i)]])
static float col_x(int c) { float x = MARGIN + c * geo()->step; return app_rtl() ? SB_W - x - geo()->w : x; }

/* ---- the data ---- */
static void defs_load(void) {
  for (int t = 0; t < NTYPE; t++) { Z.nd[t] = sb_iptv_defs(TY[t], Z.defs[t], MAXC); if (Z.sel[t] >= Z.nd[t]) Z.sel[t] = 0; }
  Z.ready = iptv_channels_ready();
}
static int has_ci(const char *h, const char *n, size_t nl) {
  for (; *h; h++) { size_t i = 0; while (i < nl && h[i] && ((h[i] | 32) == (n[i] | 32) || h[i] == n[i])) i++; if (i == nl) return 1; } return 0; }
static void refilter(void) {   /* the channels of the catalog whose name holds every word of the query (none typed: all) */
  if (Z.items.n > Z.vcap) { int *v = realloc(Z.view, sizeof(int) * (size_t)Z.items.n); if (!v) { Z.nv = 0; return; } Z.view = v; Z.vcap = Z.items.n; }
  Z.nv = 0;
  for (int i = 0; i < Z.items.n; i++) { int ok = 1; const char *w = Z.sMode ? "" : Z.q;
    while (*w && ok) { while (*w == ' ') w++; if (!*w) break; const char *e = w; while (*e && *e != ' ') e++; if (!has_ci(Z.items.items[i].name, w, (size_t)(e - w))) ok = 0; w = e; }
    if (ok) Z.view[Z.nv++] = i; }
  if (Z.idx >= Z.nv) Z.idx = Z.nv ? Z.nv - 1 : 0;
}
static void on_catalog(ItemList *l, int cached, void *ud) {
  (void)cached; if (!l) return;
  if ((unsigned)(uintptr_t)ud != Z.gen) { itemlist_free(l); return; }   /* not the one waited for any more */
  itemlist_clear(&Z.items); Z.items = *l; free(l); Z.have = 1; Z.loading = 0; Z.failed = Z.items.total < 0;
  refilter();
  timer_start(&Z.gridIn, 0.42f);
}
static void request(void) {
  Z.sMode = 0; Z.gen++; itemlist_clear(&Z.items); memset(&Z.items, 0, sizeof Z.items); Z.have = 0; Z.failed = 0; Z.idx = 0; Z.nv = 0; tween_set(&Z.gridY, 0);
  if (!ncat()) { Z.loading = 0; return; }
  Z.loading = 1; { const CatalogDef *d = &Z.defs[Z.type][Z.sel[Z.type]]; sb_catalog_url(d->url, d->type, MAXTITLES, on_catalog, (void *)(uintptr_t)Z.gen); } /* (the whole catalog: the plain call kept only its first titles) */
}

/* ---- the chips ---- */
static float chip_w0(int i) { return text_width(Z.defs[Z.type][i].title, 24, 600, 0) + 52; }   /* measured once per layout */
static void chips_layout(void) {
  float x = 0; for (int i = 0; i < ncat(); i++) { Z.cx[i] = x; x += chip_w0(i) + 12; } Z.cx[ncat()] = x > 12 ? x - 12 : 0; Z.layType = Z.type; Z.layN = ncat();
}
static float chip_w(int i) { return (i + 1 < ncat() ? Z.cx[i + 1] - 12 : Z.cx[ncat()]) - Z.cx[i]; }   /* from the layout: drawing never measures text for 500 chips a frame */
static void chips_scroll(void) { /* the focused chip (or the chosen one) kept in view */
  if (Z.layType != Z.type || Z.layN != ncat()) chips_layout(); int i = Z.zone == 1 ? Z.ci : Z.sel[Z.type]; float view = SB_W - CHIPS_X - 48.0f, want = 0;
  if (ncat() && i >= 0 && i < ncat()) { float l = Z.cx[i], r = l + chip_w(i); float cur = -Z.chipX.to; want = cur; if (l < cur) want = l; else if (r > cur + view) want = r - view; if (want < 0) want = 0; if (Z.cx[ncat()] - want < view) want = Z.cx[ncat()] - view > 0 ? Z.cx[ncat()] - view : 0; }
  tween_to(&Z.chipX, -want, 0.28f, EASE_OUT);
}

/* ---- focus ---- */
static void paint(void) { chips_scroll(); int row = Z.zone == 2 ? Z.idx / geo()->cols : 0; tween_to(&Z.gridY, -row * geo()->rowh, 0.32f, EASE_OUT); }
static void choose_type(int t) { if (t == Z.type && (Z.have || Z.loading)) return; Z.type = t; Z.ci = Z.sel[t]; request(); paint(); }
static void choose_cat(int c) { if (c == Z.sel[Z.type] && (Z.have || Z.loading) && !Z.sMode) return; Z.q[0] = 0; Z.sMode = 0; Z.sPend = 0; Z.sel[Z.type] = c; request(); paint(); }
static void later_type(int t) { Z.pendType = t; Z.pendCat = -1; Z.pendAt = app_now() + 0.3; }
static void later_cat(int c) { Z.pendCat = c; Z.pendType = -1; Z.pendAt = app_now() + 0.3; }
void iptvtab_from_bar(void) { Z.zone = ncat() > 1 ? 1 : 2; Z.bi = Z.type; Z.ci = Z.sel[Z.type]; paint(); } /* (no type buttons any more: the catalog chips, or the grid when there is one catalog) */
static void enter(const void *p) {
  (void)p; if (Z.kb) SDL_StopTextInput(); Z.kb = 0; defs_load(); int first = !Z.built; Z.built = 1; Z.pendType = Z.pendCat = -1;
  if (first) { Z.type = 0; for (int t = 0; t < NTYPE; t++) if (Z.nd[t]) { Z.type = t; break; } Z.zone = ncat() > 1 ? 1 : 2; Z.bi = Z.type; Z.ci = Z.sel[Z.type]; }
  bg_clear(); if (first || !Z.have) request(); else timer_start(&Z.gridIn, 0.3f);
  chips_layout(); tween_set(&Z.chipX, 0); paint(); tween_set(&Z.gridY, Z.gridY.to);
}
static const Item *focused(void) { return Z.zone == 2 && !Z.kb && Z.idx >= 0 && Z.idx < Z.nv ? &VIT(Z.idx) : NULL; }
static int search_url(char *out, size_t cap, const char *q) {   /* the account's own search (the IPTV addon's xt_search), asked of the same server as the catalogs */
  if (!ncat()) return 0; const char *u = Z.defs[Z.type][0].url, *c = strstr(u, "/catalog/"); if (!c) return 0; const char *j = strstr(c, ".json"), *tail = j ? j + 5 : "";
  char enc[200]; size_t n = 0; for (const unsigned char *p = (const unsigned char *)q; *p && n + 4 < sizeof enc; p++) { if (isalnum(*p) || *p == '-' || *p == '_' || *p == '.' || *p == '~') enc[n++] = (char)*p; else n += (size_t)snprintf(enc + n, 4, "%%%02X", *p); } enc[n] = 0;
  snprintf(out, cap, "%.*s/catalog/tv/xt_search/search=%s.json%s", (int)(c - u), u, enc, tail); return 1; }
static void search_go(void) {   /* the typing rested: no words, the catalog again; words, every channel of the account that holds them all */
  Z.sPend = 0; char url[700];
  if (!Z.q[0] || !search_url(url, sizeof url, Z.q)) { if (Z.sMode) { Z.sMode = 0; request(); } return; }
  Z.sMode = 1; Z.gen++; Z.loading = 1; Z.failed = 0; sb_catalog_url(url, "tv", MAXTITLES, on_catalog, (void *)(uintptr_t)Z.gen); }
static void kb_open(void) { Z.kb = 1; Z.zone = 3; SDL_StartTextInput(); }   /* the system keyboard: the one the viewer chose, as in Search */
static void kb_close(void) { if (Z.kb) SDL_StopTextInput(); Z.kb = 0; Z.zone = Z.nv ? 2 : 3; }
static void leave(void) { if (Z.kb) { SDL_StopTextInput(); Z.kb = 0; } }
static void text(const char *u) {   /* what the system keyboard types: the words of the search ("\b" a backspace) */
  if (!Z.kb || !u) return; size_t n = strlen(Z.q);
  if (!strcmp(u, "\b")) { while (n && ((unsigned char)Z.q[n - 1] & 0xc0) == 0x80) n--; if (n) n--; Z.q[n] = 0; }
  else { size_t l = strlen(u); if (n + l + 1 >= sizeof Z.q) return; memcpy(Z.q + n, u, l + 1); }
  Z.idx = 0; refilter(); tween_set(&Z.gridY, 0); Z.sPend = 1; Z.sAt = app_now() + 0.5; }
int iptvtab_row_items(const char *id, const Item **row) {
  if (!Z.have || !Z.items.n) return 0; for (int i = 0; i < Z.items.n; i++) if (!strcmp(Z.items.items[i].id, id)) { *row = Z.items.items; return Z.items.n; } return 0;
}
static int key(int k) {
  int cols = geo()->cols;
  if (Z.kb) { /* the system keyboard types (text()): OK or Down is done, Backspace a letter (none left: done), Up leaves */
    if (k == K_OK || k == K_DOWN) kb_close();
    else if (k == K_BACK) { size_t n = strlen(Z.q); if (n) { text("\b"); } else kb_close(); }
    else if (k == K_UP) { kb_close(); Z.zone = 3; }
    paint(); return 1; }
  if (Z.zone == 3) {
    if (k == K_RIGHT) { if (ncat()) { Z.zone = 1; Z.ci = Z.sel[Z.type]; } else nudge_start(&Z.nudge, k); }
    else if (k == K_OK) kb_open();
    else if (k == K_DOWN) { if (Z.nv) Z.zone = 2; else nudge_start(&Z.nudge, k); }
    else if (k == K_UP) { topnav_focus(); return 1; }
    else if (k == K_BACK) { if (Z.q[0]) { Z.q[0] = 0; Z.idx = 0; refilter(); tween_set(&Z.gridY, 0); sound_play(SND_FILTER); search_go(); } else return 0; }
    else nudge_start(&Z.nudge, k);
    paint(); return 1; }
  if (Z.zone == 0) {
    if (k == K_RIGHT) { if (Z.bi < NTYPE - 1) { Z.bi++; sound_play(SND_FILTER); later_type(Z.bi); } else nudge_start(&Z.nudge, k); }
    else if (k == K_LEFT) { if (Z.bi > 0) { Z.bi--; sound_play(SND_FILTER); later_type(Z.bi); } else nudge_start(&Z.nudge, k); }
    else if (k == K_UP) { topnav_focus(); return 1; }
    else if (k == K_DOWN || k == K_OK) { if (Z.pendType >= 0) { int t = Z.pendType; Z.pendType = -1; choose_type(t); } if (ncat() > 1) { Z.zone = 1; Z.ci = Z.sel[Z.type]; } else if (Z.nv) { Z.zone = 2; } else nudge_start(&Z.nudge, k); }
    else if (k == K_BACK) return 0;
    paint(); return 1; }
  if (Z.zone == 1) {
    if (k == K_RIGHT) { if (Z.ci < ncat() - 1) { Z.ci++; sound_play(SND_FILTER); later_cat(Z.ci); } else nudge_start(&Z.nudge, k); }
    else if (k == K_LEFT) { if (Z.ci > 0) { Z.ci--; sound_play(SND_FILTER); later_cat(Z.ci); } else { Z.zone = 3; sound_play(SND_FILTER); } }
    else if (k == K_UP) { topnav_focus(); return 1; }
    else if (k == K_DOWN || k == K_OK) { if (Z.pendCat >= 0) { int c = Z.pendCat; Z.pendCat = -1; choose_cat(c); } if (Z.nv) Z.zone = 2; else nudge_start(&Z.nudge, k); }
    else if (k == K_BACK) return 0;
    paint(); return 1; }
  if (k == K_RIGHT) { if (Z.idx % cols < cols - 1 && Z.idx < Z.nv - 1) Z.idx++; else nudge_start(&Z.nudge, k); }
  else if (k == K_LEFT) { if (Z.idx % cols > 0) Z.idx--; else nudge_start(&Z.nudge, k); }
  else if (k == K_DOWN) { if (Z.idx + cols < Z.nv) Z.idx += cols; else if (Z.idx / cols < (Z.nv - 1) / cols) Z.idx = Z.nv - 1; else nudge_start(&Z.nudge, k); }
  else if (k == K_UP) { if (Z.idx >= cols) Z.idx -= cols; else if (ncat() > 1) { Z.zone = 1; Z.ci = Z.sel[Z.type]; } else Z.zone = 3; }
  else if (k == K_BACK) return 0;
  paint(); return 1;
}
static void tick(float dt) {
  if (Z.built && Z.ready != iptv_channels_ready()) { defs_load(); request(); chips_layout(); paint(); } /* the account's addon came in or went (a refresh) */
  if ((Z.pendType >= 0 || Z.pendCat >= 0) && app_now() >= Z.pendAt) { int t = Z.pendType, c = Z.pendCat; Z.pendType = Z.pendCat = -1; if (t >= 0) choose_type(t); else choose_cat(c); }
  if (Z.sPend && app_now() >= Z.sAt) search_go();
  tween_tick(&Z.chipX, dt); tween_tick(&Z.gridY, dt); timer_tick(&Z.gridIn, dt); nudge_tick(&Z.nudge, dt);
}
/* the pointer */
__attribute__((unused)) static void btn_focus(int i, int b) { (void)b; int was = topNav.active; topNav.active = 0; if (was || Z.zone != 0 || Z.bi != i) { Z.zone = 0; Z.bi = i; paint(); } }
static void chip_focus(int i, int b) { (void)b; int was = topNav.active; topNav.active = 0; if (was || Z.zone != 1 || Z.ci != i) { Z.zone = 1; Z.ci = i; paint(); } }
__attribute__((unused)) static void btn_act(int i, int b) { btn_focus(i, b); Z.pendType = Z.pendCat = -1; choose_type(i); }      /* a click or a tap: it applies (a hover only moves the highlight) */
static void chip_act(int i, int b) { chip_focus(i, b); Z.pendType = Z.pendCat = -1; choose_cat(i); }
static void sbtn_focus(int i, int b) { (void)i; (void)b; int was = topNav.active; topNav.active = 0; if (was || Z.zone != 3) { Z.zone = 3; paint(); } }
static void sbtn_act(int i, int b) { sbtn_focus(i, b); if (!Z.kb) kb_open(); else kb_close(); }
static void card_focus(int i, int b) { (void)b; int was = topNav.active; topNav.active = 0; if (was || Z.zone != 2 || Z.idx != i) { Z.zone = 2; Z.idx = i; paint(); } }

/* ---- drawing ---- */
__attribute__((unused)) static float btn_w(int i) { return text_width(T(TY_LB[i]), 30, 600, 0) + 34 + 28 + 44; }
static void draw_card(const Item *it, float x, float y, int focus) {
  const Geo *g = geo(); int live = Z.type == 0; float r = CARD_R;
  if (live) { /* a channel: its logo on a quiet tile, its name under it */
    gfx_rrect(x, y, g->w, g->h, r, WHITE_A(focus ? 46 : 26));
    const char *src = it->logo[0] ? it->logo : it->poster; float s = 96;
    GLuint t = src[0] ? img_get_shaped(src, (int)s, (int)s, 10, 0) : 0; int failed = !t && (!src[0] || img_shaped_failed(src, (int)s, (int)s, 10, 0));
    if (!failed) ph_picture(t, x + (g->w - s) / 2, y + 18, s, s, 10, WHITE_A(255)); else card_standin(it, x + (g->w - s) / 2, y + 18, s, s, 10, 0, 0);
    { float nw = g->w - 24; uint32_t nc = WHITE_A(focus ? 255 : 217); int nwt = focus ? 700 : 500;
      if (strlen(it->name) <= 16 || text_width(it->name, 22, nwt, 0) <= nw) text_draw(it->name, x + g->w / 2, y + 18 + s + 14, 22, nwt, nc, 0, nw, ALIGN_CENTER);
      else text_draw_wrapped(it->name, x + g->w / 2, y + 18 + s + 8, nw, 2, 20, nwt, nc, 0, ALIGN_CENTER, 24); } /* (a long name: two lines, never cut) */
    return; }
  { const char *src = it->poster; int W = (int)g->w, H = (int)g->h; GLuint t = src[0] ? img_get_shaped(src, W, H, (int)r, 0) : 0;
    int failed = !t && (!src[0] || img_shaped_failed(src, W, H, (int)r, 0));
    if (!failed) ph_picture(t, x, y, g->w, g->h, r, WHITE_A(255)); else card_standin(it, x, y, g->w, g->h, r, 0, 0); }
  text_draw(it->name, x + g->w / 2, y + g->h + 12, 22, focus ? 700 : 500, WHITE_A(focus ? 255 : 204), 0, g->w, ALIGN_CENTER);
}
static void draw(void) {
  int rtl = app_rtl(); int al = rtl ? ALIGN_RIGHT : ALIGN_LEFT; float hx = rtl ? SB_W - 48 : 48;
  gfx_rect(0, 0, SB_W, SB_H, RGBA(12, 11, 17, 235));
  /* the chips: every catalog of the kind, the row scrolls to keep the focus in sight */
  gfx_clip_push(rtl ? 0 : CHIPS_X, CHIP_Y - 6, SB_W - CHIPS_X, CHIP_H + 12);
  if (ncat()) { float nx = Z.zone == 1 ? nudge_x(&Z.nudge) : 0, ny = Z.zone == 1 ? nudge_y(&Z.nudge) : 0; float sc = Z.chipX.v;
    for (int i = 0; i < ncat(); i++) { float w = chip_w(i), l = CHIPS_X + sc + Z.cx[i]; float bx = rtl ? SB_W - l - w : l; if (bx > SB_W || bx + w < 0) continue;
      int f = Z.zone == 1 && !topNav.active && Z.ci == i, cur = Z.sel[Z.type] == i; hit_add(bx, CHIP_Y, w, CHIP_H, chip_focus, chip_act, i, 0);
      if (f) gfx_rrect(bx + nx, CHIP_Y + ny, w, CHIP_H, CHIP_H / 2, WHITE_A(255)); else if (cur) gfx_rrect(bx, CHIP_Y, w, CHIP_H, CHIP_H / 2, WHITE_A(41)); else gfx_rrect(bx, CHIP_Y, w, CHIP_H, CHIP_H / 2, WHITE_A(18));
      text_draw(Z.defs[Z.type][i].title, bx + w / 2 + (f ? nx : 0), CHIP_Y + CHIP_H / 2 - text_line_height(24) / 2.0f + (f ? ny : 0), 24, 600, f ? RGB(0x15, 0x13, 0x1c) : WHITE_A(cur ? 255 : 217), 0, w - 24, ALIGN_CENTER); } }
  gfx_clip_pop();
  { /* the Search button: its own pill left of the chips; with words typed it shows them */
    float bw = SBTN_W, bx = rtl ? SB_W - 48 - bw : 48; int f = Z.zone == 3 && !topNav.active; hit_add(bx, CHIP_Y, bw, CHIP_H, sbtn_focus, sbtn_act, 0, 0);
    float nx = f ? nudge_x(&Z.nudge) : 0, ny = f ? nudge_y(&Z.nudge) : 0; uint32_t fg = f ? RGB(0x15, 0x13, 0x1c) : WHITE_A(230);
    gfx_rrect(bx + nx, CHIP_Y + ny, bw, CHIP_H, CHIP_H / 2, f ? WHITE_A(255) : Z.q[0] ? ACC : WHITE_A(30)); if (Z.kb) gfx_ring_out(bx, CHIP_Y, bw, CHIP_H, CHIP_H / 2, 3, ACC);
    if (Z.q[0] && !f) fg = ACC_FG;
    icon_draw("search_box", bx + 18 + nx, CHIP_Y + (CHIP_H - 30) / 2 + ny, 30, fg);
    { char sh[64]; snprintf(sh, sizeof sh, "%s%s", Z.q, Z.kb ? "|" : ""); text_draw(Z.q[0] || Z.kb ? sh : T("Search"), bx + 58 + nx, CHIP_Y + CHIP_H / 2 - text_line_height(24) / 2.0f + ny, 24, 600, fg, 0, bw - (Z.q[0] ? 150 : 76), ALIGN_LEFT); }
    if (Z.q[0]) { char c[32]; snprintf(c, sizeof c, "%d", Z.nv); text_draw(c, bx + bw - 22 + nx, CHIP_Y + CHIP_H / 2 - text_line_height(22) / 2.0f + ny, 22, 500, f ? RGBA(21, 19, 28, 170) : WHITE_A(190), 0, 100, ALIGN_RIGHT); } }
  /* the grid */
  gfx_clip_push(0, GRID_TOP, SB_W, SB_H - GRID_TOP);
  if (!ncat()) { float y = GRID_TOP + 60;
    int on = iptv_configured();
    text_draw(on ? T("Nothing here yet") : T("No IPTV account yet."), hx, y, 32, 600, WHITE_A(217), 0, SB_W - 96, al);
    text_draw(on ? T("This account has none of these. Try another kind.") : T("Add your IPTV account in Settings to see its channels here."), hx, y + text_line_height(32) + 10, 26, 400, WHITE_A(191), 0, SB_W - 96, al); }
  else if (Z.loading) text_draw(T("Loading\xe2\x80\xa6"), hx, GRID_TOP + 60, 30, 500, WHITE_A(191), 0, SB_W - 96, al);
  else if (Z.failed) text_draw(T("The server did not answer."), hx, GRID_TOP + 60, 30, 500, WHITE_A(191), 0, SB_W - 96, al);
  else if ((Z.items.n && !Z.nv) || (Z.sMode && !Z.items.n)) text_draw(T("No channel matches your search."), hx, GRID_TOP + 60, 30, 500, WHITE_A(191), 0, SB_W - 96, al);
  else if (!Z.items.n) text_draw(T("This catalog is empty."), hx, GRID_TOP + 60, 30, 500, WHITE_A(191), 0, SB_W - 96, al);
  { const Geo *g = geo(); float gy = Z.gridY.v; int rows = (Z.nv + g->cols - 1) / g->cols, r0 = (int)(-gy / g->rowh + 0.5f);
    float gx = Z.zone == 2 ? nudge_x(&Z.nudge) : 0, gyn = Z.zone == 2 ? nudge_y(&Z.nudge) : 0;
    for (int pass = 0; pass < 2; pass++) for (int r = r0 - 1; r <= r0 + 3; r++) { if (r < 0 || r >= rows) continue; float y = GRID_TOP + 20 + r * g->rowh + gy; if (y > SB_H || y + g->h < GRID_TOP) continue;
      for (int c = 0; c < g->cols; c++) { int i = r * g->cols + c; if (i >= Z.nv) break; int isF = Z.zone == 2 && !topNav.active && i == Z.idx; if (isF != pass) continue; float x = col_x(c);
        hit_add(x, y, g->w, g->h + (Z.type ? 40 : 0), card_focus, NULL, i, 0);
        float ia = 1, iy = 0; if (Z.gridIn.on) { float t = Z.gridIn.t - (c < 5 ? c * 0.03f : 0.15f); float k = clampf(t / 0.3f, 0, 1); k = 1 - powf(1 - k, 4); ia = k; iy = 24 * (1 - k); }
        if (ia < 1) gfx_opacity_push(ia);
        float s = isF ? 1.05f : 1; gfx_offset_push(isF ? gx : 0, (isF ? gyn : 0) + iy); gfx_scale_push(s, s, x + g->w / 2, y + g->h / 2);
        if (isF) gfx_ring_out(x, y, g->w, g->h, CARD_R, 4, WHITE_A(255));
        draw_card(&VIT(i), x, y, isF); gfx_scale_pop(); gfx_offset_pop();
        if (ia < 1) gfx_opacity_pop(); } } }
  gfx_clip_pop();
}
static int origin(float *x, float *y) {
  if (Z.zone != 2 || !Z.nv || Z.kb || topNav.active) return 0; const Geo *g = geo(); int c = Z.idx % g->cols, r = Z.idx / g->cols;
  *x = col_x(c) + g->w / 2; *y = GRID_TOP + 20 + r * g->rowh + Z.gridY.v + g->h / 2; return 1;
}
Screen iptvTabScreen = { enter, leave, key, tick, draw, focused, NULL, text, origin };
