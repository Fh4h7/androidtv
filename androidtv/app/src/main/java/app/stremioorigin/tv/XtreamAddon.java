package app.stremioorigin.tv;

import java.io.*;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.*;

/* An Xtream account served as a Stremio addon on 127.0.0.1 (this device only), so Live TV (the channel hub, zapping,
   favourites, the preview, failover to the next stream) works on it with no change of its own: it asks an addon of type
   "tv" for catalogs and streams, and that is what this answers.
     /manifest.json                  the account's categories as catalogs (up to MAX_CATS; the rest in one "More")
     /catalog/tv/<catalog>.json      its channels (at most MAX_CH: the app keeps no more per catalog)
     /meta/tv/xt:<id>.json           one channel
     /stream/tv/xt:<id>.json         its addresses: the account's preferred format first, the other as the next try
   Pure Java (no Android classes) so it runs on a computer in the tests. Never logs a name, a password or an address. */
final class XtreamAddon {
    static final String ID = "org.iptv.xtream", PREFIX = "xt:";
    static final int MAX_CATS = 60, MAX_CH = 1000;
    static final long CACHE_MS = 10 * 60 * 1000L;

    static final class Cat { final String id, name; Cat(String id, String name) { this.id = id; this.name = name; } }
    static final class Ch { final String id, name, logo, catId; Ch(String id, String name, String logo, String catId) { this.id = id; this.name = name; this.logo = logo; this.catId = catId; } }
    /* where the account's data comes from (XtreamClient on the device, a fake in the tests) */
    interface Source {
        List<Cat> categories() throws Exception;
        List<Ch> channels(String categoryId) throws Exception;   /* null: every channel of the account */
        String url(String streamId, String ext);
        String ext();                                            /* the preferred format: "m3u8" or "ts" */
    }

    private final Source src; private final boolean hideAdult;
    private ServerSocket server; private volatile boolean running;
    private List<Cat> cats; private long catsAt;
    private final Map<String, List<Ch>> chCache = new HashMap<>(); private final Map<String, Long> chAt = new HashMap<>();

    XtreamAddon(Source src, boolean hideAdult) { this.src = src; this.hideAdult = hideAdult; }

    /* starts listening: the preferred port when it is free (the address then stays the same between runs), else any; the port, 0 on failure */
    synchronized int start(int preferred) {
        if (running) return server.getLocalPort();
        try { try { server = new ServerSocket(preferred, 16, InetAddress.getByName("127.0.0.1")); } catch (IOException busy) { server = new ServerSocket(0, 16, InetAddress.getByName("127.0.0.1")); } }
        catch (IOException e) { return 0; }
        running = true;
        Thread t = new Thread(() -> { while (running) { try { final Socket s = server.accept(); Thread w = new Thread(() -> serve(s), "xtream-conn"); w.setDaemon(true); w.start(); } catch (IOException e) { if (!running) break; } } }, "xtream-accept");
        t.setDaemon(true); t.start();
        return server.getLocalPort();
    }
    synchronized void stop() { running = false; try { if (server != null) server.close(); } catch (IOException e) { } server = null; }
    int port() { return running && server != null ? server.getLocalPort() : 0; }
    synchronized void refresh() { cats = null; chCache.clear(); chAt.clear(); }

    /* ---- data ---- */
    private static final java.util.regex.Pattern ADULT = java.util.regex.Pattern.compile("(?i)\\b(xxx|adult|porn|18\\s*\\+|erotic|sex)\\b");
    private synchronized List<Cat> cats() throws Exception {
        if (cats != null && System.currentTimeMillis() - catsAt < CACHE_MS) return cats;
        List<Cat> all = src.categories(), keep = new ArrayList<>();
        for (Cat c : all) if (!(hideAdult && ADULT.matcher(c.name).find())) keep.add(c);
        cats = keep; catsAt = System.currentTimeMillis(); return cats;
    }
    private synchronized List<Ch> chans(String key, String categoryId) throws Exception {
        Long at = chAt.get(key); if (at != null && System.currentTimeMillis() - at < CACHE_MS) return chCache.get(key);
        List<Ch> l = src.channels(categoryId); chCache.put(key, l); chAt.put(key, System.currentTimeMillis()); return l;
    }
    private List<Ch> catalogChannels(String catalogId) throws Exception {
        List<Cat> cs = cats();
        if (catalogId.equals("xt_more")) {   /* the categories past the cap: every channel of the account not in the first ones */
            Set<String> shown = new HashSet<>(); for (int i = 0; i < Math.min(MAX_CATS, cs.size()); i++) shown.add(cs.get(i).id);
            Set<String> offered = new HashSet<>(); for (int i = Math.min(MAX_CATS, cs.size()); i < cs.size(); i++) offered.add(cs.get(i).id);
            List<Ch> out = new ArrayList<>(); for (Ch c : chans("*", null)) if (offered.contains(c.catId)) out.add(c); return out; }
        String id = catalogId.startsWith("xt_") ? catalogId.substring(3) : catalogId;
        for (int i = 0; i < Math.min(MAX_CATS, cs.size()); i++) if (cs.get(i).id.equals(id)) return chans(id, id);
        return Collections.emptyList();
    }

