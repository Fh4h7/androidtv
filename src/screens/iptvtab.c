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
#include "ui/sound.h"
#include "core/hit.h"
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <stdint.h>

#define NTYPE 3
#define MAXC 64                       /* a type's catalogs: the addon offers at most 60 and a "More" */
#define TOP_Y 118.0f                  /* the type buttons */
#define BTN_H 72.0f
#define CHIP_Y 214.0f                 /* the catalog chips */
#define CHIP_H 60.0f
#define GRID_TOP 306.0f
#define MARGIN 62.0f
static const char *TY[NTYPE] = { "tv", "movie", "series" };
static const char *TY_LB[NTYPE] = { "Live TV", "Movies", "Series" };
static const char *TY_IC[NTYPE] = { "lib_all", "lib_movie", "lib_series" };

/* the grid's shape per type: posters (films, series) or channel tiles */
typedef struct { int cols; float w, h, step, rowh; } Geo;
static const Geo GEO[NTYPE] = { { 6, 288, 176, 312, 232 }, { 6, 250, 375, 302, 470 }, { 6, 250, 375, 302, 470 } };

static struct {
  int built, type, zone;              /* zone: 0 the type buttons, 1 the catalog chips, 2 the grid */
  int bi, ci, idx;                    /* the focused button, chip, card */
  CatalogDef defs[NTYPE][MAXC]; int nd[NTYPE]; int sel[NTYPE]; /* each type's catalogs and the one chosen in it */
  ItemList items; int have;           /* the chosen catalog's titles (have: they are in) */
  unsigned gen; int loading, failed;  /* gen: the answer being waited for (an older one that comes late is dropped) */
  int ready;                          /* the account's addon was in at the last look (to notice it arriving or leaving) */
  Tween chipX, gridY; Timer1 gridIn; Nudge nudge;
  int pendType, pendCat; double pendAt;   /* a kind or a catalog picked with the keys: asked for once the keys rest (a panel is not asked at every press); -1 none */
  float cx[MAXC + 1];                 /* the chips' left edges and the row's width, as laid out for the type shown */
} Z;

static const Geo *geo(void) { return &GEO[Z.type]; }
static int ncat(void) { return Z.nd[Z.type]; }
static float col_x(int c) { float x = MARGIN + c * geo()->step; return app_rtl() ? SB_W - x - geo()->w : x; }

/* ---- the data ---- */
static void defs_load(void) {
  for (int t = 0; t < NTYPE; t++) { Z.nd[t] = sb_iptv_defs(TY[t], Z.defs[t], MAXC); if (Z.sel[t] >= Z.nd[t]) Z.sel[t] = 0; }
  Z.ready = iptv_channels_ready();
}
static void on_catalog(ItemList *l, int cached, void *ud) {
  (void)cached; if (!l) return;
  if ((unsigned)(uintptr_t)ud != Z.gen) { itemlist_free(l); return; }   /* not the one waited for any more */
  itemlist_clear(&Z.items); Z.items = *l; free(l); Z.have = 1; Z.loading = 0; Z.failed = Z.items.total < 0;
  if (Z.idx >= Z.items.n) Z.idx = Z.items.n ? Z.items.n - 1 : 0;
  timer_start(&Z.gridIn, 0.42f);
}
static void request(void) {
  Z.gen++; itemlist_clear(&Z.items); memset(&Z.items, 0, sizeof Z.items); Z.have = 0; Z.failed = 0; Z.idx = 0; tween_set(&Z.gridY, 0);
  if (!ncat()) { Z.loading = 0; return; }
  Z.loading = 1; sb_catalog(&Z.defs[Z.type][Z.sel[Z.type]], on_catalog, (void *)(uintptr_t)Z.gen);
}

