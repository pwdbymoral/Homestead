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
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.os.Handler;
import android.os.Looper;
import android.text.Layout;
import android.text.StaticLayout;
import android.text.TextPaint;
import android.text.TextUtils;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

/**
 * The recommendations row of the home screen. Drawing the home screen never touches the
 * network: it reads a small cache on disk (a JSON list and one 22 KB backdrop per title) and
 * draws what is there. A refresh runs on its own, at most every twelve hours per profile and
 * not more than once every fifteen minutes, builds the next list from the profile's taste,
 * fetches the Portuguese titles and the backdrops, writes the cache and tells the home screen
 * to draw again. A title rated since is left out when the cache is read, with no refresh.
 */
final class Recs {

    private static final long TTL_MS = 12L * 3600L * 1000L, RETRY_MS = 15L * 60L * 1000L;
    private static final int KEEP = 14, MIN_LEFT = 4;

    private static final ExecutorService WORK = Net.pool(1);
    private static final ExecutorService FETCH = Net.pool(4);
    private static final Handler UI = new Handler(Looper.getMainLooper());
    private static final Set<String> RUNNING = new HashSet<String>();
    private static final Map<String, Long> TRIED = new HashMap<String, Long>();
    /** The titles of the tiles last drawn, by IMDb id, for the tile that is selected. */
    private static final Map<String, Cinemeta.Title> SHOWN = new HashMap<String, Cinemeta.Title>();

    private Recs() { }

    private static File json(Context c, String profile) {
        return new File(c.getCacheDir(), "recs-" + profile + ".json");
    }

    private static File image(Context c, String id) {
        return Backdrops.file(c, id);
    }

    /** Notes the title behind a tile drawn elsewhere (the lists), for when it is selected. */
    static synchronized void remember(Cinemeta.Title t) {
        SHOWN.put(t.id, t);
    }

    /** The title behind a drawn tile. */
    static synchronized Cinemeta.Title title(String id) {
        return SHOWN.get(id);
    }

    // ------------------------------------------------------------------ reading

    /** Whether the cache for a profile exists and is still young. */
    static boolean fresh(Context c, String profile) {
        File f = json(c, profile);
        if (!f.isFile() || System.currentTimeMillis() - f.lastModified() >= TTL_MS) return false;
        // Young, but worn down by what was rated or marked since: not worth keeping.
        JSONArray a = read(f);
        if (a == null) return false;
        int left = 0;
        for (int i = 0; i < a.length(); i++) {
            JSONObject o = a.optJSONObject(i);
            if (o == null) continue;
            String id = o.optString("i");
            boolean again = o.optInt("w", 0) == 1;
            boolean live = again ? stillWorth(c, profile, id) : !rated(c, profile, id) && !Taste.isLater(c, profile, id);
            if (live && image(c, id).isFile()) left++;
        }
        return left >= MIN_LEFT;
    }

    /**
     * A rating or a mark changed what the picks should be: they are rebuilt the next time the home
     * screen is drawn, and the ones there are stay on the screen until the new ones are ready.
     */
    static synchronized void stale(Context c) {
        File[] files = c.getCacheDir().listFiles();
        if (files != null) {
            for (File f : files) {
                String n = f.getName();
                if (n.startsWith("recs-") && n.endsWith(".json")) f.setLastModified(0L);
            }
        }
        TRIED.clear();
    }

    /** One of the picks at random (not rated, not on the later list), or null if there are none. */
    static Cinemeta.Title pick(Context c, String profile) {
        JSONArray a = read(json(c, profile));
        if (a == null) return null;
        List<Cinemeta.Title> ok = new ArrayList<Cinemeta.Title>();
        for (int i = 0; i < a.length(); i++) {
            JSONObject o = a.optJSONObject(i);
            if (o == null) continue;
            String id = o.optString("i");
            if (o.optInt("w", 0) == 1 || rated(c, profile, id) || Taste.isLater(c, profile, id)) continue;
            Cinemeta.Title t = new Cinemeta.Title();
            t.id = id;
            t.name = o.optString("e");
            t.type = o.optString("t", "movie");
            t.year = o.optString("y");
            t.why = o.optString("why");
            t.rating = (float) o.optDouble("r", 0);
            JSONArray g = o.optJSONArray("g");
            if (g != null) {
                t.genres = new String[g.length()];
                for (int j = 0; j < g.length(); j++) t.genres[j] = g.optString(j);
            }
            t.poster = "https://images.metahub.space/poster/small/" + id + "/img";
            ok.add(t);
        }
        return ok.isEmpty() ? null : ok.get(new java.util.Random().nextInt(ok.size()));
    }

