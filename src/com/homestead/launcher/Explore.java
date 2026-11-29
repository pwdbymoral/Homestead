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

import java.io.IOException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

/**
 * What the Explore page can be asked for, and the pager that serves it page by page.
 *
 * A kind is All, Movies, Series, Animation or Documentaries, and a genre is one of Cinemeta's own.
 * Animation is Cinemeta's Animation lists, series and movies: anime and cartoons together. Each page of a source is fifty titles; a batch is as many pages as it
 * takes to have a dozen titles that pass the filter, so a narrow filter still fills a screen.
 */
final class Explore {

    static final String ALL = "all", MOVIES = "movie", SERIES = "series", ANIMATION = "animation", DOCS = "docs";
    static final String[] KINDS = { ALL, MOVIES, SERIES, ANIMATION, DOCS };

    /** "" is every genre. The last three exist for series only. */
    static final String[] GENRES = {
            "", "Action", "Adventure", "Animation", "Biography", "Comedy", "Crime", "Documentary", "Drama",
            "Family", "Fantasy", "History", "Horror", "Mystery", "Romance", "Sci-Fi", "Sport", "Thriller",
            "War", "Western", "Reality-TV", "Talk-Show", "Game-Show" };
    private static final Set<String> SERIES_ONLY = new HashSet<String>();
    static {
        SERIES_ONLY.add("Reality-TV");
        SERIES_ONLY.add("Talk-Show");
        SERIES_ONLY.add("Game-Show");
    }

    /** Whether a genre exists for series only (so it is no use under Movies, Animation or Documentaries). */
    static boolean seriesOnly(String g) { return SERIES_ONLY.contains(g); }

    private static final ExecutorService POOL = Net.pool(2);

    private Explore() { }

    /** A genre's name for the person: Portuguese when the app is, Cinemeta's own otherwise. */
    static String genreName(Context c, String g) {
        if (g.isEmpty()) return c.getString(R.string.dc_x_genre_all);
        if (!"pt".equals(c.getResources().getConfiguration().locale.getLanguage())) return g;
        if (g.equals("Action")) return "Ação";
        if (g.equals("Adventure")) return "Aventura";
        if (g.equals("Animation")) return "Animação";
        if (g.equals("Biography")) return "Biografia";
        if (g.equals("Comedy")) return "Comédia";
        if (g.equals("Crime")) return "Crime";
        if (g.equals("Documentary")) return "Documentário";
        if (g.equals("Drama")) return "Drama";
        if (g.equals("Family")) return "Família";
        if (g.equals("Fantasy")) return "Fantasia";
        if (g.equals("History")) return "História";
        if (g.equals("Horror")) return "Terror";
        if (g.equals("Mystery")) return "Mistério";
        if (g.equals("Romance")) return "Romance";
        if (g.equals("Sci-Fi")) return "Ficção científica";
        if (g.equals("Sport")) return "Esporte";
        if (g.equals("Thriller")) return "Suspense";
        if (g.equals("War")) return "Guerra";
        if (g.equals("Western")) return "Faroeste";
        if (g.equals("Reality-TV")) return "Reality show";
        if (g.equals("Talk-Show")) return "Talk show";
        if (g.equals("Game-Show")) return "Game show";
        if (g.equals("Music")) return "Música";
        if (g.equals("Musical")) return "Musical";
        if (g.equals("News")) return "Notícias";
        if (g.equals("Short")) return "Curta-metragem";
        if (g.equals("Film-Noir")) return "Film noir";
        return g;
    }

    static String kindName(Context c, String kind) {
        if (kind.equals(MOVIES)) return c.getString(R.string.dc_x_movies);
        if (kind.equals(SERIES)) return c.getString(R.string.dc_x_series);
        if (kind.equals(ANIMATION)) return c.getString(R.string.dc_x_animation);
        if (kind.equals(DOCS)) return c.getString(R.string.dc_x_docs);
        return c.getString(R.string.dc_x_all);
    }

    /** One catalogue list being read: its kind, its genre and how far it has been read. */
    private static final class Source {
        final String type, genre;
        int skip, fails;
        boolean end;
        Source(String type, String genre) { this.type = type; this.genre = genre; }
    }

    /** Serves a filter a batch at a time. Not for use from two threads at once. */
    static final class Pager {
        private final Context c;
        private final String kind, genre, profile;
        private final boolean forYou;
        private final List<Source> sources = new ArrayList<Source>();
        private final Set<String> seen = new HashSet<String>();
        private boolean done;
        private ForYou mine;

        Pager(Context c, String kind, String genre, String profile, boolean forYou) {
            this.c = c.getApplicationContext();
            this.kind = kind;
            this.genre = genre;
            this.profile = profile;
            this.forYou = forYou;
            if (forYou) mine = new ForYou(c, profile, kind, genre);
            boolean seriesOnly = SERIES_ONLY.contains(genre);
            if (kind.equals(MOVIES)) {
                sources.add(new Source("movie", genre));
            } else if (kind.equals(SERIES)) {
                sources.add(new Source("series", genre));
            } else if (kind.equals(ANIMATION)) {
                sources.add(new Source("series", "Animation"));
                sources.add(new Source("movie", "Animation"));
            } else if (kind.equals(DOCS)) {
                sources.add(new Source("series", "Documentary"));
                sources.add(new Source("movie", "Documentary"));
            } else {
                if (!seriesOnly) sources.add(new Source("movie", genre));
                sources.add(new Source("series", genre));
            }
            if (seriesOnly && (kind.equals(ANIMATION) || kind.equals(DOCS) || kind.equals(MOVIES))) done = true;
        }

