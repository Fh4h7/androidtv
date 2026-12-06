package app.stremioorigin.tv;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Set;

/* What an Xtream panel answers for films and series, as XtreamAddon's own small classes. Panels differ a lot in what they
   fill in (a number as text, an empty array, a field under another name), so every read is forgiving: a missing or odd
   field is "" and never an error. Nothing is logged. */
final class XtreamParse {
    private XtreamParse() { }

    static String s(JSONObject o, String k) { Object v = o == null ? null : o.opt(k); return v == null || v == JSONObject.NULL ? "" : String.valueOf(v).trim(); }
    /* the first of several names a panel may keep one thing under */
    static String first(JSONObject o, String... keys) { for (String k : keys) { String v = s(o, k); if (!v.isEmpty()) return v; } return ""; }
    static long num(String v) { try { return v == null || v.isEmpty() ? 0 : (long) Double.parseDouble(v); } catch (NumberFormatException e) { return 0; } }
    /* a picture list that may be an array, one address as text, or an empty array: its first address */
    static String firstOf(JSONObject o, String key) {
        Object v = o == null ? null : o.opt(key);
        if (v instanceof JSONArray) { JSONArray a = (JSONArray) v; for (int i = 0; i < a.length(); i++) { String t = a.optString(i, "").trim(); if (!t.isEmpty()) return t; } return ""; }
        return v == null || v == JSONObject.NULL ? "" : String.valueOf(v).trim();
    }
    static String address(String u) { return u.startsWith("http://") || u.startsWith("https://") ? u : ""; }   /* (a picture that is no address is none) */

