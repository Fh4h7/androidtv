/* Local files: folders first, then videos; OK opens a folder or picks a video; Back goes up one folder.
   Nothing here touches live TV. */
#define _FILE_OFFSET_BITS 64
#include "screens/files.h"
#include "core/app.h"
#include "core/store.h"
#include "core/keys.h"
#include "core/i18n.h"
#include "core/hit.h"
#include "ui/gfx.h"
#include "ui/text.h"
#include "ui/widgets.h"
#include "ui/sound.h"
#include "screens/player.h"
#include <ctype.h>
#include <dirent.h>
#include <errno.h>
#include <sys/stat.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <strings.h>

#define MAXE 1500
#define ROW_H 84.0f
#define LIST_TOP 190.0f
#define VIS 9
typedef struct { char name[256]; char path[768]; int dir; } Ent;
static struct {
  Ent *e; int n, inited; char cwd[768]; int atRoot, idx, depth, stack[32], nsubs;
  int err, hidden, ndir, nstatfail; char hid[6][120]; Tween y; Nudge nudge; double scanAt; char subs[8][1024];
} FL;

static int ext_is(const char *n, const char *e) { size_t a = strlen(n), b = strlen(e); return a > b && !strcasecmp(n + a - b, e); }
static int is_video(const char *n) {
  static const char *X[] = { ".mp4", ".mkv", ".m4v", ".mov", ".avi", ".ts", ".m2ts", ".mts", ".flv", ".3gp", ".vob", ".ogv", ".divx", ".iso", ".webm", ".wmv", ".mpg", ".mpeg" };
  for (size_t i = 0; i < sizeof X / sizeof *X; i++) if (ext_is(n, X[i])) return 1;
  return 0; }
static int is_sub(const char *n) { return ext_is(n, ".srt") || ext_is(n, ".vtt"); }

int files_find_subs(const char *video, char (*out)[1024], int max) {
  char dir[1024], base[256]; const char *sl = strrchr(video, '/'); if (!sl) return 0;
  size_t dl = (size_t)(sl - video); if (dl >= sizeof dir) return 0; memcpy(dir, video, dl); dir[dl] = 0;
  snprintf(base, sizeof base, "%s", sl + 1); char *dot = strrchr(base, '.'); if (dot) *dot = 0;
  size_t bl = strlen(base); if (!bl) return 0;
  DIR *d = opendir(dir); if (!d) return 0; int n = 0; struct dirent *de;
  for (int pass = 0; pass < 2; pass++) { rewinddir(d);   /* the files named like the film first, then every other subtitle in the folder */
    while (n < max && (de = readdir(d))) { if (!is_sub(de->d_name)) continue; int same = !strncasecmp(de->d_name, base, bl); if (same != (pass == 0)) continue; snprintf(out[n++], 1024, "%s/%s", dir, de->d_name); } }
  closedir(d); return n; }

static int f_cmp(const void *a, const void *b) { const Ent *x = a, *y = b; if (x->dir != y->dir) return y->dir - x->dir; return strcasecmp(x->name, y->name); }
static void f_add(const char *name, const char *path, int dir) {
  if (FL.n >= MAXE) return; Ent *e = &FL.e[FL.n++];
  snprintf(e->name, sizeof e->name, "%s", name); snprintf(e->path, sizeof e->path, "%s", path); e->dir = dir; }
static int readable(const char *p) { DIR *d = opendir(p); if (!d) return 0; closedir(d); return 1; }
static int seen(const char *p) { for (int i = 0; i < FL.n; i++) if (!strcmp(FL.e[i].path, p)) return 1; return 0; }
static void add_vol(const char *name, const char *path) {   /* dir 1: opens; dir 2: the drive is there but the app may not read it yet */
  if (seen(path)) return; int ok = readable(path); char nm[300];
  if (ok) snprintf(nm, sizeof nm, "%s", name); else snprintf(nm, sizeof nm, "%s  (%s)", name, T("OK: allow access"));
  f_add(nm, path, ok ? 1 : 2); }
#ifdef __ANDROID__
extern void atv_call_int(const char *name, int v);
#endif
static void f_ask(void) {
#ifdef __ANDROID__
  atv_call_int("filesAsk", 0);
#endif
  toast(T("Allow All files access for this app, then come back"), 4000, NULL); }