/* ---- the chips ---- */
static float chip_w(int i) { return text_width(Z.defs[Z.type][i].title, 24, 600, 0) + 52; }
static void chips_layout(void) {
  float x = 0; for (int i = 0; i < ncat(); i++) { Z.cx[i] = x; x += chip_w(i) + 12; } Z.cx[ncat()] = x > 12 ? x - 12 : 0;
}
static void chips_scroll(void) { /* the focused chip (or the chosen one) kept in view */
  chips_layout(); int i = Z.zone == 1 ? Z.ci : Z.sel[Z.type]; float view = SB_W - 2 * 48.0f, want = 0;
  if (ncat() && i >= 0 && i < ncat()) { float l = Z.cx[i], r = l + chip_w(i); float cur = -Z.chipX.to; want = cur; if (l < cur) want = l; else if (r > cur + view) want = r - view; if (want < 0) want = 0; if (Z.cx[ncat()] - want < view) want = Z.cx[ncat()] - view > 0 ? Z.cx[ncat()] - view : 0; }
  tween_to(&Z.chipX, -want, 0.28f, EASE_OUT);
}

/* ---- focus ---- */
static void paint(void) { chips_scroll(); int row = Z.zone == 2 ? Z.idx / geo()->cols : 0; tween_to(&Z.gridY, -row * geo()->rowh, 0.32f, EASE_OUT); }
static void choose_type(int t) { if (t == Z.type && (Z.have || Z.loading)) return; Z.type = t; Z.ci = Z.sel[t]; request(); paint(); }
static void choose_cat(int c) { if (c == Z.sel[Z.type] && (Z.have || Z.loading)) return; Z.sel[Z.type] = c; request(); paint(); }
static void later_type(int t) { Z.pendType = t; Z.pendCat = -1; Z.pendAt = app_now() + 0.3; }
static void later_cat(int c) { Z.pendCat = c; Z.pendType = -1; Z.pendAt = app_now() + 0.3; }
void iptvtab_from_bar(void) { Z.zone = 0; Z.bi = Z.type; paint(); }
static void enter(const void *p) {
  (void)p; defs_load(); int first = !Z.built; Z.built = 1; Z.pendType = Z.pendCat = -1;
  if (first) { Z.type = 0; for (int t = 0; t < NTYPE; t++) if (Z.nd[t]) { Z.type = t; break; } Z.zone = 0; Z.bi = Z.type; Z.ci = Z.sel[Z.type]; }
  bg_clear(); if (first || !Z.have) request(); else timer_start(&Z.gridIn, 0.3f);
  chips_layout(); tween_set(&Z.chipX, 0); paint(); tween_set(&Z.gridY, Z.gridY.to);
}
static const Item *focused(void) { return Z.zone == 2 && Z.idx >= 0 && Z.idx < Z.items.n ? &Z.items.items[Z.idx] : NULL; }
int iptvtab_row_items(const char *id, const Item **row) {
  if (!Z.have || !Z.items.n) return 0; for (int i = 0; i < Z.items.n; i++) if (!strcmp(Z.items.items[i].id, id)) { *row = Z.items.items; return Z.items.n; } return 0;
}
static int key(int k) {
  int cols = geo()->cols;
  if (Z.zone == 0) {
    if (k == K_RIGHT) { if (Z.bi < NTYPE - 1) { Z.bi++; sound_play(SND_FILTER); later_type(Z.bi); } else nudge_start(&Z.nudge, k); }
    else if (k == K_LEFT) { if (Z.bi > 0) { Z.bi--; sound_play(SND_FILTER); later_type(Z.bi); } else nudge_start(&Z.nudge, k); }
    else if (k == K_UP) { topnav_focus(); return 1; }
    else if (k == K_DOWN || k == K_OK) { if (Z.pendType >= 0) { int t = Z.pendType; Z.pendType = -1; choose_type(t); } if (ncat() > 1) { Z.zone = 1; Z.ci = Z.sel[Z.type]; } else if (Z.items.n) { Z.zone = 2; } else nudge_start(&Z.nudge, k); }
    else if (k == K_BACK) return 0;
    paint(); return 1; }
  if (Z.zone == 1) {
    if (k == K_RIGHT) { if (Z.ci < ncat() - 1) { Z.ci++; sound_play(SND_FILTER); later_cat(Z.ci); } else nudge_start(&Z.nudge, k); }
    else if (k == K_LEFT) { if (Z.ci > 0) { Z.ci--; sound_play(SND_FILTER); later_cat(Z.ci); } else nudge_start(&Z.nudge, k); }
    else if (k == K_UP) { Z.zone = 0; Z.bi = Z.type; }
    else if (k == K_DOWN || k == K_OK) { if (Z.pendCat >= 0) { int c = Z.pendCat; Z.pendCat = -1; choose_cat(c); } if (Z.items.n) Z.zone = 2; else nudge_start(&Z.nudge, k); }
    else if (k == K_BACK) return 0;
    paint(); return 1; }
  if (k == K_RIGHT) { if (Z.idx % cols < cols - 1 && Z.idx < Z.items.n - 1) Z.idx++; else nudge_start(&Z.nudge, k); }
  else if (k == K_LEFT) { if (Z.idx % cols > 0) Z.idx--; else nudge_start(&Z.nudge, k); }
  else if (k == K_DOWN) { if (Z.idx + cols < Z.items.n) Z.idx += cols; else if (Z.idx / cols < (Z.items.n - 1) / cols) Z.idx = Z.items.n - 1; else nudge_start(&Z.nudge, k); }
  else if (k == K_UP) { if (Z.idx >= cols) Z.idx -= cols; else Z.zone = ncat() > 1 ? 1 : 0; if (Z.zone == 1) Z.ci = Z.sel[Z.type]; if (Z.zone == 0) Z.bi = Z.type; }
  else if (k == K_BACK) return 0;
  paint(); return 1;
}
static void tick(float dt) {
  if (Z.built && Z.ready != iptv_channels_ready()) { defs_load(); request(); chips_layout(); paint(); } /* the account's addon came in or went (a refresh) */
  if ((Z.pendType >= 0 || Z.pendCat >= 0) && app_now() >= Z.pendAt) { int t = Z.pendType, c = Z.pendCat; Z.pendType = Z.pendCat = -1; if (t >= 0) choose_type(t); else choose_cat(c); }
  tween_tick(&Z.chipX, dt); tween_tick(&Z.gridY, dt); timer_tick(&Z.gridIn, dt); nudge_tick(&Z.nudge, dt);
}
/* the pointer */
static void btn_focus(int i, int b) { (void)b; int was = topNav.active; topNav.active = 0; if (was || Z.zone != 0 || Z.bi != i) { Z.zone = 0; Z.bi = i; paint(); } }
static void chip_focus(int i, int b) { (void)b; int was = topNav.active; topNav.active = 0; if (was || Z.zone != 1 || Z.ci != i) { Z.zone = 1; Z.ci = i; paint(); } }
static void btn_act(int i, int b) { btn_focus(i, b); Z.pendType = Z.pendCat = -1; choose_type(i); }      /* a click or a tap: it applies (a hover only moves the highlight) */
static void chip_act(int i, int b) { chip_focus(i, b); Z.pendType = Z.pendCat = -1; choose_cat(i); }
static void card_focus(int i, int b) { (void)b; int was = topNav.active; topNav.active = 0; if (was || Z.zone != 2 || Z.idx != i) { Z.zone = 2; Z.idx = i; paint(); } }

