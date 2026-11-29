package com.homestead.launcher;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.*;

/**
 * Hides part of what was rated and counts how much of it "For you" brings back near the top.
 * The arithmetic is the app's (Ranking, TasteModel, ForYou.blend and spread); the loops around
 * it mirror ForYou.start and order, so keep them in step. The daily shuffle and the picks from
 * outside the taste are left out. The data comes from tools/replay_fetch.py. After build.sh:
 * javac -cp classes:$ANDROID_JAR -d /tmp/t tools/ReplayForYou.java
 * java -cp /tmp/t:classes:$ANDROID_JAR com.homestead.launcher.ReplayForYou data-dir
 */
public class ReplayForYou {

    static final class Title {
        String imdb;
        double rating;
        boolean series;
        List<String> features;
    }

    static final class Rec {
        String key;
        int place;
        double votes;
    }

    static final class Vote {
        String id;
        int rating;
        long at;
    }

    static final class Cand {
        String key, seed;
        double[] collab;
        double votes, base, score, best;
    }

    static final Map<String, Title> TITLES = new HashMap<String, Title>();
    static final Map<String, String> KEY = new HashMap<String, String>();
    static final Map<String, List<Rec>> RECS = new HashMap<String, List<Rec>>();
    static final Map<String, List<Vote>> VOTES = new HashMap<String, List<Vote>>();
    static final String[] PEOPLE = {Taste.VINI, Taste.LENA};
    static final int CHUNK = 40, DEPTH = 80, FOLDS = 5, REPEATS = 30;
    static long now;

    public static void main(String[] args) throws IOException {
        load(args[0]);
        LinkedHashMap<String, Ranking.Config> steps = new LinkedHashMap<String, Ranking.Config>();
        Ranking.Config k = old();
        steps.put("antes", k);
        k = copy(k); k.perPerson = true; steps.put("+1 escala por pessoa", k);
        k = copy(k); k.pool = 120; steps.put("+2 fila de 120", k);
        k = copy(k); k.dislikeSeeds = 15; k.dislikeSpread = 0.5; k.fadeDislikes = true; steps.put("+3 negativas", k);
        k = copy(k); k.priorVotes = 150; steps.put("+4 nota por votos", k);
        k = copy(k); k.calibrate = true; steps.put("+5 filmes/series", k);
        k = copy(k); k.seeds = 100; steps.put("+ 100 pontos de partida", k);
        report("PASSO A PASSO (acumulado)", steps);

        LinkedHashMap<String, Ranking.Config> tries = new LinkedHashMap<String, Ranking.Config>();
        tries.put("padrao do app", new Ranking.Config());
        for (int pool : new int[] {40, 80, 200}) { k = new Ranking.Config(); k.pool = pool; tries.put("fila " + pool, k); }
        for (int s : new int[] {60, 130}) { k = new Ranking.Config(); k.seeds = s; tries.put("pontos de partida " + s, k); }
        for (int v : new int[] {0, 500}) { k = new Ranking.Config(); k.priorVotes = v; tries.put("peso dos votos " + v, k); }
        k = new Ranking.Config(); k.calibrate = false; tries.put("sem calibrar", k);
        k = new Ranking.Config(); k.perPerson = false; tries.put("sem escala por pessoa", k);
        report("VARIACOES", tries);
    }

    static Ranking.Config old() {
        Ranking.Config k = new Ranking.Config();
        k.perPerson = false; k.pool = 40; k.seeds = 60; k.dislikeSeeds = Integer.MAX_VALUE; k.dislikeSpread = 1;
        k.fadeDislikes = false; k.priorVotes = 0; k.calibrate = false;
        return k;
    }

    static Ranking.Config copy(Ranking.Config a) {
        Ranking.Config k = new Ranking.Config();
        k.perPerson = a.perPerson; k.pool = a.pool; k.seeds = a.seeds; k.dislikeSeeds = a.dislikeSeeds;
        k.dislikeSpread = a.dislikeSpread; k.fadeDislikes = a.fadeDislikes;
        k.priorVotes = a.priorVotes; k.calibrate = a.calibrate;
        return k;
    }

    // ------------------------------------------------------------------ the measure

