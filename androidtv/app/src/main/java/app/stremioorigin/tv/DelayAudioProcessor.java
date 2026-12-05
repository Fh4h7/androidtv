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
    private byte[] in = new byte[0], out = new byte[0];

    int filledMs() { return line.filledMs(); }
    int targetMs() { return line.targetMs(); }

    void setDelayMs(int ms) { wantMs = Math.max(0, Math.min(DelayLine.MAX_MS, ms)); }

    @Override protected AudioProcessor.AudioFormat onConfigure(AudioProcessor.AudioFormat f) throws UnhandledAudioFormatException {
        if (f.encoding != C.ENCODING_PCM_16BIT) return AudioProcessor.AudioFormat.NOT_SET;   /* (not 16-bit PCM: left alone, the sound plays undelayed instead of the player failing) */
        rate = f.sampleRate; channels = f.channelCount; line.configure(rate, channels, wantMs); appliedMs = wantMs;
        return f;
    }
    @Override public void queueInput(ByteBuffer input) {
        int n = input.remaining(); if (n == 0) return;
        if (wantMs != appliedMs) { line.setDelayMs(wantMs); appliedMs = wantMs; }
        if (in.length < n) { in = new byte[n]; out = new byte[n]; }
        input.get(in, 0, n); line.process(in, 0, n, out, 0);
        replaceOutputBuffer(n).put(out, 0, n).flip();
    }
    @Override protected void onFlush() { line.configure(rate, channels, wantMs); appliedMs = wantMs; }   /* (a seek or a restart: the delay starts over) */
    @Override protected void onReset() { in = new byte[0]; out = new byte[0]; }
}
