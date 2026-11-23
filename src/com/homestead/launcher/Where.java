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
import android.content.Intent;
import android.content.pm.PackageManager;
import android.net.Uri;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.IOException;
import java.net.URI;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Where a title can be watched in Brazil, and how to open it in the app that has it.
 * Offers come from JustWatch's public GraphQL endpoint (unofficial: it may change without
 * notice), matched to the exact IMDb id. Only the six services below are kept, and only
 * links whose host fits the service, so a response cannot send the TV to another address.
 *
 * The query, the host checks and the link clean-up follow Pixel-TV's WatchAvailability
 * (MIT), adapted to Fire OS package names.
 */
final class Where {

    /** Service key, display name, Fire OS package. */
    static final String[][] SERVICES = {
            {"netflix", "Netflix", "com.netflix.ninja"},
            {"prime", "Prime Video", "com.amazon.firebat"},
            {"apple", "Apple TV", "com.apple.atve.amazon.appletv"},
            {"globoplay", "Globoplay", "com.globo.globotv"},
            {"max", "HBO Max", "com.hbo.hbonow"},
            {"disney", "Disney+", "com.disney.disneyplus"},
            {"crunchyroll", "Crunchyroll", "com.crunchyroll.crunchyroid"},
            {"pluto", "Pluto TV", "tv.pluto.android"},
            {"claro", "Claro tv+", "br.com.claro.now.smarttvclient"},
    };

    static final String STREMIO_PKG = "com.stremio.one";
    static final String YOUTUBE_PKG = "com.amazon.firetv.youtube";

    private Where() { }

    static final class Offer {
        final String service, name, pkg, url, kind;
        final boolean channel;
        final String channelName;

        Offer(String service, String name, String pkg, String url, String kind,
              boolean channel, String channelName) {
            this.service = service; this.name = name; this.pkg = pkg; this.url = url;
            this.kind = kind; this.channel = channel; this.channelName = channelName;
        }
    }

    static boolean installed(Context c, String pkg) {
        try {
            c.getPackageManager().getPackageInfo(pkg, 0);
            return true;
        } catch (PackageManager.NameNotFoundException e) {
            return false;
        }
    }

    // ------------------------------------------------------------------ lookup

    /** The Portuguese title and synopsis of a title, when JustWatch has them. */
    static final class Info {
        final String title, desc;
        Info(String title, String desc) { this.title = title; this.desc = desc; }
    }

    /** What one lookup brings: the offers and the Portuguese text. */
    static final class Result {
        final List<Offer> offers;
        final Info info;
        Result(List<Offer> offers, Info info) { this.offers = offers; this.info = info; }
    }

    private static final java.util.Map<String, Info> INFO = new java.util.LinkedHashMap<String, Info>(64, 0.75f, true) {
        @Override protected boolean removeEldestEntry(java.util.Map.Entry<String, Info> e) { return size() > 400; }
    };

    // The text is also kept in a file, so a list opens in Portuguese on the next start too.
    private static boolean loaded, saveQueued;
    private static java.io.File infoFile;

    /** Reads the saved Portuguese text once; safe to call from anywhere, as often as wanted. */
    static synchronized void load(android.content.Context c) {
        if (loaded) return;
        loaded = true;
        infoFile = new java.io.File(c.getApplicationContext().getCacheDir(), "info-pt.json");
        try {
            java.io.FileInputStream in = new java.io.FileInputStream(infoFile);
            byte[] b = new byte[(int) Math.min(infoFile.length(), 512 * 1024)];
            int n = 0;
            try { while (n < b.length) { int r = in.read(b, n, b.length - n); if (r < 0) break; n += r; } }
            finally { in.close(); }
            JSONObject o = new JSONObject(new String(b, 0, n, "UTF-8"));
            java.util.Iterator<String> it = o.keys();
            while (it.hasNext()) {
                String id = it.next();
                JSONArray v = o.optJSONArray(id);
                if (v != null && !INFO.containsKey(id)) INFO.put(id, new Info(v.optString(0), v.optString(1)));
            }
        } catch (Exception ignored) { }
    }