/* ---- drawing ---- */
static float btn_w(int i) { return text_width(T(TY_LB[i]), 30, 600, 0) + 34 + 28 + 44; }
static void draw_card(const Item *it, float x, float y, int focus) {
  const Geo *g = geo(); int live = Z.type == 0; float r = CARD_R;
  if (live) { /* a channel: its logo on a quiet tile, its name under it */
    gfx_rrect(x, y, g->w, g->h, r, WHITE_A(focus ? 46 : 26));
    const char *src = it->logo[0] ? it->logo : it->poster; float s = 96;
    GLuint t = src[0] ? img_get_shaped(src, (int)s, (int)s, 10, 0) : 0; int failed = !t && (!src[0] || img_shaped_failed(src, (int)s, (int)s, 10, 0));
    if (!failed) ph_picture(t, x + (g->w - s) / 2, y + 18, s, s, 10, WHITE_A(255)); else card_standin(it, x + (g->w - s) / 2, y + 18, s, s, 10, 0, 0);
    text_draw(it->name, x + g->w / 2, y + 18 + s + 14, 22, focus ? 700 : 500, WHITE_A(focus ? 255 : 217), 0, g->w - 24, ALIGN_CENTER);
    return; }
  { const char *src = it->poster; int W = (int)g->w, H = (int)g->h; GLuint t = src[0] ? img_get_shaped(src, W, H, (int)r, 0) : 0;
    int failed = !t && (!src[0] || img_shaped_failed(src, W, H, (int)r, 0));
    if (!failed) ph_picture(t, x, y, g->w, g->h, r, WHITE_A(255)); else card_standin(it, x, y, g->w, g->h, r, 0, 0); }
  text_draw(it->name, x + g->w / 2, y + g->h + 12, 22, focus ? 700 : 500, WHITE_A(focus ? 255 : 204), 0, g->w, ALIGN_CENTER);
}
static void draw(void) {
  int rtl = app_rtl(); int al = rtl ? ALIGN_RIGHT : ALIGN_LEFT; float hx = rtl ? SB_W - 48 : 48;
  gfx_rect(0, 0, SB_W, SB_H, RGBA(12, 11, 17, 235));
  /* the type buttons */
  { float x = 48; float nx = Z.zone == 0 ? nudge_x(&Z.nudge) : 0, ny = Z.zone == 0 ? nudge_y(&Z.nudge) : 0;
    for (int i = 0; i < NTYPE; i++) { float w = btn_w(i); float bx = rtl ? SB_W - x - w : x; int f = Z.zone == 0 && Z.bi == i, cur = Z.type == i;
      hit_add(bx, TOP_Y, w, BTN_H, btn_focus, btn_act, i, 0);
      if (f) gfx_rrect(bx + nx, TOP_Y + ny, w, BTN_H, BTN_H / 2, WHITE_A(255)); else if (cur) gfx_rrect(bx, TOP_Y, w, BTN_H, BTN_H / 2, WHITE_A(41));
      uint32_t fg = f ? RGB(0x15, 0x13, 0x1c) : WHITE_A(255); float ix = rtl ? bx + w - 22 - 34 : bx + 22;
      icon_draw(TY_IC[i], ix + (f ? nx : 0), TOP_Y + 19 + (f ? ny : 0), 34, fg);
      text_draw(T(TY_LB[i]), rtl ? ix - 14 + (f ? nx : 0) : ix + 34 + 14 + (f ? nx : 0), TOP_Y + BTN_H / 2 - text_line_height(30) / 2.0f + (f ? ny : 0), 30, 600, fg, 0, 0, al);
      x += w + 16; } }
  /* the chips: every catalog of the kind, the row scrolls to keep the focus in sight */
  gfx_clip_push(0, CHIP_Y - 6, SB_W, CHIP_H + 12);
  if (ncat()) { float nx = Z.zone == 1 ? nudge_x(&Z.nudge) : 0, ny = Z.zone == 1 ? nudge_y(&Z.nudge) : 0; float sc = Z.chipX.v;
    for (int i = 0; i < ncat(); i++) { float w = chip_w(i), l = 48 + sc + Z.cx[i]; float bx = rtl ? SB_W - l - w : l; if (bx > SB_W || bx + w < 0) continue;
      int f = Z.zone == 1 && Z.ci == i, cur = Z.sel[Z.type] == i; hit_add(bx, CHIP_Y, w, CHIP_H, chip_focus, chip_act, i, 0);
      if (f) gfx_rrect(bx + nx, CHIP_Y + ny, w, CHIP_H, CHIP_H / 2, WHITE_A(255)); else if (cur) gfx_rrect(bx, CHIP_Y, w, CHIP_H, CHIP_H / 2, WHITE_A(41)); else gfx_rrect(bx, CHIP_Y, w, CHIP_H, CHIP_H / 2, WHITE_A(18));
      text_draw(Z.defs[Z.type][i].title, bx + w / 2 + (f ? nx : 0), CHIP_Y + CHIP_H / 2 - text_line_height(24) / 2.0f + (f ? ny : 0), 24, 600, f ? RGB(0x15, 0x13, 0x1c) : WHITE_A(cur ? 255 : 217), 0, w - 24, ALIGN_CENTER); } }
  gfx_clip_pop();
  /* the grid */
  gfx_clip_push(0, GRID_TOP, SB_W, SB_H - GRID_TOP);
  if (!ncat()) { float y = GRID_TOP + 60;
    int on = iptv_configured();
    text_draw(on ? T("Nothing here yet") : T("No IPTV account yet."), hx, y, 32, 600, WHITE_A(217), 0, SB_W - 96, al);
    text_draw(on ? T("This account has none of these. Try another kind.") : T("Add your IPTV account in Settings to see its channels, movies and series here."), hx, y + text_line_height(32) + 10, 26, 400, WHITE_A(191), 0, SB_W - 96, al); }
  else if (Z.loading) text_draw(T("Loading\xe2\x80\xa6"), hx, GRID_TOP + 60, 30, 500, WHITE_A(191), 0, SB_W - 96, al);
  else if (Z.failed) text_draw(T("The server did not answer."), hx, GRID_TOP + 60, 30, 500, WHITE_A(191), 0, SB_W - 96, al);
  else if (!Z.items.n) text_draw(T("This catalog is empty."), hx, GRID_TOP + 60, 30, 500, WHITE_A(191), 0, SB_W - 96, al);
  { const Geo *g = geo(); float gy = Z.gridY.v; int rows = (Z.items.n + g->cols - 1) / g->cols, r0 = (int)(-gy / g->rowh + 0.5f);
    float gx = Z.zone == 2 ? nudge_x(&Z.nudge) : 0, gyn = Z.zone == 2 ? nudge_y(&Z.nudge) : 0;
    for (int pass = 0; pass < 2; pass++) for (int r = r0 - 1; r <= r0 + 3; r++) { if (r < 0 || r >= rows) continue; float y = GRID_TOP + 20 + r * g->rowh + gy; if (y > SB_H || y + g->h < GRID_TOP) continue;
      for (int c = 0; c < g->cols; c++) { int i = r * g->cols + c; if (i >= Z.items.n) break; int isF = Z.zone == 2 && i == Z.idx; if (isF != pass) continue; float x = col_x(c);
        hit_add(x, y, g->w, g->h + (Z.type ? 40 : 0), card_focus, NULL, i, 0);
        float ia = 1, iy = 0; if (Z.gridIn.on) { float t = Z.gridIn.t - (c < 5 ? c * 0.03f : 0.15f); float k = clampf(t / 0.3f, 0, 1); k = 1 - powf(1 - k, 4); ia = k; iy = 24 * (1 - k); }
        if (ia < 1) gfx_opacity_push(ia);
        float s = isF ? 1.05f : 1; gfx_offset_push(isF ? gx : 0, (isF ? gyn : 0) + iy); gfx_scale_push(s, s, x + g->w / 2, y + g->h / 2);
        if (isF) gfx_ring_out(x, y, g->w, g->h, CARD_R, 4, WHITE_A(255));
        draw_card(&Z.items.items[i], x, y, isF); gfx_scale_pop(); gfx_offset_pop();
        if (ia < 1) gfx_opacity_pop(); } } }
  gfx_clip_pop();
}
static int origin(float *x, float *y) {
  if (Z.zone != 2 || !Z.items.n || topNav.active) return 0; const Geo *g = geo(); int c = Z.idx % g->cols, r = Z.idx / g->cols;
  *x = col_x(c) + g->w / 2; *y = GRID_TOP + 20 + r * g->rowh + Z.gridY.v + g->h / 2; return 1;
}
Screen iptvTabScreen = { enter, NULL, key, tick, draw, focused, NULL, NULL, origin };
