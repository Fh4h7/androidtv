package app.stremioorigin.tv;

import java.util.ArrayList;
import java.util.List;

/* A M3U / M3U8 playlist read as a list of entries (#EXTINF name, tvg-logo, group-title and the address after it).
   Used for the commentary lists: each entry is one audio stream (a radio, a commentator's channel). */
final class M3u {
    static final class Entry { String name = "", url = "", logo = "", group = ""; }

    static List<Entry> parse(String text) {
        List<Entry> out = new ArrayList<>(); if (text == null) return out;
        Entry cur = null;
        for (String raw : text.split("\r?\n")) {
            String ln = raw.trim(); if (ln.isEmpty()) continue;
            if (ln.startsWith("\uFEFF")) ln = ln.substring(1);
            if (ln.startsWith("#EXTINF")) {
                cur = new Entry(); int comma = titleComma(ln);
                cur.name = comma >= 0 ? ln.substring(comma + 1).trim() : "";
                cur.logo = attr(ln, "tvg-logo"); cur.group = attr(ln, "group-title");
                if (cur.name.isEmpty()) cur.name = attr(ln, "tvg-name");
            } else if (ln.startsWith("#")) { continue; }   /* (#EXTM3U, #EXTVLCOPT, #EXTGRP...: not an address) */
            else if (ln.regionMatches(true, 0, "http", 0, 4) || ln.contains("://")) {
                if (cur == null) cur = new Entry(); cur.url = ln; if (cur.name.isEmpty()) cur.name = ln; out.add(cur); cur = null; }
        }
        return out;
    }
    /* the comma that starts the title: the first one outside quotes (the title itself may hold commas) */
    private static int titleComma(String ln) { boolean q = false; for (int i = 0; i < ln.length(); i++) { char c = ln.charAt(i); if (c == '"') q = !q; else if (c == ',' && !q) return i; } return -1; }
    private static String attr(String ln, String key) {
        int i = ln.indexOf(key + "=\""); if (i < 0) return ""; i += key.length() + 2; int e = ln.indexOf('"', i); return e < 0 ? "" : ln.substring(i, e).trim();
    }
}
