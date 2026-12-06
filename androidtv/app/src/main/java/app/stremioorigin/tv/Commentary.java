package app.stremioorigin.tv;

import android.content.Context;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;

import androidx.annotation.OptIn;
import androidx.media3.common.C;
import androidx.media3.common.MediaItem;
import androidx.media3.common.MimeTypes;
import androidx.media3.common.PlaybackException;
import androidx.media3.common.Player;
import androidx.media3.common.audio.AudioProcessor;
import androidx.media3.common.util.UnstableApi;
import androidx.media3.datasource.DefaultDataSource;
import androidx.media3.datasource.DefaultHttpDataSource;
import androidx.media3.datasource.HttpDataSource;
import androidx.media3.exoplayer.DefaultLoadControl;
import androidx.media3.exoplayer.DefaultRenderersFactory;
import androidx.media3.exoplayer.ExoPlayer;
import androidx.media3.exoplayer.audio.AudioSink;
import androidx.media3.exoplayer.audio.DefaultAudioSink;
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory;
import androidx.media3.exoplayer.source.MediaSource;
import androidx.media3.exoplayer.trackselection.DefaultTrackSelector;

/* The commentary: a second, sound-only player beside the channel's own. It plays the chosen stream from the viewer's
   commentary list (an Arabic commentator's channel, a radio) while the channel's own sound is turned down, and every
   sample it plays goes through the time shift (DelayAudioProcessor, 0 to 60 s) so it can be lined up with a picture that
   runs behind it. Only a live channel opened full screen takes it (never the home screen's previews or trailers).
   All of it runs on the main thread; the native side reads state() and error(). Never logs an address. */
@OptIn(markerClass = UnstableApi.class)
final class Commentary {
    private static final Handler ui = new Handler(Looper.getMainLooper());
    private static ExoPlayer ap;
    private static final DelayAudioProcessor delay = new DelayAudioProcessor();
    private static volatile String url = "";
    private static volatile int delayMs, origPct = 15, commPct = 100;
    /* 0 off, 1 loading, 2 playing, 3 failed */
    private static volatile int state; private static volatile String error = "";
    /* the address may carry headers after a '|' (User-Agent=..&Referer=..): M3u.java puts the list's own there */
    private static final String UA_A = "IPTVSmartersPro", UA_B = "VLC/3.0.20 LibVLC/3.0.20";   /* (many panels refuse an unknown agent) */
    private static String cleanUrl = "", hdrUa = ""; private static java.util.Map<String, String> hdrs = new java.util.HashMap<>();
    private static int attempt, gen;
    private static volatile int bufMs; private static volatile long readyAt; private static boolean polling;
    private static volatile boolean lastFull, liveOn;   /* liveOn: the channel playing is a live one (whether or not a commentary is chosen yet) */   /* the last load was a film-style full-screen one (a preview or trailer is not) */
    private static boolean wanted;   /* a live channel is open and the commentary should be playing with it */

    private static void run(Runnable r) { if (Looper.myLooper() == Looper.getMainLooper()) r.run(); else ui.post(r); }

    /* the channel's own volume factor while the commentary plays (1 when it does not) */
    static float origScale() { return wanted && (state == 1 || state == 2) ? origPct / 100f : 1f; }
    static int state() { return state; }

    /* the RAM panel (read from the native side, any thread): what the commentary player holds ahead, what the time shift
       holds now (it fills as the sound plays, up to the shift), and the most it can hold (the shift) */
    static int bufferedMs() { return bufMs; }
    static int filledMs() { long t = readyAt; return t == 0 ? 0 : (int) Math.max(0, Math.min((long) delayMs, android.os.SystemClock.elapsedRealtime() - t)); }
    static int targetMs() { return delayMs; }
    private static final Runnable poll = new Runnable() { @Override public void run() {
        if (ap == null) { bufMs = 0; polling = false; return; }
        bufMs = state == 0 ? 0 : (int) Math.max(0L, Math.min((long) Integer.MAX_VALUE, ap.getTotalBufferedDuration()));
        ui.postDelayed(this, 500); } };

    /* a preview taken over by the player as it plays: no load, so the commentary is told here */
    static void onAdopt(boolean live) {
        lastFull = true; liveOn = live; stopTok++;
        run(Commentary::refresh);
    }
    /* what should be playing now: a commentary needs a live channel open full screen AND a stream chosen, in whatever order
       the two came (a stream chosen after the channel opened used to wait for the next channel to start) */
    private static void refresh() {
        wanted = liveOn && lastFull && !url.isEmpty();
        if (wanted) { if (state == 0 || state == 3) begin(); } else if (state != 0) stop();
    }
    static String error() { return error; }

