/*
 * Homestead - a replacement home screen for Fire TV.
 * Copyright (C) 2026 Homestead contributors
 *
 * This program is free software: you can redistribute it and/or modify it under the terms
 * of the GNU General Public License as published by the Free Software Foundation, either
 * version 3 of the License, or (at your option) any later version. It is distributed in
 * the hope that it will be useful, but WITHOUT ANY WARRANTY; without even the implied
 * warranty of MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE. See the GNU General
 * Public License for more details. You should have received a copy of the GNU General
 * Public License along with this program. If not, see <https://www.gnu.org/licenses/>.
 */
package com.homestead.launcher;

import android.content.Context;
import android.util.JsonReader;
import android.util.JsonToken;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.net.URLEncoder;
import java.util.ArrayList;
import java.util.List;

/**
 * Stremio's public Cinemeta catalogue: search, one title's details, and the per-genre top
 * lists the recommendations draw on. IMDb ids throughout. The big responses (a genre list is
 * about 600 KB, mostly cast and episodes) are read as a stream and reduced to the handful of
 * fields kept, and the genre lists are cached on disk for a day.
 *
 * The endpoints and the idea of using them are those of Pixel-TV (MIT), rewritten here.
 */
final class Cinemeta {

    private static final String BASE = "https://v3-cinemeta.strem.io";
    private static final long CACHE_MS = 24L * 3600L * 1000L;

    private Cinemeta() { }

    static final class Title {
        String id = "", name = "", type = "movie", year = "", poster = "", desc = "", runtime = "", trailer = "", country = "";
        /** Why it was picked for the profile, in a line; "" when nothing says. */
        String why = "";
        float rating;
        String[] genres = new String[0];

        boolean series() { return "series".equals(type); }
    }

    // ------------------------------------------------------------------ search

    /** Movies and series matching a text, interleaved so both kinds show near the top. */
    static List<Title> search(String query) throws IOException {
        String q = URLEncoder.encode(query.trim(), "UTF-8").replace("+", "%20");
        List<Title> movies = list(BASE + "/catalog/movie/top/search=" + q + ".json", "movie", 512 * 1024, 20);
        List<Title> series = list(BASE + "/catalog/series/top/search=" + q + ".json", "series", 512 * 1024, 20);
        List<Title> out = new ArrayList<Title>();
        for (int i = 0; i < Math.max(movies.size(), series.size()) && out.size() < 16; i++) {
            if (i < movies.size()) out.add(movies.get(i));
            if (i < series.size() && out.size() < 16) out.add(series.get(i));
        }
        return out;
    }

    /** A catalogue response, read as it arrives; only the fields kept are ever built. */
    private static List<Title> list(String url, String type, int max, int cap) throws IOException {
        List<Title> out = new ArrayList<Title>();
        JsonReader r = new JsonReader(Net.reader(url, max));
        try {
            r.beginObject();
            while (r.hasNext()) {
                if (!"metas".equals(r.nextName())) { r.skipValue(); continue; }
                r.beginArray();
                while (r.hasNext()) {
                    Title t = readTitle(r);
                    t.type = type;
                    if (t.id.startsWith("tt") && !t.name.isEmpty()) out.add(t);
                    // A genre list is 50 titles of 12 KB each; stop once the wanted ones are in.
                    if (out.size() >= cap) return out;
                }
                r.endArray();
            }
            r.endObject();
        } finally {
            r.close();
        }
        return out;
    }

    // ------------------------------------------------------------------ one title

    /** The details of a title: genres, rating, synopsis, runtime. */
    static Title meta(String type, String id) throws IOException {
        JsonReader r = new JsonReader(Net.reader(BASE + "/meta/" + type + "/" + id + ".json", 4 * 1024 * 1024));
        try {
            r.beginObject();
            while (r.hasNext()) {
                if (!"meta".equals(r.nextName())) { r.skipValue(); continue; }
                Title t = readTitle(r);
                t.type = type;
                return t;
            }
        } finally {
            r.close();
        }
        throw new IOException("no meta");
    }

    // ------------------------------------------------------------------ paging

    /**
     * One page (up to 50) of the top list, from skip, optionally of one genre. Stremio's addon
     * protocol: extra arguments sit in the path, joined by "&".
     */
    static List<Title> page(String type, String genre, int skip) throws IOException {
        StringBuilder extra = new StringBuilder();
        if (genre != null && !genre.isEmpty()) extra.append("genre=").append(URLEncoder.encode(genre, "UTF-8").replace("+", "%20"));
        if (skip > 0) extra.append(extra.length() == 0 ? "" : "&").append("skip=").append(skip);
        String url = BASE + "/catalog/" + type + "/top" + (extra.length() == 0 ? "" : "/" + extra) + ".json";
        return list(url, type, 4 * 1024 * 1024, 50);
    }

    // ------------------------------------------------------------------ genre lists

    /**
     * The top titles of a genre, from the disk cache when it is under a day old. Genre names
     * are Cinemeta's own (Action, Comedy, Drama...).
     */
    static List<Title> top(Context c, String type, String genre) throws IOException {
        return top(c, type, genre, 0);
    }