    /** Writes the text a few seconds after the last change, off the main thread. */
    private static synchronized void queueSave() {
        if (saveQueued || infoFile == null) return;
        saveQueued = true;
        new Thread(new Runnable() {
            public void run() {
                try { Thread.sleep(5000); } catch (InterruptedException ignored) { }
                JSONObject o = new JSONObject();
                synchronized (Where.class) {
                    saveQueued = false;
                    for (java.util.Map.Entry<String, Info> e : INFO.entrySet()) {
                        Info i = e.getValue();
                        // A title with no text is not kept: it may have some another day.
                        if (i.title.isEmpty() && i.desc.isEmpty()) continue;
                        try { o.put(e.getKey(), new JSONArray().put(i.title).put(i.desc)); } catch (Exception ignored) { }
                    }
                }
                java.io.File tmp = new java.io.File(infoFile.getPath() + ".tmp");
                try {
                    java.io.FileOutputStream out = new java.io.FileOutputStream(tmp);
                    try { out.write(o.toString().getBytes("UTF-8")); } finally { out.close(); }
                    if (!tmp.renameTo(infoFile)) { infoFile.delete(); tmp.renameTo(infoFile); }
                } catch (Exception ignored) { tmp.delete(); }
            }
        }).start();
    }

    /** The Portuguese text already fetched for a title, or null. */
    static synchronized Info cachedInfo(String imdbId) { return INFO.get(imdbId); }

    // ------------------------------------------------------------------ the breaker

    private static long justWatchOffUntil;

    /**
     * JustWatch answering 403 or 429 means it has stopped serving this client; asking again
     * only prolongs that. Calls to it are skipped for half an hour.
     */
    static synchronized boolean justWatchOff() {
        return System.currentTimeMillis() < justWatchOffUntil;
    }

    private static synchronized void noteJustWatch(IOException e) {
        String m = e.getMessage();
        if (m != null && (m.startsWith("HTTP 403") || m.startsWith("HTTP 429"))) {
            justWatchOffUntil = System.currentTimeMillis() + 30L * 60L * 1000L;
        }
    }

    private static long infoOffUntil;

    private static synchronized boolean infoOff() {
        return System.currentTimeMillis() < infoOffUntil;
    }

    private static synchronized void noteInfo(IOException e) {
        String m = e.getMessage();
        if (m != null && (m.startsWith("HTTP 403") || m.startsWith("HTTP 429"))) {
            infoOffUntil = System.currentTimeMillis() + 30L * 60L * 1000L;
        }
    }

    private static void remember(String imdbId, Info info) {
        synchronized (Where.class) { INFO.put(imdbId, info); }
        queueSave();
    }

    // ------------------------------------------------------------------ lookups

    /**
     * What the title page needs: where it can be watched and the Portuguese text. JustWatch is
     * asked for the offers, since its links open the title itself in the app; TMDB, when it has
     * a key, gives the Portuguese text and stands in for the offers if JustWatch fails or has
     * none (those open the app, not the title). Fails only when neither answered.
     */
    static Result lookup(Context c, String imdbId, String title) throws IOException {
        Tmdb.Data tmdb = null;
        if (Tmdb.available(c)) {
            try { tmdb = Tmdb.fetch(c, imdbId, true); } catch (Exception ignored) { }
        }
        List<Offer> offers = null;
        Info jwInfo = null;
        IOException jwFailure = null;
        if (justWatchOff()) {
            jwFailure = new IOException("JustWatch is off");
        } else {
            try {
                JSONObject root = request(imdbId, title);
                offers = parse(root, imdbId);
                jwInfo = infoOf(root, imdbId);
            } catch (IOException e) {
                noteJustWatch(e);
                jwFailure = e;
            }
        }
        if (offers == null && tmdb == null && jwFailure != null) throw jwFailure;
        if ((offers == null || offers.isEmpty()) && tmdb != null) offers = tmdb.offers;
        if (offers == null) offers = new ArrayList<Offer>();
        Info info = tmdb != null && tmdb.found && (!tmdb.title.isEmpty() || !tmdb.desc.isEmpty())
                ? new Info(tmdb.title, tmdb.desc) : jwInfo;
        if (info != null) remember(imdbId, info);
        return new Result(offers, info);
    }