static int recentView;   /* 1: the "Recently watched" list is showing */
#define MAXR 12
static void recent_add(const char *path) {   /* this file first, then the earlier ones (each once), kept in the app's own store */
  char buf[MAXR * 770]; size_t o = (size_t)snprintf(buf, sizeof buf, "%s", path); int n = 1; const char *all = store_get("filesRecent", "");
  for (const char *p = all; *p && n < MAXR; ) { size_t l = strcspn(p, "\n"); if (l && l < 768 && !(l == strlen(path) && !strncmp(p, path, l))) { o += (size_t)snprintf(buf + o, sizeof buf - o, "\n%.*s", (int)l, p); n++; } p += l; if (*p == '\n') p++; }
  store_set("filesRecent", buf); }
static void f_recent(void) {
  FL.n = 0; FL.atRoot = 0; recentView = 1; snprintf(FL.cwd, sizeof FL.cwd, "%s", T("Recently watched"));
  for (const char *p = store_get("filesRecent", ""); *p; ) { size_t l = strcspn(p, "\n");
    if (l && l < 768) { char path[768]; memcpy(path, p, l); path[l] = 0; struct stat st; if (!stat(path, &st) && S_ISREG(st.st_mode)) { const char *sl = strrchr(path, '/'); f_add(sl ? sl + 1 : path, path, 0); } }
    p += l; if (*p == '\n') p++; } }
static void f_root(void) {
  FL.n = 0; FL.atRoot = 1; FL.cwd[0] = 0; recentView = 0;
  if (store_get("filesRecent", "")[0]) f_add(T("Recently watched"), "", 3);
  add_vol(T("Internal storage"), "/storage/emulated/0");
  FILE *m = fopen("/proc/mounts", "r");
  if (m) { char l[1024];
    while (fgets(l, sizeof l, m)) { char dev[256], mp[512]; const char *base;
      if (sscanf(l, "%255s %511s", dev, mp) != 2) continue;
      if (!strncmp(mp, "/storage/", 9)) base = mp + 9; else if (!strncmp(mp, "/mnt/media_rw/", 14)) base = mp + 14; else continue;
      if (!*base || strchr(base, '/') || !strcmp(base, "emulated") || !strcmp(base, "self")) continue;
      char path[600]; snprintf(path, sizeof path, "/storage/%s", base);
      if (!readable(path)) { char alt[600]; snprintf(alt, sizeof alt, "/mnt/media_rw/%s", base); if (readable(alt)) { add_vol(base, alt); continue; } }
      add_vol(base, path); }
    fclose(m); }
  { const char *roots[2] = { "/storage", "/mnt/media_rw" };
    for (int r = 0; r < 2; r++) { DIR *d = opendir(roots[r]); if (!d) continue; struct dirent *de;
      while ((de = readdir(d))) { const char *n = de->d_name; if (n[0] == '.' || !strcmp(n, "self") || !strcmp(n, "emulated")) continue;
        char p[768]; snprintf(p, sizeof p, "%s/%s", roots[r], n); add_vol(n, p); }
      closedir(d); } } }
static void f_dir(const char *path) {
  FL.n = 0; FL.atRoot = 0; FL.err = 0; FL.hidden = 0; FL.ndir = 0; FL.nstatfail = 0; memset(FL.hid, 0, sizeof FL.hid); snprintf(FL.cwd, sizeof FL.cwd, "%s", path);
  DIR *d = opendir(path); if (!d) { FL.err = errno ? errno : 1; return; } struct dirent *de;
  while ((de = readdir(d))) { const char *n = de->d_name; if (n[0] == '.') continue;
    char p[768]; snprintf(p, sizeof p, "%s/%s", path, n); struct stat st; int ok = !stat(p, &st);
    int isdir = ok ? S_ISDIR(st.st_mode) : de->d_type == DT_DIR;
    int isreg = ok ? S_ISREG(st.st_mode) : (de->d_type == DT_REG || de->d_type == DT_UNKNOWN || de->d_type == DT_LNK);
    if (isdir) f_add(n, p, 1); else if (isreg && is_video(n)) f_add(n, p, 0); else { if (FL.hidden < 6) snprintf(FL.hid[FL.hidden], sizeof FL.hid[0], "%s", n); FL.hidden++; } if (!ok) FL.nstatfail++; }
  closedir(d); qsort(FL.e, (size_t)FL.n, sizeof(Ent), f_cmp); }

static void f_paint(void) {
  float want = FL.idx > 3 ? -(FL.idx - 3) * ROW_H : 0, lo = -(FL.n - VIS) * ROW_H; if (lo > 0) lo = 0; if (want < lo) want = lo;
  tween_to(&FL.y, want, 0.25f, EASE_OUT);
  FL.nsubs = 0; if (FL.idx >= 0 && FL.idx < FL.n && !FL.e[FL.idx].dir) FL.nsubs = files_find_subs(FL.e[FL.idx].path, FL.subs, 8); }