    /** The same, starting skip titles down the list (0, 50, 100...). */
    static List<Title> top(Context c, String type, String genre, int skip) throws IOException {
        File f = new File(c.getCacheDir(), "cat-" + type + "-" + genre.replace(' ', '_') + (skip > 0 ? "-" + skip : "") + ".json");
        if (f.isFile() && System.currentTimeMillis() - f.lastModified() < CACHE_MS) {
            try { return readCache(f); } catch (Exception ignored) { }
        }
        List<Title> out = list(BASE + "/catalog/" + type + "/top/genre="
                + URLEncoder.encode(genre, "UTF-8").replace("+", "%20") + (skip > 0 ? "&skip=" + skip : "") + ".json", type, 4 * 1024 * 1024, 40);
        if (out.size() > 40) out = new ArrayList<Title>(out.subList(0, 40));
        if (!out.isEmpty()) {
            try { writeCache(f, out); } catch (Exception ignored) { }
        }
        return out;
    }

    private static void writeCache(File f, List<Title> list) throws Exception {
        JSONArray a = new JSONArray();
        for (Title t : list) {
            JSONArray g = new JSONArray();
            for (String s : t.genres) g.put(s);
            a.put(new JSONObject().put("i", t.id).put("n", t.name).put("t", t.type).put("y", t.year)
                    .put("p", t.poster).put("r", (double) t.rating).put("g", g));
        }
        FileOutputStream out = new FileOutputStream(f);
        try { out.write(a.toString().getBytes("UTF-8")); } finally { out.close(); }
    }

    private static List<Title> readCache(File f) throws Exception {
        byte[] data = new byte[(int) f.length()];
        FileInputStream in = new FileInputStream(f);
        try {
            int n = 0;
            while (n < data.length) {
                int r = in.read(data, n, data.length - n);
                if (r < 0) break;
                n += r;
            }
        } finally {
            in.close();
        }
        JSONArray a = new JSONArray(new String(data, "UTF-8"));
        List<Title> out = new ArrayList<Title>();
        for (int i = 0; i < a.length(); i++) {
            JSONObject o = a.getJSONObject(i);
            Title t = new Title();
            t.id = o.getString("i");
            t.name = o.getString("n");
            t.type = o.optString("t", "movie");
            t.year = o.optString("y", "");
            t.poster = o.optString("p", "");
            t.rating = (float) o.optDouble("r", 0);
            JSONArray g = o.optJSONArray("g");
            if (g != null) {
                t.genres = new String[g.length()];
                for (int j = 0; j < g.length(); j++) t.genres[j] = g.optString(j);
            }
            out.add(t);
        }
        return out;
    }

    // ------------------------------------------------------------------ the stream reader

    /** One title object; every field not kept is skipped without being built. */
    private static Title readTitle(JsonReader r) throws IOException {
        Title t = new Title();
        r.beginObject();
        while (r.hasNext()) {
            String k = r.nextName();
            JsonToken tok = r.peek();
            if ((k.equals("trailerStreams") || k.equals("trailers")) && tok == JsonToken.BEGIN_ARRAY) {
                // The first YouTube id; every other field of these entries is skipped.
                r.beginArray();
                while (r.hasNext()) {
                    if (r.peek() != JsonToken.BEGIN_OBJECT) { r.skipValue(); continue; }
                    r.beginObject();
                    while (r.hasNext()) {
                        String f = r.nextName();
                        if ((f.equals("ytId") || f.equals("source")) && r.peek() == JsonToken.STRING) {
                            String v = r.nextString();
                            if (t.trailer.isEmpty() && v.matches("[A-Za-z0-9_-]{6,20}")) t.trailer = v;
                        } else {
                            r.skipValue();
                        }
                    }
                    r.endObject();
                }
                r.endArray();
            } else if (k.equals("genres") && tok == JsonToken.BEGIN_ARRAY) {
                List<String> g = new ArrayList<String>();
                r.beginArray();
                while (r.hasNext()) {
                    if (r.peek() == JsonToken.STRING) g.add(r.nextString()); else r.skipValue();
                }
                r.endArray();
                t.genres = g.toArray(new String[0]);
            } else if (tok == JsonToken.STRING || tok == JsonToken.NUMBER) {
                String v = r.nextString();
                if (k.equals("id") || k.equals("imdb_id") && t.id.isEmpty()) t.id = v;
                else if (k.equals("name")) t.name = v;
                else if (k.equals("year") || k.equals("releaseInfo") && t.year.isEmpty()) t.year = year(v);
                else if (k.equals("poster")) t.poster = small(v);
                else if (k.equals("description")) t.desc = v;
                else if (k.equals("runtime")) t.runtime = v;
                else if (k.equals("country")) t.country = v;
                else if (k.equals("imdbRating")) {
                    try { t.rating = Float.parseFloat(v); } catch (NumberFormatException ignored) { }
                }
            } else {
                r.skipValue();
            }
        }
        r.endObject();
        return t;
    }

    private static String year(String v) {
        return v.length() >= 4 ? v.substring(0, 4) : v;
    }

    /** The small poster, about 15 KB, is plenty for a row of a list. */
    private static String small(String url) {
        return url.replace("/poster/medium/", "/poster/small/").replace("/poster/large/", "/poster/small/");
    }
}