        private List<Cinemeta.Title> local;

        /** A pager over one of the person's own lists (Lists.LATER or Lists.REWATCH), filtered the same way. */
        Pager(Context c, String list, String kind, String genre, String profile) {
            this(c, kind, genre, profile, false);
            sources.clear();
            local = new ArrayList<Cinemeta.Title>();
            for (Taste.Vote v : Lists.source(c, list, profile)) {
                Cinemeta.Title t = Lists.toTitle(v);
                boolean ok = true;
                if (kind.equals(MOVIES)) ok = !t.series();
                else if (kind.equals(SERIES)) ok = t.series();
                else if (kind.equals(ANIMATION)) ok = has(t, "Animation");
                else if (kind.equals(DOCS)) ok = has(t, "Documentary");
                if (ok && !genre.isEmpty()) ok = has(t, genre);
                if (ok) local.add(t);
            }
            done = false;
        }

        private boolean has(Cinemeta.Title t, String g) {
            for (String x : t.genres) if (x.equals(g)) return true;
            return false;
        }

        private final List<Cinemeta.Title> queue = new ArrayList<Cinemeta.Title>();
        private static final int BATCH = 20;

        /** Nothing more to give: the lists are used up and the queue is empty. */
        boolean done() { return done && queue.isEmpty(); }

        private boolean sourcesEnded() {
            for (Source s : sources) if (!s.end) return false;
            return true;
        }

        private boolean passes(Cinemeta.Title t) {
            // A genre picked on top of Animation or Documentaries narrows what the list gave.
            if ((kind.equals(ANIMATION) || kind.equals(DOCS)) && !genre.isEmpty()
                    && !genre.equals("Animation") && !genre.equals("Documentary")) {
                boolean has = false;
                for (String g : t.genres) if (g.equals(genre)) has = true;
                if (!has) return false;
            }
            return true;
        }

        private boolean rated(String id) {
            return Taste.settled(c, profile, id);
        }

        /** The next twenty titles or fewer; empty once everything is used up. Throws if the first read fails. */
        List<Cinemeta.Title> next() throws IOException {
            if (local != null) {
                List<Cinemeta.Title> all = local;
                local = new ArrayList<Cinemeta.Title>();
                done = true;
                return all;
            }
            // What the person's own ratings lead to comes first; the popular lists only fill up after it.
            while (mine != null && queue.size() < BATCH) {
                List<Cinemeta.Title> got = mine.next();
                if (got.isEmpty()) mine = null;
                for (Cinemeta.Title t : got) if (!rated(t.id) && seen.add(t.id)) queue.add(t);
            }
            IOException failure = null;
            boolean any = false;
            for (int round = 0; round < 4 && queue.size() < BATCH && !sourcesEnded(); round++) {
                List<Future<List<Cinemeta.Title>>> jobs = new ArrayList<Future<List<Cinemeta.Title>>>();
                List<Source> asked = new ArrayList<Source>();
                for (final Source s : sources) {
                    if (s.end) continue;
                    asked.add(s);
                    final int from = s.skip;
                    jobs.add(POOL.submit(new Callable<List<Cinemeta.Title>>() {
                        public List<Cinemeta.Title> call() throws Exception { return Cinemeta.page(s.type, s.genre, from); }
                    }));
                }
                List<Cinemeta.Title> chunk = new ArrayList<Cinemeta.Title>();
                for (int i = 0; i < asked.size(); i++) {
                    Source s = asked.get(i);
                    try {
                        List<Cinemeta.Title> p = jobs.get(i).get();
                        any = true;
                        s.skip += 50;
                        s.fails = 0;
                        // A page can come back short of fifty once entries without an id are left out,
                        // so only an empty one is the end.
                        if (p.isEmpty()) s.end = true;
                        for (Cinemeta.Title t : p) {
                            if (!seen.add(t.id) || !passes(t) || rated(t.id)) continue;
                            chunk.add(t);
                        }
                    } catch (Exception e) {
                        // A slip in the connection is tried again; three in a row end the source.
                        if (++s.fails >= 3) s.end = true;
                        if (e.getCause() instanceof IOException) failure = (IOException) e.getCause();
                        else failure = new IOException("page failed");
                    }
                }
                if (forYou) chunk = Taste.rank(c, profile, chunk);
                queue.addAll(DiscoverPanel.alternate(chunk));
            }
            if (!any && failure != null && queue.isEmpty()) throw failure;
            if (sourcesEnded()) done = true;
            List<Cinemeta.Title> out = new ArrayList<Cinemeta.Title>(queue.subList(0, Math.min(BATCH, queue.size())));
            queue.subList(0, out.size()).clear();
            return out;
        }
    }
}
