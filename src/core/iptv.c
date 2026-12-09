#include "core/iptv.h"
#include "core/app.h"
#include "core/i18n.h"
#include "core/json.h"
#include "core/live.h"
#include "core/net.h"
#include "core/store.h"
#include "core/stremio.h"
#include <ctype.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <strings.h>

/* ---- platform defaults (a platform without IPTV support: nothing happens) ---- */
__attribute__((weak)) int   iptv_plat_start(const char *s, const char *u, const char *p, int h) { (void)s; (void)u; (void)p; (void)h; return 0; }
__attribute__((weak)) void  iptv_plat_stop(void) {}
__attribute__((weak)) int   iptv_plat_port(void) { return 0; }
__attribute__((weak)) void  iptv_plat_login(const char *s, const char *u, const char *p, int h) { (void)s; (void)u; (void)p; (void)h; }
__attribute__((weak)) int   iptv_plat_login_state(char *why, size_t cap) { snprintf(why, cap, "%s", "IPTV is not available on this device"); return -1; }
__attribute__((weak)) void  iptv_plat_list_load(const char *u) { (void)u; }
__attribute__((weak)) int   iptv_plat_list_state(char *why, size_t cap) { snprintf(why, cap, "%s", "IPTV is not available on this device"); return -1; }
__attribute__((weak)) char *iptv_plat_list_lines(void) { return NULL; }
__attribute__((weak)) void  iptv_plat_comment_set(const char *u, int d, int o, int c) { (void)u; (void)d; (void)o; (void)c; }
__attribute__((weak)) void  iptv_plat_comment_delay(int ms) { (void)ms; }
__attribute__((weak)) int   iptv_plat_comment_state(void) { return 0; }
__attribute__((weak)) void  iptv_plat_comment_attach(int live) { (void)live; }
__attribute__((weak)) int   iptv_plat_comment_stat(int which) { (void)which; return 0; }
__attribute__((weak)) void  iptv_plat_chan_mute(int on) { (void)on; }
__attribute__((weak)) int   iptv_plat_chan_muted(void) { return 0; }
__attribute__((weak)) void  iptv_plat_sync(int cmd) { (void)cmd; }
__attribute__((weak)) int   iptv_plat_sync_state(int *ms, int *serial, char *why, size_t cap) { if (ms) *ms = 0; if (serial) *serial = 0; if (why && cap) why[0] = 0; return 0; }
__attribute__((weak)) void  iptv_plat_pick(void) {}
__attribute__((weak)) int   iptv_plat_pick_state(char *path, size_t cap) { if (path && cap) snprintf(path, cap, "%s", "Choosing a file is not available on this device"); return -1; }

/* ---- the account ---- */
static cJSON *entry;          /* the addon's list entry ({transportUrl, manifest, flags}), once its manifest came in */
static int connectBusy;       /* a check from the screen is running */
static int curPort;           /* the addon's local port now */
static int readyCats;         /* categories the addon offers, once its manifest is in */
static char lastErr[160];     /* why it is not */
static char prevS[200], prevU[100], prevP[100], prevH[8];   /* the account kept before a new one is tried: back if the new one fails */
static int hide_adult(void) { return strcmp(store_get("iptvHideAdult", "true"), "false") != 0; }

/* an address of the account's own server, a live stream ("http(s)://<its host:port>/.../live/..."): what the IPTV addon hands out */
int iptv_owns_url(const char *url) {
  const char *sv = store_get("iptvServer", ""); if (!sv[0] || !url) return 0;
  const char *a = strstr(sv, "://"); a = a ? a + 3 : sv; size_t al = strcspn(a, "/?#");
  const char *b = strstr(url, "://"); if (!b) return 0; b += 3; size_t bl = strcspn(b, "/?#");
  if (!al || al != bl || strncasecmp(a, b, al)) return 0;
  return strstr(b + bl, "/live/") != NULL;
}
int iptv_configured(void) { return store_get("iptvServer", "")[0] && store_get("iptvUser", "")[0] && store_get("iptvPass", "")[0]; }

