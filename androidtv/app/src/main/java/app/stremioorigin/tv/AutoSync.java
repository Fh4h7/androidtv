package app.stremioorigin.tv;

import androidx.annotation.OptIn;
import androidx.media3.common.C;
import androidx.media3.common.audio.AudioProcessor;
import androidx.media3.common.audio.BaseAudioProcessor;
import androidx.media3.common.util.UnstableApi;

import java.nio.ByteBuffer;
import java.util.Arrays;

/* Auto-Sync v2: the commentary's time shift found by listening. Both players feed three loudness envelopes (total, low band,
   high band; one value per HOP_MS) into a Tap. The shift is Ac - Am + lag * HOP_MS; the lag comes from normalised
   cross-correlation averaged over up to 10 windows of 8 s and all three features, accepted only when the peak clearly stands
   out of the noise floor, beats the second peak and both halves of the windows agree. Tries at 40 s, 70 s, 100 s of sound. */
@OptIn(markerClass = UnstableApi.class)
final class AutoSync {
    static final int HOP_MS = 20, HIST = 8500, SNAPMAX = 6000, W = 400, NF = 3;
    static final Tap chan = new Tap(), comm = new Tap();
    static volatile int state, serial, resultMs;   /* state: 0 idle, 1 syncing, 2 synced, 3 failed */
    static volatile String reason = "";
    private static volatile int gen;

    static String stateLine() { return state + "\t" + resultMs + "\t" + serial + "\t" + (reason.isEmpty() ? "-" : reason); }

    static final class Snap { float[][] env; int len; long end, epoch; double anchor, spread; }

    private static float lg(double e) { return (float) Math.log(Math.sqrt(e) / 32768.0 + 1e-4); }

    static final class Tap {
        private final float[][] env = new float[NF][HIST];
        private long idx, epoch; private int rate, ch, frameLen = 960, accN, na;
        private double accT, accL, accH, lp, prev, lpA = 0.02;
        private final double[] anch = new double[200];
        synchronized void reset() { idx = 0; accN = 0; accT = accL = accH = 0; lp = prev = 0; na = 0; epoch++; }
        synchronized long epoch() { return epoch; }
        /* 16-bit PCM, interleaved; n bytes at b[off] */
        synchronized void feed(byte[] b, int off, int n, int r, int c) {
            if (r != rate || c != ch) { rate = r; ch = c; frameLen = Math.max(1, r * HOP_MS / 1000); lpA = 1 - Math.exp(-2 * Math.PI * 150.0 / r); reset(); }
            int step = c * 2, end = off + n - n % step;
            for (int p = off; p < end; p += step) {
                int s = 0; for (int k = 0; k < c; k++) s += (short) ((b[p + 2 * k + 1] << 8) | (b[p + 2 * k] & 0xff));
                double m = (double) s / c;
                lp += lpA * (m - lp); double hi = m - prev; prev = m;
                accT += m * m; accL += lp * lp; accH += hi * hi;
                if (++accN >= frameLen) {
                    int i = (int) (idx % HIST); env[0][i] = lg(accT / accN); env[1][i] = lg(accL / accN); env[2][i] = lg(accH / accN);
                    idx++; accT = accL = accH = 0; accN = 0; }
            }
            anch[na++ % anch.length] = android.os.SystemClock.elapsedRealtime() - (double) idx * HOP_MS;
        }
        synchronized Snap snap() {
            int n = Math.min(na, anch.length); if (idx == 0 || n < 20) return null;
            int len = (int) Math.min(idx, SNAPMAX); Snap s = new Snap(); s.len = len; s.env = new float[NF][len];
            for (int f = 0; f < NF; f++) for (int i = 0; i < len; i++) s.env[f][i] = env[f][(int) ((idx - len + i) % HIST)];
            s.end = idx; s.epoch = epoch;
            double[] a = Arrays.copyOf(anch, n); Arrays.sort(a); s.anchor = a[n / 2];
            double[] d = new double[n]; for (int i = 0; i < n; i++) d[i] = Math.abs(a[i] - s.anchor); Arrays.sort(d); s.spread = d[n / 2] * 1.4826;
            return s;
        }
    }