    static List<XtreamAddon.Cat> cats(JSONArray a) {
        List<XtreamAddon.Cat> l = new ArrayList<>(); if (a == null) return l;
        for (int i = 0; i < a.length(); i++) { JSONObject o = a.optJSONObject(i); if (o == null) continue; String id = s(o, "category_id"); if (id.isEmpty()) continue; l.add(new XtreamAddon.Cat(id, s(o, "category_name"))); }
        return l;
    }
    /* get_vod_streams / get_series: a catalog's titles. series: false films (stream_id), true series (series_id) */
    static List<XtreamAddon.Vid> list(JSONArray a, boolean series) {
        List<XtreamAddon.Vid> l = new ArrayList<>(); if (a == null) return l;
        for (int i = 0; i < a.length(); i++) { JSONObject o = a.optJSONObject(i); if (o == null) continue;
            String id = s(o, series ? "series_id" : "stream_id"); if (id.isEmpty()) continue;
            XtreamAddon.Vid v = new XtreamAddon.Vid(); v.id = id; v.name = s(o, "name"); v.catId = first(o, "category_id");
            v.image = address(series ? first(o, "cover", "stream_icon") : first(o, "stream_icon", "cover")); v.ext = s(o, "container_extension");
            v.rating = first(o, "rating", "rating_5based"); v.year = first(o, "year"); v.released = first(o, "releaseDate", "release_date", "releasedate");
            v.added = num(first(o, "added", "last_modified")); if (v.year.isEmpty()) v.year = XtreamAddon.year(v.released);
            if (series) { v.plot = s(o, "plot"); v.genre = s(o, "genre"); v.cast = s(o, "cast"); v.director = s(o, "director"); v.backdrop = address(firstOf(o, "backdrop_path")); v.trailer = s(o, "youtube_trailer"); }
            l.add(v); }
        return l;
    }
    private static void fill(XtreamAddon.Vid v, JSONObject info) {
        if (info == null) return;
        String img = address(first(info, "movie_image", "cover_big", "cover", "stream_icon")); if (!img.isEmpty()) v.image = img;
        String bd = address(firstOf(info, "backdrop_path")); if (!bd.isEmpty()) v.backdrop = bd;
        String t = first(info, "plot", "description"); if (!t.isEmpty()) v.plot = t;
        t = first(info, "genre"); if (!t.isEmpty()) v.genre = t;
        t = first(info, "cast", "actors"); if (!t.isEmpty()) v.cast = t;
        t = first(info, "director"); if (!t.isEmpty()) v.director = t;
        t = first(info, "releasedate", "releaseDate", "release_date"); if (!t.isEmpty()) v.released = t;
        t = first(info, "year"); if (!t.isEmpty()) v.year = t; if (v.year.isEmpty()) v.year = XtreamAddon.year(v.released);
        t = first(info, "rating", "rating_5based"); if (!t.isEmpty()) v.rating = t;
        t = first(info, "youtube_trailer"); if (!t.isEmpty()) v.trailer = t;
        long secs = num(s(info, "duration_secs")); if (secs > 0) v.runtime = (secs / 60) + " min";
        else { String d = s(info, "duration"); if (!d.isEmpty() && !d.startsWith("00:00") && !d.equals("0")) v.runtime = d; }
        t = first(info, "name", "title"); if (!t.isEmpty() && v.name.isEmpty()) v.name = t;
    }
    /* get_vod_info: {"info": {...}, "movie_data": {"stream_id", "name", "container_extension", "category_id", "added"}} */
    static XtreamAddon.Vid vodInfo(JSONObject j, String id) {
        XtreamAddon.Vid v = new XtreamAddon.Vid(); v.id = id; if (j == null) return v;
        JSONObject md = j.optJSONObject("movie_data"); if (md != null) { v.name = s(md, "name"); v.ext = s(md, "container_extension"); v.catId = s(md, "category_id"); v.added = num(s(md, "added")); }
        fill(v, j.optJSONObject("info")); return v;
    }
    /* get_series_info: {"info": {...}, "episodes": {"1": [ep, ...], "2": [...]}} (some panels: an array of arrays) */
    static XtreamAddon.Show series(JSONObject j, String id) {
        XtreamAddon.Show sh = new XtreamAddon.Show(); sh.info.id = id; if (j == null) return sh;
        JSONObject info = j.optJSONObject("info"); if (info != null) { sh.info.name = s(info, "name"); sh.info.image = address(first(info, "cover", "movie_image")); sh.info.added = num(first(info, "last_modified", "added")); sh.info.catId = s(info, "category_id"); fill(sh.info, info); }
        Object eps = j.opt("episodes");
        if (eps instanceof JSONObject) { JSONObject m = (JSONObject) eps; Iterator<String> it = m.keys(); List<String> keys = new ArrayList<>(); while (it.hasNext()) keys.add(it.next());
            for (String k : keys) addSeason(sh, k, m.optJSONArray(k)); }
        else if (eps instanceof JSONArray) { JSONArray a = (JSONArray) eps; for (int i = 0; i < a.length(); i++) addSeason(sh, String.valueOf(i + 1), a.optJSONArray(i)); }
        java.util.Collections.sort(sh.eps, new java.util.Comparator<XtreamAddon.Ep>() { public int compare(XtreamAddon.Ep a, XtreamAddon.Ep b) { return a.season != b.season ? (a.season < b.season ? -1 : 1) : a.num < b.num ? -1 : a.num > b.num ? 1 : 0; } });
        return sh;
    }
    private static void addSeason(XtreamAddon.Show sh, String key, JSONArray a) {
        if (a == null) return; int keySeason = (int) num(key); Set<String> used = new HashSet<>();
        for (XtreamAddon.Ep e : sh.eps) used.add(e.season + ":" + e.num);
        for (int i = 0; i < a.length(); i++) { JSONObject o = a.optJSONObject(i); if (o == null) continue; String id = s(o, "id"); if (id.isEmpty()) continue;
            XtreamAddon.Ep e = new XtreamAddon.Ep(); e.id = id; e.ext = s(o, "container_extension"); e.title = s(o, "title"); e.added = num(s(o, "added"));
            e.season = o.has("season") && num(s(o, "season")) > 0 ? (int) num(s(o, "season")) : keySeason; e.num = (int) num(s(o, "episode_num")); if (e.num <= 0) e.num = i + 1;
            while (used.contains(e.season + ":" + e.num)) e.num++;   /* (two episodes under one number: both kept, the second after it) */
            used.add(e.season + ":" + e.num);
            JSONObject ei = o.optJSONObject("info"); if (ei != null) { e.thumb = address(first(ei, "movie_image", "cover_big")); e.plot = first(ei, "plot", "description"); e.released = first(ei, "releasedate", "release_date", "air_date"); }
            sh.eps.add(e); }
    }
}