    /**
     * Only the Portuguese text, for a list. TMDB answers it exactly by IMDb id and without any
     * of JustWatch's volume, so it comes first when there is a key; JustWatch is the reserve.
     * A title neither has text for is remembered too, so it is not asked for again.
     */
    static Info info(Context c, String imdbId, String title) throws IOException {
        Info hit = cachedInfo(imdbId);
        if (hit != null) return hit;
        if (Tmdb.available(c)) {
            try {
                Tmdb.Data d = Tmdb.fetch(c, imdbId, false);
                if (d.found && (!d.title.isEmpty() || !d.desc.isEmpty())) {
                    Info i = new Info(d.title, d.desc);
                    remember(imdbId, i);
                    return i;
                }
            } catch (IOException ignored) { }
        }
        if (justWatchOff() || infoOff()) throw new IOException("JustWatch is off");
        Info got;
        try {
            got = infoOf(request(imdbId, title), imdbId);
        } catch (IOException e) {
            // A refusal here is for the text of a list only: it must not turn off the offers.
            noteInfo(e);
            throw e;
        }
        if (got == null) got = new Info("", "");
        remember(imdbId, got);
        return got;
    }

    private static Info infoOf(JSONObject root, String imdbId) {
        JSONObject data = root.optJSONObject("data");
        JSONObject popular = data == null ? null : data.optJSONObject("popularTitles");
        JSONArray edges = popular == null ? null : popular.optJSONArray("edges");
        if (edges == null) return null;
        for (int i = 0; i < edges.length(); i++) {
            JSONObject edge = edges.optJSONObject(i);
            JSONObject node = edge == null ? null : edge.optJSONObject("node");
            JSONObject content = node == null ? null : node.optJSONObject("content");
            JSONObject ids = content == null ? null : content.optJSONObject("externalIds");
            if (ids == null || !imdbId.equals(ids.optString("imdbId"))) continue;
            String t = content.optString("title", ""), d = content.optString("shortDescription", "");
            if (t.isEmpty() && d.isEmpty()) return null;
            return new Info(t, d);
        }
        return null;
    }

    private static JSONObject request(String imdbId, String title) throws IOException {
        if (justWatchOff()) throw new IOException("JustWatch is off");
        if (imdbId == null || !imdbId.matches("tt\\d{5,12}")) throw new IOException("bad id");
        try {
            String query = "query($title:String!){popularTitles(country:\"BR\",filter:{searchQuery:$title},first:8)"
                    + "{edges{node{content(country:\"BR\",language:\"pt-BR\"){title shortDescription externalIds{imdbId}}"
                    + " ... on MovieOrShow{offers(country:\"BR\",platform:WEB){package{clearName technicalName}"
                    + " standardWebURL monetizationType}}}}}}";
            JSONObject body = new JSONObject().put("query", query)
                    .put("variables", new JSONObject().put("title", title));
            return new JSONObject(Net.post("https://apis.justwatch.com/graphql", body.toString(), 1024 * 1024));
        } catch (org.json.JSONException e) {
            throw new IOException("bad response");
        }
    }

    /** One offer per service, the cheapest way first. */
    static List<Offer> find(String imdbId, String title) throws IOException {
        return parse(request(imdbId, title), imdbId);
    }

