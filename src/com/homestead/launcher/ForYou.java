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

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Future;

/**
 * Titles for a profile, drawn from what it rated rather than from what is popular: TMDB's
 * recommendations for each rated title are added up, then ordered with the profile's
 * TasteModel. Needs a TMDB key; without one it has nothing to give. Not for two threads at once.
 */
final class ForYou {

    private static final int CHUNK = 40, PER_SEED = 3, WINDOW = 20;
    private static final Ranking.Config K = new Ranking.Config();
    private static final long KEEP_MS = 30L * 24L * 3600L * 1000L;
    private static final ExecutorService POOL = Net.pool(6);

    /** A title TMDB recommends for something rated, and how strongly, per person. */
    private static final class Cand {
        String key;
        double[] collab;
        double votes, base, score;
        Taste.Vote seed;
        int seedOwner;
        double best;
        /** The seed that counts most for each person, null where there is none. */
        Taste.Vote[] seeds;
        double[] bests;
        JSONObject info;
        Cinemeta.Title title;
        List<String> features;
    }

    private final Context c;
    private final String profile, kind, genre;
    private final String[] people;
    private final TasteModel[] models;
    /** Who made what was liked, with the title that says so and whose rating it is. */
    private final Map<String, Cand> lovedPeople = new HashMap<String, Cand>();
    private final Set<String> seenIds = new HashSet<String>();
    private final List<Cand> waiting = new ArrayList<Cand>();
    /** Loaded and not given yet: ranked by taste together. */
    private final List<Cand> ready = new ArrayList<Cand>();
    private final List<Cinemeta.Title> wild = new ArrayList<Cinemeta.Title>();
    private boolean started;
    private double seriesShare = 0.5;

    ForYou(Context c, String profile, String kind, String genre) {
        this.c = c.getApplicationContext();
        this.profile = profile;
        this.kind = kind;
        this.genre = genre;
        people = profile.equals(Taste.BOTH) ? new String[] {Taste.VINI, Taste.LENA} : new String[] {profile};
        models = new TasteModel[people.length];
        for (int i = 0; i < people.length; i++) models[i] = new TasteModel();
    }

    // ------------------------------------------------------------------ giving

    /** The next few dozen titles in order; empty when there are no more. */
    List<Cinemeta.Title> next() {
        if (!started) {
            started = true;
            if (Tmdb.available(c)) {
                start();
                findWild();
            }
        }
        while (true) {
            while (ready.size() < K.pool && !waiting.isEmpty()) {
                List<Cand> chunk = new ArrayList<Cand>(waiting.subList(0, Math.min(CHUNK, waiting.size())));
                waiting.subList(0, chunk.size()).clear();
                ready.addAll(load(chunk));
            }
            if (ready.isEmpty()) return new ArrayList<Cinemeta.Title>();
            List<Cinemeta.Title> out = order();
            if (!out.isEmpty()) return out;
        }
    }

