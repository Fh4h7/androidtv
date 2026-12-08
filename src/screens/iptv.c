/* IPTV and commentary: the Xtream account (server, user name, password), a commentary list (an M3U address), the stream chosen from it,
   the time shift and the two volumes. A plain list of rows; OK on a text row opens the keyboard, Left / Right change a value. */
#include "screens/iptv.h"
#include "screens/login.h"
#include "screens/splash.h"
#include "core/iptv.h"
#include "core/keys.h"
#include "core/i18n.h"
#include "core/store.h"
#include "ui/gfx.h"
#include "ui/text.h"
#include "ui/osk.h"
#include "ui/widgets.h"
#include "platform/plat.h"
#include "core/hit.h"
#include <SDL2/SDL.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>

enum { R_SERVER, R_USER, R_PASS, R_KB, R_ADULT, R_CONNECT, R_NLIVE, R_NMOVIE, R_NSERIES, R_LIST, R_LOAD, R_FILE, R_LI0, R_LI1, R_LI2, R_LI3, R_LI4, R_LI5, R_LI6, R_LI7, R_FIND, R_PICK, R_SHIFT, R_ORIG, R_VOL, R_ON, R_FORGET, R_N };
#define RH 68.0f
#define IS_LI(r) ((r) >= R_LI0 && (r) < R_LI0 + IPTV_MAX_LISTS)   /* the rows of the commentary lists kept: OK takes one away */
static struct {
  int foc, editing, fromLogin, hideAdult, sel, connBusy, listBusy, pickBusy;
  char server[200], user[100], pass[100], list[300], find[64], err[200], note[200];
  int cnt[6]; double cntAt;   /* what the account holds (live, films, series offered; then the panel's own totals), -1 not read yet */
  float scroll; Osk osk; Nudge nudge;
} S;

/* the platform answers on Android TV (iptv_atv.c); elsewhere there is nothing to count */
__attribute__((weak)) int iptv_plat_counts(int out[6]) { (void)out; return 0; }

static char *buf_of(int r, size_t *cap) {
  switch (r) { case R_SERVER: *cap = sizeof S.server; return S.server; case R_USER: *cap = sizeof S.user; return S.user; case R_PASS: *cap = sizeof S.pass; return S.pass;
    case R_LIST: *cap = sizeof S.list; return S.list; case R_FIND: *cap = sizeof S.find; return S.find; default: *cap = 0; return NULL; } }
static int is_text(int r) { return r == R_SERVER || r == R_USER || r == R_PASS || r == R_LIST || r == R_FIND; }
static int visible(int r) { if (r == R_PICK || r == R_SHIFT) return 0; if (r == R_NMOVIE || r == R_NSERIES) return 0; /* (films and series are not offered in this fork) */ if (r == R_FORGET || r == R_NLIVE) return iptv_configured(); if (IS_LI(r)) return r - R_LI0 < iptv_lists_n(); if (r == R_FIND || r == R_PICK) return iptv_list_n() > 0 || store_get("commUrl", "")[0]; return 1; }
static int num(const char *k, int def) { const char *v = store_get(k, ""); return v[0] ? atoi(v) : def; }
static void put_num(const char *k, int v) { char b[16]; snprintf(b, sizeof b, "%d", v); store_set(k, b); }

static void load_drafts(void) {
  snprintf(S.server, sizeof S.server, "%s", store_get("iptvServer", "")); snprintf(S.user, sizeof S.user, "%s", store_get("iptvUser", "")); snprintf(S.pass, sizeof S.pass, "%s", store_get("iptvPass", ""));
  S.list[0] = 0; S.hideAdult = strcmp(store_get("iptvHideAdult", "true"), "false") != 0; S.find[0] = 0; S.sel = -1;
  for (int i = 0; i < iptv_list_n(); i++) if (!strcmp(iptv_list_url(i), store_get("commUrl", ""))) S.sel = i;
}
static void choose(int i) {   /* the stream the commentary plays: chosen and switched on, the player told (it starts at once on a live channel) */
  if (i < 0 || i >= iptv_list_n()) return; S.sel = i; iptv_comment_choose(i); }

static void enter(const void *p) {
  memset(&S, 0, sizeof S); S.fromLogin = p == IPTV_FROM_LOGIN; S.editing = -1; for (int i = 0; i < 6; i++) S.cnt[i] = -1; load_drafts(); S.foc = R_SERVER;
  if (iptv_lists_n() && !iptv_list_n()) { iptv_lists_reload(); S.listBusy = 1; }   /* (the kept lists come back by themselves) */
}
static void leave(void) { SDL_StopTextInput(); S.editing = -1; store_flush(); }