static void urlenc(const char *s, char *o, size_t cap) {
  static const char H[] = "0123456789ABCDEF"; size_t n = 0;
  for (; *s && n + 4 < cap; s++) { unsigned char c = (unsigned char)*s;
    if ((c >= 'A' && c <= 'Z') || (c >= 'a' && c <= 'z') || (c >= '0' && c <= '9') || strchr("-_.~/", c)) o[n++] = (char)c;
    else { o[n++] = '%'; o[n++] = H[c >> 4]; o[n++] = H[c & 15]; } }
  o[n] = 0; }
static void f_play(const Ent *e) {
  Stream st; memset(&st, 0, sizeof st); char enc[2200];
  urlenc(e->path, enc, sizeof enc); snprintf(st.url, sizeof st.url, "file://%s", enc);
  snprintf(st.name, sizeof st.name, "%s", e->name); snprintf(st.filename, sizeof st.filename, "%s", e->name); snprintf(st.addon, sizeof st.addon, "Local files");
  char id[64]; unsigned h = 5381; for (const char *q = e->path; *q; q++) h = h * 33 + (unsigned char)*q; snprintf(id, sizeof id, "local:%08x", h);
  FL.nsubs = files_find_subs(e->path, FL.subs, 8);
  if (FL.nsubs > 0) { static char ub[8][2200], lb[8][8]; const char *u[8], *l[8];
    for (int i = 0; i < FL.nsubs; i++) { char e2[2200]; urlenc(FL.subs[i], e2, sizeof e2); snprintf(ub[i], sizeof ub[i], "file://%s", e2);
      char base[1024]; snprintf(base, sizeof base, "%s", strrchr(FL.subs[i], '/') + 1); char *dot = strrchr(base, '.'); if (dot) *dot = 0; dot = strrchr(base, '.');
      snprintf(lb[i], sizeof lb[i], "und"); if (dot && strlen(dot + 1) >= 2 && strlen(dot + 1) <= 3 && strspn(dot + 1, "abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ") == strlen(dot + 1)) { snprintf(lb[i], sizeof lb[i], "%s", dot + 1); for (char *c = lb[i]; *c; c++) *c = (char)tolower((unsigned char)*c); }
      u[i] = ub[i]; l[i] = lb[i]; }
    player_next_subs(u, l, FL.nsubs); }
  fprintf(stderr, "[files] play %s (%d subtitle files)\n", e->path, FL.nsubs);
  recent_add(e->path);
  app_play(&st, "movie", id, id, 0); }   /* (0: resumes from the saved place) */
static void f_act(void) {
  if (FL.idx < 0 || FL.idx >= FL.n) return; Ent e = FL.e[FL.idx];
  if (e.dir == 2) { f_ask(); return; }
  if (e.dir == 3) { if (FL.depth < 32) FL.stack[FL.depth++] = FL.idx; f_recent(); FL.idx = 0; tween_set(&FL.y, 0); f_paint(); return; }
  if (e.dir) { if (FL.depth < 32) FL.stack[FL.depth++] = FL.idx; f_dir(e.path); FL.idx = 0; tween_set(&FL.y, 0); f_paint(); }
  else f_play(&e); }
static int f_up(void) {
  if (FL.atRoot) return 0;
  if (recentView) { int back = FL.depth > 0 ? FL.stack[--FL.depth] : 0; f_root(); FL.idx = back < FL.n ? back : 0; tween_set(&FL.y, 0); f_paint(); return 1; }
  char p[768]; snprintf(p, sizeof p, "%s", FL.cwd); char *s = strrchr(p, '/');
  int restore = FL.depth > 0 ? FL.stack[--FL.depth] : 0;
  int top = !strcmp(FL.cwd, "/storage/emulated/0") || (!strncmp(FL.cwd, "/storage/", 9) && !strchr(FL.cwd + 9, '/'));
  if (!s || s == p || top) f_root(); else { *s = 0; f_dir(p); }
  FL.idx = restore < FL.n ? restore : 0; tween_set(&FL.y, 0); f_paint(); return 1; }

static void enter(const void *p) {
  (void)p; if (!FL.e) FL.e = malloc(sizeof(Ent) * MAXE); if (!FL.e) return;
  if (!FL.inited) { FL.inited = 1; f_root(); FL.idx = 0; } else { if (FL.atRoot) f_root(); else if (recentView) f_recent(); else f_dir(FL.cwd); if (FL.idx >= FL.n) FL.idx = 0; }
  bg_clear(); tween_set(&FL.y, 0); f_paint(); }
