package app.stremioorigin.tv;

import org.json.JSONArray;
import org.json.JSONObject;

import android.net.Uri;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.ArrayList;
import java.util.List;

/* IPTV for the native side (VideoPlane's static calls reach it): the Xtream account's local addon (XtreamAddon), a
   check of the account that runs on a thread (the screen reads loginState() each frame), and the commentary list
   (an M3U fetched and read on a thread, listLines() once it is in). No password or address is ever logged. */
final class Iptv {
    private static final int PORT = 43871;   /* tried first: the addon's address then stays the same between runs */
    private static XtreamAddon addon; private static XtreamClient client;
    private static volatile String loginState = "", listState = "", listText = "";

    private static XtreamAddon.Source sourceOf(final XtreamClient c) {
        return new XtreamAddon.Source() {
            public List<XtreamAddon.Cat> categories() throws Exception { JSONArray a = c.liveCategories(); List<XtreamAddon.Cat> l = new ArrayList<>();
                for (int i = 0; i < a.length(); i++) { JSONObject o = a.optJSONObject(i); if (o != null) l.add(new XtreamAddon.Cat(o.optString("category_id"), o.optString("category_name"))); } return l; }
            public List<XtreamAddon.Ch> channels(String cat) throws Exception { JSONArray a = c.liveStreams(cat); List<XtreamAddon.Ch> l = new ArrayList<>();
                for (int i = 0; i < a.length(); i++) { JSONObject o = a.optJSONObject(i); if (o == null) continue; String id = o.optString("stream_id"); if (id.isEmpty()) continue;
                    l.add(new XtreamAddon.Ch(id, o.optString("name"), o.optString("stream_icon"), o.optString("category_id"))); } return l; }
            public String url(String id, String ext) { return c.liveUrl(id, ext); }
            public String ext() { return c.ext; }
            private List<XtreamAddon.Cat> cats(JSONArray a) { List<XtreamAddon.Cat> l = new ArrayList<>(); for (int i=0;i<a.length();i++) { JSONObject o=a.optJSONObject(i); if(o!=null) l.add(new XtreamAddon.Cat(o.optString("category_id"),o.optString("category_name"))); } return l; }
            public List<XtreamAddon.Cat> movieCategories() throws Exception { try { return cats(c.movieCategories()); } catch (Exception e) { return new ArrayList<>(); } }
            public List<XtreamAddon.Cat> seriesCategories() throws Exception { try { return cats(c.seriesCategories()); } catch (Exception e) { return new ArrayList<>(); } }
            private List<XtreamAddon.Vod> vod(JSONArray a) { List<XtreamAddon.Vod> l=new ArrayList<>(); for(int i=0;i<a.length();i++){ JSONObject o=a.optJSONObject(i); if(o==null)continue; String id=o.optString("stream_id",o.optString("series_id")); if(id.isEmpty())continue; JSONObject info=o.optJSONObject("info"); String ext=o.optString("container_extension","mp4"); l.add(new XtreamAddon.Vod(id,o.optString("name"),o.optString("stream_icon",o.optString("cover")),o.optString("category_id"),ext,info==null?"":info.optString("plot"),info==null?"":info.optString("releasedate"))); } return l; }
            public List<XtreamAddon.Vod> movies(String cat) throws Exception { return vod(c.movies(cat)); }
            public List<XtreamAddon.Vod> series(String cat) throws Exception { return vod(c.series(cat)); }
            public List<XtreamAddon.Episode> episodes(String seriesId) throws Exception { List<XtreamAddon.Episode> out=new ArrayList<>(); JSONObject root=c.seriesInfo(seriesId); JSONObject seasons=root.optJSONObject("episodes"); if(seasons==null)return out; java.util.Iterator<String> keys=seasons.keys(); while(keys.hasNext()){String season=keys.next(); JSONArray a=seasons.optJSONArray(season); if(a==null)continue; for(int i=0;i<a.length();i++){JSONObject e=a.optJSONObject(i);if(e==null)continue;String id=e.optString("id");if(id.isEmpty())continue;out.add(new XtreamAddon.Episode(id,e.optString("title",e.optString("episode_num","Episode")),e.optString("container_extension","mp4"),season,e.optString("episode_num",String.valueOf(i+1))));}} return out; }
            public String movieUrl(String id,String ext) { return c.movieUrl(id,ext); }
            public String episodeUrl(String id,String ext) { return c.episodeUrl(id,ext); }
        };
    }
    /* the addon running for this account; its port (0: it could not start) */
    static synchronized int start(String server, String user, String pass, boolean hideAdult) {
        if (addon != null) addon.stop();
        client = new XtreamClient(server, user, pass); addon = new XtreamAddon(sourceOf(client), hideAdult);
        return addon.start(PORT);
    }
    static synchronized int port() { return addon == null ? 0 : addon.port(); }
    static synchronized void stop() { if (addon != null) addon.stop(); addon = null; client = null; }
    static synchronized void refresh() { if (addon != null) addon.refresh(); }

