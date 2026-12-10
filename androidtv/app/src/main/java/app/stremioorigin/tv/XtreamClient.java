package app.stremioorigin.tv;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.util.zip.GZIPInputStream;

/* An Xtream Codes account: the panel's player_api.php (login check, live categories and channels, films, series and their
   episodes) and the address of a live stream, a film and an episode. Blocking calls: always off the UI thread. Nothing here is ever logged with a
   user name, a password or a stream address in it. */
final class XtreamClient {
    final String base, user, pass;   /* base: "http://host:port", no slash at its end */
    String ext = "m3u8";               /* what a live stream address ends in: "ts" (the fast start) or "m3u8" (HLS) */
    String status = "", expires = "", maxConn = "";

    XtreamClient(String server, String user, String pass) { this.base = normalizeBase(server); this.user = user == null ? "" : user.trim(); this.pass = pass == null ? "" : pass.trim(); }

    /* "host", "host:8080", "http://host:8080/", "http://host:8080/player_api.php?x=1", "http://host/c/" -> "http://host:8080" (a path kept
       only when the panel lives under one, as "http://host/xtream") */
    static String normalizeBase(String s) {
        if (s == null) return "";
        s = s.trim(); if (s.isEmpty()) return "";
        String lo = s.toLowerCase(java.util.Locale.ROOT);
        if (lo.startsWith("http://")) s = "http://" + s.substring(7); else if (lo.startsWith("https://")) s = "https://" + s.substring(8); else s = "http://" + s;   /* (the scheme in lower case) */
        int q = s.indexOf('?'); if (q >= 0) s = s.substring(0, q);
        int h = s.indexOf('#'); if (h >= 0) s = s.substring(0, h);
        for (String tail : new String[] { "/player_api.php", "/get.php", "/panel_api.php", "/xmltv.php", "/c", "/c/" }) {
            if (s.toLowerCase(java.util.Locale.ROOT).endsWith(tail)) { s = s.substring(0, s.length() - tail.length()); break; } }
        while (s.endsWith("/")) s = s.substring(0, s.length() - 1);
        return s;
    }
    private static String enc(String v) { try { return URLEncoder.encode(v, "UTF-8"); } catch (Exception e) { return v; } }
    private String api(String action) { return base + "/player_api.php?username=" + enc(user) + "&password=" + enc(pass) + (action == null ? "" : "&action=" + action); }

    /* the address of a live channel */
    String liveUrl(String streamId, String extension) { return base + "/live/" + enc(user) + "/" + enc(pass) + "/" + streamId + "." + (extension == null || extension.isEmpty() ? ext : extension); }

    private static String fetch(String url) throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        c.setConnectTimeout(15000); c.setReadTimeout(40000); c.setInstanceFollowRedirects(true);
        c.setRequestProperty("User-Agent", "IPTVSmartersPro"); c.setRequestProperty("Accept-Encoding", "gzip");   /* (many panels refuse an unknown agent) */
        int code = c.getResponseCode(); if (code != 200) throw new java.io.IOException("HTTP " + code);
        InputStream in = c.getInputStream(); if ("gzip".equalsIgnoreCase(c.getContentEncoding())) in = new GZIPInputStream(in);
        ByteArrayOutputStream o = new ByteArrayOutputStream(); byte[] b = new byte[16384]; int n; while ((n = in.read(b)) > 0) o.write(b, 0, n); in.close(); c.disconnect();
        return o.toString("UTF-8");
    }
    private static String str(JSONObject o, String k) { Object v = o == null ? null : o.opt(k); return v == null || v == JSONObject.NULL ? "" : String.valueOf(v); }

    /* checks the account; "" when it is good, else a short reason */
    String login() {
        if (base.isEmpty() || user.isEmpty() || pass.isEmpty()) return "Enter the server, the user name and the password";
        try {
            JSONObject j = new JSONObject(fetch(api(null)));
            JSONObject ui = j.optJSONObject("user_info");
            if (ui == null) return "This is not an Xtream server";
            if (!"1".equals(str(ui, "auth"))) return "Wrong user name or password";
            status = str(ui, "status"); expires = str(ui, "exp_date"); maxConn = str(ui, "max_connections");
            if (!status.isEmpty() && !"Active".equalsIgnoreCase(status)) return "The subscription is " + status.toLowerCase(java.util.Locale.ROOT);
            String fm = ui.optJSONArray("allowed_output_formats") != null ? ui.optJSONArray("allowed_output_formats").toString() : "";
            /* "ts" first (a live channel plays as soon as its first picture arrives; HLS first means a whole segment, often 10 s of
               a 4K channel, downloaded before anything shows); HLS stays as the second address (XtreamAddon offers both: the app
               goes to the next when one fails) and is the first only for a panel that does not list "ts" */
            ext = fm.isEmpty() || fm.contains("m3u8") ? "m3u8" : fm.contains("ts") ? "ts" : "m3u8";
            return "";
        } catch (org.json.JSONException e) { return "This is not an Xtream server"; }
        catch (Exception e) { return "No connection to the server"; }
    }
    JSONArray liveCategories() throws Exception { return new JSONArray(fetch(api("get_live_categories"))); }
    /* ---- films (VOD) and series: the same panel's player_api.php, other actions ---- */
    JSONArray vodCategories() throws Exception { return new JSONArray(fetch(api("get_vod_categories"))); }
    /* categoryId null: every film of the account */
    JSONArray vodStreams(String categoryId) throws Exception { return new JSONArray(fetch(api("get_vod_streams") + (categoryId == null ? "" : "&category_id=" + enc(categoryId)))); }
    JSONObject vodInfo(String vodId) throws Exception { return new JSONObject(fetch(api("get_vod_info") + "&vod_id=" + enc(vodId))); }
    JSONArray seriesCategories() throws Exception { return new JSONArray(fetch(api("get_series_categories"))); }
    JSONArray seriesList(String categoryId) throws Exception { return new JSONArray(fetch(api("get_series") + (categoryId == null ? "" : "&category_id=" + enc(categoryId)))); }
    JSONObject seriesInfo(String seriesId) throws Exception { return new JSONObject(fetch(api("get_series_info") + "&series_id=" + enc(seriesId))); }
    /* the address of a film and of one episode (its own id, not the series') */
    String movieUrl(String streamId, String extension) { return base + "/movie/" + enc(user) + "/" + enc(pass) + "/" + streamId + "." + (extension == null || extension.isEmpty() ? "mp4" : extension); }
    String episodeUrl(String episodeId, String extension) { return base + "/series/" + enc(user) + "/" + enc(pass) + "/" + episodeId + "." + (extension == null || extension.isEmpty() ? "mp4" : extension); }

    /* categoryId null: every channel of the account */
    JSONArray liveStreams(String categoryId) throws Exception { return new JSONArray(fetch(api("get_live_streams") + (categoryId == null ? "" : "&category_id=" + enc(categoryId)))); }
}
