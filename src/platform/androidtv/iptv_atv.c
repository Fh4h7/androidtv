/* Android TV's side of core/iptv.h: VideoPlane's static calls (IPTV account and local addon, the commentary list, the commentary
   player). Everything is a short call; the work runs on Java threads, and the screens poll the state each frame. */
#include <jni.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include "core/iptv.h"
#include "platform/androidtv/atv.h"

#define VP 1   /* atv_class(): VideoPlane */

static jstring js(JNIEnv *e, const char *s) { return (*e)->NewStringUTF(e, s ? s : ""); }

static void call3(const char *name, const char *sig, const char *a, const char *b, const char *c, int flag, int wantInt, int *outInt) {
  JNIEnv *e = atv_env(); jmethodID m = atv_method(e, VP, name, sig); if (!m) return;
  jstring ja = js(e, a), jb = js(e, b), jc = js(e, c);
  if (wantInt) { jint r = (*e)->CallStaticIntMethod(e, atv_class(e, VP), m, ja, jb, jc, (jboolean)(flag != 0)); if (atv_check(e) && outInt) *outInt = (int)r; }
  else { (*e)->CallStaticVoidMethod(e, atv_class(e, VP), m, ja, jb, jc, (jboolean)(flag != 0)); atv_check(e); }
  (*e)->DeleteLocalRef(e, ja); (*e)->DeleteLocalRef(e, jb); (*e)->DeleteLocalRef(e, jc);
}
int iptv_plat_start(const char *server, const char *user, const char *pass, int hideAdult) {
  int port = 0; call3("iptvStart", "(Ljava/lang/String;Ljava/lang/String;Ljava/lang/String;Z)I", server, user, pass, hideAdult, 1, &port); return port; }
void iptv_plat_login(const char *server, const char *user, const char *pass, int hideAdult) {
  call3("iptvLogin", "(Ljava/lang/String;Ljava/lang/String;Ljava/lang/String;Z)V", server, user, pass, hideAdult, 0, NULL); }
void iptv_plat_stop(void) { JNIEnv *e = atv_env(); jmethodID m = atv_method(e, VP, "iptvStop", "()V"); if (m) { (*e)->CallStaticVoidMethod(e, atv_class(e, VP), m); atv_check(e); } }
int iptv_plat_port(void) { JNIEnv *e = atv_env(); jmethodID m = atv_method(e, VP, "iptvPort", "()I"); if (!m) return 0; jint r = (*e)->CallStaticIntMethod(e, atv_class(e, VP), m); return atv_check(e) ? (int)r : 0; }

/* a Java String method with no arguments, as a malloc'd C string (NULL when empty or on error) */
static char *str_call(const char *name) {
  JNIEnv *e = atv_env(); jmethodID m = atv_method(e, VP, name, "()Ljava/lang/String;"); if (!m) return NULL;
  jstring s = (jstring)(*e)->CallStaticObjectMethod(e, atv_class(e, VP), m); if (!atv_check(e) || !s) return NULL;
  const char *c = (*e)->GetStringUTFChars(e, s, NULL); char *out = c && *c ? strdup(c) : NULL; if (c) (*e)->ReleaseStringUTFChars(e, s, c); (*e)->DeleteLocalRef(e, s); return out;
}
/* "", "busy", "ok", "err:<why>" -> 0, 1, 2, -1 */
static int state_of(char *t, char *why, size_t cap) {
  int r = 0; if (why && cap) why[0] = 0; if (!t) return 0;
  if (!strcmp(t, "busy")) r = 1; else if (!strcmp(t, "ok")) r = 2; else if (!strncmp(t, "err:", 4)) { r = -1; if (why && cap) snprintf(why, cap, "%s", t + 4); }
  free(t); return r;
}
int iptv_plat_login_state(char *why, size_t cap) { return state_of(str_call("iptvLoginState"), why, cap); }

void iptv_plat_list_load(const char *url) {
  JNIEnv *e = atv_env(); jmethodID m = atv_method(e, VP, "listLoad", "(Ljava/lang/String;)V"); if (!m) return;
  jstring u = js(e, url); (*e)->CallStaticVoidMethod(e, atv_class(e, VP), m, u); atv_check(e); (*e)->DeleteLocalRef(e, u); }
int iptv_plat_list_state(char *why, size_t cap) { return state_of(str_call("listState"), why, cap); }
char *iptv_plat_list_lines(void) { return str_call("listLines"); }