static void connect_now(void) {
  if (S.connBusy) return;
  if (!S.server[0] || !S.user[0] || !S.pass[0]) { snprintf(S.err, sizeof S.err, "%s", T("Enter the server, the user name and the password")); return; }
  S.err[0] = 0; S.note[0] = 0; S.connBusy = 1; iptv_connect(S.server, S.user, S.pass, S.hideAdult); toast(T("Checking the account…"), 1500, NULL); }
static void after_connect(void) {
  toast(T("Connected"), 2000, NULL);
  if (S.fromLogin) { app_splash_done = 0; splash_start(1, app_now()); topNav.idx = NAV_IPTV; app_go(SCR_IPTVTAB, NULL, 1); }   /* (the first start: on to the channels) */
  else snprintf(S.note, sizeof S.note, "%s", T("The channels are in the Live TV tab"));
}
static void add_list(const char *src) {   /* one more list kept (core/iptv.c reads them all again); what was typed is cleared once it is in */
  int r = iptv_lists_add(src);
  if (r == 1) { S.err[0] = 0; S.list[0] = 0; S.listBusy = 1; toast(T("List added"), 1800, NULL); }
  else if (r == 2) snprintf(S.err, sizeof S.err, "%s", T("This list is already added"));
  else if (r < 0) snprintf(S.err, sizeof S.err, "%s", T("As many lists as can be kept are added: remove one first"));
  else snprintf(S.err, sizeof S.err, "%s", T("Enter the address or the file path of the commentary list"));
}
static void act(int r) {
  switch (r) {
    case R_KB: store_set("kbSystem", strcmp(store_get("kbSystem", "true"), "false") ? "false" : "true"); break;
    case R_ADULT: S.hideAdult = !S.hideAdult; store_set("iptvHideAdult", S.hideAdult ? "true" : "false"); break;
    case R_CONNECT: connect_now(); break;
    case R_LOAD: if (!S.list[0]) { snprintf(S.err, sizeof S.err, "%s", T("Enter the address or the file path of the commentary list")); break; }
      add_list(S.list); break;
    case R_FILE: if (S.pickBusy) break; S.err[0] = 0; S.pickBusy = 1; iptv_pick_file(); break;
    case R_ON: if (!store_get("commUrl", "")[0]) { toast(T("Pick a commentary stream first"), 2200, NULL); break; } iptv_comment_toggle(); break;
    case R_LI0: case R_LI1: case R_LI2: case R_LI3: case R_LI4: case R_LI5: case R_LI6: case R_LI7: {   /* a kept list taken away; the focus stays beside it */
      int i = r - R_LI0; iptv_lists_remove(i); int n = iptv_lists_n(); S.foc = n > 0 ? R_LI0 + (i < n ? i : n - 1) : R_FILE; S.err[0] = 0; S.listBusy = n > 0; toast(T("List removed"), 1800, NULL); break; }
    case R_FORGET: iptv_forget(); load_drafts(); toast(T("IPTV account removed"), 2000, NULL); break;
    default: break; }
}
static void adjust(int r, int d) {   /* Left / Right on a value row */
  if (r == R_PICK && iptv_list_n() > 0) { int i = iptv_list_find(S.find, S.sel < 0 ? (d > 0 ? -1 : 0) : S.sel, d); if (i >= 0) choose(i); }
  else if (r == R_SHIFT) { iptv_comment_nudge(d * 500); }
  else if (r == R_ORIG) { int v = num("commOrig", 15) + d * 5; if (v < 0) v = 0; if (v > 100) v = 100; put_num("commOrig", v); iptv_comment_apply(); }
  else if (r == R_VOL) { int v = num("commVol", 100) + d * 5; if (v < 0) v = 0; if (v > 100) v = 100; put_num("commVol", v); iptv_comment_apply(); }
  else if (r == R_ADULT || r == R_ON || r == R_KB) act(r);
}
static void done_editing(void) {
  int r = S.editing; S.editing = -1; SDL_StopTextInput(); osk_close(&S.osk);
  if (r == R_FIND && S.find[0] && iptv_list_n() > 0) { int i = iptv_list_find(S.find, -1, 1); if (i >= 0) choose(i); else toast(T("Nothing with that name in the list"), 2000, NULL); }
}
static int nextvis(int from, int d) { int r = from; for (int k = 0; k < R_N; k++) { r += d; if (r < 0 || r >= R_N) return from; if (visible(r)) return r; } return from; }
static int key(int k) {
  if (S.editing >= 0 && S.osk.open) { size_t cap; char *f = buf_of(S.editing, &cap); int r = osk_key(&S.osk, k, f, cap);
    if (r == 2) done_editing(); else if (!r && k == K_UP) { S.editing = -1; osk_close(&S.osk); SDL_StopTextInput(); } return 1; }
  if (S.editing >= 0) { size_t cap; char *f = buf_of(S.editing, &cap);
    if (k == K_BACK) { size_t n = strlen(f); if (n) { n--; while (n && (f[n] & 0xc0) == 0x80) n--; f[n] = 0; } else { S.editing = -1; SDL_StopTextInput(); } return 1; }
    if (k == K_OK || k == K_DOWN) { done_editing(); return 1; } if (k == K_UP) { S.editing = -1; SDL_StopTextInput(); return 1; } return 1; }
  if (k == K_BACK) return 0;   /* back to where it was opened from */
  if (k == K_DOWN) { int r = nextvis(S.foc, 1); if (r == S.foc) nudge_start(&S.nudge, k); S.foc = r; return 1; }
  if (k == K_UP) { int r = nextvis(S.foc, -1); if (r == S.foc) nudge_start(&S.nudge, k); S.foc = r; return 1; }
  if (k == K_LEFT || k == K_RIGHT) { if (S.foc == R_PICK || S.foc == R_SHIFT || S.foc == R_ORIG || S.foc == R_VOL || S.foc == R_ADULT || S.foc == R_ON || S.foc == R_KB) adjust(S.foc, k == K_RIGHT ? 1 : -1); else nudge_start(&S.nudge, k); return 1; }
  if (k == K_OK) { if (is_text(S.foc)) { S.editing = S.foc; if (plat_text_input()) SDL_StartTextInput(); else osk_open(&S.osk); } else if (S.foc == R_PICK || S.foc == R_SHIFT || S.foc == R_ORIG || S.foc == R_VOL) adjust(S.foc, 1); else act(S.foc); return 1; }
  return 1;
}
static void text(const char *s) {
  if (S.editing < 0) return; size_t cap; char *f = buf_of(S.editing, &cap); if (!f) return;
  if (!strcmp(s, "\b")) { size_t n = strlen(f); while (n && ((unsigned char)f[n - 1] & 0xc0) == 0x80) n--; if (n) n--; f[n] = 0; return; }
  size_t n = strlen(f), l = strlen(s); if (n + l + 1 < cap) memcpy(f + n, s, l + 1);
}
static void tick(float dt) {
  nudge_tick(&S.nudge, dt); osk_tick(&S.osk, dt);
  if (iptv_configured() && app_now() - S.cntAt > 1.0) { int c[6]; S.cntAt = app_now(); if (iptv_plat_counts(c)) for (int i = 0; i < 6; i++) S.cnt[i] = c[i]; }   /* (the lists are read in the background: asked again each second) */
  if (S.connBusy) { char why[200]; int st = iptv_connect_state(why, sizeof why); if (st == 2) { S.connBusy = 0; load_drafts(); after_connect(); } else if (st < 0) { S.connBusy = 0; snprintf(S.err, sizeof S.err, "%s", T(why)); } else if (st == 0) S.connBusy = 0; }
  if (S.pickBusy) { char pth[300]; int st = iptv_pick_state(pth, sizeof pth);
    if (st == 2) { S.pickBusy = 0; S.err[0] = 0; add_list(pth); }   /* (the copy the app keeps: one more list, read like any list) */
    else if (st < 0) { S.pickBusy = 0; snprintf(S.err, sizeof S.err, "%s", T(pth)); } else if (st == 0) S.pickBusy = 0; }   /* (0: the picker was closed without a file) */
  if (S.listBusy) { char why[200]; int st = iptv_list_state(why, sizeof why);
    if (st == 2) { S.listBusy = 0; for (int i = 0; i < iptv_list_n(); i++) if (!strcmp(iptv_list_url(i), store_get("commUrl", ""))) S.sel = i;
      char m[96]; snprintf(m, sizeof m, "%d %s", iptv_list_n(), T("streams in the list")); toast(m, 2000, NULL); }
    else if (st < 0) { S.listBusy = 0; snprintf(S.err, sizeof S.err, "%s", T(why)); } else if (st == 0) S.listBusy = 0; }
  /* the focused row kept in view */
  float want = (S.foc - 3) * RH; if (want < 0) want = 0; S.scroll += (want - S.scroll) * (dt > 0.05f ? 0.5f : dt * 10);
}
static void focus_row(int r, int b) { (void)b; if (S.editing >= 0) return; S.foc = r; }
static void click_row(int r, int b) { (void)b; if (S.editing >= 0) return; S.foc = r; key(K_OK); }

