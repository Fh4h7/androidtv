#!/usr/bin/env python3
# Removes the automatic time shift (AutoSync) completely: python3 revert_autosync.py
import os, sys
D = "/workspaces/androidtv/androidtv/app/src/main/java/app/stremioorigin/tv"

def unpatch(fn, new, old):
    p = os.path.join(D, fn)
    s = open(p, encoding="utf-8").read()
    if new not in s:
        print("not present:", fn, "-", new[:50]); return
    open(p, "w", encoding="utf-8").write(s.replace(new, old))
    print("reverted:", fn, "-", new[:50])

if not os.path.isdir(D): sys.exit("folder not found: " + D)
unpatch("Commentary.java", "new AudioProcessor[] { AutoSync.comm, delay }", "new AudioProcessor[] { delay }")
unpatch("Commentary.java", " AutoSync.onReady();", "")
unpatch("Commentary.java", " AutoSync.onStop();", "")
unpatch("VideoPlane.java", """DefaultRenderersFactory rf = new DefaultRenderersFactory(a) {
            @Override protected androidx.media3.exoplayer.audio.AudioSink buildAudioSink(android.content.Context ctx, boolean enableFloatOutput, boolean enableAudioTrackPlaybackParams) {
                return new androidx.media3.exoplayer.audio.DefaultAudioSink.Builder(ctx).setEnableFloatOutput(enableFloatOutput).setEnableAudioTrackPlaybackParams(enableAudioTrackPlaybackParams)
                    .setAudioProcessors(new androidx.media3.common.audio.AudioProcessor[] { AutoSync.video }).build();
            }
        }""", "DefaultRenderersFactory rf = new DefaultRenderersFactory(a)")
unpatch("VideoPlane.java", """
    public static void commentAuto(int on) { AutoSync.enabled = on != 0; if (on == 0) AutoSync.onStop(); }   /* automatic time shift on/off */
    public static void commentSync() { AutoSync.syncNow(); }                                               /* measure now */""", "")
for n in ("AutoSync.java", "EnvTap.java", "SyncMath.java"):
    p = os.path.join(D, n)
    if os.path.exists(p): os.remove(p); print("deleted:", n)
print("done. build as usual.")
