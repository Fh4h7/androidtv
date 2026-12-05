package app.stremioorigin.tv;
import java.util.List;
public class T {
  static int fails = 0;
  static void eq(Object a, Object b, String w) { if (!java.util.Objects.equals(a, b)) { fails++; System.out.println("FAIL " + w + ": got <" + a + "> want <" + b + ">"); } else System.out.println("ok   " + w); }
  public static void main(String[] x) {
    eq(XtreamClient.normalizeBase("host.tv"), "http://host.tv", "bare host");
    eq(XtreamClient.normalizeBase("host.tv:8080/"), "http://host.tv:8080", "port + slash");
    eq(XtreamClient.normalizeBase("HTTP://h:80/player_api.php?username=a&password=b"), "http://h:80", "player_api url pasted");
    eq(XtreamClient.normalizeBase("https://h/get.php?username=a"), "https://h", "get.php pasted");
    eq(XtreamClient.normalizeBase("http://h:8000/c/"), "http://h:8000", "portal /c/");
    eq(XtreamClient.normalizeBase("  "), "", "blank");
    XtreamClient c = new XtreamClient("h:80", " u ", "p@ss word");
    eq(c.liveUrl("123", null), "http://h:80/live/u/p%40ss+word/123.m3u8", "live url (password encoded)");
    eq(c.liveUrl("123", "ts"), "http://h:80/live/u/p%40ss+word/123.ts", "live url ts");
    String pl = "#EXTM3U\n#EXTINF:-1 tvg-id=\"x\" tvg-logo=\"http://l/a.png\" group-title=\"Arabic, Sports\",Commentator, One HD\n#EXTVLCOPT:foo\nhttp://s/a.m3u8\n#EXTINF:-1,Radio 2\nhttp://s/b.aac\nhttp://s/naked.mp3\n";
    List<M3u.Entry> l = M3u.parse(pl);
    eq(l.size(), 3, "entries");
    eq(l.get(0).name, "Commentator, One HD", "comma in title");
    eq(l.get(0).group, "Arabic, Sports", "group with comma in quotes");
    eq(l.get(0).logo, "http://l/a.png", "logo");
    eq(l.get(1).name, "Radio 2", "second name");
    eq(l.get(2).name, "http://s/naked.mp3", "no EXTINF: url as name");
    // delay line: 1 kHz mono-ish test, 10 ms steps
    DelayLine d = new DelayLine(); d.configure(1000, 1, 100);   // 100 frames * 2 bytes = 200 bytes
    eq(d.delayBytes(), 200, "delay bytes");
    byte[] in = new byte[600], out = new byte[600]; for (int i = 0; i < 600; i++) in[i] = (byte) (i % 250 + 1);
    d.process(in, 0, 300, out, 0); d.process(in, 300, 300, out, 300);   // two chunks
    boolean sil = true; for (int i = 0; i < 200; i++) if (out[i] != 0) sil = false;
    eq(sil, true, "first 200 bytes silent");
    boolean same = true; for (int i = 200; i < 600; i++) if (out[i] != in[i - 200]) { same = false; break; }
    eq(same, true, "then input shifted by delay, across chunk edges");
    DelayLine z = new DelayLine(); z.configure(48000, 2, 0); byte[] o2 = new byte[8]; z.process(in, 0, 8, o2, 0);
    eq(java.util.Arrays.equals(o2, java.util.Arrays.copyOf(in, 8)), true, "zero delay is a copy");
    DelayLine big = new DelayLine(); big.configure(48000, 2, 999999); eq(big.delayBytes(), 48000 * 60 * 4, "delay capped at 60 s");
    // changing the delay while sound is held: 100 -> 150 ms puts 50 ms of silence in front of the held sound
    DelayLine r = new DelayLine(); r.configure(1000, 1, 100);
    byte[] a = new byte[200]; for (int i = 0; i < 200; i++) a[i] = (byte) (i % 120 + 1); byte[] o3 = new byte[200]; r.process(a, 0, 200, o3, 0); // ring now holds a[0..200)
    r.setDelayMs(150); eq(r.delayBytes(), 300, "longer: size");
    byte[] z3 = new byte[300], o4 = new byte[300]; r.process(z3, 0, 300, o4, 0);   // push zeros through: the ring comes out in order
    boolean lead = true; for (int i = 0; i < 100; i++) if (o4[i] != 0) lead = false; eq(lead, true, "longer: 50 ms silence first");
    boolean kept = true; for (int i = 0; i < 200; i++) if (o4[100 + i] != a[i]) { kept = false; break; } eq(kept, true, "longer: held sound kept after it");
    DelayLine s2 = new DelayLine(); s2.configure(1000, 1, 100); s2.process(a, 0, 200, o3, 0); s2.setDelayMs(50); eq(s2.delayBytes(), 100, "shorter: size");
    byte[] o5 = new byte[100]; s2.process(new byte[100], 0, 100, o5, 0);
    boolean newest = true; for (int i = 0; i < 100; i++) if (o5[i] != a[100 + i]) { newest = false; break; } eq(newest, true, "shorter: the newest sound is what stays");
    DelayLine f0 = new DelayLine(); f0.configure(1000, 1, 0); f0.setDelayMs(20); eq(f0.delayBytes(), 40, "from none to some");
    System.out.println(fails == 0 ? "ALL OK" : fails + " FAILED");
  }
}