/* the entry goes into a list of addons once (the one with the same manifest id is replaced) */
void iptv_merge(cJSON *addons) {
  if (!entry || !cJSON_IsArray(addons)) return;
  for (int i = cJSON_GetArraySize(addons) - 1; i >= 0; i--) { const cJSON *a = cJSON_GetArrayItem(addons, i);
    if (!strcmp(js_str(js_obj(a, "manifest"), "id", ""), IPTV_ADDON_ID)) cJSON_DeleteItemFromArray(addons, i); }
  cJSON_AddItemToArray(addons, cJSON_Duplicate(entry, 1));
}
static void install(void) {   /* the entry into the stored addon list (also when the app has no account of its own: a list made for it) */
  cJSON *cur = store_node("addons"), *n = cJSON_IsArray(cur) ? cJSON_Duplicate(cur, 1) : cJSON_CreateArray();
  iptv_merge(n); store_set_node("addons", n); sb_addons_changed(); store_flush();
  { extern void board_invalidate(void); live_refresh(1); board_invalidate(); }   /* (Home makes its Live TV row now, not at its next visit) */
}
static void on_manifest(int st, const unsigned char *b, size_t len, void *ud) {
  (void)len; (void)ud; cJSON *m = st == 200 ? net_json(b) : NULL;
  if (!m || !js_str(m, "id", NULL)) { fprintf(stderr, "[iptv] the local addon gave no manifest (%d)\n", st); snprintf(lastErr, sizeof lastErr, "%s", T("The server did not give its channel list")); readyCats = 0; net_json_free(m); return; }
  lastErr[0] = 0;
  cJSON_Delete(entry); entry = cJSON_CreateObject();
  { char url[96]; snprintf(url, sizeof url, "http://127.0.0.1:%d/manifest.json", curPort); cJSON_AddStringToObject(entry, "transportUrl", url); }
  cJSON_AddItemToObject(entry, "manifest", cJSON_Duplicate(m, 1)); cJSON_AddItemToObject(entry, "flags", cJSON_CreateObject());
  net_json_free(m); install();
  readyCats = cJSON_GetArraySize(js_arr(js_obj(entry, "manifest"), "catalogs")); if (!readyCats) snprintf(lastErr, sizeof lastErr, "%s", T("The account has no live channels"));
  fprintf(stderr, "[iptv] the account's addon is in (%d catalogs)\n", readyCats);
}
static void fetch_manifest(int port) { char u[96]; curPort = port; snprintf(u, sizeof u, "http://127.0.0.1:%d/manifest.json", port); net_get(u, on_manifest, NULL); }

void iptv_boot(void) {
  iptv_comment_apply();
  if (iptv_lists_n()) iptv_lists_reload();   /* (the commentary lists are ready when a channel opens) */   /* (the player gets the commentary settings whether or not there is an account) */
  if (!iptv_configured()) return;
  int port = iptv_plat_start(store_get("iptvServer", ""), store_get("iptvUser", ""), store_get("iptvPass", ""), hide_adult());
  if (!port) { fprintf(stderr, "[iptv] the local addon did not start\n"); return; }
  fetch_manifest(port);
}
void iptv_connect(const char *server, const char *user, const char *pass, int hideAdult) {
  char sv[200], us[100], pw[100]; snprintf(sv, sizeof sv, "%s", server ? server : ""); snprintf(us, sizeof us, "%s", user ? user : ""); snprintf(pw, sizeof pw, "%s", pass ? pass : "");
  snprintf(prevS, sizeof prevS, "%s", store_get("iptvServer", "")); snprintf(prevU, sizeof prevU, "%s", store_get("iptvUser", "")); snprintf(prevP, sizeof prevP, "%s", store_get("iptvPass", "")); snprintf(prevH, sizeof prevH, "%s", store_get("iptvHideAdult", "true"));
  store_set("iptvServer", sv); store_set("iptvUser", us); store_set("iptvPass", pw); store_set("iptvHideAdult", hideAdult ? "true" : "false");   /* (kept as typed; the kept account is back when the check fails) */
  connectBusy = 1; iptv_plat_login(sv, us, pw, hideAdult);
}
int iptv_connect_state(char *why, size_t cap) {
  if (why && cap) why[0] = 0; if (!connectBusy) return 0;
  char w[200] = ""; int s = iptv_plat_login_state(w, sizeof w);
  if (s == 1) return 1;
  connectBusy = 0;
  if (s == 2) { int port = iptv_plat_port(); if (port) fetch_manifest(port); store_flush(); return 2; }
  if (prevS[0]) { store_set("iptvServer", prevS); store_set("iptvUser", prevU); store_set("iptvPass", prevP); store_set("iptvHideAdult", prevH); iptv_boot(); }   /* (a failed account is not kept: the one before it runs again) */
  else { store_remove("iptvServer"); store_remove("iptvUser"); store_remove("iptvPass"); }
  if (why && cap) snprintf(why, cap, "%s", w[0] ? w : "Sign-in failed"); return -1;
}
int iptv_channels_ready(void) { return readyCats; }
const char *iptv_last_error(void) { return lastErr; }
void iptv_forget(void) {
  readyCats = 0; lastErr[0] = 0; iptv_plat_stop(); store_remove("iptvServer"); store_remove("iptvUser"); store_remove("iptvPass");
  cJSON_Delete(entry); entry = NULL;
  cJSON *cur = store_node("addons"); if (cJSON_IsArray(cur)) { cJSON *n = cJSON_Duplicate(cur, 1);
    for (int i = cJSON_GetArraySize(n) - 1; i >= 0; i--) if (!strcmp(js_str(js_obj(cJSON_GetArrayItem(n, i), "manifest"), "id", ""), IPTV_ADDON_ID)) cJSON_DeleteItemFromArray(n, i);
    store_set_node("addons", n); sb_addons_changed(); }
  store_flush();
}