    static List<Offer> parse(JSONObject root, String imdbId) {
        Map<String, Offer> best = new LinkedHashMap<String, Offer>();
        JSONObject data = root.optJSONObject("data");
        JSONObject popular = data == null ? null : data.optJSONObject("popularTitles");
        JSONArray edges = popular == null ? null : popular.optJSONArray("edges");
        if (edges == null) return new ArrayList<Offer>();
        for (int i = 0; i < edges.length(); i++) {
            JSONObject edge = edges.optJSONObject(i);
            JSONObject node = edge == null ? null : edge.optJSONObject("node");
            JSONObject content = node == null ? null : node.optJSONObject("content");
            JSONObject ids = content == null ? null : content.optJSONObject("externalIds");
            if (ids == null || !imdbId.equals(ids.optString("imdbId"))) continue;
            JSONArray offers = node.optJSONArray("offers");
            if (offers == null) continue;
            for (int j = 0; j < offers.length(); j++) {
                JSONObject o = offers.optJSONObject(j);
                JSONObject pkg = o == null ? null : o.optJSONObject("package");
                if (pkg == null) continue;
                String kind = o.optString("monetizationType");
                if (!(kind.equals("FLATRATE") || kind.equals("FREE") || kind.equals("ADS")
                        || kind.equals("RENT") || kind.equals("BUY"))) continue;
                String url = o.optString("standardWebURL");
                String tech = pkg.optString("technicalName").toLowerCase(Locale.ROOT);
                String svc = serviceFor(tech, url);
                if (svc.isEmpty()) continue;
                String link = cleanLink(svc, url);
                if (link.isEmpty()) continue;
                boolean channel = svc.equals("prime") && !tech.equals("amazonprimevideo")
                        && !tech.equals("amazonprimevideowithads") && !tech.equals("amazon");
                String[] s = service(svc);
                Offer cand = new Offer(svc, s[1], s[2], link, kind, channel, pkg.optString("clearName"));
                Offer old = best.get(svc);
                if (old == null || rank(cand) < rank(old)) best.put(svc, cand);
            }
        }
        List<Offer> out = new ArrayList<Offer>();
        for (String[] s : SERVICES) {
            Offer o = best.get(s[0]);
            if (o != null) out.add(o);
        }
        return byUse(out);
    }

    /** What is included or free first, then channels, then rent and buy; the usual order within each. */
    static List<Offer> byUse(List<Offer> in) {
        java.util.Collections.sort(in, new java.util.Comparator<Offer>() {
            public int compare(Offer a, Offer b) { return rank(a) - rank(b); }
        });
        return in;
    }

    private static int rank(Offer o) {
        if (o.channel) return 2;
        if (o.kind.equals("RENT") || o.kind.equals("BUY")) return 3;
        return 0;
    }

    static String[] service(String key) {
        for (String[] s : SERVICES) if (s[0].equals(key)) return s;
        return new String[] {key, key, ""};
    }

    private static String serviceFor(String tech, String url) {
        try {
            URI uri = new URI(url);
            if (!"https".equals(uri.getScheme()) || uri.getUserInfo() != null || uri.getPort() != -1) return "";
            String host = uri.getHost();
            if (host == null) return "";
            if ((host.equals("www.netflix.com") || host.equals("netflix.com")) && tech.startsWith("netflix")) return "netflix";
            if (host.equals("tv.apple.com") && (tech.equals("appletvplus") || tech.equals("itunes"))) return "apple";
            if ((host.equals("app.primevideo.com") || host.equals("www.primevideo.com") || host.equals("www.amazon.com")
                    || host.equals("www.amazon.com.br") || host.equals("watch.amazon.com")) && tech.startsWith("amazon")) return "prime";
            if (host.equals("globoplay.globo.com") && tech.equals("globoplay")) return "globoplay";
            if ((host.equals("www.max.com") || host.equals("play.max.com") || host.equals("www.hbomax.com")
                    || host.equals("play.hbomax.com")) && (tech.equals("max") || tech.equals("hbomax"))) return "max";
            if ((host.equals("www.disneyplus.com") || host.equals("www.disneyplus.com.br")) && tech.equals("disneyplus")) return "disney";
            // JustWatch's Crunchyroll links are often an affiliate redirect to the real address.
            if ((host.equals("www.crunchyroll.com") || host.equals("crunchyroll.com") || host.equals("crunchyroll.pxf.io"))
                    && tech.equals("crunchyroll")) return "crunchyroll";
            if ((host.equals("pluto.tv") || host.equals("www.pluto.tv")) && tech.equals("plutotv")) return "pluto";
        } catch (Exception ignored) { }
        return "";
    }

