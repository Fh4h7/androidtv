package app.stremioorigin.tv;

/* A delay for 16-bit PCM with a memory: every sample that goes in is kept for HISTORY_MS (two minutes) from the moment
   the commentary starts, and what comes out is what went in delayMs earlier (silence until that much has come in). The
   shift is only where the reading is taken from, so a longer shift is heard at once, from sound already kept (no wait
   for it to fill), and a shorter one jumps ahead. A ring of bytes sized for the history and the stream's format.
   Pure Java so it can be tested alone; DelayAudioProcessor puts it into the player's sound path. */
final class DelayLine {
    static final int MAX_MS = 120_000;        /* the most the shift can be, and the sound kept */
    private static final int MAX_RING = 48 * 1024 * 1024;   /* (bytes: a stream of many channels keeps less than two minutes, never more than this) */
    private byte[] ring = new byte[0]; private long total;   /* total: the bytes that have come in since the start */
    private int delayBytes, frameBytes = 4, rate = 48000;

    private int bytesFor(int ms) {
        ms = Math.max(0, Math.min(MAX_MS, ms));
        long b = (long) rate * ms / 1000 * frameBytes;
        long lim = Math.max(0L, ring.length - 2L * frameBytes); lim -= lim % frameBytes;   /* (the shift always stays inside what the ring keeps) */
        return (int) Math.min(b, lim);
    }

    static final int MIN_RING_MS = 20_000;     /* on a TV that cannot spare the two minutes the ring is made smaller, down to this, then the sound passes undelayed */
    private boolean shrunk;                    /* the ring is smaller than two minutes (the memory did not allow more) */
    boolean shrunk() { return shrunk; }
    int ringBytes() { return ring.length; }

    /* the stream's format changed (or it starts over): an empty history, the ring made for two minutes of it. When the
       memory does not allow that much, half of it, and half again, to MIN_RING_MS; never an OutOfMemoryError for the player */
    void configure(int sampleRate, int channels, int delayMs) {
        rate = Math.max(1, sampleRate); frameBytes = Math.max(2, channels * 2);
        long want = (long) rate * (MAX_MS + 500) / 1000 * frameBytes;
        int c = (int) Math.min(want, MAX_RING); c -= c % frameBytes; int full = c;
        long floor = (long) rate * MIN_RING_MS / 1000 * frameBytes;
        if (ring.length == c) java.util.Arrays.fill(ring, (byte) 0);
        else { ring = new byte[0];   /* (the old one let go first: the new one may need its room) */
            while (true) { try { ring = new byte[c]; break; } catch (OutOfMemoryError oom) { c = c / 2; c -= c % frameBytes; if (c < floor) { c = 0; break; } } }
            if (c == 0) ring = new byte[0]; }
        shrunk = ring.length < full; total = 0; delayBytes = bytesFor(delayMs); fadeLeft = 0;
    }
    /* the stream was away for ms (a reload, a reconnect): the time it was missing counts as silence, so what plays now is still
       what went in delayMs ago by the clock, not delayMs ago by the bytes. The sound kept stays */
    void skipMs(int ms) {
        int cap = ring.length; if (cap == 0 || ms <= 0) return;
        long b = (long) rate * ms / 1000 * frameBytes; b -= b % frameBytes; if (b <= 0) return;
        if (b >= cap) { java.util.Arrays.fill(ring, (byte) 0); total += b; return; }
        int w = (int) (total % cap); long left = b;
        while (left > 0) { int n = (int) Math.min(left, (long) (cap - w)); java.util.Arrays.fill(ring, w, w + n, (byte) 0); w = (w + n) % cap; left -= n; }
        total += b;
    }
    /* another shift: the sound kept stays, only the place it is read from moves */
    private int fadeFromBytes, fadeLeft, fadeTotal;   /* a shift change is crossfaded (30 ms) from the old reading place to the new one */
    void setDelayMs(int delayMs) {
        int nb = bytesFor(delayMs); if (nb == delayBytes) return;
        if (ring.length > 0 && total > 0) { fadeFromBytes = delayBytes; fadeTotal = fadeLeft = Math.max(2, (rate * 30 / 1000) * frameBytes); }
        delayBytes = nb;
    }
    boolean active() { return delayBytes > 0; }
    int filledMs() { return keptMs(); }   /* RAM panel: the sound kept now (ms) */
    int targetMs() { return (int) ((long) ring.length / frameBytes * 1000L / rate); }   /* RAM panel: the most it can keep (ms) */
    int delayBytes() { return delayBytes; }
    /* how much sound is kept now (ms), up to the history */
    int keptMs() { long b = Math.min(total, (long) ring.length); return (int) (b / frameBytes * 1000L / rate); }

    /* in: n bytes at in[off]; out gets the same number of bytes, delayed. With no shift it is a copy (the history is still kept) */
    void process(byte[] in, int off, int n, byte[] out, int outOff) {
        int cap = ring.length;
        if (cap == 0) { System.arraycopy(in, off, out, outOff, n); return; }
        int w = (int) (total % cap);
        long src0 = total - delayBytes;                         /* where the first byte out is read from (negative: before the start) */
        int silent = (int) Math.max(0L, Math.min((long) n, -src0));
        int r = src0 + silent >= 0 ? (int) ((src0 + silent) % cap) : 0;
        for (int i = 0; i < n; i++) {
            ring[w] = in[off + i]; if (++w == cap) w = 0;       /* the new byte is kept, */
            if (i < silent) out[outOff + i] = 0;                /* and the one from delayBytes ago leaves (or silence, before there is one) */
            else { out[outOff + i] = ring[r]; if (++r == cap) r = 0; }
        }
        if (fadeLeft > 0) {   /* the first bytes after a change: the old place's sound fading out under the new one's */
            long t0 = total; int m = Math.min(n, fadeLeft);
            for (int i = 0; i + 1 < m; i += 2) {
                long q = t0 + i - fadeFromBytes; int o = outOff + i;
                int oldS = q < 0 ? 0 : (short) ((ring[(int) (q % cap) + 1] << 8) | (ring[(int) (q % cap)] & 0xff));
                int newS = (short) ((out[o + 1] << 8) | (out[o] & 0xff));
                float k = (float) (fadeTotal - fadeLeft + i) / fadeTotal;
                int mix = Math.round(newS * k + oldS * (1 - k)); if (mix > 32767) mix = 32767; if (mix < -32768) mix = -32768;
                out[o] = (byte) mix; out[o + 1] = (byte) (mix >> 8);
            }
            fadeLeft -= m;
        }
        total += n;
    }
}
