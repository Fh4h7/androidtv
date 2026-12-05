package app.stremioorigin.tv;

/* A delay for 16-bit PCM: what goes in comes out delayMs later (silence until then). A ring of bytes sized for the
   delay and the stream's format. A new delay keeps what is buffered: longer, silence is put in front of it (the sound
   pauses for the difference); shorter, the oldest part is dropped (the sound jumps ahead by the difference).
   Pure Java so it can be tested alone; DelayAudioProcessor puts it into the player's sound path. */
final class DelayLine {
    static final int MAX_MS = 60_000;
    private byte[] ring = new byte[0]; private int head;   /* head: where the next byte is written (and the oldest one read) */
    private int delayBytes, frameBytes = 4, rate = 48000;
    private volatile int filledBytes;   /* how much of the ring is real sound (the rest is the silence it started with): what the RAM panel shows */

    private int bytesFor(int ms) { ms = Math.max(0, Math.min(MAX_MS, ms)); return (int) ((long) rate * ms / 1000) * frameBytes; }

    /* the stream's format changed (or it starts over): a ring of silence for the whole delay */
    void configure(int sampleRate, int channels, int delayMs) {
        rate = Math.max(1, sampleRate); frameBytes = Math.max(2, channels * 2);
        delayBytes = bytesFor(delayMs); ring = new byte[delayBytes]; head = 0; filledBytes = 0;
    }
    /* another delay, the sound in the ring kept */
    void setDelayMs(int delayMs) {
        int nb = bytesFor(delayMs); if (nb == delayBytes) return;
        byte[] nr = new byte[nb];
        if (delayBytes > 0 && nb > 0) {
            int keep = Math.min(nb, delayBytes), skip = delayBytes - keep;   /* (the newest `keep` bytes of what is held) */
            for (int i = 0; i < keep; i++) nr[nb - keep + i] = ring[(head + skip + i) % delayBytes];
        }
        int kept = Math.min(Math.min(nb, delayBytes), filledBytes);
        ring = nr; delayBytes = nb; head = 0; filledBytes = kept;
    }
    boolean active() { return delayBytes > 0; }
    /* the sound held in RAM now, and the most the ring can hold (ms): the commentary card's small panel */
    int filledMs() { int per = Math.max(1, rate / 1000 * frameBytes); return filledBytes / per; }
    int targetMs() { int per = Math.max(1, rate / 1000 * frameBytes); return delayBytes / per; }
    int delayBytes() { return delayBytes; }

    /* in: n bytes at in[off]; out gets the same number of bytes, delayed. With no delay it is a copy */
    void process(byte[] in, int off, int n, byte[] out, int outOff) {
        if (delayBytes == 0) { System.arraycopy(in, off, out, outOff, n); return; }
        for (int i = 0; i < n; i++) {
            out[outOff + i] = ring[head];   /* the oldest byte leaves, */
            ring[head] = in[off + i];       /* the new one takes its place */
            head++; if (head == delayBytes) head = 0;
        }
        int f = filledBytes + n; filledBytes = f > delayBytes ? delayBytes : f;
    }
}