    /** Whether the picks of a profile are being built right now. */
    static synchronized boolean loading(String profile) {
        return RUNNING.contains(profile);
    }

    /**
     * The tiles for a profile, read from the cache: at most max, without what was rated since,
     * each a backdrop of the given size with the Portuguese title on a dark fade.
     */
    static List<AppModel.Item> items(Context c, String profile, int w, int h, int max) {
        Where.load(c);
        List<AppModel.Item> out = new ArrayList<AppModel.Item>();
        JSONArray a = read(json(c, profile));
        if (a == null) return out;
        synchronized (Recs.class) { SHOWN.clear(); }
        for (int i = 0; i < a.length() && out.size() < max; i++) {
            JSONObject o = a.optJSONObject(i);
            if (o == null) continue;
            String id = o.optString("i");
            boolean again = o.optInt("w", 0) == 1;
            // A rewatch pick is a rated title, kept only while it is still one worth rewatching.
            if (again ? !stillWorth(c, profile, id) : rated(c, profile, id)) continue;
            if (Taste.isLater(c, profile, id)) continue;
            File img = image(c, id);
            if (!img.isFile()) continue;
            Cinemeta.Title t = new Cinemeta.Title();
            t.id = id;
            t.name = o.optString("e");
            t.type = o.optString("t", "movie");
            t.year = o.optString("y");
            t.why = o.optString("why");
            t.rating = (float) o.optDouble("r", 0);
            JSONArray g = o.optJSONArray("g");
            if (g != null) {
                t.genres = new String[g.length()];
                for (int j = 0; j < g.length(); j++) t.genres[j] = g.optString(j);
            }
            String shown = o.optString("n", t.name);
            Bitmap tile = compose(c, img, Prefs.compact(c) ? null : shown, w, h, again ? c.getString(R.string.dc_rewatch_badge) : null);
            if (tile == null) continue;
            AppModel.Item it = new AppModel.Item();
            it.type = AppModel.TYPE_TITLE;
            it.pkg = id;
            it.label = shown;
            it.banner = tile;
            out.add(it);
            synchronized (Recs.class) { SHOWN.put(id, t); }
        }
        return out;
    }

    private static boolean rated(Context c, String profile, String id) {
        return Taste.settled(c, profile, id);
    }

    private static JSONArray read(File f) {
        if (!f.isFile() || f.length() == 0 || f.length() > 512 * 1024) return null;
        try {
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
            return new JSONArray(new String(data, "UTF-8"));
        } catch (Exception e) {
            return null;
        }
    }

    /** A backdrop cropped to the tile, rounded, with the title over a fade at its foot. */
    private static Bitmap compose(Context c, File img, String title, int w, int h, String badge) {
        Bitmap src = decode(img, w);
        return src == null ? null : composeFrom(c, src, title, w, h, badge);
    }

    private static boolean stillWorth(Context c, String profile, String id) {
        for (Taste.Vote v : Taste.rewatch(c, profile)) if (v.id.equals(id)) return true;
        return false;
    }

    /** A backdrop file decoded at about the width asked for. */
    static Bitmap decode(File img, int w) {
        try {
            BitmapFactory.Options o = new BitmapFactory.Options();
            o.inJustDecodeBounds = true;
            BitmapFactory.decodeFile(img.getPath(), o);
            int sample = 1;
            while (o.outWidth / (sample * 2) >= w) sample *= 2;
            o = new BitmapFactory.Options();
            o.inSampleSize = sample;
            Bitmap b = BitmapFactory.decodeFile(img.getPath(), o);
            // A file that is no picture is let go, so it is fetched again rather than kept for ever.
            if (b == null) img.delete();
            return b;
        } catch (Throwable t) {
            return null;
        }
    }

    /** Draws the tile from a backdrop already decoded; the backdrop is recycled. */
    static Bitmap composeFrom(Context c, Bitmap src, String title, int w, int h) {
        return composeFrom(c, src, title, w, h, null);
    }

    /** A tile with no picture yet: the title on a dark colour. */
    static Bitmap plainTile(Context c, String title, int w, int h) {
        Bitmap solid = Bitmap.createBitmap(16, 9, Bitmap.Config.ARGB_8888);
        solid.eraseColor(0xFF26344F);
        return composeFrom(c, solid, title, w, h, null);
    }