    /* what the viewer set (Settings, or the player's keys): the stream ("" = off), the time shift, the two volumes */
    static void set(String u, int delayMs0, int origPct0, int commPct0) {
        final String nu = u == null ? "" : u; delayMs = Math.max(0, Math.min(DelayLine.MAX_MS, delayMs0)); origPct = Math.max(0, Math.min(100, origPct0)); commPct = Math.max(0, Math.min(100, commPct0));
        final boolean changed = !nu.equals(url); url = nu; delay.setDelayMs(delayMs);
        run(() -> { if (ap != null) ap.setVolume(commPct / 100f); VideoPlane.applyVolume();
            if (changed || state == 3) { if (nu.isEmpty()) stop(); else { wanted = liveOn && lastFull; if (wanted) begin(); } } });
    }
    static void setDelay(int ms) { delayMs = Math.max(0, Math.min(DelayLine.MAX_MS, ms)); delay.setDelayMs(delayMs); }

    /* the channel's own player was loaded: a live one opened full screen starts the commentary with it, anything else ends it */
    static void onVideoLoad(boolean live, boolean fullScreen) {
        lastFull = fullScreen; liveOn = live; stopTok++;
        run(() -> {
            wanted = liveOn && lastFull && !url.isEmpty();
            /* a commentary already playing goes on when the channel's player loads again (a stall recovered, the live edge rejoined, another
               channel zapped to). It was started again each time: its buffer and the sound held by the time shift were emptied, so it fell
               silent for the whole shift, just when the channel itself had hiccuped (that was the stutter, and the buffer going to zero) */
            if (wanted) { if (state == 0 || state == 3) begin(); }
            else if (state != 0) stopSoon();   /* (not live yet, maybe: video_set_live comes after the load; onLive then keeps it) */
        });
    }
    private static int stopTok;
    /* the commentary ends in a moment, unless a live channel is open again by then (a reload is an unload and a load close together) */
    private static void stopSoon() {
        final int t = ++stopTok;
        ui.postDelayed(() -> { if (t == stopTok && !(liveOn && lastFull && !url.isEmpty())) stop(); }, 1500);
    }
    /* the source was marked live AFTER its load (video_set_live comes after video_load, so the load itself said "not live") */
    static void onLive(boolean live) {
        liveOn = live;
        run(Commentary::refresh);
    }
    static void onVideoUnload() { liveOn = false; wanted = false; run(() -> { if (state != 0) stopSoon(); }); }

