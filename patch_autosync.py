#!/usr/bin/env python3
# AutoSync: automatic time shift for the commentary. Run once from anywhere: python3 patch_autosync.py
import os, sys
D = "/workspaces/androidtv/androidtv/app/src/main/java/app/stremioorigin/tv"

FILES = {
'SyncMath.java': r'''package app.stremioorigin.tv;

import java.util.Arrays;

/* How far the commentary's sound runs ahead of the channel's: two loudness curves (one value per 20 ms) are slid
   against each other and the best match wins. Pure Java (no Android), so it can be tested alone. */
final class SyncMath {
    static final class Result {
        double lagFrames;   /* how many frames the commentary is ahead = the shift it needs */
        double r, n;        /* the average match there (-1..1), over how many windows */
        double z, z2;       /* how far above the other lags it stands; the best one more than 3 s away from it */
    }

    private static final double MIN_VALID = 0.85;

    /* loudness curve -> what is left once the slow level (a few seconds) is taken away, so only swells, whistles
       and roars are compared, not how loud one source is. NaN stays NaN (no sound there). */
    static float[] feature(float[] raw) {
        int n = raw.length, k = 0; double sum = 0;
        for (float x : raw) if (!Float.isNaN(x)) { sum += x; k++; }
        float[] out = new float[n];
        if (k == 0) { Arrays.fill(out, Float.NaN); return out; }
        double mean = sum / k;
        double[] x = new double[n];
        for (int i = 0; i < n; i++) x[i] = Float.isNaN(raw[i]) ? 0 : raw[i] - mean;
        double[] s = box(x, 2), slow = box(s, 100);
        for (int i = 0; i < n; i++) out[i] = Float.isNaN(raw[i]) ? Float.NaN : (float) (s[i] - slow[i]);
        return out;
    }

    private static double[] box(double[] x, int half) {
        int n = x.length; double[] p = new double[n + 1], y = new double[n];
        for (int i = 0; i < n; i++) p[i + 1] = p[i] + x[i];
        for (int i = 0; i < n; i++) { int a = Math.max(0, i - half), b = Math.min(n, i + half + 1); y[i] = (p[b] - p[a]) / (b - a); }
        return y;
    }

    /* v: the channel's last W frames. c: the commentary's last maxLag + W frames. v[j] is compared with
       c[maxLag + j - L] for every lag L from 0 to maxLag: the match (-1..1) at each lag, NaN where the commentary
       has not run that long yet. null when the channel gives too little sound to decide. */
    static double[] curve(float[] v, float[] c, int maxLag) {
        int w = v.length, nv = 0;
        if (c.length < w + maxLag) return null;
        double sv = 0, sv2 = 0;
        for (float x : v) if (!Float.isNaN(x)) { nv++; sv += x; sv2 += (double) x * x; }
        if (nv < MIN_VALID * w) return null;
        double mv = sv / nv, sd = Math.sqrt(Math.max(0, sv2 / nv - mv * mv));
        if (sd < 0.05) return null;                                  /* flat: silence or a dead stream */
        double[] vz = new double[w];
        for (int j = 0; j < w; j++) vz[j] = Float.isNaN(v[j]) ? 0 : (v[j] - mv) / sd;
        double vn = Math.sqrt(nv);

        int nc = c.length;
        double[] cz = new double[nc], p1 = new double[nc + 1], p2 = new double[nc + 1]; int[] pn = new int[nc + 1];
        for (int i = 0; i < nc; i++) {
            boolean ok = !Float.isNaN(c[i]); double x = ok ? c[i] : 0; cz[i] = x;
            p1[i + 1] = p1[i] + x; p2[i + 1] = p2[i] + x * x; pn[i + 1] = pn[i] + (ok ? 1 : 0);
        }
        double[] r = new double[maxLag + 1]; Arrays.fill(r, Double.NaN);
        boolean any = false;
        for (int lag = 0; lag <= maxLag; lag++) {
            int s = maxLag - lag, e = s + w;
            if (pn[e] - pn[s] < MIN_VALID * w) continue;
            double m = (p1[e] - p1[s]) / w, var = (p2[e] - p2[s]) / w - m * m;
            if (var < 1e-4) continue;
            double dot = 0;
            for (int j = 0; j < w; j++) dot += vz[j] * cz[s + j];
            r[lag] = dot / (vn * Math.sqrt(w * var)); any = true;
        }
        return any ? r : null;
    }

    /* One measurement alone cannot tell: a window of 20 s holds a few events, and among thousands of lags some
       match by chance. Curves of several windows are added up (older ones fade): a chance match does not repeat,
       the true lag does. sum[L] / sqrt(count[L]) has the same spread at every lag whether chance or not, so a lag
       standing z spreads above the rest is a real one. */
    static final class Acc {
        final double[] sum, cnt; int adds;
        Acc(int maxLag) { sum = new double[maxLag + 1]; cnt = new double[maxLag + 1]; }
        void reset() { Arrays.fill(sum, 0); Arrays.fill(cnt, 0); adds = 0; }
        void add(double[] r) {
            for (int i = 0; i < sum.length; i++) { sum[i] *= FADE; cnt[i] *= FADE; if (!Double.isNaN(r[i])) { sum[i] += r[i]; cnt[i] += 1; } }
            adds++;
        }
        Result decide() {
            int n = sum.length, k = 0; double mean = 0, m2 = 0;
            double[] s = new double[n];
            for (int i = 0; i < n; i++) {
                if (cnt[i] < MIN_COUNT) { s[i] = Double.NaN; continue; }
                s[i] = sum[i] / Math.sqrt(cnt[i]); k++;
                double d = s[i] - mean; mean += d / k; m2 += d * (s[i] - mean);
            }
            if (k < 200) return null;
            double sd = Math.sqrt(m2 / k); if (sd < 1e-6) return null;
            int b = -1;
            for (int i = 0; i < n; i++) if (!Double.isNaN(s[i]) && (b < 0 || s[i] > s[b])) b = i;
            double z2 = -1e9;
            for (int i = 0; i < n; i++) if (!Double.isNaN(s[i]) && Math.abs(i - b) > 150) z2 = Math.max(z2, (s[i] - mean) / sd);
            Result res = new Result(); res.lagFrames = b; res.z = (s[b] - mean) / sd; res.z2 = z2; res.r = sum[b] / cnt[b]; res.n = cnt[b];
            if (b > 0 && b < n - 1 && !Double.isNaN(s[b - 1]) && !Double.isNaN(s[b + 1])) {
                double den = s[b - 1] - 2 * s[b] + s[b + 1];
                if (den < -1e-9) res.lagFrames = b + Math.max(-1, Math.min(1, 0.5 * (s[b - 1] - s[b + 1]) / den));
            }
            return res;
        }
    }
    static final double FADE = 0.95, MIN_COUNT = 2.5;
}
''',
'EnvTap.java': r'''package app.stremioorigin.tv;

import androidx.annotation.OptIn;
import androidx.media3.common.C;
import androidx.media3.common.audio.AudioProcessor;
import androidx.media3.common.audio.BaseAudioProcessor;
import androidx.media3.common.util.UnstableApi;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.ShortBuffer;
import java.util.Arrays;

/* A listener in a player's sound path (AutoSync): the sound passes through untouched, and its loudness is kept,
   one value per 20 ms for the last 3 minutes, each stamped with the clock so two players can be laid side by side.
   A pause or a stall leaves a hole (NaN), a seek or a new stream starts the history over. */
@OptIn(markerClass = UnstableApi.class)
final class EnvTap extends BaseAudioProcessor {
    static final int FRAME_MS = 20, KEEP = 9000;                 /* 180 s */
    private static final int GAP = 75, AHEAD = 250;              /* 1.5 s of nothing = a hole; 5 s ahead of the clock = start over */

    private final float[] ring = new float[KEEP];
    private long t0 = -1, total;                                 /* t0: the clock at frame 0 */
    private volatile int epoch;
    private int channels = 2, frameSamples = 960, cnt;
    private double acc;
    private float[] tmp = new float[64];

    int epoch() { return epoch; }
    synchronized boolean hasData() { return total > 0; }
    synchronized long historyMs() { return Math.min(total, KEEP) * FRAME_MS; }

    @Override protected AudioProcessor.AudioFormat onConfigure(AudioProcessor.AudioFormat f) throws UnhandledAudioFormatException {
        if (f.encoding != C.ENCODING_PCM_16BIT) return AudioProcessor.AudioFormat.NOT_SET;   /* (passthrough or other: nothing to hear) */
        channels = Math.max(1, f.channelCount); frameSamples = Math.max(1, f.sampleRate * FRAME_MS / 1000);
        acc = 0; cnt = 0;
        return f;
    }

    @Override public void queueInput(ByteBuffer input) {
        int n = input.remaining(); if (n == 0) return;
        ShortBuffer sb = input.duplicate().order(ByteOrder.LITTLE_ENDIAN).asShortBuffer();
        int made = 0;
        while (sb.remaining() >= channels) {
            int s = 0; for (int k = 0; k < channels; k++) s += sb.get();
            double m = s / (double) channels / 32768.0;
            acc += m * m;
            if (++cnt >= frameSamples) {
                if (made == tmp.length) tmp = Arrays.copyOf(tmp, made * 2);
                tmp[made++] = (float) (10 * Math.log10(acc / cnt + 1e-10));
                acc = 0; cnt = 0;
            }
        }
        commit(made, android.os.SystemClock.elapsedRealtime());
        ByteBuffer o = replaceOutputBuffer(n); o.put(input); o.flip();
    }

    private synchronized void commit(int frames, long now) {
        if (frames == 0) return;
        if (t0 < 0) { t0 = now - (long) frames * FRAME_MS; total = 0; epoch++; }
        long start = (now - t0) / FRAME_MS - frames;
        if (start - total > GAP) {
            if (start - total >= KEEP) { Arrays.fill(ring, Float.NaN); total = start; }
            else while (total < start) { ring[(int) (total % KEEP)] = Float.NaN; total++; }
        } else if (total - start > AHEAD) {
            t0 = now - (long) frames * FRAME_MS; total = 0; epoch++;
        }
        for (int i = 0; i < frames; i++) { ring[(int) (total % KEEP)] = tmp[i]; total++; }
    }

    /* the loudness from the clock time startMs on, count frames; NaN where there is no sound kept */
    synchronized float[] snapshot(long startMs, int count) {
        float[] out = new float[count]; Arrays.fill(out, Float.NaN);
        if (t0 < 0 || total == 0) return out;
        long first = Math.floorDiv(startMs - t0, (long) FRAME_MS);
        for (int i = 0; i < count; i++) {
            long idx = first + i;
            if (idx >= 0 && idx < total && idx >= total - KEEP) out[i] = ring[(int) (idx % KEEP)];
        }
        return out;
    }

    @Override protected void onFlush() { clear(); }
    @Override protected void onReset() { clear(); }
    private synchronized void clear() { t0 = -1; total = 0; acc = 0; cnt = 0; epoch++; }
}
''',
'AutoSync.java': r'''package app.stremioorigin.tv;

import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/* The automatic time shift. The commentary's sound and the channel's sound are listened to (EnvTap, before the
   shift), their loudness curves are compared, and the lag where they match is the shift the commentary needs.
   Measured every 20 s, the evidence added up; it is applied only when one lag clearly stands out and holds.
   When the sound gives no clear answer the shift stays as the viewer set it. */
final class AutoSync {
    static final EnvTap video = new EnvTap(), comm = new EnvTap();
    static volatile boolean enabled = true;

    private static final int WINDOW_MS = 20000, FIRST_MS = 20000, EVERY_MS = 20000, SETTLED_MS = 60000, STEP_MS = 250, HOLD_MS = 300;
    private static final double MIN_Z = 5.5, MIN_GAP = 1.0, MIN_R = 0.15;
    private static final int MAX_LAG = DelayLine.MAX_MS / EnvTap.FRAME_MS;

    private static final Handler ui = new Handler(Looper.getMainLooper());
    private static final ExecutorService ex = Executors.newSingleThreadExecutor(r -> { Thread t = new Thread(r, "autosync"); t.setDaemon(true); return t; });
    private static final SyncMath.Acc acc = new SyncMath.Acc(MAX_LAG);
    private static boolean running, busy;
    private static int gen, lastMs = -1, lockMs = -1, tries, epochV = -1, epochC = -1;

    private static final Runnable tick = new Runnable() { @Override public void run() {
        if (!running) return;
        if (busy || Commentary.state() != 2) { ui.postDelayed(this, 5000); return; }
        busy = true; final int g = gen, ev = video.epoch(), ec = comm.epoch();
        ex.execute(() -> {
            double[] r = null;
            try { r = measure(); } catch (Throwable ignore) { }
            final double[] rr = r;
            ui.post(() -> {
                busy = false;
                if (g == gen && running) {
                    if (ev != video.epoch() || ec != comm.epoch() || ev != epochV || ec != epochC) { acc.reset(); epochV = ev; epochC = ec; lastMs = -1; lockMs = -1; }
                    if (rr != null) acc.add(rr);
                    apply();
                    ui.removeCallbacks(tick);
                    ui.postDelayed(tick, lockMs < 0 ? EVERY_MS : SETTLED_MS);
                }
            });
        });
    } };

    /* the commentary is playing (any number of times: the first one counts) */
    static void onReady() { ui.post(() -> {
        if (!enabled || running) return;
        running = true; gen++; acc.reset(); lastMs = -1; lockMs = -1; tries = 0; epochV = video.epoch(); epochC = comm.epoch();
        ui.removeCallbacks(tick); ui.postDelayed(tick, FIRST_MS);
    }); }

    static void onStop() { ui.post(() -> { running = false; gen++; ui.removeCallbacks(tick); acc.reset(); lastMs = -1; lockMs = -1; }); }

    /* a measurement now, without waiting (a button, a key) */
    static void syncNow() { ui.post(() -> { if (running && !busy) { ui.removeCallbacks(tick); ui.post(tick); } }); }

    private static double[] measure() {
        if (video.historyMs() < WINDOW_MS || comm.historyMs() < WINDOW_MS + 5000) return null;
        long end = SystemClock.elapsedRealtime() - 500;
        int w = WINDOW_MS / EnvTap.FRAME_MS;
        float[] v = video.snapshot(end - WINDOW_MS, w);
        float[] c = comm.snapshot(end - WINDOW_MS - DelayLine.MAX_MS, w + MAX_LAG);   /* (the commentary's history is longer: the channel is behind it) */
        return SyncMath.curve(SyncMath.feature(v), SyncMath.feature(c), MAX_LAG);
    }

    private static void apply() {
        tries++;
        SyncMath.Result r = acc.decide();
        if (r == null || r.z < MIN_Z || r.z - r.z2 < MIN_GAP || r.r < MIN_R) {
            if (tries % 6 == 1) MainActivity.log("[autosync] " + (video.hasData() ? "no clear match yet" : "the channel's sound is not readable (passthrough?)")
                + (r == null ? "" : " (best " + Math.round(r.lagFrames * EnvTap.FRAME_MS) + " ms, z " + Math.round(r.z * 10) / 10.0 + ")"));
            return;
        }
        int ms = (int) Math.max(0, Math.min(DelayLine.MAX_MS, Math.round(r.lagFrames * EnvTap.FRAME_MS)));
        int prev = lastMs; lastMs = ms;
        if (prev < 0 || Math.abs(ms - prev) > HOLD_MS) { MainActivity.log("[autosync] candidate " + ms + " ms (z " + Math.round(r.z * 10) / 10.0 + ")"); return; }   /* twice in a row, or not yet */
        int target = (ms + prev) / 2;
        if (lockMs < 0 || Math.abs(target - Commentary.targetMs()) > STEP_MS) {
            Commentary.setDelay(target);
            MainActivity.log("[autosync] shift " + target + " ms (z " + Math.round(r.z * 10) / 10.0 + ", match " + Math.round(r.r * 100) / 100.0 + ")");
        }
        lockMs = target;
    }
}
''',
}