    /* the channel's sound passes through unchanged; only its envelopes are read (16-bit PCM: a passed-through stream never gets here) */
    static final class TapProcessor extends BaseAudioProcessor {
        private final Tap tap; private int rate = 48000, ch = 2; private byte[] buf = new byte[0];
        TapProcessor(Tap t) { tap = t; }
        @Override protected AudioProcessor.AudioFormat onConfigure(AudioProcessor.AudioFormat f) throws UnhandledAudioFormatException {
            if (f.encoding != C.ENCODING_PCM_16BIT) return AudioProcessor.AudioFormat.NOT_SET;
            rate = f.sampleRate; ch = f.channelCount; return f; }
        @Override public void queueInput(ByteBuffer in) {
            int n = in.remaining(); if (n == 0) return; if (buf.length < n) buf = new byte[n];
            in.get(buf, 0, n); tap.feed(buf, 0, n, rate, ch); replaceOutputBuffer(n).put(buf, 0, n).flip(); }
        @Override protected void onFlush() { tap.reset(); }
        @Override protected void onReset() { tap.reset(); buf = new byte[0]; }
    }

    static synchronized void start() {
        if (state == 1) return;
        gen++; final int g = gen; state = 1; reason = "";
        Thread t = new Thread(() -> run(g), "autosync"); t.setPriority(Thread.MIN_PRIORITY); t.setDaemon(true); t.start();
    }
    static synchronized void cancel() { gen++; if (state == 1) state = 0; }

    private static void fail(int g, String why) { if (g != gen) return; MainActivity.log("[autosync] failed: " + why); reason = why; state = 3; }

    private static void run(int g) {
        try {
            final int[] steps = { 2000, 3500, 5000 }; int si = 0; String last = "weak";
            long t0 = android.os.SystemClock.elapsedRealtime();
            while (true) {
                if (g != gen) return;
                Snap c = chan.snap(), m = comm.snap(); long el = android.os.SystemClock.elapsedRealtime() - t0;
                if (el > 12000 && c == null) { fail(g, "nochan"); return; }
                if (el > 12000 && m == null) { fail(g, "nocomm"); return; }
                if (el > 180000) { fail(g, si > 0 ? last : "timeout"); return; }
                if (c != null && m != null && c.len >= steps[si] && m.len >= steps[si]) {
                    MainActivity.log("[autosync] try " + (si + 1) + ": " + c.len / 50 + " s of sound; anchors spread channel " + (int) c.spread + " ms, commentary " + (int) m.spread + " ms");
                    String[] why = { "weak" }; double d;
                    if (c.spread > 200 || m.spread > 200) { why[0] = "unstable"; d = Double.NaN; } else d = measure(c, m, g, why);
                    if (g != gen) return;
                    if (c.epoch != chan.epoch() || m.epoch != comm.epoch()) { fail(g, "interrupted"); return; }
                    if (!Double.isNaN(d)) {
                        if (d < 0 && d > -200) d = 0;
                        if (d < 0) { MainActivity.log("[autosync] commentary is " + (int) -d + " ms behind the picture"); fail(g, "behind"); return; }
                        if (d > DelayLine.MAX_MS) { fail(g, "toolong"); return; }
                        resultMs = (int) Math.round(d); Commentary.setDelay(resultMs); serial++; reason = ""; state = 2;
                        MainActivity.log("[autosync] shift " + resultMs + " ms applied"); return;
                    }
                    if (why[0].equals("cancelled")) return;
                    last = why[0]; MainActivity.log("[autosync] try " + (si + 1) + " not sure: " + last);
                    if (si == steps.length - 1) { fail(g, last); return; }
                    si++;
                }
                Thread.sleep(1000);
            }
        } catch (Throwable e) { MainActivity.log("[autosync] error " + e); fail(g, "weak"); }
    }

