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

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;

/**
 * The arithmetic of ForYou, free of Android, so tools/ReplayForYou.java can measure it on a
 * computer with the same code the TV runs.
 */
final class Ranking {

    private static final long YEAR_MS = 365L * 24L * 3600L * 1000L;

    /** The numbers that can be tried one against another. The defaults are what the app uses. */
    static final class Config {
        /** Each person's sums are put on the same scale before "Juntos" blends them. */
        boolean perPerson = true;
        /** How many candidates are ranked by taste together; a screenful is then taken from the top. */
        int pool = 120;
        /** How many rated titles each person's picks start from. */
        int seeds = 100;
        /** Of those, the most that may be dislikes. */
        int dislikeSeeds = 15;
        /** How much of a dislike is passed on to the titles like the disliked one. */
        double dislikeSpread = 0.5;
        /** An old dislike fades like an old like. */
        boolean fadeDislikes = true;
        /** A TMDB rating is pulled to the average as if this many more people had given the average. */
        double priorVotes = 150;
        /** Movies and series in the proportion liked, rather than one of each. */
        boolean calibrate = true;
    }

    private Ranking() { }

    /** Loved counts twice a like, and what was rated lately more than what was rated long ago. */
    static double weight(int rating, long ageMs, Config k) {
        double fade = 0.5 + 0.5 * Math.exp(-Math.max(0, ageMs) / (double) YEAR_MS);
        if (rating == Taste.NO) return k.fadeDislikes ? -fade : -1;
        if (rating == Taste.LOVE) return fade;
        return rating == Taste.LIKE ? 0.5 * fade : 0;
    }

    /**
     * Which titles to start from, strongest first. Dislikes have a limited number of places, so
     * they cannot crowd out what was liked.
     */
    static List<Integer> seeds(int[] ratings, final double[] weights, Config k) {
        List<Integer> order = new ArrayList<Integer>();
        for (int i = 0; i < weights.length; i++) if (weights[i] != 0) order.add(i);
        Collections.sort(order, new Comparator<Integer>() {
            public int compare(Integer a, Integer b) {
                return Double.compare(Math.abs(weights[b]), Math.abs(weights[a]));
            }
        });
        int dislikes = 0;
        List<Integer> out = new ArrayList<Integer>();
        for (int i : order) {
            if (out.size() >= k.seeds) break;
            if (ratings[i] == Taste.NO && dislikes++ >= k.dislikeSeeds) continue;
            out.add(i);
        }
        return out;
    }

    /** What a seed of this weight gives the title TMDB lists in this place among its recommendations. */
    static double passedOn(double weight, int place, Config k) {
        return (weight < 0 ? weight * k.dislikeSpread : weight) / (1 + place / 10.0);
    }

    /**
     * Puts each column (a person) on a scale of -1 to 1 of its own, so that having rated more
     * does not make one person's numbers weigh more. Without perPerson one scale serves all.
     */
    static void scale(List<double[]> rows, Config k) {
        if (rows.isEmpty()) return;
        double[] max = new double[rows.get(0).length];
        for (double[] r : rows) for (int p = 0; p < max.length; p++) max[p] = Math.max(max[p], Math.abs(r[p]));
        if (!k.perPerson) {
            double all = 0;
            for (double m : max) all = Math.max(all, m);
            for (int p = 0; p < max.length; p++) max[p] = all;
        }
        for (double[] r : rows) for (int p = 0; p < max.length; p++) if (max[p] > 1e-9) r[p] /= max[p];
    }

    /** What a title's TMDB rating adds: the fewer the votes, the nearer to nothing. */
    static double rating(double rating, double votes, Config k) {
        double trust = k.priorVotes <= 0 ? 1 : Math.max(0, votes) / (Math.max(0, votes) + k.priorVotes);
        return 0.15 * trust * (rating - 6.5);
    }

    /**
     * The order that mixes movies and series so that series are `share` of every stretch,
     * keeping each kind in its own order. A share of a half is one of each, movie first.
     */
    static List<Integer> mix(boolean[] series, double share) {
        List<Integer> movies = new ArrayList<Integer>(), shows = new ArrayList<Integer>(), out = new ArrayList<Integer>();
        for (int i = 0; i < series.length; i++) (series[i] ? shows : movies).add(i);
        int m = 0, s = 0;
        while (m < movies.size() || s < shows.size()) {
            boolean show = m >= movies.size() || (s < shows.size() && s + 0.5 < share * (out.size() + 1) - 1e-9);
            out.add(show ? shows.get(s++) : movies.get(m++));
        }
        return out;
    }

    /** The share of series among what was liked, never so low or high that one kind goes missing. */
    static double seriesShare(double series, double all) {
        return all <= 0 ? 0.5 : Math.max(0.2, Math.min(0.8, series / all));
    }

    // ------------------------------------------------------------------ seen and passed over

    private static final int FORGET_DAYS = 21;

    /**
     * The record of a title the person had on the screen, "days,lastDay": how many different
     * days, forgotten after three weeks away.
     */
    static String seenOn(String record, long day) {
        int[] r = parse(record);
        if (r == null || day - r[1] > FORGET_DAYS) return "1," + day;
        return r[1] == day ? record : (r[0] + 1) + "," + day;
    }

    /**
     * What a title loses for having been on the screen on earlier days and not been taken up:
     * nothing for the first day, then a little more for each, up to a limit. It says nothing of
     * taste; the title only makes room for others.
     */
    static double passedOver(String record, long day) {
        int[] r = parse(record);
        if (r == null || day - r[1] > FORGET_DAYS) return 0;
        int earlier = r[1] == day ? r[0] - 1 : r[0];
        return 0.08 * Math.max(0, Math.min(3, earlier - 1));
    }

    static boolean forgotten(String record, long day) {
        int[] r = parse(record);
        return r == null || day - r[1] > FORGET_DAYS;
    }

    private static int[] parse(String record) {
        if (record == null) return null;
        int comma = record.indexOf(',');
        if (comma < 0) return null;
        try {
            return new int[] {Integer.parseInt(record.substring(0, comma)), Integer.parseInt(record.substring(comma + 1))};
        } catch (NumberFormatException e) {
            return null;
        }
    }
}