    /** As above, with a small label in the top left corner (Rewatch), when badge is not null. */
    static Bitmap composeFrom(Context c, Bitmap src, String title, int w, int h, String badge) {
        try {
            Bitmap out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
            Canvas cv = new Canvas(out);
            float r = AppModel.dp(c, AppModel.cornerDp(c));
            Path clip = new Path();
            clip.addRoundRect(new RectF(0, 0, w, h), r, r, Path.Direction.CW);
            cv.clipPath(clip);
            float s = Math.max((float) w / src.getWidth(), (float) h / src.getHeight());
            float dw = src.getWidth() * s, dh = src.getHeight() * s;
            cv.drawBitmap(src, null, new RectF((w - dw) / 2f, (h - dh) / 2f, (w + dw) / 2f, (h + dh) / 2f),
                    new Paint(Paint.FILTER_BITMAP_FLAG));
            // No title: the compact design writes it under the picture instead.
            int pad = Math.round(w * 0.05f);
            if (title != null) {
                Paint fade = new Paint();
                fade.setShader(new LinearGradient(0, h * 0.42f, 0, h, 0x00000000, 0xE6000000, Shader.TileMode.CLAMP));
                cv.drawRect(0, 0, w, h, fade);
                TextPaint tp = new TextPaint(Paint.ANTI_ALIAS_FLAG);
                tp.setColor(0xFFFFFFFF);
                tp.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
                tp.setTextSize(h * 0.115f);
                CharSequence fit = TextUtils.ellipsize(title, tp, (w - 2 * pad) * 1.85f, TextUtils.TruncateAt.END);
                StaticLayout lay = new StaticLayout(fit, tp, w - 2 * pad, Layout.Alignment.ALIGN_NORMAL, 1f, 0f, false);
                cv.save();
                cv.translate(pad, h - pad * 0.7f - lay.getHeight());
                lay.draw(cv);
                cv.restore();
            }
            if (badge != null) {
                TextPaint bp = new TextPaint(Paint.ANTI_ALIAS_FLAG);
                bp.setColor(0xFF2A1F00);
                bp.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
                bp.setTextSize(h * 0.085f);
                float bw = bp.measureText(badge) + pad * 1.4f, bh = h * 0.085f + pad * 0.9f;
                Paint bg = new Paint(Paint.ANTI_ALIAS_FLAG);
                bg.setColor(0xFFE0C070);
                cv.drawRoundRect(new RectF(pad, pad, pad + bw, pad + bh), bh / 2f, bh / 2f, bg);
                cv.drawText(badge, pad + pad * 0.7f, pad + bh / 2f + h * 0.085f * 0.35f, bp);
            }
            src.recycle();
            return out;
        } catch (Throwable t) {
            return null;
        }
    }

    /** The tile at the end of the row: a dark card saying "see more", with an arrow. */
    static AppModel.Item moreTile(Context c, int w, int h) {
        return moreTile(c, w, h, "discover");
    }

    /** The same tile for one of the lists: what it opens is in cls. */
    static AppModel.Item moreTile(Context c, int w, int h, String mode) {
        AppModel.Item it = new AppModel.Item();
        it.cls = mode;
        it.type = AppModel.TYPE_MORE;
        it.label = c.getString(R.string.dc_more_tile);
        Bitmap b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        Canvas cv = new Canvas(b);
        if (Prefs.compact(c)) {
            compactMore(c, cv, it.label, w, h);
            it.banner = b;
            return it;
        }
        float r = AppModel.dp(c, 8);
        Path clip = new Path();
        clip.addRoundRect(new RectF(0, 0, w, h), r, r, Path.Direction.CW);
        cv.clipPath(clip);
        Paint bg = new Paint();
        bg.setShader(new LinearGradient(0, 0, w, h, 0xFF2A3F63, 0xFF152540, Shader.TileMode.CLAMP));
        cv.drawRect(0, 0, w, h, bg);
        TextPaint tp = new TextPaint(Paint.ANTI_ALIAS_FLAG);
        tp.setColor(0xFFFFFFFF);
        tp.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        tp.setTextSize(h * 0.15f);
        tp.setTextAlign(Paint.Align.CENTER);
        cv.drawText(it.label, w / 2f, h * 0.52f, tp);
        Paint line = new Paint(Paint.ANTI_ALIAS_FLAG);
        line.setColor(0xFFFFFFFF);
        line.setStyle(Paint.Style.STROKE);
        line.setStrokeWidth(h * 0.03f);
        line.setStrokeCap(Paint.Cap.ROUND);
        line.setStrokeJoin(Paint.Join.ROUND);
        float cx = w / 2f, cy = h * 0.74f, a = h * 0.07f;
        Path chev = new Path();
        chev.moveTo(cx - a, cy - a);
        chev.lineTo(cx + a, cy);
        chev.lineTo(cx - a, cy + a);
        cv.drawPath(chev, line);
        it.banner = b;
        return it;
    }

