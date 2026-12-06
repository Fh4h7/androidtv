package app.stremioorigin.tv;

import java.io.*;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.*;

/* An Xtream account served as a Stremio addon on 127.0.0.1 (this device only), so everything the app already does with an
   addon works on it with no change of its own: Live TV (the channel hub, zapping, favourites, the preview, failover to the
   next stream) asks for type "tv"; the IPTV tab, the title page and the stream list ask for "movie" and "series".
     /manifest.json                       the account's categories as catalogs: live (up to MAX_CATS; the rest in one "More"),
                                          then the same for films and for series
     /catalog/tv/xt_<cat>.json            its channels                    (at most MAX_CH: the app keeps no more per catalog)
     /catalog/movie/xtm_<cat>.json        its films, newest first          (xtm_more: the categories past the cap)
     /catalog/series/xts_<cat>.json       its series, newest first          (xts_more likewise)
     /catalog/<type>/<xt_|xtm_|xts_>search/search=<word>.json   the app's search page: titles holding the word (the one that starts with it first)
     /meta/tv/xt:<id>.json                one channel
     /meta/movie/xt:m:<id>.json           one film, with its story, genres, cast and picture
     /meta/series/xt:s:<id>.json          one series, with every episode (season, number, title, picture, date)
     /stream/tv/xt:<id>.json              its addresses: the account's preferred format first, the other as the next try
     /stream/movie/xt:m:<id>.json         the film's address (its own container: mp4, mkv ...)
     /stream/series/xt:s:<id>:<season>:<episode>.json   that episode's address
   The id of a channel is "xt:<number>", of a film "xt:m:<number>", of a series "xt:s:<number>", of an episode the series' and
   ":season:episode" after it (as every addon's series are). A panel with no films or no series (or one that refuses to say)
   simply offers none: the channels never wait on them.
   Pure Java (no Android classes) so it runs on a computer in the tests. Never logs a name, a password or an address. */
final class XtreamAddon {
    static final String ID = "org.iptv.xtream", PREFIX = "xt:", MOVIE_PREFIX = "xt:m:", SERIES_PREFIX = "xt:s:";
    static final int MAX_CATS = 500, MAX_CH = 10000;
    static final long CACHE_MS = 10 * 60 * 1000L;
    private static final int INFO_KEEP = 200;   /* film and series pages kept at most (each is one request to the panel) */

    static final class Cat { final String id, name; Cat(String id, String name) { this.id = id; this.name = name; } }
    static final class Ch { final String id, name, logo, catId; Ch(String id, String name, String logo, String catId) { this.id = id; this.name = name; this.logo = logo; this.catId = catId; } }
    /* a film or a series, as a catalog lists it (only the first few fields) and as its own page tells it (all of them); "" where the panel did not say */
    static final class Vid {
        String id = "", name = "", image = "", catId = "", ext = "", rating = "", year = "", plot = "", genre = "", backdrop = "", cast = "", director = "", runtime = "", trailer = "", released = "";
        long added;   /* unix seconds, 0 unknown */
    }
    static final class Ep { String id = "", ext = "", title = "", plot = "", thumb = "", released = ""; int season, num; long added; }
    static final class Show { Vid info = new Vid(); List<Ep> eps = new ArrayList<>(); }
    /* where the account's data comes from (XtreamClient on the device, a fake in the tests) */
    interface Source {
        List<Cat> categories() throws Exception;
        List<Ch> channels(String categoryId) throws Exception;   /* null: every channel of the account */
        String url(String streamId, String ext);
        String ext();                                            /* the preferred format: "m3u8" or "ts" */
        /* films and series: a source that has none leaves these (the account then offers only its channels) */
        default List<Cat> vodCategories() throws Exception { return new ArrayList<>(); }
        default List<Vid> vodStreams(String categoryId) throws Exception { return new ArrayList<>(); }   /* null: every film of the account */
        default Vid vodInfo(String id) throws Exception { return null; }
        default String movieUrl(String id, String ext) { return ""; }
        default List<Cat> seriesCategories() throws Exception { return new ArrayList<>(); }
        default List<Vid> seriesList(String categoryId) throws Exception { return new ArrayList<>(); }  /* null: every series of the account */
        default Show seriesInfo(String id) throws Exception { return null; }
        default String episodeUrl(String episodeId, String ext) { return ""; }
    }

