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
import android.graphics.PorterDuff;
import android.graphics.PorterDuffXfermode;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;

/**
 * One title's page: its art fading into the home background, what it is, where to watch it, a row
 * of marks and what is like it. It is drawn at once from what is known and filled in as the
 * answers arrive; an answer for a page that was left is dropped.
 */
final class TitlePage {

    private static final int TEXT = 0xFFFFFFFF, SUB = 0xFFC9D3DE, WHY = 0xFF9CC4F2;
    private static final int PILL = 0x24FFFFFF, FOCUS_BG = 0xFFF4F7FA, FOCUS_TEXT = 0xFF0B1F38;
    private static final int COLUMN = 520;

    private static final ExecutorService WORK = Net.pool(4);
    private static final Handler UI = new Handler(Looper.getMainLooper());

    private final Context c;
    private final SettingsPanel.Host host;
    private final String prof;
    private Cinemeta.Title t;
    private boolean full;
    private JSONObject extra;
    private Where.Info info;

    private final FrameLayout root;
    private final ScrollView scroll;
    private final ImageView art;
    private final LinearLayout column, actions, similar;
    private final TextView title, meta, why, synopsis, credits, status, caption, similarHead;
    private final TextView watch, trailer, more;
    private final List<Runnable> paints = new ArrayList<Runnable>();
    private Runnable onWatch;
    private List<Where.Offer> others = new ArrayList<Where.Offer>();
    private final List<String> missing = new ArrayList<String>();

    static void open(Context c, SettingsPanel.Host host, Cinemeta.Title base) {
        TitlePage p = new TitlePage(c, host, base);
        host.showPanel(p.root);
        p.load();
    }