    static void report(String head, LinkedHashMap<String, Ranking.Config> configs) {
        System.out.println("\n" + head);
        for (String profile : Taste.IDS) {
            boolean both = profile.equals(Taste.BOTH);
            System.out.println("  [" + profile + "] "
                    + (both ? "no14 / no40 = favoritos escondidos dos dois que voltam; vini40 / lena40 = de cada um"
                            : "no14 / no40 = favoritos escondidos que voltam; alcance = quantos existem entre os candidatos")
                    + "; ruins40 = rejeitados escondidos que aparecem");
            for (Map.Entry<String, Ranking.Config> e : configs.entrySet()) {
                double[] sum = new double[8];
                int runs = 0;
                for (int rep = 0; rep < REPEATS; rep++) {
                    List<String> ids = hideable(profile);
                    Collections.shuffle(ids, new Random(1000 + rep));
                    for (int f = 0; f < FOLDS; f++) {
                        Set<String> hidden = new HashSet<String>();
                        for (int i = f; i < ids.size(); i += FOLDS) hidden.add(ids.get(i));
                        measure(profile, hidden, run(profile, hidden, e.getValue()), sum);
                        runs++;
                    }
                }
                for (int i = 0; i < sum.length; i++) sum[i] /= runs;
                if (both) System.out.printf(Locale.US, "    %-24s no14 %.2f  no40 %.2f (de %.1f)  vini40 %.2f  lena40 %.2f  ruins40 %.2f  series %2.0f%%%n",
                        e.getKey(), sum[0], sum[1], sum[2], sum[3], sum[4], sum[5], 100 * sum[6]);
                else System.out.printf(Locale.US, "    %-24s no14 %.2f  no40 %.2f (de %.1f)  alcance %.1f  ruins40 %.2f  series %2.0f%%  ndcg40 %.3f%n",
                        e.getKey(), sum[0], sum[1], sum[2], sum[3], sum[5], 100 * sum[6], sum[7]);
            }
        }
    }

    static Map<String, Integer> ratings(String person) {
        Map<String, Integer> m = new HashMap<String, Integer>();
        for (Vote v : VOTES.get(person)) m.put(v.id, v.rating);
        return m;
    }

    static List<String> hideable(String profile) {
        TreeSet<String> ids = new TreeSet<String>();
        for (String p : people(profile)) for (Vote v : VOTES.get(p)) if (v.rating != Taste.WATCHED) ids.add(v.id);
        return new ArrayList<String>(ids);
    }

    static String[] people(String profile) {
        return profile.equals(Taste.BOTH) ? PEOPLE : new String[] {profile};
    }

    static boolean good(Integer r) { return r != null && (r == Taste.LOVE || r == Taste.LIKE); }

    static void measure(String profile, Set<String> hidden, List<String> list, double[] sum) {
        boolean both = profile.equals(Taste.BOTH);
        Map<String, Integer> a = ratings(people(profile)[0]), b = both ? ratings(PEOPLE[1]) : a;
        int relevant = 0, reach = 0, series = 0;
        List<Integer> gains = new ArrayList<Integer>();
        for (String id : hidden) {
            if (good(a.get(id)) && good(b.get(id))) {
                relevant++;
                gains.add(both ? 1 : a.get(id) == Taste.LOVE ? 2 : 1);
                if (RECS_KEYS.contains(KEY.get(id))) reach++;
            }
        }
        double dcg = 0, ideal = 0;
        Collections.sort(gains, Collections.<Integer>reverseOrder());
        for (int i = 0; i < Math.min(40, gains.size()); i++) ideal += gains.get(i) / (Math.log(i + 2) / Math.log(2));
        for (int i = 0; i < Math.min(40, list.size()); i++) {
            Title t = TITLES.get(list.get(i));
            String id = t.imdb;
            if (t.series) series++;
            if (!hidden.contains(id)) continue;
            Integer x = a.get(id), y = b.get(id);
            if (good(x) && good(y)) {
                sum[1]++;
                if (i < 14) sum[0]++;
                dcg += (both ? 1 : x == Taste.LOVE ? 2 : 1) / (Math.log(i + 2) / Math.log(2));
            }
            if (both) {
                if (good(x) && (y == null || y != Taste.NO)) sum[3]++;
                if (good(y) && (x == null || x != Taste.NO)) sum[4]++;
            }
            if ((x != null && x == Taste.NO) || (y != null && y == Taste.NO)) sum[5]++;
        }
        sum[2] += relevant;
        if (!both) sum[3] += reach;
        sum[6] += series / (double) Math.max(1, Math.min(40, list.size()));
        sum[7] += ideal == 0 ? 0 : dcg / ideal;
    }

    static final Set<String> RECS_KEYS = new HashSet<String>();