    private void start() {
        SeenPicks.prune(c);
        File[] old = file("x").getParentFile().listFiles();
        if (old != null) for (File f : old) if (System.currentTimeMillis() - f.lastModified() >= KEEP_MS) f.delete();
        Map<String, Cand> all = new HashMap<String, Cand>();
        Set<String> known = new HashSet<String>();
        long now = System.currentTimeMillis();
        double share = 0;
        for (int p = 0; p < people.length; p++) {
            List<Taste.Vote> votes = Taste.votes(c, people[p]);
            int[] ratings = new int[votes.size()];
            double[] weights = new double[votes.size()];
            double liked = 0, series = 0;
            for (int i = 0; i < ratings.length; i++) {
                ratings[i] = votes.get(i).rating;
                weights[i] = weight(votes.get(i), now);
                if (weights[i] <= 0) continue;
                liked += weights[i];
                if ("series".equals(votes.get(i).type)) series += weights[i];
            }
            share += Ranking.seriesShare(series, liked) / people.length;
            List<Taste.Vote> seeds = new ArrayList<Taste.Vote>();
            for (int i : Ranking.seeds(ratings, weights, K)) seeds.add(votes.get(i));
            List<Future<JSONObject>> jobs = new ArrayList<Future<JSONObject>>();
            for (final Taste.Vote v : seeds) {
                jobs.add(POOL.submit(new Callable<JSONObject>() {
                    public JSONObject call() throws Exception { return seed(v.id); }
                }));
            }
            for (int s = 0; s < seeds.size(); s++) {
                JSONObject o;
                try { o = jobs.get(s).get(); } catch (Exception e) { continue; }
                Taste.Vote v = seeds.get(s);
                double w = weight(v, now);
                models[p].learn(features(o), w);
                if (w > 0) for (String f : features(o)) if (f.startsWith("p:") && !lovedPeople.containsKey(f)) {
                    Cand from = new Cand();
                    from.seed = v;
                    from.seedOwner = p;
                    lovedPeople.put(f, from);
                }
                known.add(o.optString("key"));
                JSONArray recs = o.optJSONArray("recs");
                for (int i = 0; recs != null && i < recs.length(); i++) {
                    JSONObject r = recs.optJSONObject(i);
                    if (r == null) continue;
                    String key = r.optString("key");
                    Cand cand = all.get(key);
                    if (cand == null) {
                        cand = new Cand();
                        cand.key = key;
                        cand.info = r;
                        cand.votes = r.optDouble("votes", 0);
                        cand.collab = new double[people.length];
                        cand.seeds = new Taste.Vote[people.length];
                        cand.bests = new double[people.length];
                        all.put(key, cand);
                    }
                    double add = Ranking.passedOn(w, i, K);
                    cand.collab[p] += add;
                    if (add > cand.bests[p]) { cand.bests[p] = add; cand.seeds[p] = v; }
                    if (add > cand.best) { cand.best = add; cand.seed = v; cand.seedOwner = p; }
                }
            }
        }
        if (K.calibrate) seriesShare = share;
        List<double[]> sums = new ArrayList<double[]>();
        for (Cand x : all.values()) {
            if (x.seed == null || x.votes < 30 || known.contains(x.key) || !passes(x.info)) continue;
            waiting.add(x);
            sums.add(x.collab);
        }
        Ranking.scale(sums, K);
        double max = 1e-9;
        for (Cand x : waiting) max = Math.max(max, blend(x.collab));
        for (Cand x : waiting) x.score = x.base = blend(x.collab) / max - popular(x.votes);
        sort(waiting);
    }

    private static double weight(Taste.Vote v, long now) {
        return Ranking.weight(v.rating, now - v.at, K);
    }

    /** "Juntos" is pulled well toward the lower of the two, so what both like comes first. */
    static double blend(double[] s) {
        if (s.length == 1) return s[0];
        return 0.25 * ((s[0] + s[1]) / 2) + 0.75 * Math.min(s[0], s[1]);
    }

    /** What is taken off a title everyone has seen: about 0.26 for twenty thousand votes, 0.12 for a hundred. */
    private static double popular(double votes) {
        return 0.06 * Math.log10(1 + Math.max(0, votes));
    }

    private static void sort(List<Cand> l) {
        Collections.sort(l, new Comparator<Cand>() {
            public int compare(Cand a, Cand b) { return Double.compare(b.score, a.score); }
        });
    }

    private List<Cand> load(List<Cand> chunk) {
        List<Future<JSONObject>> jobs = new ArrayList<Future<JSONObject>>();
        for (final Cand x : chunk) {
            jobs.add(POOL.submit(new Callable<JSONObject>() {
                public JSONObject call() throws Exception { return details(x.key, false); }
            }));
        }
        List<Cand> out = new ArrayList<Cand>();
        for (int i = 0; i < chunk.size(); i++) {
            Cand x = chunk.get(i);
            try { x.info = jobs.get(i).get(); } catch (Exception e) { continue; }
            x.title = title(x.info);
            if (!wanted(x.title)) continue;
            x.features = features(x.info);
            out.add(x);
        }
        return out;
    }