static const char *label(int r) {
  switch (r) { case R_SERVER: return T("Server"); case R_USER: return T("User name"); case R_PASS: return T("Password"); case R_KB: return T("Keyboard"); case R_ADULT: return T("Hide adult categories"); case R_CONNECT: return T("Connect");
    case R_LIST: return T("Add a commentary list (link or file path)"); case R_LOAD: return T("Add the list"); case R_FILE: return T("Choose an M3U file"); case R_FIND: return T("Find in the list"); case R_PICK: return T("Commentary stream");
    case R_NLIVE: return T("Live channels"); case R_NMOVIE: return T("Movies"); case R_NSERIES: return T("Series");
    case R_SHIFT: return T("Time shift"); case R_ORIG: return T("The channel’s own sound"); case R_VOL: return T("Commentary sound"); case R_ON: return T("Commentary"); case R_FORGET: return T("Remove the IPTV account"); }
  if (IS_LI(r)) { static char nm[IPTV_MAX_LISTS][110]; char *b = nm[r - R_LI0]; iptv_lists_name(r - R_LI0, b, sizeof nm[0]); return b; }
  return ""; }
static void value(int r, char *o, size_t cap) {
  o[0] = 0;
  if (IS_LI(r)) { snprintf(o, cap, "%s", T("Remove")); return; }
  switch (r) {
    case R_SERVER: snprintf(o, cap, "%s", S.server); break; case R_USER: snprintf(o, cap, "%s", S.user); break;
    case R_PASS: { size_t n = 0; for (const char *p = S.pass; *p; p++) if ((*p & 0xc0) != 0x80) n++; for (size_t i = 0; i < n && i + 4 < cap && i < 30; i++) { o[i * 3] = (char)0xe2; o[i * 3 + 1] = (char)0x80; o[i * 3 + 2] = (char)0xa2; o[i * 3 + 3] = 0; if (i * 3 + 7 >= cap) break; } break; }
    case R_KB: snprintf(o, cap, "%s", strcmp(store_get("kbSystem", "true"), "false") ? T("System keyboard") : T("App keyboard")); break;
    case R_ADULT: snprintf(o, cap, "%s", S.hideAdult ? T("Yes") : T("No")); break;
    case R_LIST: snprintf(o, cap, "%s", S.list); break; case R_FIND: snprintf(o, cap, "%s", S.find); break;
    case R_PICK: if (S.sel >= 0 && S.sel < iptv_list_n()) snprintf(o, cap, "%s  (%d/%d)", iptv_list_name(S.sel), S.sel + 1, iptv_list_n()); else snprintf(o, cap, "%s", store_get("commName", "") [0] ? store_get("commName", "") : T("None")); break;
    case R_SHIFT: { int ms = iptv_comment_shift(); snprintf(o, cap, "%d.%d s", ms / 1000, (ms % 1000) / 100); break; }
    case R_ORIG: snprintf(o, cap, "%d %%", num("commOrig", 15)); break; case R_VOL: snprintf(o, cap, "%d %%", num("commVol", 100)); break;
    case R_ON: { int st = iptv_comment_state(); snprintf(o, cap, "%s", !iptv_comment_on() ? T("Off") : st == 3 ? T("Failed") : st == 1 ? T("Starting…") : T("On")); break; }
    case R_CONNECT: if (S.connBusy) snprintf(o, cap, "%s", T("Checking…")); else if (iptv_configured()) { int n = iptv_channels_ready(); if (n > 0) snprintf(o, cap, "%s · %d %s", T("Connected"), n, T("categories")); else if (iptv_last_error()[0]) snprintf(o, cap, "%s", iptv_last_error()); else snprintf(o, cap, "%s", T("Connected")); } break;
    case R_NLIVE: case R_NMOVIE: case R_NSERIES: { int k = r - R_NLIVE, shown = S.cnt[k], all = S.cnt[k + 3];
      if (shown < 0 && all < 0) snprintf(o, cap, "%s", T("Loading…")); else if (shown < 0) snprintf(o, cap, "%d", all);
      else if (all > shown) snprintf(o, cap, "%d  (%d %s)", shown, all - shown, T("hidden")); else snprintf(o, cap, "%d", shown); break; }
    case R_LOAD: if (S.listBusy) snprintf(o, cap, "%s", T("Loading…")); break;
    case R_FILE: if (S.pickBusy) snprintf(o, cap, "%s", T("Choosing…")); break;
    default: break; }
}
static void draw(void) {
  int rtl = app_rtl(); gfx_rect(0, 0, SB_W, SB_H, PAGE | 0xff000000u); login_glows_draw();
  float W = 1280, X = SB_W / 2 - W / 2, y0 = 150 - S.scroll; if (S.editing >= 0) y0 -= 0;
  gfx_clip_push(0, 120, SB_W, SB_H - 120 - (S.osk.a.v > 0.001f ? 0 : 0));
  float y = y0; int shown = 0;
  for (int r = 0; r < R_N; r++) {
    if (!visible(r)) continue;
    if (r == R_SERVER || r == R_LIST) { const char *h = r == R_SERVER ? T("IPTV account (Xtream)") : T("Commentary over a channel"); y += shown ? 22 : 0; text_draw(h, rtl ? X + W : X, y, 30, 700, WHITE_A(200), 0, W, rtl ? ALIGN_RIGHT : ALIGN_LEFT); y += 46; }
    int foc = S.foc == r && S.editing < 0, edit = S.editing == r; char v[320]; value(r, v, sizeof v);
    float nx = foc ? nudge_x(&S.nudge) : 0, ny = foc ? nudge_y(&S.nudge) : 0; int actionRow = r == R_CONNECT || r == R_LOAD || r == R_FILE || r == R_FORGET;
    if (y > 100 && y < SB_H) { hit_add(X, y, W, RH - 8, focus_row, click_row, r, 0); }
    gfx_rrect(X + nx, y + ny, W, RH - 8, 18, WHITE_A(foc || edit ? 44 : 18)); if (foc || edit) gfx_ring(X + nx, y + ny, W, RH - 8, 18, 2.5f, ACC | 0xff000000u);
    float lw = actionRow ? W - 60 : 470; text_draw(label(r), rtl ? X + W - 28 + nx : X + 28 + nx, y + 13 + ny, 28, actionRow ? 700 : 500, WHITE_A(255), 0, lw, rtl ? ALIGN_RIGHT : ALIGN_LEFT);
    if (!actionRow || v[0]) { float vx = rtl ? X + 28 + nx : X + 28 + 470 + 20 + nx, vw = W - 56 - 470 - 20; if (actionRow) { vx = rtl ? X + 28 + nx : X + W - 28 - 300 + nx; vw = 300; }
      text_draw(v[0] ? v : (is_text(r) ? T("Tap OK to type") : ""), vx, y + 13 + ny, 28, 400, WHITE_A(v[0] ? 235 : 110), 0, vw, rtl ? ALIGN_LEFT : (actionRow ? ALIGN_RIGHT : ALIGN_LEFT)); }
    if (edit && ((int)(app_now() * 2) & 1)) { float cw = text_width(v, 28, 400, 0); float cx = (rtl ? X + 28 : X + 28 + 470 + 20) + cw + 2; gfx_rect(cx, y + 15, 3, text_line_height(28) - 4, WHITE_A(255)); }
    y += RH; shown++;
  }
  y += 14; if (S.err[0]) text_draw(S.err, rtl ? X + W : X, y, 26, 400, RGB(0xff, 0x9a, 0x9a), 0, W, rtl ? ALIGN_RIGHT : ALIGN_LEFT), y += 40;
  if (S.note[0]) text_draw(S.note, rtl ? X + W : X, y, 26, 400, WHITE_A(190), 0, W, rtl ? ALIGN_RIGHT : ALIGN_LEFT), y += 40;
  text_draw(T("In a live channel with a commentary on, Left and Right move the time shift"), rtl ? X + W : X, y, 24, 400, WHITE_A(130), 0, W, rtl ? ALIGN_RIGHT : ALIGN_LEFT);
  gfx_clip_pop();
  if (S.editing >= 0 && S.osk.a.v > 0.001f) { float kw = 10 * 76 + 9 * 8; gfx_rect(0, SB_H - osk_height() - 60, SB_W, osk_height() + 60, PAGE | 0xf2000000u); osk_draw(&S.osk, SB_W / 2 - kw / 2, SB_H - osk_height() - 30, kw); }
}
Screen iptvScreen = { enter, leave, key, tick, draw, NULL, NULL, text };