/* ---- the commentary list ---- */
static struct { char *text; char **name, **url, **group; int n; } LST;
static void list_free(void) { free(LST.text); free(LST.name); free(LST.url); free(LST.group); memset(&LST, 0, sizeof LST); }
/* ---- the commentary lists' sources: kept as "commLists" (one per line); "commList" keeps the first (older builds, and the player's check that there is one) ---- */
static char SRC[IPTV_MAX_LISTS][300]; static int nsrc; static char srcKey[IPTV_MAX_LISTS * 301 + 1]; static int srcInit;
static void srcs_sync(void) {   /* what the store holds now (a profile switch changes it under us); an older build's single list is taken as the first */
  const char *all = store_get("commLists", ""); if (!all[0]) all = store_get("commList", "");
  if (srcInit && !strcmp(all, srcKey)) return; srcInit = 1; snprintf(srcKey, sizeof srcKey, "%s", all); nsrc = 0;
  for (const char *p = all; *p && nsrc < IPTV_MAX_LISTS; ) { size_t l = strcspn(p, "\n"); if (l && l < sizeof SRC[0]) { memcpy(SRC[nsrc], p, l); SRC[nsrc][l] = 0; nsrc++; } p += l; if (*p == '\n') p++; }
}
static void srcs_save(void) {
  char all[IPTV_MAX_LISTS * 301 + 1]; size_t o = 0; all[0] = 0;
  for (int i = 0; i < nsrc; i++) o += (size_t)snprintf(all + o, sizeof all - o, "%s%s", i ? "\n" : "", SRC[i]);
  store_set("commLists", all); store_set("commList", nsrc ? SRC[0] : ""); snprintf(srcKey, sizeof srcKey, "%s", all);
}
int iptv_lists_n(void) { srcs_sync(); return nsrc; }
const char *iptv_lists_src(int i) { srcs_sync(); return i >= 0 && i < nsrc ? SRC[i] : ""; }
void iptv_lists_name(int i, char *out, size_t cap) {   /* a file: its name (the app's copy keeps the picked file's name after "commentary_<number>_"); a link: its last part, else its host; no extension */
  const char *s = iptv_lists_src(i); char t[300] = ""; const char *b = s;
  if (!strncmp(s, "file://", 7) || s[0] == '/') { const char *sl = strrchr(s, '/'); b = sl ? sl + 1 : s;
    if (!strncmp(b, "commentary_", 11)) { const char *q = b + 11; while (isdigit((unsigned char)*q)) q++; if (q > b + 11 && *q == '_') b = q + 1; }
    snprintf(t, sizeof t, "%s", b); }
  else if (!strncmp(s, "http", 4)) { const char *h = strstr(s, "://"); h = h ? h + 3 : s; const char *path = strchr(h, '/'); size_t pl = path ? strcspn(path, "?#") : 0;
    while (pl > 1 && path[pl - 1] == '/') pl--;
    if (path && pl > 1) { const char *e = path + pl, *st = e; while (st > path && st[-1] != '/') st--; snprintf(t, sizeof t, "%.*s", (int)(e - st), st); }
    if (!t[0]) snprintf(t, sizeof t, "%.*s", (int)strcspn(h, "/?#"), h); }
  else snprintf(t, sizeof t, "%s", s);
  char *d = strrchr(t, '.'); if (d && d != t && strlen(d) <= 5) *d = 0;
  if (!t[0]) snprintf(t, sizeof t, "%s", "List");
  snprintf(out, cap, "%s", t);
}
void iptv_lists_reload(void) {
  list_free(); srcs_sync(); if (!nsrc) return;
  char all[IPTV_MAX_LISTS * 301 + 1]; size_t o = 0; all[0] = 0; for (int i = 0; i < nsrc; i++) o += (size_t)snprintf(all + o, sizeof all - o, "%s%s", i ? "\n" : "", SRC[i]);
  iptv_plat_list_load(all);   /* (the platform reads each line as one source, into the one list) */
}
int iptv_lists_add(const char *src) {
  srcs_sync(); char s[300]; snprintf(s, sizeof s, "%s", src ? src : ""); size_t n = strlen(s);
  while (n && isspace((unsigned char)s[n - 1])) s[--n] = 0; char *p = s; while (*p && isspace((unsigned char)*p)) p++;
  if (!*p || strchr(p, '\n')) return 0;
  for (int i = 0; i < nsrc; i++) if (!strcmp(SRC[i], p)) return 2;
  if (nsrc >= IPTV_MAX_LISTS) return -1;
  snprintf(SRC[nsrc++], sizeof SRC[0], "%s", p); srcs_save(); iptv_lists_reload(); return 1;
}
void iptv_lists_remove(int i) {
  srcs_sync(); if (i < 0 || i >= nsrc) return;
  if (SRC[i][0] == '/' && strstr(SRC[i], "/data/commentary")) remove(SRC[i]);   /* (the copy the app made of a picked file: nothing else is ever deleted) */
  for (int k = i; k + 1 < nsrc; k++) memcpy(SRC[k], SRC[k + 1], sizeof SRC[0]); nsrc--; srcs_save(); iptv_lists_reload();
}
void iptv_list_load(const char *url) { if (url && *url && iptv_lists_add(url) == 1) return; iptv_lists_reload(); }
int iptv_list_state(char *why, size_t cap) {
  if (why && cap) why[0] = 0; char w[200] = ""; int s = iptv_plat_list_state(w, sizeof w);
  if (s == 2 && !LST.n) {   /* (the lines taken once, split in place) */
    char *t = iptv_plat_list_lines(); if (!t) { if (why) snprintf(why, cap, "%s", "No streams found in this list"); return -1; }
    int cap2 = 64, n = 0; LST.name = malloc(sizeof(char *) * (size_t)cap2); LST.url = malloc(sizeof(char *) * (size_t)cap2); LST.group = malloc(sizeof(char *) * (size_t)cap2);
    for (char *ln = t; ln && *ln && LST.name && LST.url && LST.group; ) {
      char *nl = strchr(ln, '\n'); if (nl) *nl = 0; char *f1 = strchr(ln, '\t'), *f2 = f1 ? strchr(f1 + 1, '\t') : NULL;
      if (f1 && f2) { *f1 = 0; *f2 = 0;
        if (n == cap2) { cap2 *= 2; char **a = realloc(LST.name, sizeof(char *) * (size_t)cap2), **b = realloc(LST.url, sizeof(char *) * (size_t)cap2), **c = realloc(LST.group, sizeof(char *) * (size_t)cap2); if (!a || !b || !c) break; LST.name = a; LST.url = b; LST.group = c; }
        LST.name[n] = ln; LST.url[n] = f1 + 1; LST.group[n] = f2 + 1; n++; }
      ln = nl ? nl + 1 : NULL; }
    LST.text = t; LST.n = n; }
  if (s < 0 && why) snprintf(why, cap, "%s", w[0] ? w : "No connection");
  return s;
}
void iptv_pick_file(void) { iptv_plat_pick(); }
int iptv_pick_state(char *path, size_t cap) { if (path && cap) path[0] = 0; return iptv_plat_pick_state(path, cap); }
int iptv_list_n(void) { return LST.n; }
const char *iptv_list_name(int i) { return i >= 0 && i < LST.n ? LST.name[i] : ""; }
const char *iptv_list_url(int i) { return i >= 0 && i < LST.n ? LST.url[i] : ""; }
const char *iptv_list_group(int i) { return i >= 0 && i < LST.n ? LST.group[i] : ""; }
static int has_ci(const char *h, const char *n) { if (!*n) return 1; size_t ln = strlen(n); for (; *h; h++) { size_t k = 0; while (k < ln && h[k] && tolower((unsigned char)h[k]) == tolower((unsigned char)n[k])) k++; if (k == ln) return 1; } return 0; }
int iptv_list_find(const char *needle, int from, int dir) {
  if (LST.n <= 0) return -1; if (dir >= 0) dir = 1; else dir = -1;
  for (int k = 1; k <= LST.n; k++) { int i = ((from + dir * k) % LST.n + LST.n) % LST.n; if (has_ci(LST.name[i], needle ? needle : "") || has_ci(LST.group[i], needle ? needle : "")) return i; }
  return -1;
}