void iptv_plat_comment_set(const char *url, int delayMs, int origPct, int commPct) {
  JNIEnv *e = atv_env(); jmethodID m = atv_method(e, VP, "commentSet", "(Ljava/lang/String;III)V"); if (!m) return;
  jstring u = js(e, url); (*e)->CallStaticVoidMethod(e, atv_class(e, VP), m, u, (jint)delayMs, (jint)origPct, (jint)commPct); atv_check(e); (*e)->DeleteLocalRef(e, u); }
void iptv_plat_comment_delay(int ms) { JNIEnv *e = atv_env(); jmethodID m = atv_method(e, VP, "commentDelay", "(I)V"); if (m) { (*e)->CallStaticVoidMethod(e, atv_class(e, VP), m, (jint)ms); atv_check(e); } }
int iptv_plat_comment_state(void) { JNIEnv *e = atv_env(); static jmethodID m; if (!m) m = atv_method(e, VP, "commentState", "()I"); if (!m) return 0; jint r = (*e)->CallStaticIntMethod(e, atv_class(e, VP), m); return atv_check(e) ? (int)r : 0; }

/* the commentary's RAM panel, the live channel's mute, the preview taken over by the player, the M3U file picker */
static int int_call(const char *name, jmethodID *cache) {
  JNIEnv *e = atv_env(); if (!*cache) *cache = atv_method(e, VP, name, "()I"); if (!*cache) return 0;
  jint r = (*e)->CallStaticIntMethod(e, atv_class(e, VP), *cache); return atv_check(e) ? (int)r : 0; }
/* "live \t films \t series \t liveAll \t filmsAll \t seriesAll" -> out[6]; 0 when the account is not running */
int iptv_plat_counts(int out[6]) {
  char *t = str_call("iptvCounts"); if (!t) return 0; int n = 0; char *p = t;
  for (; n < 6; n++) { char *e; long v = strtol(p, &e, 10); if (e == p) break; out[n] = (int)v; p = e; while (*p == '\t') p++; }
  free(t); return n == 6; }
int iptv_plat_comment_stat(int which) {
  static jmethodID mb, mf, mt;
  return which == 0 ? int_call("commentBuf", &mb) : which == 1 ? int_call("commentFill", &mf) : int_call("commentTarget", &mt); }
int iptv_plat_chan_muted(void) { static jmethodID m; return int_call("chanMuted", &m); }
void iptv_plat_chan_mute(int on) { JNIEnv *e = atv_env(); jmethodID m = atv_method(e, VP, "chanMute", "(I)V"); if (m) { (*e)->CallStaticVoidMethod(e, atv_class(e, VP), m, (jint)on); atv_check(e); } }
void iptv_plat_comment_attach(int live) { JNIEnv *e = atv_env(); jmethodID m = atv_method(e, VP, "commentAttach", "(Z)V"); if (m) { (*e)->CallStaticVoidMethod(e, atv_class(e, VP), m, (jboolean)(live != 0)); atv_check(e); } }
void iptv_plat_pick(void) { JNIEnv *e = atv_env(); jmethodID m = atv_method(e, VP, "listPick", "()V"); if (m) { (*e)->CallStaticVoidMethod(e, atv_class(e, VP), m); atv_check(e); } }
/* "" nothing yet, "busy", "err:<why>", or the path of the copy */
int iptv_plat_pick_state(char *path, size_t cap) {
  if (path && cap) path[0] = 0;
  char *t = str_call("listPicked"); if (!t) return 0;
  int r;
  if (!strcmp(t, "busy")) r = 1;
  else if (!strncmp(t, "err:", 4)) { r = -1; if (path && cap) snprintf(path, cap, "%s", t + 4); }
  else { r = 2; if (path && cap) snprintf(path, cap, "%s", t); }
  free(t); return r; }

/* Auto-Sync: "state \t ms \t serial \t reason" */
void iptv_plat_sync(int cmd) { JNIEnv *e = atv_env(); jmethodID m = atv_method(e, VP, "commentSync", "(I)V"); if (m) { (*e)->CallStaticVoidMethod(e, atv_class(e, VP), m, (jint)cmd); atv_check(e); } }
int iptv_plat_sync_state(int *ms, int *serial, char *why, size_t cap) {
  if (ms) *ms = 0; if (serial) *serial = 0; if (why && cap) why[0] = 0;
  char *t = str_call("commentSyncState"); if (!t) return 0;
  int st = 0, v = 0, s = 0; char r[40] = ""; sscanf(t, "%d\t%d\t%d\t%39[^\t\n]", &st, &v, &s, r);
  if (ms) *ms = v; if (serial) *serial = s; if (why && cap) snprintf(why, cap, "%s", !strcmp(r, "-") ? "" : r);
  free(t); return st; }
