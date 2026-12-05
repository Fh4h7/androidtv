package app.stremioorigin.tv;

import org.json.JSONArray;
import org.json.JSONObject;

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

    /* the commentary list: fetched and read; listState(): "busy", "ok" or "err:<reason>"; listLines(): "name \t address \t group" per line */
    static void loadList(final String url) {
        listState = "busy"; listText = "";
        Thread t = new Thread(() -> {
            try { HttpURLConnection c = (HttpURLConnection) new URL(url.trim()).openConnection(); c.setConnectTimeout(15000); c.setReadTimeout(30000); c.setInstanceFollowRedirects(true);
                c.setRequestProperty("User-Agent", "StremioOrigin/1.1 (Android TV)");
                if (c.getResponseCode() != 200) { listState = "err:HTTP " + c.getResponseCode(); return; }
                java.io.ByteArrayOutputStream o = new java.io.ByteArrayOutputStream(); byte[] b = new byte[16384]; int n; java.io.InputStream in = c.getInputStream();
                while ((n = in.read(b)) > 0 && o.size() < 8 * 1024 * 1024) o.write(b, 0, n); in.close(); c.disconnect();
                StringBuilder sb = new StringBuilder(); int k = 0;
                for (M3u.Entry e : M3u.parse(o.toString("UTF-8"))) { sb.append(e.name.replace('\t', ' ').replace('\n', ' ')).append('\t').append(e.url).append('\t').append(e.group.replace('\t', ' ')).append('\n'); k++; }
                if (k == 0) { listState = "err:No streams found in this list"; return; }
                listText = sb.toString(); listState = "ok";
            } catch (Exception e) { listState = "err:No connection"; }
        }, "iptv-list");
        t.setDaemon(true); t.start();
    }
    static String listState() { return listState; }
    static String listLines() { return listText; }
}