def patch(fn, old, new, done):
    p = os.path.join(D, fn)
    s = open(p, encoding="utf-8").read()
    if done in s:
        print("already done:", fn, "-", done[:50]); return
    if s.count(old) != 1:
        sys.exit("ANCHOR FAILED in %s (found %d times): %s" % (fn, s.count(old), old))
    open(p, "w", encoding="utf-8").write(s.replace(old, new))
    print("patched:", fn, "-", done[:50])

if not os.path.isdir(D): sys.exit("folder not found: " + D)
for n, t in FILES.items():
    open(os.path.join(D, n), "w", encoding="utf-8").write(t); print("wrote:", n)

# the commentary: listen before the shift, start measuring when it plays, stop when it stops
patch("Commentary.java", "new AudioProcessor[] { delay }", "new AudioProcessor[] { AutoSync.comm, delay }", "AutoSync.comm")
patch("Commentary.java", "state = 2; if (readyAt == 0) readyAt = android.os.SystemClock.elapsedRealtime();",
      "state = 2; if (readyAt == 0) readyAt = android.os.SystemClock.elapsedRealtime(); AutoSync.onReady();", "AutoSync.onReady();")
patch("Commentary.java", "state = 0; error = \"\"; gen++; readyAt = 0;", "state = 0; error = \"\"; gen++; readyAt = 0; AutoSync.onStop();", "readyAt = 0; AutoSync.onStop();")
patch("Commentary.java", "wanted = false; state = 0; gen++;", "wanted = false; state = 0; gen++; AutoSync.onStop();", "gen++; AutoSync.onStop();")