    // ------------------------------------------------------------------ the pipeline, as in ForYou

    static List<String> run(String profile, Set<String> hidden, Ranking.Config k) {
        String[] people = people(profile);
        TasteModel[] models = new TasteModel[people.length];
        Map<String, Cand> all = new TreeMap<String, Cand>();
        Set<String> known = new HashSet<String>(), settled = new HashSet<String>();
        double[] series = new double[people.length], liked = new double[people.length];
        for (int p = 0; p < people.length; p++) {
            models[p] = new TasteModel();
            List<Vote> from = new ArrayList<Vote>();
            for (Vote v : VOTES.get(people[p])) if (!hidden.contains(v.id)) { from.add(v); settled.add(v.id); }
            int[] r = new int[from.size()];
            double[] w = new double[from.size()];
            for (int i = 0; i < r.length; i++) {
                r[i] = from.get(i).rating;
                w[i] = Ranking.weight(r[i], now - from.get(i).at, k);
                String key = KEY.get(from.get(i).id);
                if (w[i] > 0 && key != null) {
                    liked[p] += w[i];
                    if (key.startsWith("tv/")) series[p] += w[i];
                }
            }
            for (int s : Ranking.seeds(r, w, k)) {
                String id = from.get(s).id, key = KEY.get(id);
                if (key == null) continue;
                models[p].learn(TITLES.get(key).features, w[s]);
                known.add(key);
                List<Rec> recs = RECS.get(id);
                for (int i = 0; recs != null && i < recs.size(); i++) {
                    Rec rec = recs.get(i);
                    Cand c = all.get(rec.key);
                    if (c == null) {
                        c = new Cand();
                        c.key = rec.key;
                        c.votes = rec.votes;
                        c.collab = new double[people.length];
                        all.put(rec.key, c);
                    }
                    double add = Ranking.passedOn(w[s], rec.place, k);
                    c.collab[p] += add;
                    if (add > c.best || c.seed == null) { c.best = Math.max(add, c.best); c.seed = id; }
                }
            }
        }
        List<Cand> waiting = new ArrayList<Cand>();
        List<double[]> rows = new ArrayList<double[]>();
        for (Cand c : all.values()) {
            if (c.votes < 30 || known.contains(c.key) || !TITLES.containsKey(c.key)) continue;
            waiting.add(c);
            rows.add(c.collab);
        }
        Ranking.scale(rows, k);
        double max = 1e-9;
        for (Cand c : waiting) max = Math.max(max, ForYou.blend(c.collab));
        for (Cand c : waiting) c.base = ForYou.blend(c.collab) / max - 0.06 * Math.log10(1 + c.votes);
        Comparator<Cand> by = new Comparator<Cand>() {
            public int compare(Cand x, Cand y) { return Double.compare(y.score, x.score); }
        };
        for (Cand c : waiting) c.score = c.base;
        Collections.sort(waiting, by);

        double share = 0.5;
        if (k.calibrate) {
            double s = 0;
            for (int p = 0; p < people.length; p++) s += Ranking.seriesShare(series[p], liked[p]);
            share = s / people.length;
        }
        List<String> out = new ArrayList<String>();
        List<Cand> ready = new ArrayList<Cand>();
        Set<String> given = new HashSet<String>();
        int next = 0;
        while (out.size() < DEPTH) {
            while (ready.size() < k.pool && next < waiting.size()) {
                Cand c = waiting.get(next++);
                String id = TITLES.get(c.key).imdb;
                if (id.startsWith("tt") && given.add(id) && !settled.contains(id)) ready.add(c);
            }
            if (ready.isEmpty()) break;
            List<List<String>> features = new ArrayList<List<String>>();
            for (Cand c : ready) features.add(TITLES.get(c.key).features);
            Map<String, Integer> df = TasteModel.count(features);
            List<double[]> content = new ArrayList<double[]>();
            for (Cand c : ready) {
                double[] s = new double[people.length];
                for (int p = 0; p < people.length; p++) s[p] = models[p].score(TITLES.get(c.key).features, df, ready.size());
                content.add(s);
            }
            Ranking.scale(content, k);
            for (int i = 0; i < ready.size(); i++) {
                Cand c = ready.get(i);
                c.score = c.base + ForYou.blend(content.get(i)) + Ranking.rating(TITLES.get(c.key).rating, c.votes, k);
            }
            List<Cand> sorted = new ArrayList<Cand>(ready);
            Collections.sort(sorted, by);
            boolean[] show = new boolean[sorted.size()];
            for (int i = 0; i < show.length; i++) show[i] = TITLES.get(sorted.get(i).key).series;
            List<Cand> mixed = new ArrayList<Cand>();
            for (int i : Ranking.mix(show, share)) mixed.add(sorted.get(i));
            List<String> seeds = new ArrayList<String>();
            for (Cand c : mixed) seeds.add(c.seed);
            List<Integer> order = ForYou.spread(seeds, 3, 20);
            for (int i = 0; i < Math.min(CHUNK, order.size()); i++) {
                Cand c = mixed.get(order.get(i));
                out.add(c.key);
                ready.remove(c);
            }
        }
        return out;
    }