    /** Ranks what is ready and takes a screenful or so from the top. */
    private List<Cinemeta.Title> order() {
        List<List<String>> all = new ArrayList<List<String>>();
        for (Cand x : ready) all.add(x.features);
        Map<String, Integer> df = TasteModel.count(all);
        long day = System.currentTimeMillis() / 86400000L;
        Random rnd = new Random(day * 31 + profile.hashCode());
        List<double[]> content = new ArrayList<double[]>();
        for (Cand x : ready) {
            double[] s = new double[models.length];
            for (int p = 0; p < models.length; p++) s[p] = models[p].score(x.features, df, ready.size());
            content.add(s);
        }
        Ranking.scale(content, K);
        Map<String, ?> seen = SeenPicks.all(c);
        for (int i = 0; i < ready.size(); i++) {
            Cand x = ready.get(i);
            // x.base holds the recommendations less the popularity.
            x.score = x.base + blend(content.get(i)) + Ranking.rating(x.title.rating, x.votes, K)
                    - Ranking.passedOver((String) seen.get(SeenPicks.key(profile, x.title.id)), day)
                    + (rnd.nextDouble() - 0.5) * 0.08;
        }
        sort(ready);
        boolean[] series = new boolean[ready.size()];
        for (int i = 0; i < series.length; i++) series[i] = ready.get(i).title.series();
        List<Cand> mixed = new ArrayList<Cand>();
        for (int i : Ranking.mix(series, seriesShare)) mixed.add(ready.get(i));
        List<String> ids = new ArrayList<String>();
        for (Cand x : mixed) ids.add(x.seed.id);
        List<Cinemeta.Title> out = new ArrayList<Cinemeta.Title>();
        int given = 0;
        for (int i : spread(ids, PER_SEED, WINDOW)) {
            if (given++ >= CHUNK) break;
            Cand x = mixed.get(i);
            ready.remove(x);
            x.title.why = why(x);
            out.add(x.title);
            // One in ten comes from outside the taste, so it does not close in on itself.
            if (out.size() % 10 == 9) {
                while (!wild.isEmpty()) {
                    Cinemeta.Title t = wild.remove(0);
                    if (wanted(t)) { out.add(t); break; }
                }
            }
        }
        return out;
    }

    /** The order that keeps any one seed from filling a screen: at most `most` in each window while others remain. */
    static List<Integer> spread(List<String> seeds, int most, int window) {
        List<Integer> left = new ArrayList<Integer>(), out = new ArrayList<Integer>();
        for (int i = 0; i < seeds.size(); i++) left.add(i);
        while (!left.isEmpty()) {
            int take = 0;
            for (int i = 0; i < left.size(); i++) {
                int n = 0;
                for (int j = Math.max(0, out.size() - window + 1); j < out.size(); j++) {
                    if (seeds.get(out.get(j)).equals(seeds.get(left.get(i)))) n++;
                }
                if (n < most) { take = i; break; }
            }
            out.add(left.remove(take));
        }
        return out;
    }

    private String why(Cand x) {
        boolean pair = people.length == 2 && x.seeds[0] != null && x.seeds[1] != null;
        JSONArray who = x.info.optJSONArray("people");
        for (int i = 0; who != null && i < who.length(); i++) {
            JSONObject o = who.optJSONObject(i);
            Cand from = o == null || o.optInt("lead") != 1 ? null : lovedPeople.get("p:" + o.optInt("id"));
            // For both, one person's maker says less than a title from each.
            if (from != null && (!pair || shared(from.seed))) {
                return line(from, o.optString("name"), R.string.dc_why_person_love, R.string.dc_why_person_like,
                        R.string.dc_why_person_both_love, R.string.dc_why_person_both_like,
                        R.string.dc_why_person_one_love, R.string.dc_why_person_one_like);
            }
        }
        if (pair && !shared(x.seed)) return c.getString(R.string.dc_why_pair, part(x, 0), part(x, 1));
        return line(x, "", R.string.dc_why_love, R.string.dc_why_like, R.string.dc_why_both_love,
                R.string.dc_why_both_like, R.string.dc_why_one_love, R.string.dc_why_one_like);
    }

    private boolean shared(Taste.Vote v) {
        return Taste.vote(c, people[0], v.id) == Taste.vote(c, people[1], v.id);
    }

    private String part(Cand x, int p) {
        return c.getString(x.seeds[p].rating == Taste.LOVE ? R.string.dc_why_part_love : R.string.dc_why_part_like,
                DiscoverPanel.name(c, people[p]), seedName(x.seeds[p]));
    }

    private static String seedName(Taste.Vote v) {
        Where.Info pt = Where.cachedInfo(v.id);
        return pt != null && !pt.title.isEmpty() ? pt.title : v.name;
    }

    /** The line for a rated title: the strings take its name, whose rating it is and who made it. */
    private String line(Cand x, String maker, int love, int like, int bothLove, int bothLike, int oneLove, int oneLike) {
        String name = seedName(x.seed);
        boolean loved = x.seed.rating == Taste.LOVE;
        int s;
        if (people.length == 1) s = loved ? love : like;
        else if (shared(x.seed)) s = loved ? bothLove : bothLike;
        else s = loved ? oneLove : oneLike;
        return c.getString(s, name, DiscoverPanel.name(c, people[x.seedOwner]), maker);
    }

    // ------------------------------------------------------------------ the filter

