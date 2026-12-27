package com.gathin.tvprobe;

import android.content.ContentResolver;
import android.content.Context;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.media.tv.TvContract;
import android.net.Uri;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/** Reads the shared TV rows the way the launcher will: no selection, no system rights, filter afterwards. */
final class Rows {

    static final List<String> SMARTTUBE = Arrays.asList("org.smarttube.beta", "org.smarttube.stable",
            "app.smarttube.fdroid", "app.smarttube", "com.liskovsoft.smarttubetv.beta", "com.teamsmart.videomanager.tv");
    static final String LAMPA = "top.rootu.lampa";
    static final List<String> LAUNCHERS = Arrays.asList("com.google.android.tvlauncher",
            "com.google.android.apps.tv.launcherx", "com.google.android.leanbacklauncher", "com.mitv.tvhome.atv");

    static final class Item {
        String title = "", key = "", intent = "", poster = "";
        long weight, position, duration, engaged;
        int type;
    }

    static final class Row {
        String pkg, title, kind;
        List<Item> items = new ArrayList<>();

        String firstKey() {
            return items.isEmpty() ? "" : items.get(0).key;
        }
    }

    final List<Row> rows = new ArrayList<>();
    final StringBuilder log = new StringBuilder();
    final Map<String, Integer> otherChannels = new TreeMap<>();
    String error;
    boolean hasSystemKeyColumn;

    static Rows read(Context ctx) {
        Rows out = new Rows();
        try {
            out.channels(ctx.getContentResolver());
            out.watchNext(ctx.getContentResolver());
        } catch (Exception e) {
            out.error = e.getClass().getSimpleName() + ": " + e.getMessage();
            out.log.append("ERROR ").append(out.error).append('\n');
        }
        return out;
    }

    /** Known row of this kind, or null. */
    Row find(boolean smartTube, String kind) {
        for (Row r : rows) {
            if (SMARTTUBE.contains(r.pkg) == smartTube && kind.equals(r.kind)) return r;
        }
        return null;
    }

    private void channels(ContentResolver cr) {
        List<Map<String, String>> found = dump(cr, TvContract.Channels.CONTENT_URI, "channels");
        for (Map<String, String> c : found) {
            String pkg = c.getOrDefault("package_name", "");
            if (!SMARTTUBE.contains(pkg) && !LAMPA.equals(pkg)) {
                otherChannels.merge(pkg, 1, Integer::sum);
                continue;
            }
            Row row = new Row();
            row.pkg = pkg;
            row.title = c.getOrDefault("display_name", "?");
            row.kind = kind(pkg, c);
            Uri uri = TvContract.buildPreviewProgramsUriForChannel(number(c, "_id"));
            for (Map<String, String> p : dump(cr, uri, "programs of " + pkg + " / " + row.title)) row.items.add(item(p));
            Collections.sort(row.items, (a, b) -> Long.compare(b.weight, a.weight));
            rows.add(row);
        }
    }

    private void watchNext(ContentResolver cr) {
        Map<String, Row> byPkg = new LinkedHashMap<>();
        for (Map<String, String> p : dump(cr, TvContract.WatchNextPrograms.CONTENT_URI, "watch next")) {
            String pkg = p.getOrDefault("package_name", "?");
            Row row = byPkg.computeIfAbsent(pkg, k -> {
                Row r = new Row();
                r.pkg = k;
                r.title = "Недосмотренное";
                r.kind = "next";
                return r;
            });
            row.items.add(item(p));
        }
        for (Row r : byPkg.values()) {
            Collections.sort(r.items, (a, b) -> Long.compare(b.engaged, a.engaged));
            rows.add(r);
        }
    }

    private static String kind(String pkg, Map<String, String> c) {
        if (LAMPA.equals(pkg)) {
            String d = c.getOrDefault("internal_provider_data", "");
            return d.equals("history") || d.equals("recs") || d.equals("book") ? d : "other:" + d;
        }
        String id = c.getOrDefault("internal_provider_id", "");
        return id.equals("2") ? "history" : id.equals("3") ? "recs" : "other:" + id;
    }

    private static Item item(Map<String, String> p) {
        Item i = new Item();
        i.title = p.getOrDefault("title", "");
        i.intent = p.getOrDefault("intent_uri", "");
        i.poster = p.getOrDefault("poster_art_uri", "");
        i.key = p.getOrDefault("internal_provider_id", "") + "|" + i.title;
        i.weight = number(p, "weight");
        i.position = number(p, "last_playback_position_millis");
        i.duration = number(p, "duration_millis");
        i.engaged = number(p, "last_engagement_time_utc_millis");
        i.type = (int) number(p, "type");
        return i;
    }

    private static long number(Map<String, String> m, String key) {
        try {
            return Long.parseLong(m.getOrDefault(key, "0"));
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    /** Every column of every row, as text; also written to the log file. */
    private List<Map<String, String>> dump(ContentResolver cr, Uri uri, String what) {
        List<Map<String, String>> out = new ArrayList<>();
        try (Cursor c = cr.query(uri, null, null, null, null)) {
            if (c == null) throw new IllegalStateException("no answer for " + uri);
            log.append("\n== ").append(what).append(": ").append(c.getCount()).append(" rows, columns ")
                    .append(Arrays.toString(c.getColumnNames())).append('\n');
            hasSystemKeyColumn |= c.getColumnIndex("system_channel_key") >= 0;
            while (c.moveToNext()) {
                Map<String, String> m = new LinkedHashMap<>();
                for (int k = 0; k < c.getColumnCount(); k++) {
                    int t = c.getType(k);
                    if (t == Cursor.FIELD_TYPE_NULL) continue;
                    String v = t == Cursor.FIELD_TYPE_BLOB ? new String(c.getBlob(k)) : c.getString(k);
                    m.put(c.getColumnName(k), v.replace("\u0000", ""));
                }
                out.add(m);
                if (out.size() <= 5) log.append(m).append('\n');
            }
        }
        return out;
    }

    /** "нет", "есть" or "отключён"; a disabled package must still count as present for SmartTube. */
    static String state(Context ctx, String pkg) {
        try {
            ApplicationInfo a = ctx.getPackageManager().getPackageInfo(pkg, 0).applicationInfo;
            return a.enabled ? "есть" : "отключён";
        } catch (PackageManager.NameNotFoundException e) {
            return "нет";
        }
    }
}