    private TitlePage(Context c, SettingsPanel.Host host, Cinemeta.Title base) {
        this.c = c;
        this.host = host;
        this.t = base;
        this.prof = Taste.selected(c);
        Where.load(c);
        info = Where.cachedInfo(base.id);

        root = new FrameLayout(c);
        root.setBackgroundColor(0xFF0B1F38);
        root.setTag(Panel.HOME_BG_TAG);
        root.setClickable(true);
        art = new ImageView(c);
        art.setScaleType(ImageView.ScaleType.FIT_XY);
        art.setAlpha(0f);
        root.addView(art, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        scroll = new ScrollView(c);
        scroll.setVerticalScrollBarEnabled(false);
        scroll.setClipToPadding(false);
        column = new LinearLayout(c);
        column.setOrientation(LinearLayout.VERTICAL);
        column.setPadding(dp(48), dp(28), dp(48), dp(20));
        column.setClipChildren(false);
        column.setClipToPadding(false);
        scroll.addView(column);
        root.addView(scroll, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        title = text(34, TEXT, 2, 0);
        title.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        meta = text(15, SUB, 2, 6);
        why = text(15, WHY, 2, 6);
        synopsis = text(16, 0xFFE6ECF2, 4, 12);
        synopsis.setLineSpacing(dp(3), 1f);
        credits = text(14, SUB, 3, 10);

        actions = row(16);
        watch = pill(actions, new Runnable() { public void run() { if (onWatch != null) onWatch.run(); } });
        watch.setText(R.string.dc_loading_where);
        trailer = pill(actions, new Runnable() {
            public void run() { DiscoverPanel.trailer(TitlePage.this.c, t, name()); }
        });
        trailer.setText(R.string.dc_p_trailer);
        if (!Where.installed(c, Where.YOUTUBE_PKG)) trailer.setVisibility(View.GONE);
        more = pill(actions, new Runnable() { public void run() { showOthers(); } });
        more.setText(R.string.dc_p_more);
        more.setVisibility(View.GONE);
        status = text(14, SUB, 1, 6);
        status.setVisibility(View.GONE);

        LinearLayout marks = row(12);
        mark(marks, R.drawable.ic_rate_love, 0xFFFF6B9A, Taste.LOVE);
        mark(marks, R.drawable.ic_rate_like, 0xFF7BD88F, Taste.LIKE);
        mark(marks, R.drawable.ic_rate_no, 0xFFF0B35A, Taste.NO);
        mark(marks, R.drawable.ic_rate_seen, 0xFF8FB8FF, Taste.WATCHED);
        mark(marks, R.drawable.ic_rate_later, 0xFFE0C070, 0);
        caption = plain(14, SUB);
        caption.setSingleLine(true);
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        clp.leftMargin = dp(8);
        marks.addView(caption, clp);

        similarHead = text(17, TEXT, 1, 22);
        similarHead.setText(R.string.dc_p_similar);
        similarHead.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        similarHead.setVisibility(View.GONE);
        HorizontalScrollView hs = new HorizontalScrollView(c);
        hs.setHorizontalScrollBarEnabled(false);
        hs.setClipToPadding(false);
        hs.setClipChildren(false);
        hs.setPadding(dp(4), dp(10), dp(4), dp(10));
        similar = new LinearLayout(c);
        similar.setClipChildren(false);
        similar.setClipToPadding(false);
        hs.addView(similar);
        column.addView(hs);
        fill();
        refreshMarks();
    }

    // ------------------------------------------------------------------ building

    private int dp(int v) { return AppModel.dp(c, v); }

    private TextView plain(int sp, int color) {
        TextView v = new TextView(c);
        v.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        v.setTextColor(color);
        return v;
    }

    private TextView text(int sp, int color, int lines, int top) {
        TextView v = plain(sp, color);
        v.setMaxLines(lines);
        v.setEllipsize(TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(dp(COLUMN), ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(top);
        column.addView(v, lp);
        return v;
    }

    private LinearLayout row(int top) {
        LinearLayout r = new LinearLayout(c);
        r.setGravity(Gravity.CENTER_VERTICAL);
        r.setClipChildren(false);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(top);
        column.addView(r, lp);
        return r;
    }

    private GradientDrawable round(int color) {
        GradientDrawable g = new GradientDrawable();
        g.setCornerRadius(dp(22));
        g.setColor(color);
        return g;
    }

    /** Focus on the top part brings the title back into view. */
    private void toTop() { scroll.smoothScrollTo(0, 0); }

    private TextView pill(LinearLayout in, final Runnable act) {
        final TextView v = plain(16, TEXT);
        v.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        v.setSingleLine(true);
        v.setGravity(Gravity.CENTER_VERTICAL);
        v.setPadding(dp(20), 0, dp(20), 0);
        v.setFocusable(true);
        v.setFocusableInTouchMode(true);
        v.setBackground(round(PILL));
        v.setOnFocusChangeListener(new View.OnFocusChangeListener() {
            public void onFocusChange(View x, boolean has) {
                v.setBackground(round(has ? FOCUS_BG : PILL));
                v.setTextColor(has ? FOCUS_TEXT : TEXT);
                if (has) toTop();
            }
        });
        v.setOnClickListener(new View.OnClickListener() { public void onClick(View x) { act.run(); } });
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(44));
        lp.rightMargin = dp(10);
        in.addView(v, lp);
        return v;
    }

    /** A round mark; what it is called shows beside the row while it has focus. A mark of 0 is "watch later". */
    private void mark(LinearLayout in, int res, final int color, final int rating) {
        final ImageView v = new ImageView(c);
        final String label = rating == 0 ? c.getString(R.string.dc_later) : DiscoverPanel.ratingLabel(c, rating);
        v.setImageResource(res);
        v.setScaleType(ImageView.ScaleType.FIT_CENTER);
        v.setPadding(dp(11), dp(11), dp(11), dp(11));
        v.setFocusable(true);
        v.setFocusableInTouchMode(true);
        v.setContentDescription(label);
        final Runnable paint = new Runnable() {
            public void run() {
                boolean on = isOn(rating), has = v.isFocused();
                GradientDrawable g = round(has ? FOCUS_BG : PILL);
                if (on) g.setStroke(dp(2), color);
                v.setBackground(g);
                v.setSelected(on);
                v.setColorFilter(on ? color : has ? FOCUS_TEXT : TEXT, PorterDuff.Mode.SRC_IN);
            }
        };
        paints.add(paint);
        v.setOnFocusChangeListener(new View.OnFocusChangeListener() {
            public void onFocusChange(View x, boolean has) {
                paint.run();
                caption.setText(has ? label : voters());
                if (has) toTop();
            }
        });
        v.setOnClickListener(new View.OnClickListener() {
            public void onClick(View x) {
                boolean on = isOn(rating);
                if (rating == 0) Taste.setLater(c, prof, t, !on);
                else if (!on) Taste.rate(c, prof, t, rating);
                // "Watched" kept beside a rating is not undone here: that would drop the rating.
                else if (Taste.vote(c, prof, t.id) == rating) Taste.rate(c, prof, t, 0);
                refreshMarks();
            }
        });
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(dp(44), dp(44));
        lp.rightMargin = dp(8);
        in.addView(v, lp);
    }

    private boolean isOn(int rating) {
        if (rating == 0) return Taste.isLater(c, prof, t.id);
        if (rating == Taste.WATCHED) return Taste.seen(c, prof, t.id);
        return Taste.vote(c, prof, t.id) == rating;
    }

    private void refreshMarks() {
        for (Runnable r : paints) r.run();
        caption.setText(voters());
    }

    /** What each of the two made of it. */
    private String voters() {
        StringBuilder s = new StringBuilder();
        for (String p : new String[] {Taste.VINI, Taste.LENA}) {
            int v = Taste.vote(c, p, t.id);
            int res = v == Taste.LOVE ? R.string.dc_p_loved : v == Taste.LIKE ? R.string.dc_p_liked
                    : v == Taste.NO ? R.string.dc_p_disliked : v == Taste.WATCHED ? R.string.dc_p_watched : R.string.dc_p_unrated;
            s.append(s.length() == 0 ? "" : "  ·  ").append(c.getString(res, DiscoverPanel.name(c, p)));
        }
        return s.toString();
    }

    // ------------------------------------------------------------------ filling

    private String name() { return info != null && !info.title.isEmpty() ? info.title : t.name; }

    private static void show(TextView v, String s) {
        v.setText(s);
        v.setVisibility(s.isEmpty() ? View.GONE : View.VISIBLE);
    }

    private static String join(String a, String sep, String b) {
        return a.isEmpty() ? b : b.isEmpty() ? a : a + sep + b;
    }

    private void fill() {
        title.setText(name());
        String dot = "  ·  ";
        String m = c.getString(t.series() ? R.string.dc_type_series : R.string.dc_type_movie);
        m = join(m, dot, t.year);
        m = join(m, dot, t.runtime);
        if (t.series() && extra != null && extra.optInt("seasons") > 0) {
            int n = extra.optInt("seasons");
            m = join(m, dot, n == 1 ? c.getString(R.string.dc_p_season) : c.getString(R.string.dc_p_seasons, n));
            String st = extra.optString("status");
            if (st.equals("Ended")) m = join(m, dot, c.getString(R.string.dc_p_ended));
            else if (st.equals("Canceled")) m = join(m, dot, c.getString(R.string.dc_p_canceled));
            else if (st.equals("Returning Series")) m = join(m, dot, c.getString(R.string.dc_p_airing));
        }
        // Named only once it is Cinemeta's: a list may carry TMDB's, which is another number.
        if (full && t.rating > 0) m = join(m, dot, "IMDb " + t.rating);
        String g = "";
        for (int i = 0; i < t.genres.length && i < 3; i++) g = join(g, ", ", Explore.genreName(c, t.genres[i]));
        show(meta, join(m, dot, g));
        show(why, t.why);
        show(synopsis, info != null && !info.desc.isEmpty() ? info.desc : t.desc);
        String cr = "";
        if (extra != null) {
            String lead = "", cast = "";
            JSONArray a = extra.optJSONArray("people");
            int n = 0;
            for (int i = 0; a != null && i < a.length() && n < 3; i++) {
                JSONObject o = a.optJSONObject(i);
                if (o != null && o.optInt("lead") == 1) { lead = join(lead, ", ", o.optString("name")); n++; }
            }
            a = extra.optJSONArray("castNames");
            for (int i = 0; a != null && i < a.length(); i++) cast = join(cast, ", ", a.optString(i));
            if (!lead.isEmpty()) cr = c.getString(t.series() ? R.string.dc_p_creator : R.string.dc_p_director, lead);
            if (!cast.isEmpty()) cr = join(cr, "\n", c.getString(R.string.dc_p_cast, cast));
        }
        if (!name().equalsIgnoreCase(t.name)) cr = join(cr, "\n", c.getString(R.string.dc_original_title, t.name));
        show(credits, cr);
    }

    private boolean gone() { return !root.isAttachedToWindow(); }

    private void load() {
        watch.post(new Runnable() { public void run() { watch.requestFocus(); } });
        final Cinemeta.Title base = t;
        WORK.execute(new Runnable() {
            public void run() {
                try {
                    final Cinemeta.Title m = Cinemeta.meta(base.type, base.id);
                    if (m.poster.isEmpty()) m.poster = base.poster;
                    if (m.genres.length == 0) m.genres = base.genres;
                    m.why = base.why;
                    UI.post(new Runnable() {
                        public void run() { if (!gone()) { t = m; full = true; fill(); } }
                    });
                } catch (Exception ignored) { }
            }
        });
        WORK.execute(new Runnable() {
            public void run() {
                Where.Result r = null;
                try { r = Where.lookup(c, base.id, base.name); } catch (Exception ignored) { }
                final Where.Result res = r;
                UI.post(new Runnable() {
                    public void run() {
                        if (gone()) return;
                        info = res != null && res.info != null ? res.info : Where.cachedInfo(base.id);
                        fill();
                        offers(res == null ? null : res.offers);
                    }
                });
            }
        });
        WORK.execute(new Runnable() { public void run() { loadArt(base.id); } });
        WORK.execute(new Runnable() {
            public void run() {
                try {
                    ForYou f = new ForYou(c, prof, Explore.ALL, "");
                    final JSONObject page = f.page(base.id);
                    UI.post(new Runnable() {
                        public void run() { if (!gone()) { extra = page; fill(); } }
                    });
                    final List<Cinemeta.Title> like = f.like(page);
                    DiscoverPanel.prefetch(c, like);
                    UI.post(new Runnable() { public void run() { if (!gone()) addSimilar(like); } });
                } catch (Exception ignored) { }
            }
        });
    }

    // ------------------------------------------------------------------ where to watch

    private void offers(List<Where.Offer> list) {
        others = new ArrayList<Where.Offer>();
        missing.clear();
        if (list != null) {
            for (Where.Offer o : list) {
                if (Where.installed(c, o.pkg)) others.add(o); else missing.add(o.name);
            }
        }
        boolean stremio = Where.installed(c, Where.STREMIO_PKG);
        if (!others.isEmpty()) {
            final Where.Offer o = others.remove(0);
            watch.setText(c.getString(R.string.dc_p_watch, o.name) + "  ·  " + DiscoverPanel.offerKind(c, o));
            onWatch = new Runnable() { public void run() { DiscoverPanel.launch(c, o.pkg, o.name, o.url, t); } };
        } else {
            show(status, c.getString(list == null ? R.string.dc_where_failed : R.string.dc_not_in_apps));
            if (stremio) {
                watch.setText(R.string.dc_open_stremio);
                onWatch = new Runnable() { public void run() { openStremio(); } };
                stremio = false;
            } else {
                boolean had = watch.isFocused();
                View next = trailer.getVisibility() == View.VISIBLE ? trailer : ((ViewGroup) caption.getParent()).getChildAt(0);
                if (had) next.requestFocus();
                watch.setVisibility(View.GONE);
            }
        }
        if (stremio || !others.isEmpty() || !missing.isEmpty()) more.setVisibility(View.VISIBLE);
    }

    private void openStremio() {
        DiscoverPanel.launch(c, Where.STREMIO_PKG, "Stremio", Where.stremioLink(t), t);
    }

    private void showOthers() {
        Panel p = new Panel(c, c.getString(R.string.dc_where), null, Panel.SHEET);
        for (final Where.Offer o : others) {
            p.addRow(o.name, DiscoverPanel.offerKind(c, o), new Runnable() {
                public void run() { host.closePanel(); DiscoverPanel.launch(c, o.pkg, o.name, o.url, t); }
            });
        }
        if (Where.installed(c, Where.STREMIO_PKG)) {
            p.addRow("Stremio", c.getString(R.string.dc_stremio_value), new Runnable() {
                public void run() { host.closePanel(); openStremio(); }
            });
        }
        if (!missing.isEmpty()) p.addText(c.getString(R.string.dc_also_on, TextUtils.join(", ", missing)));
        p.addRow(c.getString(R.string.set_close), "", new Runnable() { public void run() { host.closePanel(); } });
        host.showPanel(p.root);
    }

    // ------------------------------------------------------------------ the art

    /** The small picture first, if it is there, then a larger one; each fades into the page's background. */
    private void loadArt(String id) {
        File small = Backdrops.ensure(c, id);
        if (small != null) showArt(masked(Recs.decode(small, 480)));
        if (gone()) return;
        try {
            byte[] data = Net.download("https://images.metahub.space/background/medium/" + id + "/img", 3 * 1024 * 1024);
            BitmapFactory.Options o = new BitmapFactory.Options();
            o.inJustDecodeBounds = true;
            BitmapFactory.decodeByteArray(data, 0, data.length, o);
            int sample = 1;
            while (o.outWidth / (sample * 2) >= 960) sample *= 2;
            o = new BitmapFactory.Options();
            o.inSampleSize = sample;
            showArt(masked(BitmapFactory.decodeByteArray(data, 0, data.length, o)));
        } catch (Throwable ignored) { }
    }

    private static Bitmap masked(Bitmap src) {
        if (src == null) return null;
        try {
            int w = 960, h = 540;
            Bitmap out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
            Canvas cv = new Canvas(out);
            float s = Math.max((float) w / src.getWidth(), (float) h / src.getHeight());
            float dw = src.getWidth() * s, dh = src.getHeight() * s;
            cv.drawBitmap(src, null, new RectF((w - dw) / 2, (h - dh) / 2, (w + dw) / 2, (h + dh) / 2), new Paint(Paint.FILTER_BITMAP_FLAG));
            src.recycle();
            Paint p = new Paint();
            p.setXfermode(new PorterDuffXfermode(PorterDuff.Mode.DST_IN));
            p.setShader(new LinearGradient(w * 0.4f, 0, w * 0.92f, 0, 0x00000000, 0xE6000000, Shader.TileMode.CLAMP));
            cv.drawRect(0, 0, w, h, p);
            p.setShader(new LinearGradient(0, h * 0.5f, 0, h * 0.95f, 0xFF000000, 0x1A000000, Shader.TileMode.CLAMP));
            cv.drawRect(0, 0, w, h, p);
            return out;
        } catch (Throwable t) {
            return null;
        }
    }

    private void showArt(final Bitmap b) {
        if (b == null) return;
        UI.post(new Runnable() {
            public void run() {
                if (gone()) return;
                art.setImageBitmap(b);
                art.animate().alpha(1f).setDuration(300).start();
            }
        });
    }

    // ------------------------------------------------------------------ what is like it

    private void addSimilar(List<Cinemeta.Title> list) {
        if (list.isEmpty()) return;
        similarHead.setVisibility(View.VISIBLE);
        for (Cinemeta.Title x : list) addCard(x);
    }

    private void addCard(final Cinemeta.Title x) {
        final int w = dp(164), h = w * 9 / 16;
        final FrameLayout card = new FrameLayout(c);
        card.setFocusable(true);
        card.setFocusableInTouchMode(true);
        GradientDrawable ph = round(PILL);
        ph.setCornerRadius(dp(8));
        card.setBackground(ph);
        final TextView label = plain(14, SUB);
        label.setText(DiscoverPanel.shownName(x));
        label.setGravity(Gravity.CENTER);
        label.setPadding(dp(8), dp(4), dp(8), dp(4));
        card.addView(label, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        final ImageView img = new ImageView(c);
        img.setScaleType(ImageView.ScaleType.FIT_XY);
        card.addView(img, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        card.setOnFocusChangeListener(new View.OnFocusChangeListener() {
            public void onFocusChange(View v, boolean has) {
                GradientDrawable ring = new GradientDrawable();
                ring.setCornerRadius(dp(8));
                ring.setStroke(dp(3), 0xF2FFFFFF);
                card.setForeground(has ? ring : null);
                card.setScaleX(has ? 1.06f : 1f);
                card.setScaleY(has ? 1.06f : 1f);
                if (has) scroll.smoothScrollTo(0, column.getHeight());
            }
        });
        card.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { open(c, host, x); }
        });
        card.setOnKeyListener(new View.OnKeyListener() {
            public boolean onKey(View v, int code, KeyEvent e) {
                if (code != KeyEvent.KEYCODE_MENU || Prefs.simpleMode(c)) return false;
                if (e.getAction() == KeyEvent.ACTION_UP) {
                    DiscoverPanel.showMenu(c, host, x, new Runnable() { public void run() { dropCard(card, x); } });
                }
                return true;
            }
        });
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(w, h);
        lp.rightMargin = dp(12);
        similar.addView(card, lp);
        WORK.execute(new Runnable() {
            public void run() {
                File f = Backdrops.ensure(c, x.id);
                Bitmap src = f == null ? null : Recs.decode(f, w);
                final Bitmap tile = src == null ? null : Recs.composeFrom(c, src, DiscoverPanel.shownName(x), w, h);
                if (tile == null) return;
                UI.post(new Runnable() {
                    public void run() {
                        if (gone()) return;
                        img.setImageBitmap(tile);
                        label.setVisibility(View.GONE);
                    }
                });
            }
        });
    }

    private void dropCard(View card, Cinemeta.Title x) {
        if (!Taste.settled(c, prof, x.id) && !Taste.isLater(c, prof, x.id)) return;
        final int at = similar.indexOfChild(card);
        similar.removeView(card);
        if (similar.getChildCount() == 0) similarHead.setVisibility(View.GONE);
        UI.post(new Runnable() {
            public void run() {
                if (similar.getChildCount() == 0) watch.requestFocus();
                else similar.getChildAt(Math.max(0, Math.min(at, similar.getChildCount() - 1))).requestFocus();
            }
        });
    }
}
