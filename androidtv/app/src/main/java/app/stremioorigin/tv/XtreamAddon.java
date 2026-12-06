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
    static final int MAX_CATS = 500, MAX_CH = 100000;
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
    private ServerSocket server; private volatile boolean running; private java.util.concurrent.ThreadPoolExecutor pool;
    private List<Cat> cats; private long catsAt;
    private List<Cat> vodCats, serCats; private long vodCatsAt, serCatsAt;
    /* each kind's categories as the panel lists them (Raw) and the ones kept once the adult ones are out (Kept): a title whose category is in neither is "loose" and goes to "More" */
    private volatile Set<String> liveRaw, liveKept, vodRaw, vodKept, serRaw, serKept;
    private final Map<String, List<Ch>> chCache = new HashMap<>(); private final Map<String, Long> chAt = new HashMap<>();   /* only for a panel that will not give its whole list at once */
    private final Map<String, List<Vid>> vCache = new HashMap<>(); private final Map<String, Long> vAt = new HashMap<>();   /* key: "m:<cat>" / "s:<cat>" (same) */
    private final Map<String, Vid> vodInfoCache = new HashMap<>(); private final Map<String, Long> vodInfoAt = new HashMap<>();
    private final Map<String, Show> showCache = new HashMap<>(); private final Map<String, Long> showAt = new HashMap<>();

    /* The whole list of a kind, asked of the panel ONCE (a panel answers "every channel" in one go and refuses hundreds of small
       questions), then split by category here. Each kind has its own lock, so a slow list never holds up the others or the manifest. */
    private static final class Snap<T> { final List<T> all; final Map<String, List<T>> by; Snap(List<T> all, Map<String, List<T>> by) { this.all = all; this.by = by; } }
    private static final class Bulk<T> { volatile Snap<T> snap; volatile long at; final Object lock = new Object(); void reset() { snap = null; at = 0; } }
    private interface Fetch<T> { List<T> get() throws Exception; }
    private interface CatOf<T> { String of(T t); }
    private final Bulk<Ch> liveB = new Bulk<Ch>(); private final Bulk<Vid> vodB = new Bulk<Vid>(), serB = new Bulk<Vid>();
    private static final Comparator<Vid> NEWEST = new Comparator<Vid>() { public int compare(Vid a, Vid b) { return a.added == b.added ? 0 : a.added > b.added ? -1 : 1; } };   /* (stable: a panel that gives no date keeps its own order) */
    private <T> Snap<T> bulk(Bulk<T> b, Fetch<T> f, CatOf<T> k, Comparator<T> sort) throws Exception {
        Snap<T> sn = b.snap; if (sn != null && System.currentTimeMillis() - b.at < CACHE_MS) return sn;
        synchronized (b.lock) {
            sn = b.snap; if (sn != null && System.currentTimeMillis() - b.at < CACHE_MS) return sn;
            List<T> got = f.get(); List<T> l = new ArrayList<T>(got == null ? Collections.<T>emptyList() : got); if (sort != null) Collections.sort(l, sort);
            Map<String, List<T>> m = new HashMap<String, List<T>>();
            for (T t : l) { String c = k.of(t); if (c == null) c = ""; List<T> x = m.get(c); if (x == null) { x = new ArrayList<T>(); m.put(c, x); } x.add(t); }
            sn = new Snap<T>(l, m); b.snap = sn; b.at = System.currentTimeMillis(); return sn;
        }
    }
    private Snap<Ch> liveAll() throws Exception {
        return bulk(liveB, new Fetch<Ch>() { public List<Ch> get() throws Exception { return src.channels(null); } }, new CatOf<Ch>() { public String of(Ch c) { return c.catId; } }, null);
    }
    private Snap<Vid> vidAll(final boolean series) throws Exception {
        return bulk(series ? serB : vodB, new Fetch<Vid>() { public List<Vid> get() throws Exception { return series ? src.seriesList(null) : src.vodStreams(null); } }, new CatOf<Vid>() { public String of(Vid v) { return v.catId; } }, NEWEST);
    }

    XtreamAddon(Source src, boolean hideAdult) { this.src = src; this.hideAdult = hideAdult; }

    /* starts listening: the preferred port when it is free (the address then stays the same between runs), else any; the port, 0 on failure */
    synchronized int start(int preferred) {
        if (running) return server.getLocalPort();
        try { try { server = new ServerSocket(preferred, 64, InetAddress.getByName("127.0.0.1")); } catch (IOException busy) { server = new ServerSocket(0, 64, InetAddress.getByName("127.0.0.1")); } }
        catch (IOException e) { return 0; }
        running = true;
        /* a fixed few workers (the app asks for hundreds of categories at once: a thread each would be hundreds of threads) */
        pool = new java.util.concurrent.ThreadPoolExecutor(24, 24, 30, java.util.concurrent.TimeUnit.SECONDS, new java.util.concurrent.LinkedBlockingQueue<Runnable>(), new java.util.concurrent.ThreadFactory() {
            public Thread newThread(Runnable r) { Thread w = new Thread(r, "xtream-conn"); w.setDaemon(true); return w; } });
        pool.allowCoreThreadTimeOut(true);
        final ServerSocket ss = server; final java.util.concurrent.ThreadPoolExecutor pl = pool;
        Thread t = new Thread(() -> { while (running) { try { final Socket s = ss.accept(); pl.execute(() -> serve(s)); } catch (IOException e) { if (!running) break; } catch (java.util.concurrent.RejectedExecutionException e) { break; } } }, "xtream-accept");
        t.setDaemon(true); t.start();
        warm();
        return server.getLocalPort();
    }
    synchronized void stop() { running = false; try { if (server != null) server.close(); } catch (IOException e) { } server = null; if (pool != null) pool.shutdownNow(); pool = null; }
    int port() { return running && server != null ? server.getLocalPort() : 0; }
    synchronized void refresh() {
        cats = null; vodCats = null; serCats = null; chCache.clear(); chAt.clear(); vCache.clear(); vAt.clear();
        vodInfoCache.clear(); vodInfoAt.clear(); showCache.clear(); showAt.clear(); liveB.reset(); vodB.reset(); serB.reset();
        warm();
    }
    /* the three whole lists fetched in the background right away (live first), so the first screens find them ready and counts() can say what the account holds */
    private volatile int warmGen;
    private void warm() {
        final int gen = ++warmGen;
        Thread t = new Thread(() -> {
            try { cats(); liveAll(); } catch (Exception e) { }
            /* IPTV-only fork: films and series are never fetched */
        }, "xtream-warm");
        t.setDaemon(true); t.start();
    }

    /* what the account holds, for the IPTV settings: "live \t films \t series \t liveAll \t filmsAll \t seriesAll". The first three are what the app offers
       (the adult categories out when they are hidden), the last three what the panel has; -1: not read yet (the lists are fetched in the background) */
    String counts() {
        int[] l = countOf(liveB.snap == null ? null : liveB.snap.all, liveKept, liveRaw), v = countOf(vodB.snap == null ? null : vodB.snap.all, vodKept, vodRaw), e = countOf(serB.snap == null ? null : serB.snap.all, serKept, serRaw);
        return l[0] + "\t" + v[0] + "\t" + e[0] + "\t" + l[1] + "\t" + v[1] + "\t" + e[1];
    }
    private int[] countOf(List<?> all, Set<String> kept, Set<String> raw) {
        if (all == null) return new int[] { -1, -1 }; if (kept == null || raw == null) return new int[] { -1, all.size() };
        int n = 0; for (Object o : all) if (shown(catOf(o), kept, raw)) n++; return new int[] { n, all.size() };
    }
    private static String catOf(Object o) { return o instanceof Ch ? ((Ch) o).catId : o instanceof Vid ? ((Vid) o).catId : ""; }
    /* a title is offered when its category is kept, or when the panel does not list its category at all ("loose": it would otherwise be nowhere) */
    private static boolean shown(String cat, Set<String> kept, Set<String> raw) { if (cat == null) cat = ""; return kept.contains(cat) || !raw.contains(cat); }

    /* ---- data ---- */
    private static final java.util.regex.Pattern ADULT = java.util.regex.Pattern.compile("(?i)\\b(xxx|adult|porn|18\\s*\\+|erotic|sex)\\b");
    private List<Cat> keepable(List<Cat> all) { List<Cat> keep = new ArrayList<>(); for (Cat c : all) if (!(hideAdult && ADULT.matcher(c.name).find())) keep.add(c); return keep; }
    private static Set<String> ids(List<Cat> l) { Set<String> s = new HashSet<>(); for (Cat c : l) s.add(c.id == null ? "" : c.id); return s; }
    private synchronized List<Cat> cats() throws Exception {
        if (cats != null && System.currentTimeMillis() - catsAt < CACHE_MS) return cats;
        List<Cat> raw = src.categories(); List<Cat> keep = keepable(raw); liveRaw = ids(raw); liveKept = ids(keep);
        cats = keep; catsAt = System.currentTimeMillis(); return cats;
    }
    /* films' and series' categories: a panel without them (or an answer that is not one) gives none, never an error for the whole account;
       an answer that failed is asked again in 20 s, not kept for the whole cache time */
    private synchronized List<Cat> vodCats() {
        if (vodCats != null && System.currentTimeMillis() - vodCatsAt < CACHE_MS) return vodCats;
        try { List<Cat> raw = src.vodCategories(); List<Cat> keep = keepable(raw); vodRaw = ids(raw); vodKept = ids(keep); vodCats = keep; vodCatsAt = System.currentTimeMillis(); }
        catch (Exception e) { vodCats = new ArrayList<>(); vodCatsAt = System.currentTimeMillis() - CACHE_MS + 20000; }
        return vodCats;
    }
    private synchronized List<Cat> serCats() {
        if (serCats != null && System.currentTimeMillis() - serCatsAt < CACHE_MS) return serCats;
        try { List<Cat> raw = src.seriesCategories(); List<Cat> keep = keepable(raw); serRaw = ids(raw); serKept = ids(keep); serCats = keep; serCatsAt = System.currentTimeMillis(); }
        catch (Exception e) { serCats = new ArrayList<>(); serCatsAt = System.currentTimeMillis() - CACHE_MS + 20000; }
        return serCats;
    }
    /* a catalog's channels: split from the whole list; only a panel that gives no whole list is asked category by category */
    private synchronized List<Ch> chansOne(String categoryId) throws Exception {
        Long at = chAt.get(categoryId); if (at != null && System.currentTimeMillis() - at < CACHE_MS) return chCache.get(categoryId);
        List<Ch> l = src.channels(categoryId); chCache.put(categoryId, l); chAt.put(categoryId, System.currentTimeMillis()); return l;
    }
    private List<Ch> catalogChannels(String catalogId) throws Exception {
        List<Cat> cs = cats(); Snap<Ch> sn = liveAll(); int cap = Math.min(MAX_CATS, cs.size());
        if (catalogId.equals("xt_more")) {   /* the categories past the cap, and the channels whose category the panel does not list */
            Set<String> offered = new HashSet<>(); for (int i = cap; i < cs.size(); i++) offered.add(cs.get(i).id); Set<String> raw = liveRaw == null ? new HashSet<String>() : liveRaw;
            List<Ch> out = new ArrayList<>(); for (Ch c : sn.all) if (offered.contains(c.catId) || !raw.contains(c.catId == null ? "" : c.catId)) out.add(c); return out; }
        String id = catalogId.startsWith("xt_") ? catalogId.substring(3) : catalogId;
        for (int i = 0; i < cap; i++) if (cs.get(i).id.equals(id)) { if (sn.all.isEmpty()) return chansOne(id); List<Ch> l = sn.by.get(id); return l == null ? Collections.<Ch>emptyList() : l; }
        return Collections.emptyList();
    }
    private synchronized List<Vid> vidsOne(boolean series, String categoryId) throws Exception {
        String k = (series ? "s:" : "m:") + categoryId; Long at = vAt.get(k); if (at != null && System.currentTimeMillis() - at < CACHE_MS) return vCache.get(k);
        List<Vid> got = series ? src.seriesList(categoryId) : src.vodStreams(categoryId); List<Vid> l = new ArrayList<>(got == null ? Collections.<Vid>emptyList() : got); Collections.sort(l, NEWEST);
        vCache.put(k, l); vAt.put(k, System.currentTimeMillis()); return l;
    }
    private List<Vid> catalogVids(boolean series, String catalogId) throws Exception {
        List<Cat> cs = series ? serCats() : vodCats(); String pre = series ? "xts_" : "xtm_"; int cap = Math.min(MAX_CATS, cs.size()); Set<String> raw = series ? serRaw : vodRaw;
        if (cs.isEmpty() && (raw == null || raw.isEmpty()) && !catalogId.equals(pre + "more")) return Collections.emptyList();
        Snap<Vid> sn = vidAll(series);
        if (catalogId.equals(pre + "more")) {
            Set<String> offered = new HashSet<>(); for (int i = cap; i < cs.size(); i++) offered.add(cs.get(i).id); if (raw == null) raw = new HashSet<String>();
            List<Vid> out = new ArrayList<>(); for (Vid v : sn.all) if (offered.contains(v.catId) || !raw.contains(v.catId == null ? "" : v.catId)) out.add(v); return out; }
        String id = catalogId.startsWith(pre) ? catalogId.substring(pre.length()) : catalogId;
        for (int i = 0; i < cap; i++) if (cs.get(i).id.equals(id)) { if (sn.all.isEmpty()) return vidsOne(series, id); List<Vid> l = sn.by.get(id); return l == null ? Collections.<Vid>emptyList() : l; }
        return Collections.emptyList();
    }
    /* are there titles whose category the panel does not list (the manifest then offers "More" for them)? Answered from what is already read: it never waits */
    private boolean loose(Bulk<?> b, Set<String> raw) {
        Snap<?> sn = b.snap; if (sn == null || raw == null) return false; for (Object o : sn.all) { String c = catOf(o); if (!raw.contains(c == null ? "" : c)) return true; } return false;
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
        List<Cat> cs = cats(); StringBuilder b = new StringBuilder();
        b.append("{\"id\":\"").append(ID).append("\",\"version\":\"1.1.0\",\"name\":\"IPTV\",\"description\":\"Your IPTV subscription (Xtream): live channels\",\"resources\":[\"catalog\",\"meta\",\"stream\"],\"types\":[\"tv\"],\"idPrefixes\":[\"")
         .append(PREFIX).append("\"],\"catalogs\":[");
        int k = 0;
        k = catalogsOf(b, k, cs, "tv", "xt_", loose(liveB, liveRaw));
        /* one search per kind: it needs a word (isRequired), so the app asks it only from its search page, never as a row or a list */
        String[][] se = { { "tv", "xt_search", "IPTV \u00b7 Live TV" } };
        for (String[] x : se) b.append(k++ > 0 ? "," : "").append("{\"type\":\"").append(x[0]).append("\",\"id\":\"").append(x[1]).append("\",\"name\":\"").append(x[2]).append("\",\"extra\":[{\"name\":\"search\",\"isRequired\":true}]}");
        return b.append("]}").toString();
    }
    private static int catalogsOf(StringBuilder b, int k, List<Cat> cs, String type, String pre, boolean loose) {
        int n = Math.min(MAX_CATS, cs.size());
        for (int i = 0; i < n; i++) b.append(k++ > 0 ? "," : "").append("{\"type\":\"").append(type).append("\",\"id\":\"").append(pre).append(esc(cs.get(i).id)).append("\",\"name\":\"").append(esc(cs.get(i).name)).append("\"}");
        if (cs.size() > n || loose) b.append(k++ > 0 ? "," : "").append("{\"type\":\"").append(type).append("\",\"id\":\"").append(pre).append("more\",\"name\":\"More\"}");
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
        String n = name == null ? "" : name.toLowerCase(Locale.ROOT); int at = n.indexOf(needle);
        if (at < 0) {   /* several words: the name must hold every one of them, in any order (the first word decides how high it ranks) */
            String[] w = needle.split("\\s+"); if (w.length < 2) return -1; int first = -1;
            for (String x : w) { if (x.isEmpty()) continue; int i = n.indexOf(x); if (i < 0) return -1; if (first < 0) first = i; }
            return first == 0 || (first > 0 && !Character.isLetterOrDigit(n.charAt(first - 1))) ? 0 : 1; }
        return at == 0 || !Character.isLetterOrDigit(n.charAt(at - 1)) ? 0 : 1;
    }
    private static final int MAX_FOUND = 3000;   /* (the IPTV tab's search shows them all: it was 60) */
    /* a search for a word in the channels, the films or the series of the account (the categories it keeps: the adult ones stay out) */
    private String searchCatalog(String type, String query) throws Exception {
        String needle = query == null ? "" : query.trim().toLowerCase(Locale.ROOT); StringBuilder b = new StringBuilder("{\"metas\":[");
        if (!needle.isEmpty()) {
            if (type.equals("tv")) {
                cats(); Set<String> kept = liveKept, raw = liveRaw; List<Ch> a = new ArrayList<>(), z = new ArrayList<>();
                for (Ch c : liveAll().all) { if (!shown(c.catId, kept, raw)) continue; int r = rank(c.name, needle); if (r == 0) a.add(c); else if (r == 1) z.add(c); }
                a.addAll(z); for (int i = 0; i < Math.min(MAX_FOUND, a.size()); i++) b.append(i > 0 ? "," : "").append(meta(a.get(i), null));
            } else {
                boolean series = type.equals("series"); if (series) serCats(); else vodCats(); Set<String> kept = series ? serKept : vodKept, raw = series ? serRaw : vodRaw;
                List<Vid> a = new ArrayList<>(), z = new ArrayList<>(); if (kept == null || raw == null) return b.append("],\"cacheMaxAge\":60}").toString();
                for (Vid v : vidAll(series).all) { if (!shown(v.catId, kept, raw)) continue; int r = rank(v.name, needle); if (r == 0) a.add(v); else if (r == 1) z.add(v); }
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
    String route(String path) throws Exception {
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
                for (Ch c : liveAll().all) if (c.id.equals(sid)) return "{\"meta\":" + meta(c, null) + "}"; return null; }
            default: return null;
        }
    }
    private static String dec(String s) { try { return URLDecoder.decode(s.replace("+", "%2B"), "UTF-8"); } catch (Exception e) { return s; } }
}
