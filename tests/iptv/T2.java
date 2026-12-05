package app.stremioorigin.tv;
import java.io.*; import java.net.*; import java.util.*;
public class T2 {
  static int fails = 0;
  static void eq(Object a, Object b, String w) { if (!Objects.equals(a, b)) { fails++; System.out.println("FAIL " + w + ": got <" + a + "> want <" + b + ">"); } else System.out.println("ok   " + w); }
  static void yes(boolean c, String w) { eq(c, true, w); }
  static String get(int port, String path) throws Exception { HttpURLConnection c = (HttpURLConnection) new URL("http://127.0.0.1:" + port + path).openConnection(); int code = c.getResponseCode(); InputStream in = code < 400 ? c.getInputStream() : c.getErrorStream(); String b = new String(in.readAllBytes(), "UTF-8"); return code + " " + b; }
  public static void main(String[] a) throws Exception {
    final int[] calls = { 0 };
    XtreamAddon.Source fake = new XtreamAddon.Source() {
      public List<XtreamAddon.Cat> categories() { calls[0]++; List<XtreamAddon.Cat> l = new ArrayList<>(); for (int i = 1; i <= 64; i++) l.add(new XtreamAddon.Cat("" + i, i == 3 ? "ADULT XXX" : "Cat \"" + i + "\"")); return l; }
      public List<XtreamAddon.Ch> channels(String cat) { List<XtreamAddon.Ch> l = new ArrayList<>(); for (int c = 1; c <= 64; c++) { if (cat != null && !cat.equals("" + c)) continue; l.add(new XtreamAddon.Ch("" + (c * 100), "Ch \u0642\u0646\u0627\u0629 " + c, "http://l/" + c + ".png", "" + c)); } return l; }
      public String url(String id, String ext) { return "http://h:80/live/u/p/" + id + "." + ext; }
      public String ext() { return "m3u8"; }
    };
    XtreamAddon ad = new XtreamAddon(fake, true); int port = ad.start(0); yes(port > 0, "listening on loopback");
    String m = get(port, "/manifest.json"); yes(m.startsWith("200 "), "manifest 200");
    yes(m.contains("\"id\":\"org.iptv.xtream\"") && m.contains("\"idPrefixes\":[\"xt:\"]") && m.contains("\"types\":[\"tv\"]"), "manifest identity, tv type, id prefix");
    yes(!m.contains("ADULT"), "adult category hidden");
    yes(m.contains("\"id\":\"xt_more\""), "More catalog because 63 categories exceed the cap of 60");
    int nCat = m.split("\"id\":\"xt_", -1).length - 1; eq(nCat, 61, "60 categories + More");
    yes(m.contains("Cat \\\"1\\\""), "quotes escaped in names");
    String c1 = get(port, "/catalog/tv/xt_1.json"); yes(c1.startsWith("200 ") && c1.contains("\"id\":\"xt:100\"") && c1.contains("\u0642\u0646\u0627\u0629") && c1.contains("\"type\":\"tv\""), "catalog 1 channel with Arabic name");
    String c2 = get(port, "/catalog/tv/xt_2/skip%3D0.json"); yes(c2.contains("xt:200"), "catalog with an extra segment");
    String more = get(port, "/catalog/tv/xt_more.json"); yes(more.contains("xt:6300") && !more.contains("xt:100\""), "More holds only the categories past the cap (63, 64 minus the hidden one)");
    String st = get(port, "/stream/tv/xt%3A123.json"); yes(st.contains("http://h:80/live/u/p/123.m3u8") && st.contains("123.ts"), "stream: preferred format then the fallback");
    eq(st.indexOf("m3u8") < st.indexOf(".ts"), true, "m3u8 listed first");
    String me = get(port, "/meta/tv/xt%3A200.json"); yes(me.contains("\"meta\":{") && me.contains("xt:200"), "meta");
    yes(get(port, "/stream/tv/other.json").startsWith("404"), "unknown id: 404");
    yes(get(port, "/catalog/movie/x.json").startsWith("404"), "other type: 404");
    int before = calls[0]; get(port, "/manifest.json"); get(port, "/manifest.json"); eq(calls[0], before, "categories cached (no new fetch)");
    ad.refresh(); get(port, "/manifest.json"); eq(calls[0], before + 1, "refresh asks again");
    ad.stop(); yes(ad.port() == 0, "stopped");
    System.out.println(fails == 0 ? "ALL OK" : fails + " FAILED");
  }
}