# the channel's player: listen to its sound too (same sink as the default one, plus the listener)
patch("VideoPlane.java", "DefaultRenderersFactory rf = new DefaultRenderersFactory(a)",
"""DefaultRenderersFactory rf = new DefaultRenderersFactory(a) {
            @Override protected androidx.media3.exoplayer.audio.AudioSink buildAudioSink(android.content.Context ctx, boolean enableFloatOutput, boolean enableAudioTrackPlaybackParams) {
                return new androidx.media3.exoplayer.audio.DefaultAudioSink.Builder(ctx).setEnableFloatOutput(enableFloatOutput).setEnableAudioTrackPlaybackParams(enableAudioTrackPlaybackParams)
                    .setAudioProcessors(new androidx.media3.common.audio.AudioProcessor[] { AutoSync.video }).build();
            }
        }""", "AutoSync.video")
patch("VideoPlane.java", "public static void commentDelay(int ms) { Commentary.setDelay(ms); }",
"""public static void commentDelay(int ms) { Commentary.setDelay(ms); }
    public static void commentAuto(int on) { AutoSync.enabled = on != 0; if (on == 0) AutoSync.onStop(); }   /* automatic time shift on/off */
    public static void commentSync() { AutoSync.syncNow(); }                                               /* measure now */""", "commentSync()")
print("done. build as usual.")