    private boolean wanted(Cinemeta.Title t) {
        if (!t.id.startsWith("tt") || t.name.isEmpty() || !seenIds.add(t.id) || Taste.isLater(c, profile, t.id)) return false;
        return !Taste.settled(c, profile, t.id);
    }

    private boolean passes(JSONObject o) {
        boolean tv = o.optString("key").startsWith("tv/");
        List<String> g = genres(o);
        if (kind.equals(Explore.MOVIES) && tv || kind.equals(Explore.SERIES) && !tv) return false;
        if (kind.equals(Explore.ANIMATION) && !g.contains("Animation")) return false;
        if (kind.equals(Explore.DOCS) && !g.contains("Documentary")) return false;
        return genre.isEmpty() || g.contains(genre);
    }

    // ------------------------------------------------------------------ outside the taste

    /** Well rated titles of a genre the profile does not go to, another one each day. */
    private void findWild() {
        if (waiting.isEmpty()) return;
        List<Integer> options = new ArrayList<Integer>();
        List<String> top = Taste.topGenres(c, profile, 5);
        for (int id : WILD) if (!top.contains(GENRES.get(id)[0])) options.add(id);
        if (options.isEmpty()) return;
        int day = (int) (System.currentTimeMillis() / 86400000L);
        int g = options.get(Math.abs((day + profile.hashCode()) % options.size()));
        List<Cand> found = new ArrayList<Cand>();
        for (String type : new String[] {"movie", "tv"}) {
            try {
                JSONArray a = Tmdb.get(c, "/discover/" + type + "?sort_by=vote_average.desc&vote_count.gte=300&with_genres="
                        + g + "&page=" + (day % 3 + 1)).optJSONArray("results");
                for (int i = 0; a != null && i < a.length(); i++) {
                    JSONObject r = a.getJSONObject(i);
                    Cand x = new Cand();
                    x.key = type + "/" + r.getInt("id");
                    x.info = new JSONObject().put("key", x.key).put("genres", r.optJSONArray("genre_ids"));
                    if (passes(x.info)) found.add(x);
                }
            } catch (Exception ignored) { }
        }
        Collections.shuffle(found, new Random(day));
        for (Cand x : found.subList(0, Math.min(12, found.size()))) {
            try {
                Cinemeta.Title t = title(details(x.key, false));
                t.why = c.getString(R.string.dc_why_wild);
                wild.add(t);
            } catch (Exception ignored) { }
        }
    }

    // ------------------------------------------------------------------ TMDB

    private static final int[] WILD = {12, 16, 35, 80, 99, 18, 10751, 9648, 37};
    private static final Map<Integer, String[]> GENRES = new HashMap<Integer, String[]>();
    static {
        Object[][] all = { {28, "Action"}, {12, "Adventure"}, {16, "Animation"}, {35, "Comedy"}, {80, "Crime"},
                {99, "Documentary"}, {18, "Drama"}, {10751, "Family"}, {14, "Fantasy"}, {36, "History"},
                {27, "Horror"}, {10402, "Music"}, {9648, "Mystery"}, {10749, "Romance"}, {878, "Sci-Fi"},
                {53, "Thriller"}, {10752, "War"}, {37, "Western"}, {10759, "Action", "Adventure"},
                {10762, "Family"}, {10763, "News"}, {10764, "Reality-TV"}, {10765, "Sci-Fi", "Fantasy"},
                {10767, "Talk-Show"}, {10768, "War"} };
        for (Object[] a : all) GENRES.put((Integer) a[0], Arrays.copyOfRange(a, 1, a.length, String[].class));
    }

    /** Cinemeta's names for the TMDB genre ids of a title. */
    private static List<String> genres(JSONObject o) {
        List<String> out = new ArrayList<String>();
        JSONArray a = o.optJSONArray("genres");
        for (int i = 0; a != null && i < a.length(); i++) {
            String[] names = GENRES.get(a.optInt(i));
            if (names != null) for (String n : names) if (!out.contains(n)) out.add(n);
        }
        return out;
    }

    private static Cinemeta.Title title(JSONObject o) {
        Cinemeta.Title t = new Cinemeta.Title();
        t.id = o.optString("imdb");
        t.name = o.optString("name");
        t.type = o.optString("key").startsWith("tv/") ? "series" : "movie";
        t.year = o.optString("year");
        t.desc = o.optString("desc");
        t.rating = Math.round(o.optDouble("rating", 0) * 10) / 10f;
        t.genres = genres(o).toArray(new String[0]);
        t.poster = "https://images.metahub.space/poster/small/" + t.id + "/img";
        return t;
    }