static int key(int k) {
  if (k == K_UP) { if (FL.idx > 0) { FL.idx--; sound_focus(); f_paint(); } else topnav_focus(); return 1; }
  if (k == K_DOWN) { if (FL.idx < FL.n - 1) { FL.idx++; sound_focus(); f_paint(); } else nudge_start(&FL.nudge, k); return 1; }
  if (k == K_LEFT || k == K_RIGHT) { nudge_start(&FL.nudge, k); return 1; }
  if (k == K_OK) { f_act(); return 1; }
  if (k == K_BACK) return f_up();
  return 0; }
static void tick(float dt) { tween_tick(&FL.y, dt); nudge_tick(&FL.nudge, dt);
  if (FL.e && FL.atRoot && app_now() - FL.scanAt > 2.0) { FL.scanAt = app_now(); int was = FL.n; f_root(); if (FL.idx >= FL.n) FL.idx = FL.n ? FL.n - 1 : 0; if (was != FL.n) f_paint(); } }
void files_from_bar(void) { if (FL.idx >= FL.n) FL.idx = 0; f_paint(); }
static void row_focus(int i, int b) { (void)b; int was = topNav.active; topNav.active = 0; if (was || FL.idx != i) { FL.idx = i; f_paint(); } }
static void row_act(int i, int b) { row_focus(i, b); f_act(); }

static void draw(void) {
  int rtl = app_rtl(), al = rtl ? ALIGN_RIGHT : ALIGN_LEFT; float hx = rtl ? SB_W - 120 : 120, RW = SB_W - 240;
  gfx_rect(0, 0, SB_W, SB_H, RGBA(12, 11, 17, 235));
  text_draw(FL.atRoot ? T("Local files") : FL.cwd, hx, 112, 28, 600, WHITE_A(200), 0, RW, al);
  if (!FL.n) text_draw(FL.atRoot ? T("No storage found. Plug in the USB drive and allow the app All files access.") : FL.err ? T("This folder cannot be read. Allow All files access for the app.") : T("No videos in this folder."), hx, LIST_TOP + 20, 28, 500, WHITE_A(191), 0, RW, al);
  if (!FL.n && !FL.atRoot) { char dg[200]; snprintf(dg, sizeof dg, "other files: %d   stat failed: %d   err: %d", FL.hidden, FL.nstatfail, FL.err);
    text_draw(dg, hx, LIST_TOP + 70, 24, 500, WHITE_A(160), 0, RW, al);
    for (int i = 0; i < FL.hidden && i < 6; i++) text_draw(FL.hid[i], hx, LIST_TOP + 110 + i * 36, 24, 500, WHITE_A(160), 0, RW, al); }
  gfx_clip_push(0, LIST_TOP - 8, SB_W, SB_H - LIST_TOP - 90);
  float nx = nudge_x(&FL.nudge), ny = nudge_y(&FL.nudge);
  for (int i = 0; i < FL.n; i++) {
    float y = LIST_TOP + i * ROW_H + FL.y.v; if (y > SB_H || y + ROW_H < LIST_TOP - 8) continue;
    int f = i == FL.idx && !topNav.active; float ox = f ? nx : 0, oy = f ? ny : 0, rh = ROW_H - 8;
    hit_add(120, y, RW, rh, row_focus, row_act, i, 0);
    gfx_rrect(120 + ox, y + oy, RW, rh, 20, f ? WHITE_A(255) : WHITE_A(22));
    gfx_circle(rtl ? SB_W - 160 + ox : 160 + ox, y + rh / 2 + oy, 11, FL.e[i].dir == 2 ? RGB(0xef, 0x3b, 0x3b) : FL.e[i].dir ? ACC : WHITE_A(f ? 120 : 70));
    text_draw(FL.e[i].name, (rtl ? SB_W - 200 : 200) + ox, y + rh / 2 - text_line_height(30) / 2.0f + oy, 30, f ? 700 : 500,
              f ? RGB(0x15, 0x13, 0x1c) : WHITE_A(230), 0, RW - 160, al); }
  gfx_clip_pop();
  if (FL.nsubs) { const char *s = strrchr(FL.subs[0], '/'); char b[400];
    snprintf(b, sizeof b, "%s: %s%s", T("Subtitles"), s ? s + 1 : FL.subs[0], FL.nsubs > 1 ? " +" : "");
    text_draw(b, hx, SB_H - 76, 26, 500, WHITE_A(170), 0, RW, al); } }

Screen filesScreen = { .enter = enter, .key = key, .tick = tick, .draw = draw };
