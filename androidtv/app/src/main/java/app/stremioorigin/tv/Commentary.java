package app.stremioorigin.tv;

import android.content.Context;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;

import androidx.annotation.OptIn;
import androidx.media3.common.C;
import androidx.media3.common.MediaItem;
import androidx.media3.common.PlaybackException;
import androidx.media3.common.Player;
import androidx.media3.common.audio.AudioProcessor;
import androidx.media3.common.util.UnstableApi;
import androidx.media3.datasource.DefaultDataSource;
import androidx.media3.datasource.DefaultHttpDataSource;
import androidx.media3.exoplayer.DefaultLoadControl;
import androidx.media3.exoplayer.DefaultRenderersFactory;
import androidx.media3.exoplayer.ExoPlayer;
import androidx.media3.exoplayer.audio.AudioSink;
import androidx.media3.exoplayer.audio.DefaultAudioSink;
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory;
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
    private static boolean wanted;   /* a live channel is open and the commentary should be playing with it */

    private static void run(Runnable r) { if (Looper.myLooper() == Looper.getMainLooper()) r.run(); else ui.post(r); }

    /* the channel's own volume factor while the commentary plays (1 when it does not) */
    static float origScale() { return wanted && (state == 1 || state == 2) ? origPct / 100f : 1f; }
    static int state() { return state; }
    static String error() { return error; }

    /* what the viewer set (Settings, or the player's keys): the stream ("" = off), the time shift, the two volumes */
    static void set(String u, int delayMs0, int origPct0, int commPct0) {
        final String nu = u == null ? "" : u; delayMs = Math.max(0, Math.min(DelayLine.MAX_MS, delayMs0)); origPct = Math.max(0, Math.min(100, origPct0)); commPct = Math.max(0, Math.min(100, commPct0));
        final boolean changed = !nu.equals(url); url = nu; delay.setDelayMs(delayMs);
        run(() -> { if (ap != null) ap.setVolume(commPct / 100f); VideoPlane.applyVolume();
            if (changed) { if (nu.isEmpty()) stop(); else if (wanted) begin(); } });
    }
    static void setDelay(int ms) { delayMs = Math.max(0, Math.min(DelayLine.MAX_MS, ms)); delay.setDelayMs(delayMs); }

    /* the channel's own player was loaded: a live one opened full screen starts the commentary with it, anything else ends it */
    static void onVideoLoad(boolean live, boolean fullScreen) {
        wanted = live && fullScreen && !url.isEmpty();
        if (wanted) begin(); else stop();
    }
    static void onVideoUnload() { wanted = false; stop(); }

    private static void ensure() {
        if (ap != null) return; Context a = MainActivity.self; if (a == null) return;
        DefaultRenderersFactory rf = new DefaultRenderersFactory(a) {
            @Override protected AudioSink buildAudioSink(Context c, boolean enableFloatOutput, boolean enableAudioTrackPlaybackParams) {
                return new DefaultAudioSink.Builder(c).setEnableFloatOutput(false).setEnableAudioTrackPlaybackParams(enableAudioTrackPlaybackParams)
                    .setAudioProcessors(new AudioProcessor[] { delay }).build(); } }
            .setExtensionRendererMode(DefaultRenderersFactory.EXTENSION_RENDERER_MODE_ON).setEnableDecoderFallback(true);
        DefaultTrackSelector sel = new DefaultTrackSelector(a);
        sel.setParameters(sel.buildUponParameters().setTrackTypeDisabled(C.TRACK_TYPE_VIDEO, true).setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true).setTunnelingEnabled(false));
        DefaultLoadControl lc = new DefaultLoadControl.Builder().setBufferDurationsMs(4000, 15000, 1000, 2000).setTargetBufferBytes(4 * 1024 * 1024).build();
        DefaultHttpDataSource.Factory http = new DefaultHttpDataSource.Factory().setAllowCrossProtocolRedirects(true).setUserAgent("StremioOrigin/1.1 (Android TV)").setConnectTimeoutMs(20000).setReadTimeoutMs(30000);
        ap = new ExoPlayer.Builder(a, rf).setTrackSelector(sel).setLoadControl(lc).setMediaSourceFactory(new DefaultMediaSourceFactory(new DefaultDataSource.Factory(a, http))).build();
        /* no audio focus of its own: the channel's player holds it (a second holder would make each pause the other) */
        ap.setAudioAttributes(new androidx.media3.common.AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_SPEECH).build(), false);
        ap.setVolume(commPct / 100f);
        ap.addListener(new Player.Listener() {
            @Override public void onPlaybackStateChanged(int s) { if (s == Player.STATE_READY && state != 3) { state = 2; VideoPlane.applyVolume(); } }
            @Override public void onPlayerError(PlaybackException e) { error = e.getErrorCodeName(); state = 3; VideoPlane.applyVolume(); MainActivity.log("[commentary] error " + e.getErrorCodeName()); }
        });
    }
    private static void begin() {
        run(() -> {
            if (url.isEmpty()) return; ensure(); if (ap == null) return;
            error = ""; state = 1; MainActivity.log("[commentary] start (shift " + delayMs + " ms, channel at " + origPct + " %)");
            ap.setMediaItem(new MediaItem.Builder().setUri(Uri.parse(url)).setLiveConfiguration(new MediaItem.LiveConfiguration.Builder().build()).build());
            ap.setVolume(commPct / 100f); ap.setPlayWhenReady(true); ap.prepare(); VideoPlane.applyVolume();
        });
    }
    private static void stop() {
        state = 0; error = "";
        run(() -> { if (ap != null) { ap.stop(); ap.clearMediaItems(); } VideoPlane.applyVolume(); });
    }
    static void pause() { run(() -> { if (ap != null && state != 0) ap.pause(); }); }
    static void resume() { run(() -> { if (ap != null && state != 0 && wanted) ap.play(); }); }
    /* the app is not seen (or the player is let go): nothing keeps playing behind it */
    static void release() { wanted = false; state = 0; run(() -> { if (ap != null) { ap.release(); ap = null; } }); }
}