    // ------------------------------------------------------------------ the data

    static List<String[]> tsv(String dir, String name) throws IOException {
        List<String[]> out = new ArrayList<String[]>();
        for (String line : Files.readAllLines(Paths.get(dir, name), StandardCharsets.UTF_8)) out.add(line.split("\t", -1));
        return out;
    }

    static List<String> list(String s) {
        return s.isEmpty() ? new ArrayList<String>() : new ArrayList<String>(Arrays.asList(s.split(",")));
    }

    static void load(String dir) throws IOException {
        Map<String, String> names = new HashMap<String, String>();
        for (String g : ("28:Action 12:Adventure 16:Animation 35:Comedy 80:Crime 99:Documentary 18:Drama 10751:Family "
                + "14:Fantasy 36:History 27:Horror 10402:Music 9648:Mystery 10749:Romance 878:Sci-Fi 53:Thriller "
                + "10752:War 37:Western 10759:Action,Adventure 10762:Family 10763:News 10764:Reality-TV "
                + "10765:Sci-Fi,Fantasy 10767:Talk-Show 10768:War").split(" ")) {
            names.put(g.split(":")[0], g.split(":")[1]);
        }
        for (String[] r : tsv(dir, "titles.tsv")) {
            Title t = new Title();
            t.series = r[0].startsWith("tv/");
            t.imdb = r[1];
            t.rating = Math.round(Double.parseDouble(r[4]) * 10) / 10.0;
            Set<String> out = new HashSet<String>();
            TreeSet<String> genres = new TreeSet<String>();
            for (String id : list(r[5])) if (names.containsKey(id)) genres.addAll(Arrays.asList(names.get(id).split(",")));
            List<String> g = new ArrayList<String>(genres);
            for (int i = 0; i < g.size(); i++) {
                out.add("g:" + g.get(i));
                for (int j = i + 1; j < g.size(); j++) out.add("x:" + g.get(i) + "+" + g.get(j));
            }
            if (r[2].length() == 4) out.add("d:" + r[2].substring(0, 3));
            if (!r[3].isEmpty()) out.add("l:" + r[3]);
            for (String s : list(r[6])) out.add("o:" + s);
            for (String s : list(r[7])) out.add("k:" + s);
            for (String s : list(r[8])) out.add("c:" + s);
            for (String s : list(r[9])) out.add("p:" + s);
            t.features = new ArrayList<String>(out);
            TITLES.put(r[0], t);
        }
        for (String[] r : tsv(dir, "seeds.tsv")) KEY.put(r[0], r[1]);
        for (String[] r : tsv(dir, "recs.tsv")) {
            Rec x = new Rec();
            x.place = Integer.parseInt(r[1]);
            x.key = r[2];
            x.votes = Double.parseDouble(r[3]);
            List<Rec> l = RECS.get(r[0]);
            if (l == null) RECS.put(r[0], l = new ArrayList<Rec>());
            l.add(x);
            if (x.votes >= 30) RECS_KEYS.add(x.key);
        }
        for (String p : PEOPLE) VOTES.put(p, new ArrayList<Vote>());
        for (String[] r : tsv(dir, "votes.tsv")) {
            if (!r[0].equals("data") || !VOTES.containsKey(r[1])) continue;
            Vote v = new Vote();
            v.id = r[2];
            v.rating = Integer.parseInt(r[3]);
            v.at = Long.parseLong(r[4]);
            VOTES.get(r[1]).add(v);
            now = Math.max(now, v.at);
        }
        // Newest first, as Taste.votes gives them.
        for (List<Vote> l : VOTES.values()) {
            Collections.sort(l, new Comparator<Vote>() {
                public int compare(Vote a, Vote b) { return a.at < b.at ? 1 : a.at > b.at ? -1 : 0; }
            });
        }
    }
}