    private static List<String> features(JSONObject o) {
        Set<String> out = new HashSet<String>();
        List<String> g = genres(o);
        Collections.sort(g);
        for (int i = 0; i < g.size(); i++) {
            out.add("g:" + g.get(i));
            for (int j = i + 1; j < g.size(); j++) out.add("x:" + g.get(i) + "+" + g.get(j));
        }
        if (o.optString("year").length() == 4) out.add("d:" + o.optString("year").substring(0, 3));
        if (!o.optString("lang").isEmpty()) out.add("l:" + o.optString("lang"));
        add(out, "o:", o.optJSONArray("countries"));
        add(out, "k:", o.optJSONArray("themes"));
        add(out, "c:", o.optJSONArray("cast"));
        JSONArray who = o.optJSONArray("people");
        for (int i = 0; who != null && i < who.length(); i++) out.add("p:" + who.optJSONObject(i).optInt("id"));
        return new ArrayList<String>(out);
    }

    private static void add(Set<String> out, String prefix, JSONArray a) {
        for (int i = 0; a != null && i < a.length(); i++) out.add(prefix + a.optString(i));
    }

    /** A rated title, found by its IMDb id, with what TMDB recommends for it. */
    private JSONObject seed(String imdb) throws Exception {
        if (!imdb.matches("tt\\d{5,12}")) throw new IOException("bad id");
        File f = file("find-" + imdb);
        JSONObject hit = read(f);
        if (hit == null) {
            JSONObject r = Tmdb.get(c, "/find/" + imdb + "?external_source=imdb_id");
            hit = new JSONObject();
            JSONArray m = r.optJSONArray("movie_results"), tv = r.optJSONArray("tv_results");
            if (m != null && m.length() > 0) hit.put("key", "movie/" + m.getJSONObject(0).getInt("id"));
            else if (tv != null && tv.length() > 0) hit.put("key", "tv/" + tv.getJSONObject(0).getInt("id"));
            write(f, hit);
        }
        if (!hit.has("key")) throw new IOException("not on TMDB");
        return details(hit.getString("key"), true);
    }

    /** The fingerprint of a title, kept on disk for a month; the rest of the answer is let go. */
    private JSONObject details(String key, boolean recs) throws Exception {
        File f = file((recs ? "seed2-" : "") + key.replace('/', '-'));
        JSONObject o = read(f);
        if (o != null) return o;
        boolean tv = key.startsWith("tv/");
        JSONObject r = Tmdb.get(c, "/" + key + "?language=en-US&append_to_response=keywords,credits,external_ids"
                + (recs ? ",recommendations" : ""));
        String date = r.optString(tv ? "first_air_date" : "release_date");
        o = new JSONObject().put("key", key).put("name", r.optString(tv ? "name" : "title"))
                .put("imdb", r.optJSONObject("external_ids") == null ? "" : r.getJSONObject("external_ids").optString("imdb_id"))
                .put("year", date.length() >= 4 ? date.substring(0, 4) : "").put("desc", r.optString("overview"))
                .put("rating", r.optDouble("vote_average", 0)).put("lang", r.optString("original_language"))
                .put("genres", ids(r.optJSONArray("genres"), 10));
        JSONArray countries = new JSONArray(), a = r.optJSONArray("production_countries");
        for (int i = 0; a != null && i < a.length() && i < 3; i++) countries.put(a.getJSONObject(i).optString("iso_3166_1"));
        o.put("countries", countries);
        JSONObject k = r.optJSONObject("keywords");
        o.put("themes", ids(k == null ? null : k.optJSONArray(tv ? "results" : "keywords"), 30));
        JSONObject credits = r.optJSONObject("credits");
        o.put("cast", ids(credits == null ? null : credits.optJSONArray("cast"), 5));
        if (recs) {
            JSONArray names = new JSONArray();
            a = credits == null ? null : credits.optJSONArray("cast");
            for (int i = 0; a != null && i < a.length() && i < 4; i++) names.put(a.getJSONObject(i).optString("name"));
            o.put("castNames", names).put("seasons", r.optInt("number_of_seasons")).put("status", r.optString("status"));
        }
        Map<Integer, JSONObject> who = new LinkedHashMap<Integer, JSONObject>();
        a = r.optJSONArray("created_by");
        for (int i = 0; a != null && i < a.length(); i++) person(who, a.getJSONObject(i), true);
        a = credits == null ? null : credits.optJSONArray("crew");
        for (int i = 0; a != null && i < a.length(); i++) {
            String job = a.getJSONObject(i).optString("job");
            if (job.equals("Director")) person(who, a.getJSONObject(i), !tv);
            else if (job.equals("Writer") || job.equals("Screenplay")) person(who, a.getJSONObject(i), false);
        }
        o.put("people", new JSONArray(who.values()));
        if (recs) {
            JSONArray out = new JSONArray();
            JSONObject rec = r.optJSONObject("recommendations");
            a = rec == null ? null : rec.optJSONArray("results");
            for (int i = 0; a != null && i < a.length(); i++) {
                JSONObject x = a.getJSONObject(i);
                out.put(new JSONObject().put("key", x.optString("media_type", tv ? "tv" : "movie") + "/" + x.getInt("id"))
                        .put("genres", x.optJSONArray("genre_ids")).put("votes", x.optDouble("vote_count", 0)));
            }
            o.put("recs", out);
        }
        write(f, o);
        return o;
    }