/* ---- the commentary ---- */
static int num(const char *key, int def, int lo, int hi) { int v = atoi(store_get(key, "")); if (!store_get(key, "")[0]) v = def; return v < lo ? lo : v > hi ? hi : v; }
int iptv_comment_on(void) { return !strcmp(store_get("commOn", "false"), "true") && store_get("commUrl", "")[0]; }
int iptv_comment_state(void) { return iptv_comment_on() ? iptv_plat_comment_state() : 0; }
int iptv_comment_shift(void) { iptv_sync_state(NULL, NULL, 0); return num("commShift", 0, 0, 120000); }   /* (a finished Auto-Sync is kept first) */
void iptv_comment_apply(void) {
  iptv_plat_comment_set(iptv_comment_on() ? store_get("commUrl", "") : "", iptv_comment_shift(), num("commOrig", 15, 0, 100), num("commVol", 100, 0, 100)); }
void iptv_comment_toggle(void) { store_set("commOn", iptv_comment_on() ? "false" : "true"); iptv_comment_apply(); }
void iptv_comment_set_shift(int ms) { char b[16]; if (ms < 0) ms = 0; if (ms > 120000) ms = 120000; snprintf(b, sizeof b, "%d", ms); store_set("commShift", b); iptv_plat_comment_delay(ms); }
int iptv_comment_selected(void) { const char *u = store_get("commUrl", ""); if (!u[0]) return -1; for (int i = 0; i < LST.n; i++) if (!strcmp(LST.url[i], u)) return i; return -1; }
void iptv_comment_choose(int i) {
  if (i < 0 || i >= LST.n) { store_set("commOn", "false"); iptv_comment_apply(); return; }
  store_set("commUrl", LST.url[i]); store_set("commName", LST.name[i]); store_set("commOn", "true"); iptv_comment_apply(); }