    private static String cleanLink(String svc, String url) {
        try {
            URI uri = new URI(url);
            String path = uri.getPath();
            if (svc.equals("netflix")) {
                Matcher m = Pattern.compile("/(?:title|watch)/(\\d+)").matcher(path);
                return m.find() ? "https://www.netflix.com/title/" + m.group(1) : "";
            }
            if (svc.equals("prime")) {
                if (uri.getHost().equals("app.primevideo.com")) return uri.toString();
                if (uri.getHost().equals("www.primevideo.com")) {
                    return new URI("https", "app.primevideo.com", path, uri.getQuery(), null).toString();
                }
                Matcher m = Pattern.compile("/(?:detail|dp|gp/video/detail)/([A-Za-z0-9.\\-]+)").matcher(path);
                return m.find() ? "https://app.primevideo.com/detail?gti=" + m.group(1) : "";
            }
            if (svc.equals("crunchyroll")) return crunchyrollLink(uri);
            return new URI("https", uri.getHost(), path, null, null).toString();
        } catch (Exception ignored) {
            return "";
        }
    }

    /**
     * The Crunchyroll app takes only its own scheme, not the web address JustWatch lists. The
     * address is found under the affiliate redirect's "u" argument when there is one, its
     * language prefix dropped, and a /watch/ID or /series/ID turned into crunchyroll://watch/ID
     * or crunchyroll://series/ID (the series link opens the show's page; both were seen to
     * be taken by the app on a Fire TV Stick).
     */
    private static String crunchyrollLink(URI uri) throws Exception {
        URI real = uri;
        if ("crunchyroll.pxf.io".equals(uri.getHost())) {
            String q = uri.getRawQuery();
            if (q == null) return "";
            String target = null;
            for (String part : q.split("&")) {
                if (part.startsWith("u=")) target = java.net.URLDecoder.decode(part.substring(2), "UTF-8");
            }
            if (target == null) return "";
            real = new URI(target);
        }
        String host = real.getHost();
        if (!"https".equals(real.getScheme()) || host == null
                || !(host.equals("www.crunchyroll.com") || host.equals("crunchyroll.com"))) return "";
        String path = real.getPath() == null ? "" : real.getPath();
        Matcher m = Pattern.compile("^/(?:[a-z]{2}(?:-[a-z]{2})?/)?(watch|series)/([A-Za-z0-9]+)").matcher(path);
        return m.find() ? "crunchyroll://" + m.group(1) + "/" + m.group(2) : "";
    }

    // ------------------------------------------------------------------ opening

    /** The Stremio page of a title, where its sources are chosen. */
    static String stremioLink(Cinemeta.Title t) {
        if (!t.id.matches("tt\\d{5,12}")) return "";
        return "stremio:///detail/" + (t.series() ? "series/" + t.id : "movie/" + t.id + "/" + t.id)
                + "?autoPlay=false";
    }

    /**
     * The trailer in the YouTube app: the video Cinemeta lists, or, when it lists none, the
     * YouTube search for the title's trailer.
     */
    static String trailerLink(Cinemeta.Title t, String shownName) {
        if (!t.trailer.isEmpty()) return "https://www.youtube.com/watch?v=" + t.trailer;
        try {
            String q = java.net.URLEncoder.encode(shownName + " trailer", "UTF-8");
            return "https://www.youtube.com/results?search_query=" + q;
        } catch (java.io.UnsupportedEncodingException e) {
            return "";
        }
    }

    /**
     * Opens a link in an app. Returns false when the app could not take it, so the caller can
     * say so; the app itself is then started as a fallback.
     */
    static boolean open(Context c, String pkg, String link) {
        try {
            if (link != null && !link.isEmpty()) {
                Intent i = new Intent(Intent.ACTION_VIEW, Uri.parse(link)).setPackage(pkg)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                // Netflix's TV app routes an outside link only with this source.
                if (pkg.equals("com.netflix.ninja")) i.putExtra("source", "30");
                if (i.resolveActivity(c.getPackageManager()) != null) {
                    c.startActivity(i);
                    return true;
                }
            }
            Intent launch = c.getPackageManager().getLeanbackLaunchIntentForPackage(pkg);
            if (launch == null) launch = c.getPackageManager().getLaunchIntentForPackage(pkg);
            if (launch != null) {
                launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                c.startActivity(launch);
            }
        } catch (Throwable ignored) { }
        return false;
    }
}