    /** The compact design's "see more": an outline and the words, nothing filled in. */
    private static void compactMore(Context c, Canvas cv, String label, int w, int h) {
        float r = AppModel.dp(c, AppModel.cornerDp(c)), line = AppModel.dp(c, 1);
        Paint edge = new Paint(Paint.ANTI_ALIAS_FLAG);
        edge.setStyle(Paint.Style.STROKE);
        edge.setStrokeWidth(line);
        edge.setColor(0xFF55555F);
        cv.drawRoundRect(new RectF(line / 2f, line / 2f, w - line / 2f, h - line / 2f), r, r, edge);
        TextPaint tp = new TextPaint(Paint.ANTI_ALIAS_FLAG);
        tp.setColor(0xFFF4F4F0);
        tp.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        tp.setTextSize(h * 0.15f);
        tp.setTextAlign(Paint.Align.CENTER);
        cv.drawText(label, w / 2f, h / 2f - (tp.ascent() + tp.descent()) / 2f, tp);
    }

    // ------------------------------------------------------------------ refreshing

    /**
     * Makes sure a profile's cache is fresh, building it in the background if it is not. The
     * callback runs on the main thread when a new list has been written.
     */
    static void ensure(final Context c, final String profile, final Runnable onNew) {
        if (fresh(c, profile)) return;
        synchronized (Recs.class) {
            if (RUNNING.contains(profile)) return;
            Long last = TRIED.get(profile);
            if (last != null && System.currentTimeMillis() - last < RETRY_MS) return;
            RUNNING.add(profile);
            TRIED.put(profile, System.currentTimeMillis());
        }
        WORK.execute(new Runnable() {
            public void run() {
                boolean ok = false;
                try { ok = build(c, profile); } catch (Throwable ignored) { }
                synchronized (Recs.class) { RUNNING.remove(profile); }
                if (ok && onNew != null) UI.post(onNew);
            }
        });
    }

    private static List<Cinemeta.Title> byGenre(final Context c, String profile) {
        List<String> genres = Taste.topGenres(c, profile, 3);
        // The picks differ from one day to the next: another stretch of each list, and one genre
        // the person has not rated much, so the taste does not close in on itself.
        final long day = System.currentTimeMillis() / 86400000L;
        final int skip = (int) ((day + profile.hashCode()) % 3 + 3) % 3 * 50;
        final String wild = Explore.GENRES[1 + (int) ((day + profile.hashCode()) % (Explore.GENRES.length - 4) + (Explore.GENRES.length - 4)) % (Explore.GENRES.length - 4)];
        final Set<String> wildIds = new HashSet<String>();
        List<Future<List<Cinemeta.Title>>> jobs = new ArrayList<Future<List<Cinemeta.Title>>>();
        for (final String type : new String[] {"movie", "series"}) {
            for (final String g : genres) {
                jobs.add(FETCH.submit(new Callable<List<Cinemeta.Title>>() {
                    public List<Cinemeta.Title> call() throws Exception { return Cinemeta.top(c, type, g, skip); }
                }));
            }
            if (!genres.contains(wild) && !(Explore.seriesOnly(wild) && type.equals("movie"))) {
                jobs.add(FETCH.submit(new Callable<List<Cinemeta.Title>>() {
                    public List<Cinemeta.Title> call() throws Exception {
                        List<Cinemeta.Title> l = Cinemeta.top(c, type, wild, 0);
                        synchronized (wildIds) { for (Cinemeta.Title t : l) wildIds.add(t.id); }
                        return l;
                    }
                }));
            }
        }
        List<Cinemeta.Title> pool = new ArrayList<Cinemeta.Title>();
        for (Future<List<Cinemeta.Title>> f : jobs) {
            try { pool.addAll(f.get()); } catch (Exception ignored) { }
        }
        if (pool.isEmpty()) return pool;
        List<Cinemeta.Title> ranked = DiscoverPanel.alternate(Taste.rank(c, profile, pool));
        if (ranked.size() > KEEP) ranked = new ArrayList<Cinemeta.Title>(ranked.subList(0, KEEP));
        // One title of the genre off the beaten path, in fourth place.
        for (Cinemeta.Title t : Taste.rank(c, profile, pool)) {
            boolean w;
            synchronized (wildIds) { w = wildIds.contains(t.id); }
            if (!w) continue;
            boolean there = false;
            for (Cinemeta.Title x : ranked) if (x.id.equals(t.id)) there = true;
            if (!there) ranked.add(Math.min(3, ranked.size()), t);
            break;
        }
        return ranked;
    }