    private final Source src; private final boolean hideAdult;
    private ServerSocket server; private volatile boolean running;
    private List<Cat> cats; private long catsAt;
    private List<Cat> vodCats, serCats; private long vodCatsAt, serCatsAt;
    private final Map<String, List<Ch>> chCache = new HashMap<>(); private final Map<String, Long> chAt = new HashMap<>();
    private final Map<String, List<Vid>> vCache = new HashMap<>(); private final Map<String, Long> vAt = new HashMap<>();   /* key: "m:<cat>" / "s:<cat>" */
    private final Map<String, Vid> vodInfoCache = new HashMap<>(); private final Map<String, Long> vodInfoAt = new HashMap<>();
    private final Map<String, Show> showCache = new HashMap<>(); private final Map<String, Long> showAt = new HashMap<>();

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
    synchronized void refresh() {
        cats = null; vodCats = null; serCats = null; chCache.clear(); chAt.clear(); vCache.clear(); vAt.clear();
        vodInfoCache.clear(); vodInfoAt.clear(); showCache.clear(); showAt.clear();
    }

    /* ---- data ---- */
    private static final java.util.regex.Pattern ADULT = java.util.regex.Pattern.compile("(?i)\\b(xxx|adult|porn|18\\s*\\+|erotic|sex)\\b");
    private List<Cat> keepable(List<Cat> all) { List<Cat> keep = new ArrayList<>(); for (Cat c : all) if (!(hideAdult && ADULT.matcher(c.name).find())) keep.add(c); return keep; }
    private synchronized List<Cat> cats() throws Exception {
        if (cats != null && System.currentTimeMillis() - catsAt < CACHE_MS) return cats;
        cats = keepable(src.categories()); catsAt = System.currentTimeMillis(); return cats;
    }
    /* films' and series' categories: a panel without them (or an answer that is not one) gives none, never an error for the whole account */
    private synchronized List<Cat> vodCats() {
        if (vodCats != null && System.currentTimeMillis() - vodCatsAt < CACHE_MS) return vodCats;
        try { vodCats = keepable(src.vodCategories()); } catch (Exception e) { vodCats = new ArrayList<>(); }
        vodCatsAt = System.currentTimeMillis(); return vodCats;
    }
    private synchronized List<Cat> serCats() {
        if (serCats != null && System.currentTimeMillis() - serCatsAt < CACHE_MS) return serCats;
        try { serCats = keepable(src.seriesCategories()); } catch (Exception e) { serCats = new ArrayList<>(); }
        serCatsAt = System.currentTimeMillis(); return serCats;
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
    /* films (series = false) or series: a catalog's titles, the newest first. key: the category's id, or "*" for every title */
    private synchronized List<Vid> vids(boolean series, String key, String categoryId) throws Exception {
        String k = (series ? "s:" : "m:") + key; Long at = vAt.get(k); if (at != null && System.currentTimeMillis() - at < CACHE_MS) return vCache.get(k);
        List<Vid> got = series ? src.seriesList(categoryId) : src.vodStreams(categoryId);
        List<Vid> l = new ArrayList<>(got == null ? Collections.<Vid>emptyList() : got);
        Collections.sort(l, new Comparator<Vid>() { public int compare(Vid a, Vid b) { return a.added == b.added ? 0 : a.added > b.added ? -1 : 1; } });   /* (stable: a panel that gives no date keeps its own order) */
        vCache.put(k, l); vAt.put(k, System.currentTimeMillis()); return l;
    }
    private List<Vid> catalogVids(boolean series, String catalogId) throws Exception {
        List<Cat> cs = series ? serCats() : vodCats(); String pre = series ? "xts_" : "xtm_";
        if (catalogId.equals(pre + "more")) {
            Set<String> offered = new HashSet<>(); for (int i = Math.min(MAX_CATS, cs.size()); i < cs.size(); i++) offered.add(cs.get(i).id);
            List<Vid> out = new ArrayList<>(); if (offered.isEmpty()) return out; for (Vid v : vids(series, "*", null)) if (offered.contains(v.catId)) out.add(v); return out; }
        String id = catalogId.startsWith(pre) ? catalogId.substring(pre.length()) : catalogId;
        for (int i = 0; i < Math.min(MAX_CATS, cs.size()); i++) if (cs.get(i).id.equals(id)) return vids(series, id, id);
        return Collections.emptyList();
    }
    private synchronized Vid vodInfo(String id) throws Exception {
        Long at = vodInfoAt.get(id); if (at != null && System.currentTimeMillis() - at < CACHE_MS) return vodInfoCache.get(id);
        Vid v = src.vodInfo(id); if (vodInfoCache.size() >= INFO_KEEP) { vodInfoCache.clear(); vodInfoAt.clear(); }
        if (v != null) { vodInfoCache.put(id, v); vodInfoAt.put(id, System.currentTimeMillis()); } return v;
    }
    private synchronized Show show(String id) throws Exception {
        Long at = showAt.get(id); if (at != null && System.currentTimeMillis() - at < CACHE_MS) return showCache.get(id);
        Show s = src.seriesInfo(id); if (showCache.size() >= INFO_KEEP) { showCache.clear(); showAt.clear(); }
        if (s != null) { showCache.put(id, s); showAt.put(id, System.currentTimeMillis()); } return s;
    }

    /* ---- JSON ---- */
    static String esc(String s) {
        StringBuilder b = new StringBuilder(s == null ? 0 : s.length() + 8);
        if (s != null) for (int i = 0; i < s.length(); i++) { char c = s.charAt(i);
            switch (c) { case '"': b.append("\\\""); break; case '\\': b.append("\\\\"); break; case '\n': b.append("\\n"); break; case '\r': b.append("\\r"); break; case '\t': b.append("\\t"); break;
                default: if (c < 0x20) b.append(String.format("\\u%04x", (int) c)); else b.append(c); } }
        return b.toString();
    }
    private static void kv(StringBuilder b, String k, String v) { b.append(",\"").append(k).append("\":\"").append(esc(v)).append('"'); }
    private static void kvIf(StringBuilder b, String k, String v) { if (v != null && !v.isEmpty()) kv(b, k, v); }
    private static void list(StringBuilder b, String k, String csv, int max) {
        if (csv == null || csv.trim().isEmpty()) return; StringBuilder a = new StringBuilder(); int n = 0;
        for (String p : csv.split("[,/|]")) { p = p.trim(); if (p.isEmpty() || n >= max) continue; a.append(n++ > 0 ? "," : "").append('"').append(esc(p)).append('"'); }
        if (n > 0) b.append(",\"").append(k).append("\":[").append(a).append(']');
    }
    /* "7.5" from whatever the panel keeps in its rating ("0", "", "7.5", "7,5", "8/10" are all met); "" when it is none */
    static String rating(String r) {
        if (r == null) return ""; r = r.trim().replace(',', '.'); int cut = r.indexOf('/'); if (cut >= 0) r = r.substring(0, cut).trim();
        try { double d = Double.parseDouble(r); if (d <= 0 || d > 10) return ""; return String.format(Locale.ROOT, "%.1f", d); } catch (NumberFormatException e) { return ""; }
    }
    /* an ISO date-time ("2020-05-12T00:00:00.000Z") from a day the panel gave ("2020-05-12", "2020-05-12 10:00:00"), else from a unix time, else the fallback */
    static String iso(String day, long unix, String fallback) {
        if (day != null) { java.util.regex.Matcher m = java.util.regex.Pattern.compile("^\\s*(\\d{4})-(\\d{2})-(\\d{2})").matcher(day); if (m.find()) return m.group(1) + "-" + m.group(2) + "-" + m.group(3) + "T00:00:00.000Z"; }
        if (unix > 0) { java.text.SimpleDateFormat f = new java.text.SimpleDateFormat("yyyy-MM-dd'T'00:00:00.000'Z'", Locale.ROOT); f.setTimeZone(TimeZone.getTimeZone("UTC")); return f.format(new Date(unix * 1000L)); }
        return fallback;
    }
    static String year(String s) { if (s == null) return ""; java.util.regex.Matcher m = java.util.regex.Pattern.compile("(19|20)\\d{2}").matcher(s); return m.find() ? m.group() : ""; }
    private static String meta(Ch c, String catName) {
        String logo = c.logo == null ? "" : c.logo;
        return "{\"id\":\"" + PREFIX + esc(c.id) + "\",\"type\":\"tv\",\"name\":\"" + esc(c.name) + "\",\"poster\":\"" + esc(logo) + "\",\"logo\":\"" + esc(logo) + "\",\"posterShape\":\"square\"" + (catName == null ? "" : ",\"genres\":[\"" + esc(catName) + "\"]") + "}";
    }
    /* a film or a series in a catalog: what a poster card needs */
    private static String card(Vid v, boolean series) {
        StringBuilder b = new StringBuilder("{\"id\":\"").append(series ? SERIES_PREFIX : MOVIE_PREFIX).append(esc(v.id)).append("\",\"type\":\"").append(series ? "series" : "movie").append("\"");
        kv(b, "name", v.name); kv(b, "poster", v.image); kv(b, "posterShape", "poster");
        String y = !v.year.isEmpty() ? year(v.year) : year(v.released); kvIf(b, "releaseInfo", y); String r = rating(v.rating); kvIf(b, "imdbRating", r);
        return b.append('}').toString();
    }
    private static String filmMeta(Vid v) {
        StringBuilder b = new StringBuilder("{\"id\":\"").append(MOVIE_PREFIX).append(esc(v.id)).append("\",\"type\":\"movie\"");
        kv(b, "name", v.name); kv(b, "poster", v.image); kv(b, "posterShape", "poster"); kvIf(b, "background", v.backdrop.isEmpty() ? v.image : v.backdrop);
        kvIf(b, "description", v.plot); String y = !v.year.isEmpty() ? year(v.year) : year(v.released); kvIf(b, "releaseInfo", y); kvIf(b, "imdbRating", rating(v.rating)); kvIf(b, "runtime", v.runtime);
        kvIf(b, "released", iso(v.released, 0, "")); list(b, "genres", v.genre, 6); list(b, "cast", v.cast, 12); list(b, "director", v.director, 4);
        if (!v.trailer.isEmpty()) b.append(",\"trailers\":[{\"source\":\"").append(esc(v.trailer)).append("\",\"type\":\"Trailer\"}]");
        return b.append('}').toString();
    }
    private static String seriesMeta(Show s) {
        Vid v = s.info; StringBuilder b = new StringBuilder("{\"id\":\"").append(SERIES_PREFIX).append(esc(v.id)).append("\",\"type\":\"series\"");
        kv(b, "name", v.name); kv(b, "poster", v.image); kv(b, "posterShape", "poster"); kvIf(b, "background", v.backdrop.isEmpty() ? v.image : v.backdrop);
        kvIf(b, "description", v.plot); String y = !v.year.isEmpty() ? year(v.year) : year(v.released); kvIf(b, "releaseInfo", y); kvIf(b, "imdbRating", rating(v.rating)); kvIf(b, "runtime", v.runtime);
        list(b, "genres", v.genre, 6); list(b, "cast", v.cast, 12); list(b, "director", v.director, 4);
        if (!v.trailer.isEmpty()) b.append(",\"trailers\":[{\"source\":\"").append(esc(v.trailer)).append("\",\"type\":\"Trailer\"}]");
        /* every episode: "released" is never left out (the app counts an episode with no date as not yet out) */
        String fallback = iso(v.released, v.added, "2000-01-01T00:00:00.000Z"); b.append(",\"videos\":[");
        for (int i = 0; i < s.eps.size(); i++) { Ep e = s.eps.get(i); if (i > 0) b.append(',');
            b.append("{\"id\":\"").append(SERIES_PREFIX).append(esc(v.id)).append(':').append(e.season).append(':').append(e.num).append("\",\"season\":").append(e.season).append(",\"episode\":").append(e.num);
            kv(b, "title", e.title.isEmpty() ? "Episode " + e.num : e.title); kv(b, "released", iso(e.released, e.added, fallback)); kvIf(b, "thumbnail", e.thumb); kvIf(b, "overview", e.plot); b.append('}'); }
        return b.append(']').append('}').toString();
    }
    String manifest() throws Exception {
        List<Cat> cs = cats(), vc = vodCats(), sc = serCats(); StringBuilder b = new StringBuilder();
        b.append("{\"id\":\"").append(ID).append("\",\"version\":\"1.1.0\",\"name\":\"IPTV\",\"description\":\"Your IPTV subscription (Xtream): live channels, films and series\",\"resources\":[\"catalog\",\"meta\",\"stream\"],\"types\":[\"tv\",\"movie\",\"series\"],\"idPrefixes\":[\"")
         .append(PREFIX).append("\"],\"catalogs\":[");
        int k = 0;
        k = catalogsOf(b, k, cs, "tv", "xt_"); k = catalogsOf(b, k, vc, "movie", "xtm_"); k = catalogsOf(b, k, sc, "series", "xts_");
        /* one search per kind: it needs a word (isRequired), so the app asks it only from its search page, never as a row or a list */
        String[][] se = { { "tv", "xt_search", "IPTV \u00b7 Live TV" }, { "movie", "xtm_search", "IPTV \u00b7 Movies" }, { "series", "xts_search", "IPTV \u00b7 Series" } };
        for (String[] x : se) b.append(k++ > 0 ? "," : "").append("{\"type\":\"").append(x[0]).append("\",\"id\":\"").append(x[1]).append("\",\"name\":\"").append(x[2]).append("\",\"extra\":[{\"name\":\"search\",\"isRequired\":true}]}");
        return b.append("]}").toString();
    }
    private static int catalogsOf(StringBuilder b, int k, List<Cat> cs, String type, String pre) {
        int n = Math.min(MAX_CATS, cs.size());
        for (int i = 0; i < n; i++) b.append(k++ > 0 ? "," : "").append("{\"type\":\"").append(type).append("\",\"id\":\"").append(pre).append(esc(cs.get(i).id)).append("\",\"name\":\"").append(esc(cs.get(i).name)).append("\"}");
        if (cs.size() > n) b.append(k++ > 0 ? "," : "").append("{\"type\":\"").append(type).append("\",\"id\":\"").append(pre).append("more\",\"name\":\"More\"}");
        return k;
    }
    private String catalog(String type, String catalogId) throws Exception {
        StringBuilder b = new StringBuilder("{\"metas\":[");
        if (type.equals("tv")) { List<Ch> l = catalogChannels(catalogId); int n = Math.min(MAX_CH, l.size()); for (int i = 0; i < n; i++) b.append(i > 0 ? "," : "").append(meta(l.get(i), null)); }
        else { boolean series = type.equals("series"); List<Vid> l = catalogVids(series, catalogId); int n = Math.min(MAX_CH, l.size()); for (int i = 0; i < n; i++) b.append(i > 0 ? "," : "").append(card(l.get(i), series)); }
        return b.append("],\"cacheMaxAge\":300}").toString();
    }
    /* 0 the name starts with the word (or a word of it does), 1 it holds it, -1 it does not */
    private static int rank(String name, String needle) {
        String n = name == null ? "" : name.toLowerCase(Locale.ROOT); int at = n.indexOf(needle); if (at < 0) return -1;
        return at == 0 || !Character.isLetterOrDigit(n.charAt(at - 1)) ? 0 : 1;
    }
    private static final int MAX_FOUND = 60;
    /* a search for a word in the channels, the films or the series of the account (the categories it keeps: the adult ones stay out) */
    private String searchCatalog(String type, String query) throws Exception {
        String needle = query == null ? "" : query.trim().toLowerCase(Locale.ROOT); StringBuilder b = new StringBuilder("{\"metas\":[");
        if (!needle.isEmpty()) {
            if (type.equals("tv")) {
                Set<String> ok = new HashSet<>(); for (Cat c : cats()) ok.add(c.id); List<Ch> a = new ArrayList<>(), z = new ArrayList<>();
                for (Ch c : chans("*", null)) { if (!ok.contains(c.catId)) continue; int r = rank(c.name, needle); if (r == 0) a.add(c); else if (r == 1) z.add(c); }
                a.addAll(z); for (int i = 0; i < Math.min(MAX_FOUND, a.size()); i++) b.append(i > 0 ? "," : "").append(meta(a.get(i), null));
            } else {
                boolean series = type.equals("series"); Set<String> ok = new HashSet<>(); for (Cat c : series ? serCats() : vodCats()) ok.add(c.id); List<Vid> a = new ArrayList<>(), z = new ArrayList<>();
                for (Vid v : vids(series, "*", null)) { if (!ok.contains(v.catId)) continue; int r = rank(v.name, needle); if (r == 0) a.add(v); else if (r == 1) z.add(v); }
                a.addAll(z); for (int i = 0; i < Math.min(MAX_FOUND, a.size()); i++) b.append(i > 0 ? "," : "").append(card(a.get(i), series));
            }
        }
        return b.append("],\"cacheMaxAge\":60}").toString();
    }
    private String stream(String id) {
        String first = src.ext(), second = first.equals("ts") ? "m3u8" : "ts";
        return "{\"streams\":[{\"url\":\"" + esc(src.url(id, first)) + "\",\"name\":\"IPTV\"},{\"url\":\"" + esc(src.url(id, second)) + "\",\"name\":\"IPTV (" + second + ")\"}]}";
    }
    private static String oneStream(String url, String ext) {
        if (url == null || url.isEmpty()) return "{\"streams\":[]}";
        return "{\"streams\":[{\"url\":\"" + esc(url) + "\",\"name\":\"IPTV\",\"title\":\"" + esc(ext == null || ext.isEmpty() ? "" : ext.toUpperCase(Locale.ROOT)) + "\"}]}";
    }
    private String filmStream(String id) throws Exception {
        Vid v = null; try { v = vodInfo(id); } catch (Exception e) { }   /* (its container; mp4 when the panel will not say) */
        String ext = v != null && !v.ext.isEmpty() ? v.ext : "mp4"; return oneStream(src.movieUrl(id, ext), ext);
    }
    /* "xt:s:<series>:<season>:<episode>" (the part after the prefix): that episode's address */
    private String episodeStream(String rest) throws Exception {
        String[] p = rest.split(":"); if (p.length < 3) return "{\"streams\":[]}";
        int season, num; try { season = Integer.parseInt(p[p.length - 2]); num = Integer.parseInt(p[p.length - 1]); } catch (NumberFormatException e) { return "{\"streams\":[]}"; }
        StringBuilder sid = new StringBuilder(); for (int i = 0; i < p.length - 2; i++) sid.append(i > 0 ? ":" : "").append(p[i]);
        Show s = show(sid.toString()); if (s == null) return "{\"streams\":[]}";
        for (Ep e : s.eps) if (e.season == season && e.num == num) return oneStream(src.episodeUrl(e.id, e.ext.isEmpty() ? "mp4" : e.ext), e.ext.isEmpty() ? "mp4" : e.ext);
        return "{\"streams\":[]}";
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
    String route(String path) throws Exception { android.util.Log.d("XTREAM", "route " + path);
        if (path.equals("/manifest.json")) return manifest();
        String[] seg = path.split("/"); if (seg.length < 4 || !seg[0].isEmpty()) return null;   /* "", resource, type, id[, extra].json */
        String type = seg[2]; if (!type.equals("tv") && !type.equals("movie") && !type.equals("series")) return null;
        String id = dec(seg[3]); if (id.endsWith(".json")) id = id.substring(0, id.length() - 5);
        switch (seg[1]) {
            case "catalog": {
                if (id.endsWith("_search")) { String q = ""; if (seg.length > 4) { String e = dec(seg[4]); if (e.endsWith(".json")) e = e.substring(0, e.length() - 5); for (String part : e.split("&")) if (part.startsWith("search=")) q = part.substring(7); }
                    return searchCatalog(type, q); }
                return catalog(type, id); }
            case "stream":
                if (type.equals("movie")) return id.startsWith(MOVIE_PREFIX) ? filmStream(id.substring(MOVIE_PREFIX.length())) : null;
                if (type.equals("series")) return id.startsWith(SERIES_PREFIX) ? episodeStream(id.substring(SERIES_PREFIX.length())) : null;
                return id.startsWith(PREFIX) ? stream(id.substring(PREFIX.length())) : null;
            case "meta": {
                if (type.equals("movie")) { if (!id.startsWith(MOVIE_PREFIX)) return null; Vid v = vodInfo(id.substring(MOVIE_PREFIX.length())); return v == null ? null : "{\"meta\":" + filmMeta(v) + "}"; }
                if (type.equals("series")) { if (!id.startsWith(SERIES_PREFIX)) return null; Show s = show(id.substring(SERIES_PREFIX.length())); return s == null ? null : "{\"meta\":" + seriesMeta(s) + "}"; }
                if (!id.startsWith(PREFIX)) return null; String sid = id.substring(PREFIX.length());
                for (Ch c : chans("*", null)) if (c.id.equals(sid)) return "{\"meta\":" + meta(c, null) + "}"; return null; }
            default: return null;
        }
    }
    private static String dec(String s) { try { return URLDecoder.decode(s.replace("+", "%2B"), "UTF-8"); } catch (Exception e) { return s; } }
}
