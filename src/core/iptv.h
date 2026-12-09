/* IPTV and the commentary (this fork's addition).
   - An Xtream account (server, user name, password) kept on this device. Its channels come in as an addon of type "tv" that
     the app serves to itself on 127.0.0.1 (androidtv/.../XtreamAddon.java): Live TV, the channel hub, zapping, favourites and
     failover all work on it unchanged. The addon's entry is merged into the addon list (after every sync too).
   - A commentary: a stream from the viewer's own M3U list played beside a live channel, the channel's sound turned down, with a
     time shift (0 to 60 s) so a commentary lines up with a picture that runs behind it.
   Settings are in the store: iptvServer, iptvUser, iptvPass, iptvHideAdult, commList, commUrl, commName, commOn, commShift (ms),
   commOrig (the channel's own volume, %), commVol (the commentary's, %). Main thread only. */
#ifndef SB_IPTV_H
#define SB_IPTV_H
#include <stddef.h>
#include "cJSON.h"

#define IPTV_ADDON_ID "org.iptv.xtream"

/* ---- the account ---- */
int  iptv_configured(void);                     /* a server, a user name and a password are kept */
void iptv_boot(void);                           /* at start: the addon for the kept account is started and its entry installed */
void iptv_connect(const char *server, const char *user, const char *pass, int hideAdult);   /* checks the account (a thread); on success keeps it and installs the addon */
int  iptv_connect_state(char *why, size_t cap); /* 0 not started, 1 checking, 2 done (the account is kept), -1 failed (why) */
int  iptv_channels_ready(void);                 /* the account's addon is in: how many categories it offers (0: not yet, or none) */
const char *iptv_last_error(void);              /* why the addon is not in ("" when it is, or not asked yet) */
void iptv_forget(void);                         /* the account and its addon removed */
int  iptv_owns_url(const char *url);            /* an address of the IPTV account's own server (its /live/ streams): live.c does not pre-check these, the player is the check */
void iptv_merge(cJSON *addons);                 /* adds the account's addon entry to a list of addons (the list is changed); a no-op without one */

/* ---- the commentary lists (M3U files or links: up to IPTV_MAX_LISTS, all read into the one list below) ---- */
#define IPTV_MAX_LISTS 8
int  iptv_lists_n(void);                                  /* the lists kept (their sources: a link or a file's path) */
const char *iptv_lists_src(int i);                        /* list i's source ("" when there is none) */
void iptv_lists_name(int i, char *out, size_t cap);       /* list i's name for the screens: the file's own name, or the last part of its link */
int  iptv_lists_add(const char *src);                     /* keeps one more and reads them all again: 1 added, 2 already there, 0 empty, -1 as many as can be kept */
void iptv_lists_remove(int i);                            /* takes list i away (a file the app copied in is deleted) and reads the rest again */
void iptv_lists_reload(void);                             /* reads every kept list again (the screens then poll iptv_list_state) */
void iptv_list_load(const char *url);                     /* as before for one address: kept with the others (never twice), then every list read; "" or NULL: all read again */
int  iptv_list_state(char *why, size_t cap);    /* 0 not started, 1 loading, 2 loaded, -1 failed (why) */
int  iptv_list_n(void);
const char *iptv_list_name(int i), *iptv_list_url(int i), *iptv_list_group(int i);
void iptv_pick_file(void);                       /* the device's file picker for an M3U file (the chosen one is copied into the app) */
int  iptv_pick_state(char *path, size_t cap);   /* 0 nothing, 1 picker open or copying, 2 a file is in (path: the copy), -1 failed (path: why) */
int  iptv_list_find(const char *needle, int from, int dir);  /* the next entry (from i, going dir = +1 / -1, wrapping) whose name holds needle, any case; -1 none */

/* ---- the commentary itself ---- */
int  iptv_comment_on(void);                     /* switched on and a stream chosen */
int  iptv_comment_state(void);                  /* 0 off, 1 starting, 2 playing, 3 failed */
void iptv_comment_apply(void);                  /* the kept settings handed to the player */
void iptv_comment_toggle(void);
int  iptv_comment_shift(void);                  /* the time shift now, ms */
void iptv_comment_set_shift(int ms);            /* kept and applied at once (0 to 60 000) */
int  iptv_comment_selected(void);              /* the list entry now chosen (by its address), -1 none */
void iptv_comment_choose(int i);                /* entry i is the commentary, switched on; -1: off */
int  iptv_comment_muted(void);                  /* the live channel's own sound is muted (with or without a commentary; it ends with the channel) */
void iptv_comment_mute_toggle(void);
void iptv_comment_nudge(int deltaMs);
void iptv_comment_attach(void);                 /* the player took over a live preview as it plays (no load): the commentary starts with it */
int  iptv_comment_buffer_ms(void);              /* the commentary player's own buffer, ahead of what plays (ms): the card's RAM panel */
int  iptv_comment_fill_ms(void);                /* the sound the time shift holds in RAM now (ms) */
int  iptv_comment_target_ms(void);              /* the most it holds at this shift (ms) */           /* the shift moved by deltaMs; a toast says where it is */

/* ---- Auto-Sync: the shift found by listening to both streams ---- */
void iptv_sync_start(void);                      /* measures (a thread; takes up to a minute or two while sound is collected) */
void iptv_sync_cancel(void);
int  iptv_sync_state(int *ms, char *why, size_t cap);   /* 0 idle, 1 syncing, 2 synced (ms), 3 failed (why: a short code); a result is kept as commShift once */
void iptv_plat_sync(int cmd);
int  iptv_plat_sync_state(int *ms, int *serial, char *why, size_t cap);

/* ---- the platform (Android TV: iptv_atv.c; elsewhere these do nothing) ---- */
int   iptv_plat_start(const char *server, const char *user, const char *pass, int hideAdult);  /* the addon's local port, 0 none */
void  iptv_plat_stop(void);
int   iptv_plat_port(void);                           /* the addon's local port now, 0 when it is not running */
void  iptv_plat_login(const char *server, const char *user, const char *pass, int hideAdult);
int   iptv_plat_login_state(char *why, size_t cap);   /* 0 idle, 1 busy, 2 ok, -1 failed (why) */
void  iptv_plat_list_load(const char *url);
int   iptv_plat_list_state(char *why, size_t cap);
char *iptv_plat_list_lines(void);               /* "name \t address \t group" lines; malloc'd, NULL none */
void  iptv_plat_comment_set(const char *url, int delayMs, int origPct, int commPct);
void  iptv_plat_comment_delay(int ms);
int   iptv_plat_comment_state(void);
void  iptv_plat_comment_attach(int live);
int   iptv_plat_counts(int out[6]);                  /* what the account holds: live, films, series (offered), then live, films, series (the panel's); -1 not read yet; 0 when there is no answer */
int   iptv_plat_comment_stat(int which);              /* 0 the player's buffer, 1 the time shift's RAM now, 2 its most (ms) */
void  iptv_plat_chan_mute(int on);
int   iptv_plat_chan_muted(void);
void  iptv_plat_pick(void);
int   iptv_plat_pick_state(char *path, size_t cap);   /* 0 nothing, 1 busy, 2 picked (path), -1 failed (why) */
#endif
