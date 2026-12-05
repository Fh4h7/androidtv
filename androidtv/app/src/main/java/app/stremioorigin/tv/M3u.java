package app.stremioorigin.tv;

import java.util.ArrayList;
import java.util.List;

/* A M3U / M3U8 playlist read as a list of entries (#EXTINF name, tvg-logo, group-title and the address after it).
   Used for the commentary lists: each entry is one audio stream (a radio, a commentator's channel). */
final class M3u {
    static final class Entry { String name = "", url = "", logo = "", group = ""; }

    static List<Entry> parse(String text) {
        List<Entry> out = new ArrayList<>(); if (text == null) return out;
        Entry cur = null; String ua = "", ref = "";   /* (#EXTVLCOPT lines: the next address's own agent / referrer) */
        for (String raw : text.split("\r?\n")) {
            String ln = raw.trim(); if (ln.isEmpty()) continue;
            if (ln.startsWith("\uFEFF")) ln = ln.substring(1);
            if (ln.startsWith("#EXTINF")) {
                cur = new Entry(); int comma = titleComma(ln);
                cur.name = comma >= 0 ? ln.substring(comma + 1).trim() : "";
                cur.logo = attr(ln, "tvg-logo"); cur.group = attr(ln, "group-title");
                if (cur.name.isEmpty()) cur.name = attr(ln, "tvg-name");
            } else if (ln.regionMatches(true, 0, "#EXTVLCOPT:", 0, 11)) {
                String o = ln.substring(11).trim(); int eq = o.indexOf('=');
                if (eq > 0) { String k = o.substring(0, eq).trim().toLowerCase(), v = o.substring(eq + 1).trim();
                    if (k.equals("http-user-agent")) ua = v; else if (k.equals("http-referrer") || k.equals("http-referer")) ref = v; }
            } else if (ln.startsWith("#")) { continue; }   /* (#EXTM3U, #EXTVLCOPT, #EXTGRP...: not an address) */
            else if (ln.regionMatches(true, 0, "http", 0, 4) || ln.contains("://")) {
                if (cur == null) cur = new Entry(); cur.url = withHeaders(ln, ua, ref); ua = ref = ""; if (cur.name.isEmpty()) cur.name = ln; out.add(cur); cur = null; }
        }
        return out;
    }
    /* an address with its own headers: url|User-Agent=..&Referer=.. (the form Kodi lists use; Commentary.java reads it) */
    private static String withHeaders(String u, String ua, String ref) {
        if (u.indexOf('|') >= 0 || (ua.isEmpty() && ref.isEmpty())) return u;
        StringBuilder b = new StringBuilder(u).append('|');
        try { if (!ua.isEmpty()) b.append("User-Agent=").append(java.net.URLEncoder.encode(ua, "UTF-8"));
            if (!ref.isEmpty()) { if (!ua.isEmpty()) b.append('&'); b.append("Referer=").append(java.net.URLEncoder.encode(ref, "UTF-8")); } } catch (Exception ignore) { return u; }
        return b.toString();
    }
    /* the comma that starts the title: the first one outside quotes (the title itself may hold commas) */
    private static int titleComma(String ln) { boolean q = false; for (int i = 0; i < ln.length(); i++) { char c = ln.charAt(i); if (c == '"') q = !q; else if (c == ',' && !q) return i; } return -1; }
    private static String attr(String ln, String key) {
        int i = ln.indexOf(key + "=\""); if (i < 0) return ""; i += key.length() + 2; int e = ln.indexOf('"', i); return e < 0 ? "" : ln.substring(i, e).trim();
    }
}