/* the live channel's own sound muted: a button of its own (the card's "Channel sound"), working with a commentary on or not; it
   ends with the channel (VideoPlane). The commentary's own turn-down (commOrig) stays as the Settings row sets it */
int iptv_comment_muted(void) { return iptv_plat_chan_muted(); }
void iptv_comment_mute_toggle(void) {
  int m = !iptv_plat_chan_muted(); iptv_plat_chan_mute(m); toast(T(m ? "Channel sound muted" : "Channel sound on"), 1400, "chmute"); }
void iptv_comment_attach(void) { iptv_plat_comment_attach(1); }
int iptv_comment_buffer_ms(void) { return iptv_plat_comment_stat(0); }
int iptv_comment_fill_ms(void) { return iptv_plat_comment_stat(1); }
int iptv_comment_target_ms(void) { return iptv_plat_comment_stat(2); }
static int syncSerial;
void iptv_sync_start(void) { iptv_plat_sync(0); }
void iptv_sync_cancel(void) { iptv_plat_sync(1); }
int iptv_sync_state(int *ms, char *why, size_t cap) {
  int m = 0, ser = 0, st = iptv_plat_sync_state(&m, &ser, why, cap);
  if (st == 2 && ser != syncSerial) { syncSerial = ser; char b[16]; snprintf(b, sizeof b, "%d", m); store_set("commShift", b); }
  if (ms) *ms = m; return st; }
void iptv_comment_nudge(int d) {
  iptv_comment_set_shift(iptv_comment_shift() + d); char m[96]; int ms = iptv_comment_shift();
  snprintf(m, sizeof m, "%s %d.%d s", T("Commentary shift"), ms / 1000, (ms % 1000) / 100); toast(m, 1400, "commshift");
}
