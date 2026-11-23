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
import android.content.pm.PackageManager;
import android.os.Environment;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * The official TMDB API, as the reserve for JustWatch and the source of the Portuguese title
 * and synopsis of the lists when a key is present. It takes a TMDB key (free for personal
 * use), read from /sdcard/Homestead/tmdb-key.txt: either the v3 "API Key" or the v4 "API Read
 * Access Token". Without the file every call here fails at once and the app behaves as it did
 * with JustWatch alone.
 *
 * What TMDB says about where to watch is which services have a title, not a link to it in each
 * app, so an offer from here opens the app and asks the person to search; JustWatch's offers,
 * when it answers, carry the direct link and are preferred.
 *
 * This product uses the TMDB API but is not endorsed or certified by TMDB. Where-to-watch data
 * is provided by JustWatch through TMDB.
 */
final class Tmdb {

    private static final String BASE = "https://api.themoviedb.org/3";

    private Tmdb() { }

    /** What one title yields: its Portuguese text and, if asked for, the offers in Brazil. */
    static final class Data {
        boolean found;
        String title = "", desc = "";
        List<Where.Offer> offers = new ArrayList<Where.Offer>();
    }

    private static String cachedKey;

    /** The key from the file, or null when there is none or storage cannot be read. */
    static synchronized String key(Context c) {
        // A key found is kept; with none, the file is looked at again each time (a stat), so a
        // key saved later takes effect without restarting the app.
        if (cachedKey != null) return cachedKey;
        try {
            if (c.checkSelfPermission("android.permission.READ_EXTERNAL_STORAGE") != PackageManager.PERMISSION_GRANTED) {
                return null;
            }
            File f = new File(new File(Environment.getExternalStorageDirectory(), "Homestead"), "tmdb-key.txt");
            if (f.isFile() && f.length() > 0 && f.length() < 2048) {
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
                String k = new String(data, "UTF-8").trim();
                int nl = k.indexOf('\n');
                if (nl > 0) k = k.substring(0, nl).trim();
                cachedKey = k.matches("[A-Za-z0-9._-]{20,}") ? k : null;
            }
        } catch (Exception ignored) {
            cachedKey = null;
        }
        return cachedKey;
    }

    static boolean available(Context c) { return key(c) != null; }

    private static JSONObject get(Context c, String path) throws IOException {
        String key = key(c);
        if (key == null) throw new IOException("no TMDB key");
        boolean token = key.startsWith("eyJ");
        String url = BASE + path + (token ? "" : (path.contains("?") ? "&" : "?") + "api_key=" + key);
        try {
            return new JSONObject(Net.getAuth(url, 512 * 1024, token ? key : null));
        } catch (org.json.JSONException e) {
            throw new IOException("bad TMDB response");
        }
    }

    /** The title found for an IMDb id, in Portuguese (Brazil), with its Brazilian offers if wanted. */
    static Data fetch(Context c, String imdbId, boolean withOffers) throws IOException {
        if (imdbId == null || !imdbId.matches("tt\\d{5,12}")) throw new IOException("bad id");
        Data d = new Data();
        try {
            JSONObject find = get(c, "/find/" + imdbId + "?external_source=imdb_id&language=pt-BR");
            JSONArray movies = find.optJSONArray("movie_results"), shows = find.optJSONArray("tv_results");
            String kind;
            JSONObject hit;
            if (movies != null && movies.length() > 0) { kind = "movie"; hit = movies.getJSONObject(0); }
            else if (shows != null && shows.length() > 0) { kind = "tv"; hit = shows.getJSONObject(0); }
            else return d;
            d.found = true;
            d.title = hit.optString(kind.equals("movie") ? "title" : "name", "");
            d.desc = hit.optString("overview", "");
            if (withOffers) {
                JSONObject prov = get(c, "/" + kind + "/" + hit.getInt("id") + "/watch/providers");
                JSONObject results = prov.optJSONObject("results");
                JSONObject br = results == null ? null : results.optJSONObject("BR");
                if (br != null) d.offers = offers(br);
            }
        } catch (org.json.JSONException e) {
            throw new IOException("bad TMDB response");
        }
        return d;
    }

    private static final String[][] KINDS = {
            {"flatrate", "FLATRATE"}, {"free", "FREE"}, {"ads", "ADS"}, {"rent", "RENT"}, {"buy", "BUY"} };

    /** One offer per service we know, from the best way TMDB lists for it. */
    private static List<Where.Offer> offers(JSONObject br) {
        List<Where.Offer> out = new ArrayList<Where.Offer>();
        for (String[] s : Where.SERVICES) {
            Where.Offer best = null;
            for (String[] k : KINDS) {
                JSONArray list = br.optJSONArray(k[0]);
                if (list == null || best != null) continue;
                for (int i = 0; i < list.length(); i++) {
                    JSONObject p = list.optJSONObject(i);
                    if (p != null && s[0].equals(serviceOf(p.optString("provider_name")))) {
                        best = new Where.Offer(s[0], s[1], s[2], "", k[1], false, "");
                        break;
                    }
                }
            }
            if (best != null) out.add(best);
        }
        return Where.byUse(out);
    }

    /** Our key for a TMDB provider name, or "". Amazon Channels are Prime Video's, not the service's. */
    static String serviceOf(String name) {
        String n = name == null ? "" : name.toLowerCase(Locale.ROOT);
        if (n.isEmpty() || n.contains("channel")) return "";
        if (n.contains("netflix")) return "netflix";
        if (n.contains("prime video")) return "prime";
        if (n.contains("apple tv")) return "apple";
        if (n.contains("globoplay")) return "globoplay";
        if (n.equals("max") || n.contains("hbo max")) return "max";
        if (n.contains("disney")) return "disney";
        if (n.contains("crunchyroll")) return "crunchyroll";
        if (n.contains("pluto")) return "pluto";
        if (n.contains("claro")) return "claro";
        return "";
    }
}