    /* the shift in ms, or NaN (why[0] says why) */
    private static double measure(Snap c, Snap m, int g, String[] why) {
        float[][] cc = new float[NF][], mm = new float[NF][];
        for (int f = 0; f < NF; f++) { cc[f] = hp(c.env[f]); mm[f] = hp(m.env[f]); }
        int cl = cc[0].length, ml = mm[0].length;
        long cBase = c.end - cl, mBase = m.end - ml;
        double off = c.anchor - m.anchor;   /* Ac - Am */
        int kMin = (int) Math.ceil((-30000.0 - off) / HOP_MS), kMax = (int) Math.floor((DelayLine.MAX_MS - off) / HOP_MS), nk = kMax - kMin + 1;
        int nW = Math.min(10, (cl - 50) / W);
        if (nk <= 0 || nW < 3) { why[0] = "weak"; return Double.NaN; }
        double[][] p1 = new double[NF][ml + 1], p2 = new double[NF][ml + 1];
        for (int f = 0; f < NF; f++) for (int i = 0; i < ml; i++) { double v = mm[f][i]; p1[f][i + 1] = p1[f][i] + v; p2[f][i + 1] = p2[f][i] + v * v; }
        double[][] sum = new double[2][nk]; int[][] cnt = new int[2][nk]; float[] a = new float[W];
        for (int w = 0; w < nW; w++) {
            int s = cl - (w + 1) * W, par = w & 1; if (s < 0) break;
            for (int f = 0; f < NF; f++) {
                double mean = 0, sa = 0; for (int i = 0; i < W; i++) mean += cc[f][s + i]; mean /= W;
                for (int i = 0; i < W; i++) { a[i] = (float) (cc[f][s + i] - mean); sa += a[i] * a[i]; }
                if (sa < 0.3) continue; sa = Math.sqrt(sa);
                float[] mf = mm[f];
                for (int ki = 0; ki < nk; ki++) {
                    if ((ki & 255) == 0 && g != gen) { why[0] = "cancelled"; return Double.NaN; }
                    long jl = cBase + s - (kMin + ki) - mBase; if (jl < 0 || jl > ml - W) continue; int j = (int) jl;
                    double sb = p1[f][j + W] - p1[f][j], var = p2[f][j + W] - p2[f][j] - sb * sb / W; if (var < 1e-6) continue;
                    double sab = 0; for (int i = 0; i < W; i++) sab += a[i] * mf[j + i];
                    sum[par][ki] += sab / (sa * Math.sqrt(var)); cnt[par][ki]++;
                }
            }
        }
        int maxCnt = 0; for (int ki = 0; ki < nk; ki++) maxCnt = Math.max(maxCnt, cnt[0][ki] + cnt[1][ki]);
        if (maxCnt == 0) { why[0] = "weak"; return Double.NaN; }
        double[] score = new double[nk]; double mean = 0, sq = 0; int nv = 0, best = -1;
        for (int ki = 0; ki < nk; ki++) {
            int n = cnt[0][ki] + cnt[1][ki];
            if (n >= maxCnt / 2 && n > 0) { score[ki] = (sum[0][ki] + sum[1][ki]) / n; mean += score[ki]; sq += score[ki] * score[ki]; nv++; if (best < 0 || score[ki] > score[best]) best = ki; }
            else score[ki] = -9;
        }
        if (nv < 50 || best < 0) { why[0] = "weak"; return Double.NaN; }
        mean /= nv; double std = Math.sqrt(Math.max(1e-9, sq / nv - mean * mean));
        double second = 0; for (int ki = 0; ki < nk; ki++) if (Math.abs(ki - best) > 25 && score[ki] > second) second = score[ki];
        double bs = score[best], z = (bs - mean) / std;
        double hA = 0, hB = 0;
        for (int ki = Math.max(0, best - 2); ki <= Math.min(nk - 1, best + 2); ki++) {
            if (cnt[0][ki] > 0) hA = Math.max(hA, sum[0][ki] / cnt[0][ki]);
            if (cnt[1][ki] > 0) hB = Math.max(hB, sum[1][ki] / cnt[1][ki]);
        }
        MainActivity.log(String.format(java.util.Locale.ROOT, "[autosync] best %.3f (%.0f ms) second %.3f z %.1f halves %.3f/%.3f windows %d", bs, off + (kMin + best) * (double) HOP_MS, second, z, hA, hB, nW));
        if (bs < 0.08 || z < 5.5 || bs < 1.3 * second) { why[0] = "weak"; return Double.NaN; }
        if (hA < 0.4 * bs || hB < 0.4 * bs) { why[0] = "inconsistent"; return Double.NaN; }
        double frac = 0;
        if (best > 0 && best < nk - 1 && score[best - 1] > -9 && score[best + 1] > -9) { double y0 = score[best - 1], y1 = score[best], y2 = score[best + 1], den = y0 - 2 * y1 + y2; if (den < -1e-9) frac = Math.max(-0.5, Math.min(0.5, 0.5 * (y0 - y2) / den)); }
        return off + (kMin + best + frac) * HOP_MS;
    }

    /* the envelope minus its own 1 s moving average: events (a whistle, a roar) stand out, the level does not matter */
    private static float[] hp(float[] x) {
        int n = x.length, k = 25; double[] ps = new double[n + 1]; for (int i = 0; i < n; i++) ps[i + 1] = ps[i] + x[i];
        float[] y = new float[n];
        for (int i = 0; i < n; i++) { int lo = Math.max(0, i - k), hi = Math.min(n - 1, i + k); y[i] = (float) (x[i] - (ps[hi + 1] - ps[lo]) / (hi - lo + 1)); }
        return y;
    }
}