    /* the account checked, then its addon started; loginState(): "busy", "ok" or "err:<reason>" */
    static void login(final String server, final String user, final String pass, final boolean hideAdult) {
        loginState = "busy";
        Thread t = new Thread(() -> {
            XtreamClient c = new XtreamClient(server, user, pass); String why = c.login();
            if (!why.isEmpty()) { loginState = "err:" + why; return; }
            synchronized (Iptv.class) { if (addon != null) addon.stop(); client = c; addon = new XtreamAddon(sourceOf(c), hideAdult); if (addon.start(PORT) == 0) { loginState = "err:The app could not open its local port"; return; } }
            loginState = "ok";
        }, "iptv-login");
        t.setDaemon(true); t.start();
    }
    static String loginState() { return loginState; }
    /* what the account says about itself once checked: "status \t expires (unix seconds) \t connections" */
    static synchronized String account() { return client == null ? "" : client.status + "\t" + client.expires + "\t" + client.maxConn; }

    /* the commentary list: fetched or read from a file, and parsed; listState(): "busy", "ok" or "err:<reason>"; listLines(): "name \t address \t group" per line.
       src: a link (http / https), a file's path on the device ("/sdcard/Download/list.m3u" or "file:///..."), a "content://" address, or
       a path under the app's own folder (the file the picker copied in) */
    static void loadList(final String src) {
        listState = "busy"; listText = "";
        Thread t = new Thread(() -> {
            try {
                String s = src == null ? "" : src.trim(); InputStream in; HttpURLConnection c = null;
                if (s.startsWith("content://")) { MainActivity a = MainActivity.self; if (a == null) { listState = "err:The app is not ready"; return; } in = a.getContentResolver().openInputStream(Uri.parse(s)); }
                else if (s.startsWith("file://") || s.startsWith("/")) { String path = s.startsWith("file://") ? Uri.parse(s).getPath() : s; File f = path == null ? null : new File(path);
                    if (f == null || !f.isFile()) { listState = "err:File not found"; return; } if (!f.canRead()) { listState = "err:The file cannot be read: pick it with Choose a file"; return; } in = new FileInputStream(f); }
                else { c = (HttpURLConnection) new URL(s).openConnection(); c.setConnectTimeout(15000); c.setReadTimeout(30000); c.setInstanceFollowRedirects(true);
                    c.setRequestProperty("User-Agent", "StremioOrigin/1.1 (Android TV)");
                    if (c.getResponseCode() != 200) { listState = "err:HTTP " + c.getResponseCode(); return; } in = c.getInputStream(); }
                if (in == null) { listState = "err:File not found"; return; }
                ByteArrayOutputStream o = new ByteArrayOutputStream(); byte[] b = new byte[16384]; int n;
                while ((n = in.read(b)) > 0 && o.size() < 8 * 1024 * 1024) o.write(b, 0, n); in.close(); if (c != null) c.disconnect();
                StringBuilder sb = new StringBuilder(); int k = 0;
                for (M3u.Entry e : M3u.parse(o.toString("UTF-8"))) { sb.append(e.name.replace('\t', ' ').replace('\n', ' ')).append('\t').append(e.url).append('\t').append(e.group.replace('\t', ' ')).append('\n'); k++; }
                if (k == 0) { listState = "err:No streams found in this list"; return; }
                listText = sb.toString(); listState = "ok";
            } catch (SecurityException e) { listState = "err:The file cannot be read: pick it with Choose a file";
            } catch (java.io.FileNotFoundException e) { listState = "err:File not found";
            } catch (Exception e) { listState = "err:No connection"; }
        }, "iptv-list");
        t.setDaemon(true); t.start();
    }
    static String listState() { return listState; }
    static String listLines() { return listText; }

    /* ---- the M3U file picked on the device: the system's picker (MainActivity.pickM3u) hands its answer here; the file is copied
       into the app's own folder (data/commentary.m3u) so it can be read again at the next start without any permission ---- */
    private static volatile String pickedPath = "";   /* "" waiting or nothing asked, "busy" the picker is open, a path once copied, "err:<why>" */
    static void pickBegin() { pickedPath = "busy"; }
    static void pickFailed(String why) { pickedPath = "err:" + why; }
    static void pickDone(final MainActivity a, final Uri uri) {
        if (uri == null) { pickedPath = ""; return; }   /* (closed without choosing) */
        pickedPath = "busy";
        Thread t = new Thread(() -> {
            try {
                File dir = new File(a.getFilesDir(), "data"); dir.mkdirs(); File dst = new File(dir, "commentary.m3u"), tmp = new File(dir, "commentary.m3u.tmp");
                InputStream in = a.getContentResolver().openInputStream(uri); if (in == null) { pickedPath = "err:File not found"; return; }
                long total = 0; try (FileOutputStream out = new FileOutputStream(tmp)) { byte[] b = new byte[16384]; int n; while ((n = in.read(b)) > 0 && total < 8L * 1024 * 1024) { out.write(b, 0, n); total += n; } } finally { in.close(); }
                if (total == 0) { tmp.delete(); pickedPath = "err:The file is empty"; return; }
                dst.delete(); if (!tmp.renameTo(dst)) { pickedPath = "err:The file could not be kept"; return; }
                pickedPath = dst.getAbsolutePath();
            } catch (Exception e) { pickedPath = "err:The file could not be read"; }
        }, "iptv-pick");
        t.setDaemon(true); t.start();
    }
    /* once, the answer: the copy's path (or "err:..."); "" while nothing new */
    static synchronized String picked() { String p = pickedPath; if (p.isEmpty() || p.equals("busy")) return p.equals("busy") ? "busy" : ""; pickedPath = ""; return p; }
}