    /** What a title's page shows beyond the catalogue: who made it, who is in it, its seasons and what is like it. */
    JSONObject page(String imdb) throws Exception {
        if (!Tmdb.available(c)) throw new IOException("no TMDB key");
        return seed(imdb);
    }

    /** What TMDB recommends for a title, in the order of the profile's taste, without what it rated or hid. */
    List<Cinemeta.Title> like(JSONObject page) {
        if (!started) { started = true; start(); }
        List<Cand> list = new ArrayList<Cand>();
        JSONArray recs = page.optJSONArray("recs");
        for (int i = 0; recs != null && i < recs.length(); i++) {
            Cand x = new Cand();
            x.info = recs.optJSONObject(i);
            x.key = x.info.optString("key");
            x.score = 1 / (1 + i / 10.0);
            list.add(x);
        }
        list = load(list);
        List<List<String>> all = new ArrayList<List<String>>();
        for (Cand x : list) all.add(x.features);
        Map<String, Integer> df = TasteModel.count(all);
        double max = 1e-9;
        double[] fit = new double[list.size()];
        for (int i = 0; i < fit.length; i++) {
            double[] s = new double[models.length];
            for (int p = 0; p < s.length; p++) s[p] = models[p].score(list.get(i).features, df, list.size());
            fit[i] = blend(s);
            max = Math.max(max, Math.abs(fit[i]));
        }
        for (int i = 0; i < fit.length; i++) list.get(i).score += fit[i] / max;
        sort(list);
        List<Cinemeta.Title> out = new ArrayList<Cinemeta.Title>();
        for (Cand x : list) if (out.size() < 14) out.add(x.title);
        return out;
    }

    private static JSONArray ids(JSONArray a, int most) {
        JSONArray out = new JSONArray();
        for (int i = 0; a != null && i < a.length() && i < most; i++) out.put(a.optJSONObject(i).optInt("id"));
        return out;
    }

    private static void person(Map<Integer, JSONObject> who, JSONObject p, boolean lead) throws Exception {
        JSONObject o = who.get(p.getInt("id"));
        if (o == null) who.put(p.getInt("id"), o = new JSONObject().put("id", p.getInt("id")).put("name", p.optString("name")));
        if (lead) o.put("lead", 1);
    }

    // ------------------------------------------------------------------ the disk cache

    private File file(String name) {
        File dir = new File(c.getCacheDir(), "foryou");
        dir.mkdirs();
        return new File(dir, name + ".json");
    }

    private static JSONObject read(File f) {
        if (!f.isFile()) return null;
        if (System.currentTimeMillis() - f.lastModified() >= KEEP_MS || f.length() > 512 * 1024) { f.delete(); return null; }
        try {
            byte[] data = new byte[(int) f.length()];
            java.io.DataInputStream in = new java.io.DataInputStream(new FileInputStream(f));
            try { in.readFully(data); } finally { in.close(); }
            return new JSONObject(new String(data, "UTF-8"));
        } catch (Exception e) {
            return null;
        }
    }

    private static void write(File f, JSONObject o) {
        try {
            File tmp = File.createTempFile("new", ".tmp", f.getParentFile());
            FileOutputStream out = new FileOutputStream(tmp);
            try { out.write(o.toString().getBytes("UTF-8")); } finally { out.close(); }
            if (!tmp.renameTo(f)) tmp.delete();
        } catch (IOException ignored) { }
    }
}
