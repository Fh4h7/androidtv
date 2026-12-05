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

    /* the stream's format changed (or it starts over): an empty history, the ring made for two minutes of it */
    void configure(int sampleRate, int channels, int delayMs) {
        rate = Math.max(1, sampleRate); frameBytes = Math.max(2, channels * 2);
        long want = (long) rate * (MAX_MS + 500) / 1000 * frameBytes;
        int c = (int) Math.min(want, MAX_RING); c -= c % frameBytes;
        if (ring.length != c) ring = new byte[c]; else java.util.Arrays.fill(ring, (byte) 0);
        total = 0; delayBytes = bytesFor(delayMs);
    }
    /* another shift: the sound kept stays, only the place it is read from moves */
    void setDelayMs(int delayMs) { delayBytes = bytesFor(delayMs); }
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
        total += n;
    }
}
