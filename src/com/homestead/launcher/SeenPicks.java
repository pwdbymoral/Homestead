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
import android.content.SharedPreferences;

import java.util.Map;

/**
 * Which picks a profile had the focus on, on how many days, without opening them, so ForYou can
 * make room for others. Only focus counts: a tile merely on the screen may never have been
 * looked at. It stays on the TV, outside the backup, and is forgotten after three weeks.
 */
final class SeenPicks {

    private SeenPicks() { }

    private static SharedPreferences sp(Context c) {
        return c.getSharedPreferences("seen-picks", Context.MODE_PRIVATE);
    }

    private static long today() { return System.currentTimeMillis() / 86400000L; }

    static String key(String profile, String id) { return profile + ":" + id; }

    static Map<String, ?> all(Context c) { return sp(c).getAll(); }

    static void focused(Context c, String profile, String id) {
        String key = key(profile, id), old = sp(c).getString(key, null);
        String now = Ranking.seenOn(old, today());
        if (!now.equals(old)) sp(c).edit().putString(key, now).apply();
    }

    /** Opening a title is taking it up: what was counted against it is dropped. */
    static void opened(Context c, String profile, String id) {
        if (sp(c).contains(key(profile, id))) sp(c).edit().remove(key(profile, id)).apply();
    }

    static void prune(Context c) {
        long day = today();
        SharedPreferences.Editor edit = sp(c).edit();
        for (Map.Entry<String, ?> e : sp(c).getAll().entrySet()) {
            if (Ranking.forgotten(String.valueOf(e.getValue()), day)) edit.remove(e.getKey());
        }
        edit.apply();
    }
}