    /* ---- JSON ---- */
    static String esc(String s) {
        StringBuilder b = new StringBuilder(s == null ? 0 : s.length() + 8);
        if (s != null) for (int i = 0; i < s.length(); i++) { char c = s.charAt(i);
            switch (c) { case '"': b.append("\\\""); break; case '\\': b.append("\\\\"); break; case '\n': b.append("\\n"); break; case '\r': b.append("\\r"); break; case '\t': b.append("\\t"); break;
                default: if (c < 0x20) b.append(String.format("\\u%04x", (int) c)); else b.append(c); } }
        return b.toString();
    }
    private static String meta(Ch c, String catName) {
        String logo = c.logo == null ? "" : c.logo;
        return "{\"id\":\"" + PREFIX + esc(c.id) + "\",\"type\":\"tv\",\"name\":\"" + esc(c.name) + "\",\"poster\":\"" + esc(logo) + "\",\"logo\":\"" + esc(logo) + "\",\"posterShape\":\"square\"" + (catName == null ? "" : ",\"genres\":[\"" + esc(catName) + "\"]") + "}";
    }
    String manifest() throws Exception {
        List<Cat> cs = cats(); StringBuilder b = new StringBuilder();
        b.append("{\"id\":\"").append(ID).append("\",\"version\":\"1.0.0\",\"name\":\"IPTV\",\"description\":\"Your IPTV subscription (Xtream)\",\"resources\":[\"catalog\",\"meta\",\"stream\"],\"types\":[\"tv\"],\"idPrefixes\":[\"")
         .append(PREFIX).append("\"],\"catalogs\":[");
        int n = Math.min(MAX_CATS, cs.size());
        for (int i = 0; i < n; i++) b.append(i > 0 ? "," : "").append("{\"type\":\"tv\",\"id\":\"xt_").append(esc(cs.get(i).id)).append("\",\"name\":\"").append(esc(cs.get(i).name)).append("\"}");
        if (cs.size() > n) b.append(n > 0 ? "," : "").append("{\"type\":\"tv\",\"id\":\"xt_more\",\"name\":\"More\"}");
        return b.append("]}").toString();
    }
    private String catalog(String catalogId) throws Exception {
        List<Ch> l = catalogChannels(catalogId); StringBuilder b = new StringBuilder("{\"metas\":["); int n = Math.min(MAX_CH, l.size());
        for (int i = 0; i < n; i++) b.append(i > 0 ? "," : "").append(meta(l.get(i), null));
        return b.append("],\"cacheMaxAge\":300}").toString();
    }
    private String stream(String id) {
        String first = src.ext(), second = first.equals("ts") ? "m3u8" : "ts";
        return "{\"streams\":[{\"url\":\"" + esc(src.url(id, first)) + "\",\"name\":\"IPTV\"},{\"url\":\"" + esc(src.url(id, second)) + "\",\"name\":\"IPTV (" + second + ")\"}]}";
    }

    /* ---- HTTP ---- */
    private void serve(Socket s) {
        try { s.setSoTimeout(15000);
            BufferedReader in = new BufferedReader(new InputStreamReader(s.getInputStream(), StandardCharsets.ISO_8859_1));
            String req = in.readLine(); if (req == null) return; for (String h; (h = in.readLine()) != null && !h.isEmpty(); ) { }
            String[] p = req.split(" "); String path = p.length > 1 ? p[1] : "/"; int q = path.indexOf('?'); if (q >= 0) path = path.substring(0, q);
            int code = 200; String body;
            try { body = route(path); if (body == null) { code = 404; body = "{\"err\":\"not found\"}"; } }
            catch (Exception e) { code = 502; body = "{\"err\":\"the server did not answer\"}"; }
            byte[] bb = body.getBytes(StandardCharsets.UTF_8); OutputStream out = s.getOutputStream();
            out.write(("HTTP/1.1 " + code + (code == 200 ? " OK" : " Error") + "\r\nContent-Type: application/json; charset=utf-8\r\nAccess-Control-Allow-Origin: *\r\nContent-Length: " + bb.length + "\r\nConnection: close\r\n\r\n").getBytes(StandardCharsets.ISO_8859_1));
            out.write(bb); out.flush();
        } catch (IOException e) { } finally { try { s.close(); } catch (IOException e) { } }
    }
    String route(String path) throws Exception {
        if (path.equals("/manifest.json")) return manifest();
        String[] seg = path.split("/"); if (seg.length < 4 || !seg[0].isEmpty()) return null;   /* "", resource, type, id[, extra].json */
        if (!seg[2].equals("tv")) return null;
        String id = dec(seg[3]); if (id.endsWith(".json")) id = id.substring(0, id.length() - 5);
        switch (seg[1]) {
            case "catalog": return catalog(id);
            case "stream": return id.startsWith(PREFIX) ? stream(id.substring(PREFIX.length())) : null;
            case "meta": { if (!id.startsWith(PREFIX)) return null; String sid = id.substring(PREFIX.length());
                for (Ch c : chans("*", null)) if (c.id.equals(sid)) return "{\"meta\":" + meta(c, null) + "}"; return null; }
            default: return null;
        }
    }
    private static String dec(String s) { try { return URLDecoder.decode(s.replace("+", "%2B"), "UTF-8"); } catch (Exception e) { return s; } }
}