    private static boolean build(final Context c, String profile) throws Exception {
        List<Cinemeta.Title> ranked = new ForYou(c, profile, Explore.ALL, "").next();
        if (ranked.size() < KEEP) {
            // Few ratings, or no TMDB key: the genre lists fill up the row.
            Set<String> have = new HashSet<String>();
            for (Cinemeta.Title t : ranked) have.add(t.id);
            for (Cinemeta.Title t : byGenre(c, profile)) if (have.add(t.id)) ranked.add(t);
        }
        if (ranked.isEmpty()) return false;
        if (ranked.size() > KEEP) ranked = new ArrayList<Cinemeta.Title>(ranked.subList(0, KEEP));
        // A title loved at least six months ago comes back as a pick, marked, in third place.
        final Set<String> again = new HashSet<String>();
        List<Taste.Vote> due = Taste.rewatchDue(c, profile, 180L * 24L * 3600L * 1000L);
        if (!due.isEmpty()) {
            Cinemeta.Title t = Lists.toTitle(due.get(0));
            boolean there = false;
            for (Cinemeta.Title x : ranked) if (x.id.equals(t.id)) there = true;
            if (!there) {
                ranked.add(Math.min(2, ranked.size()), t);
                again.add(t.id);
            }
        }

        // The Portuguese title of each and its backdrop, four at a time.
        final Map<String, String> names = new HashMap<String, String>();
        List<Future<?>> parts = new ArrayList<Future<?>>();
        for (final Cinemeta.Title t : ranked) {
            parts.add(FETCH.submit(new Runnable() {
                public void run() {
                    try {
                        Where.Info i = Where.info(c, t.id, t.name);
                        if (i != null && !i.title.isEmpty()) synchronized (names) { names.put(t.id, i.title); }
                    } catch (Exception ignored) { }
                    Backdrops.ensure(c, t.id);
                }
            }));
        }
        for (Future<?> f : parts) {
            try { f.get(); } catch (Exception ignored) { }
        }

        JSONArray a = new JSONArray();
        Set<String> keep = new HashSet<String>();
        for (Cinemeta.Title t : ranked) {
            if (!image(c, t.id).isFile()) continue;
            JSONArray g = new JSONArray();
            for (String s : t.genres) g.put(s);
            String pt;
            synchronized (names) { pt = names.get(t.id); }
            a.put(new JSONObject().put("i", t.id).put("e", t.name).put("n", pt == null ? t.name : pt)
                    .put("t", t.type).put("y", t.year).put("r", (double) t.rating).put("g", g)
                    .put("why", t.why).put("w", again.contains(t.id) ? 1 : 0));
            keep.add(t.id);
        }
        if (a.length() == 0) return false;
        File f = json(c, profile), tmp = new File(f.getPath() + ".tmp");
        FileOutputStream out = new FileOutputStream(tmp);
        try { out.write(a.toString().getBytes("UTF-8")); } finally { out.close(); }
        if (!tmp.renameTo(f)) { f.delete(); tmp.renameTo(f); }
        prune(c);
        return true;
    }

    /** Drops the backdrops no profile's list mentions any more. */
    private static void prune(Context c) {
        Set<String> used = new HashSet<String>();
        for (String p : Taste.IDS) {
            JSONArray a = read(json(c, p));
            if (a == null) continue;
            for (int i = 0; i < a.length(); i++) {
                JSONObject o = a.optJSONObject(i);
                if (o != null) used.add(o.optString("i"));
            }
        }
        File[] files = c.getCacheDir().listFiles();
        if (files == null) return;
        for (File f : files) {
            String n = f.getName();
            // The pictures this file used to keep under its own names: now one file per title.
            if (n.startsWith("recs-tt") && n.endsWith(".jpg")) f.delete();
        }
        Backdrops.trim(c, used);
    }
}
