package app.stremioorigin.tv;

import androidx.annotation.OptIn;
import androidx.media3.common.C;
import androidx.media3.common.audio.AudioProcessor;
import androidx.media3.common.audio.BaseAudioProcessor;
import androidx.media3.common.util.UnstableApi;

import java.nio.ByteBuffer;

/* The commentary player's sound path: everything it plays is delayed by the viewer's time shift (0 to 60 s), so the
   commentary lines up with a picture that runs behind it. 16-bit PCM only (what the decoders give; a stream passed
   through undecoded is not touched by processors at all). */
@OptIn(markerClass = UnstableApi.class)
final class DelayAudioProcessor extends BaseAudioProcessor {
    private final DelayLine line = new DelayLine();
    private volatile int wantMs;          /* set from any thread */
    private int appliedMs = -1, rate = 48000, channels = 2;
    private volatile boolean wipe;      /* a new stream starts (Commentary.begin) or the commentary ended: what is kept belongs to another one */
    private boolean configured, gapPending; private long lastInAt;   /* gapPending: a flush came, the next sound says how long the stream was away */
    private byte[] in = new byte[0], out = new byte[0];

    int filledMs() { return line.filledMs(); }
    int targetMs() { return line.targetMs(); }

    /* the next stream is not the last one: its time shift starts empty. Without this, the sound kept of the previous commentary (another
       commentator's channel) would come out after the shift, one stream after another. Applied at the next flush or sound, on the audio thread */
    void wipeHistory() { wipe = true; }
    private void wipeNow() { AutoSync.comm.reset(); wipe = false; gapPending = false; lastInAt = 0; if (configured) { line.configure(rate, channels, wantMs); appliedMs = wantMs; } }

    void setDelayMs(int ms) { wantMs = Math.max(0, Math.min(DelayLine.MAX_MS, ms)); }

    @Override protected AudioProcessor.AudioFormat onConfigure(AudioProcessor.AudioFormat f) throws UnhandledAudioFormatException {
        if (f.encoding != C.ENCODING_PCM_16BIT) return AudioProcessor.AudioFormat.NOT_SET;   /* (not 16-bit PCM: left alone, the sound plays undelayed instead of the player failing) */
        if (configured && rate == f.sampleRate && channels == f.channelCount) { appliedMs = -1; return f; }   /* (the same format again, after a reload: the sound kept stays) */
        rate = f.sampleRate; channels = f.channelCount; line.configure(rate, channels, wantMs); appliedMs = wantMs; configured = true; lastInAt = 0; gapPending = false;
        MainActivity.log("[delay] " + rate + " Hz, " + channels + " ch: ring " + (line.targetMs() / 1000) + " s" + (line.shrunk() ? " (SMALLER than two minutes: the memory did not allow more)" : ""));
        return f;
    }
    @Override public void queueInput(ByteBuffer input) {
        int n = input.remaining(); if (n == 0) return;
        if (wipe) wipeNow();
        if (wantMs != appliedMs) { line.setDelayMs(wantMs); appliedMs = wantMs; }
        long now = android.os.SystemClock.elapsedRealtime();
        if (gapPending) { gapPending = false; long gap = lastInAt == 0 ? 0 : now - lastInAt;   /* (a short stop is nothing; a long one is time the sound did not come) */
            if (gap > 1500 && wantMs > 0) { int g = (int) Math.min(gap, (long) wantMs);   /* (more than the shift changes nothing: it is all silence by then) */ line.skipMs(g); MainActivity.log("[delay] the sound was away " + g + " ms: counted as silence, " + line.filledMs() / 1000 + " s kept"); } }
        lastInAt = now;
        if (in.length < n) { in = new byte[n]; out = new byte[n]; }
        input.get(in, 0, n); AutoSync.comm.feed(in, 0, n, rate, channels); line.process(in, 0, n, out, 0);
        replaceOutputBuffer(n).put(out, 0, n).flip();
    }
    /* a flush (the player re-prepared, the stream came again): the sound kept stays, so the shift is not heard as that much silence all over
       again. It only notes that the stream may have been away; the next sound counts how long */
    @Override protected void onFlush() { AutoSync.comm.reset(); if (wipe) { wipeNow(); MainActivity.log("[delay] a new stream: the time shift starts empty"); return; } if (configured) gapPending = true; MainActivity.log("[delay] flush: " + line.filledMs() / 1000 + " s of sound kept"); }
    @Override protected void onReset() { AutoSync.comm.reset(); in = new byte[0]; out = new byte[0]; configured = false; }   /* (the player let go: the next stream starts with an empty history) */
}