    private static void ensure() {
        if (ap != null) return; Context a = MainActivity.self; if (a == null) return;
        DefaultRenderersFactory rf = new DefaultRenderersFactory(a) {
            @Override protected AudioSink buildAudioSink(Context c, boolean enableFloatOutput, boolean enableAudioTrackPlaybackParams) {
                return new DefaultAudioSink.Builder(c).setEnableFloatOutput(false).setEnableAudioTrackPlaybackParams(enableAudioTrackPlaybackParams)
                    .setAudioProcessors(new AudioProcessor[] { delay }).build(); } }
            .setExtensionRendererMode(DefaultRenderersFactory.EXTENSION_RENDERER_MODE_ON).setEnableDecoderFallback(true);
        DefaultTrackSelector sel = new DefaultTrackSelector(a);
        sel.setParameters(sel.buildUponParameters().setTrackTypeDisabled(C.TRACK_TYPE_VIDEO, true).setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true).setTunnelingEnabled(false));
        /* a longer buffer: a gap in the stream comes out again after the time shift, so it is better filled ahead (the start waits are hidden by the shift) */
        DefaultLoadControl lc = new DefaultLoadControl.Builder().setBufferDurationsMs(15000, 40000, 2500, 5000).setTargetBufferBytes(16 * 1024 * 1024).setPrioritizeTimeOverSizeThresholds(true).build();
        DefaultHttpDataSource.Factory http = new DefaultHttpDataSource.Factory().setAllowCrossProtocolRedirects(true).setUserAgent("StremioOrigin/1.1 (Android TV)").setConnectTimeoutMs(20000).setReadTimeoutMs(30000);
        ap = new ExoPlayer.Builder(a, rf).setTrackSelector(sel).setLoadControl(lc).setMediaSourceFactory(new DefaultMediaSourceFactory(new DefaultDataSource.Factory(a, http))).build();
        /* no audio focus of its own: the channel's player holds it (a second holder would make each pause the other) */
        ap.setAudioAttributes(new androidx.media3.common.AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_SPEECH).build(), false);
        ap.setVolume(commPct / 100f);
        if (!polling) { polling = true; ui.post(poll); }
        ap.addListener(new Player.Listener() {
            @Override public void onPlaybackStateChanged(int s) { if (s == Player.STATE_READY && state != 3) { state = 2; if (readyAt == 0) readyAt = android.os.SystemClock.elapsedRealtime(); VideoPlane.applyVolume(); } }
            @Override public void onPlayerError(PlaybackException e) {
                String why = e.getErrorCodeName(); Throwable c = e.getCause();
                while (c != null && !(c instanceof HttpDataSource.InvalidResponseCodeException)) c = c.getCause();
                if (c != null) why += " HTTP " + ((HttpDataSource.InvalidResponseCodeException) c).responseCode;
                MainActivity.log("[commentary] error " + why + " (try " + (attempt + 1) + ")");
                if (wanted && !url.isEmpty() && attempt < 3) {   /* another agent / another go before giving up */
                    attempt++; state = 1; final int g = gen;
                    ui.postDelayed(() -> { if (g == gen && wanted && state == 1 && ap != null) startPlay(); }, 1500); return; }
                error = why; state = 3; VideoPlane.applyVolume(); }
        });
    }
    private static void parseUrl() {
        hdrs = new java.util.HashMap<>(); hdrUa = ""; String u = url; int bar = u.indexOf('|');
        cleanUrl = (bar < 0 ? u : u.substring(0, bar)).trim();
        if (bar < 0) return;
        for (String kv : u.substring(bar + 1).split("&")) {
            int eq = kv.indexOf('='); if (eq <= 0) continue; String k = kv.substring(0, eq).trim(), v = kv.substring(eq + 1);
            try { v = java.net.URLDecoder.decode(v, "UTF-8"); } catch (Exception ignore) { }
            if (k.equalsIgnoreCase("user-agent")) hdrUa = v; else hdrs.put(k, v); }
    }
    private static void startPlay() {
        Context a = MainActivity.self; if (a == null || ap == null) return;
        String ua = !hdrUa.isEmpty() ? hdrUa : (attempt % 2 == 0 ? UA_A : UA_B);
        DefaultHttpDataSource.Factory http = new DefaultHttpDataSource.Factory().setAllowCrossProtocolRedirects(true).setUserAgent(ua).setConnectTimeoutMs(20000).setReadTimeoutMs(30000);
        if (!hdrs.isEmpty()) http.setDefaultRequestProperties(hdrs);
        MediaItem.Builder mb = new MediaItem.Builder().setUri(Uri.parse(cleanUrl)).setLiveConfiguration(new MediaItem.LiveConfiguration.Builder().build());
        String path = cleanUrl.toLowerCase(java.util.Locale.ROOT); int q = path.indexOf('?'); if (q >= 0) path = path.substring(0, q);
        if (path.endsWith(".m3u8")) mb.setMimeType(MimeTypes.APPLICATION_M3U8);
        MediaSource src = new DefaultMediaSourceFactory(new DefaultDataSource.Factory(a, http)).createMediaSource(mb.build());
        ap.setMediaSource(src); ap.setVolume(commPct / 100f); ap.setPlayWhenReady(true); ap.prepare(); VideoPlane.applyVolume();
    }
    private static void begin() {
        run(() -> {
            if (url.isEmpty()) return; ensure(); if (ap == null) return;
            gen++; attempt = 0; readyAt = 0; parseUrl();
            error = ""; state = 1; MainActivity.log("[commentary] start (shift " + delayMs + " ms, channel at " + origPct + " %)");
            startPlay();
        });
    }
    private static void stop() {
        state = 0; error = ""; gen++; readyAt = 0;
        run(() -> { if (ap != null) { ap.stop(); ap.clearMediaItems(); } VideoPlane.applyVolume(); });
    }
    static void pause() { run(() -> { if (ap != null && state != 0) ap.pause(); }); }
    static void resume() { run(() -> { if (ap != null && state != 0 && wanted) ap.play(); }); }
    /* the app is not seen (or the player is let go): nothing keeps playing behind it */
    static void release() { wanted = false; state = 0; gen++; run(() -> { if (ap != null) { ap.release(); ap = null; } }); }
}
