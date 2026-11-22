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
import android.graphics.Bitmap;
import android.os.Handler;
import android.os.Looper;

import java.io.File;
import java.io.FileOutputStream;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * The two lists a person builds, as rows of the home screen: what was marked to watch later,
 * and what was loved or liked and is worth watching again. They are read from the ratings and
 * marks, which are on the TV, so a row is drawn at once; a tile whose picture or Portuguese title
 * is not there yet is drawn plain and filled in afterwards, once, in the background.
 */
final class Lists {

    static final String LATER = "later", REWATCH = "rewatch";

    private static final long RETRY_MS = 15L * 60L * 1000L;
    private static final ExecutorService WORK = Executors.newSingleThreadExecutor();
    private static final Handler UI = new Handler(Looper.getMainLooper());
    private static final Set<String> BUSY = new HashSet<String>();
    private static final Map<String, Long> TRIED = new HashMap<String, Long>();

    private Lists() { }

    static List<Taste.Vote> source(Context c, String kind, String profile) {
        return LATER.equals(kind) ? Taste.later(c, profile) : Taste.rewatch(c, profile);
    }

    /** A stored title as a title, its poster found from its id. */
    static Cinemeta.Title toTitle(Taste.Vote v) {
        Cinemeta.Title t = new Cinemeta.Title();
        t.id = v.id;
        t.name = v.name;
        t.type = v.type;
        t.year = v.year;
        t.genres = v.genres;
        t.poster = "https://images.metahub.space/poster/small/" + v.id + "/img";
        return t;
    }

    private static File image(Context c, String id) {
        return new File(c.getCacheDir(), "bd-" + id + ".jpg");
    }

    /**
     * Tiles for a row, at most max. A title whose backdrop or Portuguese name is still to come is
     * drawn from what there is, and onNew runs on the main thread once the missing parts have
     * arrived, so the home screen can draw the row again.
     */
    static List<AppModel.Item> items(final Context c, String kind, String profile, int w, int h, int max,
                                     final Runnable onNew) {
        List<AppModel.Item> out = new ArrayList<AppModel.Item>();
        final List<Cinemeta.Title> missing = new ArrayList<Cinemeta.Title>();
        for (Taste.Vote v : source(c, kind, profile)) {
            if (out.size() >= max) break;
            Cinemeta.Title t = toTitle(v);
            Where.Info info = Where.cachedInfo(v.id);
            String name = info != null && !info.title.isEmpty() ? info.title : v.name;
            File img = image(c, v.id);
            Bitmap tile = null;
            if (img.isFile()) {
                Bitmap src = Recs.decode(img, w);
                if (src != null) tile = Recs.composeFrom(c, src, name, w, h);
            }
            if (img.isFile() == false || info == null) missing.add(t);
            if (tile == null) tile = Recs.plainTile(c, name, w, h);
            AppModel.Item it = new AppModel.Item();
            it.type = AppModel.TYPE_TITLE;
            it.pkg = v.id;
            it.label = name;
            it.banner = tile;
            out.add(it);
            Recs.remember(t);
        }
        if (!missing.isEmpty() && onNew != null) complete(c, missing, onNew);
        return out;
    }

    private static void complete(final Context c, List<Cinemeta.Title> titles, final Runnable onNew) {
        final List<Cinemeta.Title> todo = new ArrayList<Cinemeta.Title>();
        long now = System.currentTimeMillis();
        synchronized (Lists.class) {
            for (Cinemeta.Title t : titles) {
                Long last = TRIED.get(t.id);
                if (BUSY.contains(t.id) || (last != null && now - last < RETRY_MS)) continue;
                BUSY.add(t.id);
                TRIED.put(t.id, now);
                todo.add(t);
            }
        }
        if (todo.isEmpty()) return;
        WORK.execute(new Runnable() {
            public void run() {
                boolean changed = false;
                for (Cinemeta.Title t : todo) {
                    File img = image(c, t.id);
                    if (!img.isFile()) {
                        try {
                            byte[] data = Net.download("https://images.metahub.space/background/small/" + t.id + "/img", 300 * 1024);
                            FileOutputStream f = new FileOutputStream(img);
                            try { f.write(data); } finally { f.close(); }
                            changed = true;
                        } catch (Exception ignored) { }
                    }
                    if (Where.cachedInfo(t.id) == null) {
                        try {
                            Where.info(c, t.id, t.name);
                            changed = true;
                        } catch (Exception ignored) { }
                    }
                }
                synchronized (Lists.class) { for (Cinemeta.Title t : todo) BUSY.remove(t.id); }
                if (changed) UI.post(onNew);
            }
        });
    }
}
