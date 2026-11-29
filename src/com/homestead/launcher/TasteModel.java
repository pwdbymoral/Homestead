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

import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * What one person likes, learned from the fingerprints of what they rated: themes, people,
 * genre pairs, decade, language and country. A feature key is a letter, a colon and a value.
 */
final class TasteModel {

    private final Map<String, double[]> acc = new HashMap<String, double[]>();

    /** Takes in one rated title; the weight is negative for a dislike. */
    void learn(Iterable<String> features, double weight) {
        for (String f : features) {
            double[] a = acc.get(f);
            if (a == null) { a = new double[2]; acc.put(f, a); }
            a[0] += weight;
            a[1] += 1;
        }
    }

    /** A feature's value, held back by how few ratings there are. */
    double value(String f) {
        double[] a = acc.get(f);
        return a == null ? 0 : a[0] / (a[1] + 2);
    }

    /** How much a kind of feature says about a title. */
    private static double kind(String f) {
        switch (f.charAt(0)) {
            case 'k': case 'p': return 1.0;   // theme; director, writer or creator
            case 'c': return 0.6;             // cast
            case 'x': return 0.3;             // two genres together
            case 'g': return 0.3;             // one genre
            case 'd': case 'l': return 0.2;   // decade, language
            default: return 0.1;              // country
        }
    }

    /** How many of the titles have each feature. */
    static Map<String, Integer> count(List<? extends Iterable<String>> titles) {
        Map<String, Integer> df = new HashMap<String, Integer>();
        for (Iterable<String> t : titles) {
            for (String f : t) {
                Integer n = df.get(f);
                df.put(f, n == null ? 1 : n + 1);
            }
        }
        return df;
    }

    /** How well a title matches, about -1 to 1; a rare feature in common says more than a usual one. */
    double score(Iterable<String> features, Map<String, Integer> df, int titles) {
        double sum = 0, norm = 0;
        for (String f : features) {
            Integer n = df.get(f);
            double w = kind(f) * Math.log(1 + (titles + 1.0) / (n == null ? 1 : n));
            sum += w * value(f);
            norm += w * w;
        }
        return norm == 0 ? 0 : sum / Math.sqrt(norm);
    }
}
