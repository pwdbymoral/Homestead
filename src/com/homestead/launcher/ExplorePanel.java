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
import android.graphics.Bitmap;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Explore: the catalogue by kind (movies, series, anime, documentaries) and genre, either in
 * the order of the selected profile's taste or by popularity, as a list or as thumbnails, in one
 * endless scroll: the next batch is asked for when the focus gets near the end of what is
 * shown. Thumbnails are loaded for the screens around the one in view and let go of beyond,
 * so the page stays small however far it is scrolled.
 */
final class ExplorePanel {

    private static final int NAVY = 0xFF0B1F38, TEXT = 0xFFEAF0F7, SUB = 0xFFA9BACC, MUTE = 0xFF7C8FA4;
    private static final int ROW_BG = 0x14FFFFFF, FOCUS_BG = 0xFFE8EEF6, FOCUS_TEXT = 0xFF0B1F38, HEAD = 0xFF7FA8D8;
    private static final int COLS = 5;

    private static final ExecutorService WORK = Net.pool(1);
    private static final ExecutorService FETCH = Net.pool(3);
    private static final Handler UI = new Handler(Looper.getMainLooper());

    private final Context c;
    private final SettingsPanel.Host host;
    final FrameLayout root;
    private final ScrollView scroll;
    private final LinearLayout content;
    private final TextView status;
    private final Chip kindChip, genreChip, orderChip, formatChip;

    private String kind = Explore.ALL, genre = "", mode = "discover";
    private final Chip modeChip;
    private boolean forYou, grid, firstLoad = true, loading;
    private Explore.Pager pager;
    private int generation;
    private final List<Cinemeta.Title> shown = new ArrayList<Cinemeta.Title>();
    private final List<View> cells = new ArrayList<View>();
    private final List<Card> cards = new ArrayList<Card>();
    private final List<RowThumb> thumbs = new ArrayList<RowThumb>();
    private LinearLayout gridRow;
    private View skeleton;
    private final int cardW, cardH, gap;

    /** Opens Explore on top of the home screen. */
    static void open(Context c, SettingsPanel.Host host, boolean forYou) {
        open(c, host, "discover", forYou);
    }

    /** Opens Explore on one of the sources: "discover", Lists.LATER or Lists.REWATCH. */
    static void open(Context c, SettingsPanel.Host host, String mode) {
        open(c, host, mode, true);
    }

    private static void open(Context c, SettingsPanel.Host host, String mode, boolean forYou) {
        ExplorePanel p = new ExplorePanel(c, host, forYou);
        p.mode = mode;
        host.showPanel(p.root);
        p.restart();
    }

    private int dp(int v) { return AppModel.dp(c, v); }

    private static SharedPreferences prefs(Context c) {
        return c.getSharedPreferences("taste", Context.MODE_PRIVATE);
    }

    private ExplorePanel(Context ctx, SettingsPanel.Host host, boolean forYou) {
        this.c = ctx;
        Where.load(ctx);
        this.host = host;
        this.forYou = forYou;
        this.grid = prefs(ctx).getBoolean("explore_grid", false);
        this.gap = dp(14);
        int avail = ctx.getResources().getDisplayMetrics().widthPixels - 2 * dp(48) - 2 * dp(8);
        this.cardW = (avail - (COLS - 1) * gap) / COLS;
        this.cardH = cardW * 9 / 16;

        root = new FrameLayout(ctx);
        root.setBackgroundColor(NAVY);
        root.setTag(Panel.HOME_BG_TAG);
        root.setClickable(true);

        LinearLayout main = new LinearLayout(ctx);
        main.setOrientation(LinearLayout.VERTICAL);
        main.setPadding(dp(48), dp(30), dp(48), 0);

        TextView title = text(ctx.getString(R.string.dc_explore), 28, TEXT);
        title.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        main.addView(title, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        LinearLayout chips = new LinearLayout(ctx);
        chips.setOrientation(LinearLayout.HORIZONTAL);
        chips.setClipChildren(false);
        modeChip = new Chip(ctx.getString(R.string.dc_x_show), new Runnable() {
            public void run() { cycleMode(); }
        });
        kindChip = new Chip(ctx.getString(R.string.dc_x_kind), new Runnable() {
            public void run() { cycleKind(); }
        });
        genreChip = new Chip(ctx.getString(R.string.dc_x_genre), new Runnable() {
            public void run() { pickGenre(); }
        });
        orderChip = new Chip(ctx.getString(R.string.dc_x_order), new Runnable() {
            public void run() { ExplorePanel.this.forYou = !ExplorePanel.this.forYou; restart(); }
        });
        formatChip = new Chip(ctx.getString(R.string.dc_x_format), new Runnable() {
            public void run() { toggleFormat(); }
        });
        for (Chip ch : new Chip[] {modeChip, kindChip, genreChip, orderChip, formatChip}) {
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            lp.rightMargin = dp(10);
            chips.addView(ch.cell, lp);
        }
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        clp.topMargin = dp(14);
        clp.bottomMargin = dp(8);
        main.addView(chips, clp);

        scroll = new ScrollView(ctx);
        scroll.setVerticalScrollBarEnabled(false);
        scroll.setClipToPadding(false);
        scroll.setClipChildren(false);
        scroll.setPadding(dp(8), dp(10), dp(8), dp(24));
        content = new LinearLayout(ctx);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setClipChildren(false);
        scroll.addView(content, new ScrollView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        main.addView(scroll, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        root.addView(main, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        status = text("", 15, SUB);
        status.setPadding(dp(4), dp(12), 0, dp(12));

        scroll.getViewTreeObserver().addOnScrollChangedListener(new android.view.ViewTreeObserver.OnScrollChangedListener() {
            public void onScrollChanged() {
                UI.removeCallbacks(trim);
                UI.postDelayed(trim, 250);
            }
        });
        refreshChips();
        // Closed for good (a page above it only hides it): stop the reads that chain on.
        root.addOnAttachStateChangeListener(new View.OnAttachStateChangeListener() {
            public void onViewAttachedToWindow(View v) { }
            public void onViewDetachedFromWindow(View v) {
                generation++;
                loading = false;
                UI.removeCallbacks(trim);
            }
        });
    }

    private TextView text(String s, int sp, int color) {
        TextView t = new TextView(c);
        t.setText(s);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        t.setTextColor(color);
        return t;
    }

    // ------------------------------------------------------------------ the filters

    /** A button of the bar: its name small above its value. */
    private final class Chip {
        final LinearLayout cell;
        private final TextView name, value;
        private boolean focused;

        Chip(String label, final Runnable onSelect) {
            cell = new LinearLayout(c);
            cell.setOrientation(LinearLayout.VERTICAL);
            cell.setFocusable(true);
            cell.setFocusableInTouchMode(true);
            cell.setPadding(dp(16), dp(8), dp(16), dp(9));
            name = text(label.toUpperCase(java.util.Locale.getDefault()), 13, MUTE);
            name.setLetterSpacing(0.1f);
            value = text("", 17, TEXT);
            value.setSingleLine(true);
            value.setEllipsize(TextUtils.TruncateAt.END);
            cell.addView(name);
            cell.addView(value);
            cell.setOnFocusChangeListener(new View.OnFocusChangeListener() {
                public void onFocusChange(View v, boolean has) { focused = has; paint(); }
            });
            cell.setOnClickListener(new View.OnClickListener() {
                public void onClick(View v) { onSelect.run(); }
            });
            paint();
        }

        void set(String v) { value.setText(v); }

        void paint() {
            GradientDrawable bg = new GradientDrawable();
            bg.setCornerRadius(dp(12));
            bg.setColor(focused ? FOCUS_BG : ROW_BG);
            cell.setBackground(bg);
            name.setTextColor(focused ? 0xFF4A6178 : MUTE);
            value.setTextColor(focused ? FOCUS_TEXT : TEXT);
        }
    }

    private boolean local() { return !"discover".equals(mode); }

    private void cycleMode() {
        mode = "discover".equals(mode) ? Lists.LATER : Lists.LATER.equals(mode) ? Lists.REWATCH : "discover";
        restart();
    }

    private void refreshChips() {
        modeChip.set(c.getString(Lists.LATER.equals(mode) ? R.string.dc_later_row
                : Lists.REWATCH.equals(mode) ? R.string.dc_rewatch_row : R.string.dc_x_src_discover));
        orderChip.cell.setVisibility(local() ? View.GONE : View.VISIBLE);
        kindChip.set(Explore.kindName(c, kind));
        genreChip.set(Explore.genreName(c, genre));
        orderChip.set(forYou ? c.getString(R.string.dc_x_foryou, DiscoverPanel.name(c, Taste.selected(c)))
                : c.getString(R.string.dc_x_trending));
        formatChip.set(c.getString(grid ? R.string.dc_x_thumbs : R.string.dc_x_list));
    }

    private void cycleKind() {
        int i = 0;
        for (int k = 0; k < Explore.KINDS.length; k++) if (Explore.KINDS[k].equals(kind)) i = k;
        kind = Explore.KINDS[(i + 1) % Explore.KINDS.length];
        if (Explore.seriesOnly(genre) && !kind.equals(Explore.ALL) && !kind.equals(Explore.SERIES)) genre = "";
        restart();
    }

    private void pickGenre() {
        Panel p = new Panel(c, c.getString(R.string.dc_x_genre), null);
        for (final String g : Explore.GENRES) {
            if (Explore.seriesOnly(g) && !kind.equals(Explore.ALL) && !kind.equals(Explore.SERIES)) continue;
            p.addRow(Explore.genreName(c, g), g.equals(genre) ? "✓" : "", new Runnable() {
                public void run() {
                    genre = g;
                    host.closePanel();
                    restart();
                }
            });
        }
        host.showPanel(p.root);
    }

    private void toggleFormat() {
        grid = !grid;
        prefs(c).edit().putBoolean("explore_grid", grid).apply();
        refreshChips();
        clearItems();
        for (Cinemeta.Title t : shown) addItem(t);
        setStatus();
        UI.post(new Runnable() { public void run() { focusFirstItem(); } });
    }

    // ------------------------------------------------------------------ loading

    private void restart() {
        generation++;
        loading = false;
        shown.clear();
        clearItems();
        pager = local() ? new Explore.Pager(c, mode, kind, genre, Taste.selected(c))
                : new Explore.Pager(c, kind, genre, Taste.selected(c), forYou);
        refreshChips();
        loadMore();
    }

    private void loadMore() {
        if (loading || pager == null) return;
        if (pager.done()) { setStatus(); return; }
        loading = true;
        status.setText("");
        status.setFocusable(false);
        showSkeleton();
        final int gen = generation;
        final Explore.Pager p = pager;
        WORK.execute(new Runnable() {
            public void run() {
                List<Cinemeta.Title> batch = null;
                try {
                    batch = p.next();
                    if (!batch.isEmpty()) DiscoverPanel.prefetch(c, batch);
                } catch (IOException e) {
                    batch = null;
                }
                final List<Cinemeta.Title> got = batch;
                UI.post(new Runnable() {
                    public void run() {
                        if (gen != generation) return;
                        loading = false;
                        hideSkeleton();
                        if (got == null) { showRetry(); return; }
                        boolean wasEmpty = shown.isEmpty();
                        for (Cinemeta.Title t : got) { shown.add(t); addItem(t); }
                        setStatus();
                        if (wasEmpty && !got.isEmpty() && firstLoad) {
                            firstLoad = false;
                            focusFirstItem();
                        }
                        // Short of a screenful, or nothing passed the filter on this round: go on.
                        UI.post(new Runnable() {
                            public void run() {
                                if (gen != generation || loading || pager.done()) return;
                                if (got.isEmpty() || content.getHeight() < scroll.getHeight()) loadMore();
                            }
                        });
                    }
                });
            }
        });
    }

    /** A line at the foot of the list that asks again when selected, for after a failed read. */
    private void showRetry() {
        status.setText(c.getString(R.string.dc_offline) + "  " + c.getString(R.string.dc_x_retry));
        status.setFocusable(true);
        status.setFocusableInTouchMode(true);
        status.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { loadMore(); }
        });
    }

    private void setStatus() {
        status.setFocusable(false);
        status.setOnClickListener(null);
        if (pager != null && pager.done()) {
            int none = Lists.LATER.equals(mode) ? R.string.dc_x_empty_later : Lists.REWATCH.equals(mode) ? R.string.dc_x_empty_rewatch : R.string.dc_x_none;
            status.setText(c.getString(shown.isEmpty() ? none : R.string.dc_x_end));
        } else {
            status.setText("");
        }
    }

    private void focusFirstItem() {
        if (!cells.isEmpty()) cells.get(0).requestFocus();
    }

    // ------------------------------------------------------------------ the items

    /** Placeholders at the foot of the list while the next batch is on its way. */
    private void showSkeleton() {
        hideSkeleton();
        boolean first = shown.isEmpty();
        skeleton = grid ? Skeleton.cardGrid(c, first ? 3 : 1, COLS, cardW, cardH, gap)
                : Skeleton.listRows(c, first ? 6 : 2);
        content.addView(skeleton, Math.max(0, content.getChildCount() - 1), new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
    }

    private void hideSkeleton() {
        if (skeleton != null) {
            content.removeView(skeleton);
            skeleton = null;
        }
    }

    private void clearItems() {
        skeleton = null;
        content.removeAllViews();
        cells.clear();
        cards.clear();
        thumbs.clear();
        gridRow = null;
        content.addView(status);
    }

    private void addItem(Cinemeta.Title t) {
        View cell;
        if (grid) {
            Card card = new Card(t);
            cards.add(card);
            cell = card.view;
            if (gridRow == null || gridRow.getChildCount() == COLS) {
                gridRow = new LinearLayout(c);
                gridRow.setOrientation(LinearLayout.HORIZONTAL);
                gridRow.setClipChildren(false);
                LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                rlp.bottomMargin = gap;
                content.addView(gridRow, content.getChildCount() - 1, rlp);
            }
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(cardW, cardH);
            if (gridRow.getChildCount() > 0) lp.leftMargin = gap;
            gridRow.addView(cell, lp);
            card.maybeLoad();
        } else {
            cell = listRow(t);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.bottomMargin = dp(8);
            content.addView(cell, content.getChildCount() - 1, lp);
        }
        cells.add(cell);
        final Cinemeta.Title title = t;
        cell.setOnKeyListener(new View.OnKeyListener() {
            public boolean onKey(View v, int code, android.view.KeyEvent e) {
                if (code != android.view.KeyEvent.KEYCODE_MENU || Prefs.simpleMode(c)) return false;
                if (e.getAction() == android.view.KeyEvent.ACTION_UP) {
                    DiscoverPanel.showMenu(c, host, title, new Runnable() {
                        public void run() { dropIfGone(title); }
                    });
                }
                return true;
            }
        });
        View.OnFocusChangeListener base = cell.getOnFocusChangeListener();
        final View.OnFocusChangeListener inner = base;
        cell.setOnFocusChangeListener(new View.OnFocusChangeListener() {
            public void onFocusChange(View v, boolean has) {
                if (inner != null) inner.onFocusChange(v, has);
                if (has && forYou && !local()) SeenPicks.focused(c, Taste.selected(c), title.id);
                // Near the end of what is shown: ask for the next batch before it is needed.
                if (has && cells.indexOf(v) >= cells.size() - 8) loadMore();
            }
        });
    }

    /** Takes a title off the page once what was chosen in its menu means it no longer belongs there. */
    private void dropIfGone(Cinemeta.Title t) {
        String prof = Taste.selected(c);
        boolean gone;
        if (Lists.LATER.equals(mode)) gone = !Taste.isLater(c, prof, t.id);
        else if (local()) {
            gone = true;
            for (Taste.Vote v : Taste.rewatch(c, prof)) if (v.id.equals(t.id)) gone = false;
        } else gone = Taste.settled(c, prof, t.id) || forYou && Taste.isLater(c, prof, t.id);
        final int at = shown.indexOf(t);
        if (!gone || at < 0) return;
        shown.remove(at);
        View cell = cells.remove(at);
        if (grid) {
            cards.remove(at);
            // The cards after it move up by one; the rows are the first children of the page.
            for (int r = at / COLS; r * COLS <= cells.size(); r++) ((LinearLayout) content.getChildAt(r)).removeAllViews();
            for (int i = at / COLS * COLS; i < cells.size(); i++) {
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(cardW, cardH);
                if (i % COLS > 0) lp.leftMargin = gap;
                ((LinearLayout) content.getChildAt(i / COLS)).addView(cells.get(i), lp);
            }
            gridRow = cells.isEmpty() ? null : (LinearLayout) content.getChildAt((cells.size() - 1) / COLS);
            // A row left empty goes, or the next batch would be added after it.
            if (cells.size() % COLS == 0) content.removeViewAt(cells.size() / COLS);
        } else {
            thumbs.remove(at);
            content.removeView(cell);
        }
        // After the page has taken its focus back from the menu.
        UI.post(new Runnable() {
            public void run() {
                if (cells.isEmpty()) kindChip.cell.requestFocus();
                else cells.get(Math.min(at, cells.size() - 1)).requestFocus();
                if (cells.size() - at < 8) loadMore();
                UI.post(trim);
            }
        });
    }

    private String shownName(Cinemeta.Title t) {
        Where.Info i = Where.cachedInfo(t.id);
        return i != null && !i.title.isEmpty() ? i.title : t.name;
    }

    private void open(Cinemeta.Title t) {
        DiscoverPanel.showTitle(c, host, t);
    }

    // ---- the list format

    private View listRow(final Cinemeta.Title t) {
        final LinearLayout row = new LinearLayout(c);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setFocusable(true);
        row.setFocusableInTouchMode(true);
        row.setPadding(dp(14), dp(10), dp(16), dp(10));

        ImageView thumb = new ImageView(c);
        thumb.setScaleType(ImageView.ScaleType.CENTER_CROP);
        GradientDrawable ph = new GradientDrawable();
        ph.setCornerRadius(dp(6));
        ph.setColor(0x33FFFFFF);
        thumb.setBackground(ph);
        thumb.setClipToOutline(true);
        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(dp(54), dp(81));
        tlp.rightMargin = dp(16);
        row.addView(thumb, tlp);
        final RowThumb rt = new RowThumb(row, thumb, t.poster);
        thumbs.add(rt);
        rt.load();

        LinearLayout col = new LinearLayout(c);
        col.setOrientation(LinearLayout.VERTICAL);
        final TextView name = text(label(t), 18, TEXT);
        name.setSingleLine(true);
        name.setEllipsize(TextUtils.TruncateAt.END);
        name.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        final TextView meta = text(meta(t), 15, SUB);
        meta.setSingleLine(true);
        Where.Info info = Where.cachedInfo(t.id);
        String syn = info != null && !info.desc.isEmpty() ? info.desc : t.desc;
        final TextView desc = text(syn, 15, MUTE);
        desc.setMaxLines(2);
        desc.setEllipsize(TextUtils.TruncateAt.END);
        col.addView(name);
        col.addView(meta);
        col.addView(desc);
        final TextView why = text(t.why, 14, HEAD);
        why.setSingleLine(true);
        why.setEllipsize(TextUtils.TruncateAt.END);
        if (t.why.isEmpty()) why.setVisibility(View.GONE);
        col.addView(why);
        row.addView(col, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        final View.OnFocusChangeListener paint = new View.OnFocusChangeListener() {
            public void onFocusChange(View v, boolean has) {
                GradientDrawable bg = new GradientDrawable();
                bg.setCornerRadius(dp(12));
                bg.setColor(has ? FOCUS_BG : ROW_BG);
                row.setBackground(bg);
                name.setTextColor(has ? FOCUS_TEXT : TEXT);
                meta.setTextColor(has ? 0xFF4A6178 : SUB);
                why.setTextColor(has ? 0xFF2A5A94 : HEAD);
                desc.setTextColor(has ? 0xFF4A6178 : MUTE);
                // Past what was fetched up front: the Portuguese text is fetched when the row is reached.
                if (has && Where.cachedInfo(t.id) == null) fillText(t, name, desc);
            }
        };
        row.setOnFocusChangeListener(paint);
        paint.onFocusChange(row, false);
        row.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { open(t); }
        });
        return row;
    }

    private void fillText(final Cinemeta.Title t, final TextView name, final TextView desc) {
        final int gen = generation;
        FETCH.execute(new Runnable() {
            public void run() {
                try { Where.info(c, t.id, t.name); } catch (Exception ignored) { }
                final Where.Info i = Where.cachedInfo(t.id);
                if (i == null) return;
                UI.post(new Runnable() {
                    public void run() {
                        if (gen != generation) return;
                        name.setText(label(t));
                        if (!i.desc.isEmpty()) desc.setText(i.desc);
                    }
                });
            }
        });
    }

    private String label(Cinemeta.Title t) {
        String n = shownName(t);
        return t.year.isEmpty() ? n : n + " (" + t.year + ")";
    }

    private String meta(Cinemeta.Title t) {
        StringBuilder s = new StringBuilder(c.getString(t.series() ? R.string.dc_type_series : R.string.dc_type_movie));
        if (t.rating > 0) s.append("   ★ ").append(t.rating);
        if (t.genres.length > 0) {
            s.append("   ");
            for (int i = 0; i < t.genres.length && i < 3; i++) {
                s.append(i == 0 ? "" : ", ").append(Explore.genreName(c, t.genres[i]));
            }
        }
        return s.toString();
    }

    private void loadThumb(final ImageView iv, final String url) {
        if (url == null || url.isEmpty()) return;
        Bitmap hit = Net.cachedPoster(url);
        if (hit != null) { iv.setImageBitmap(hit); return; }
        FETCH.execute(new Runnable() {
            public void run() {
                final Bitmap b = Net.poster(url, 108, 162);
                if (b == null) return;
                UI.post(new Runnable() {
                    public void run() { if (iv.isAttachedToWindow()) iv.setImageBitmap(b); }
                });
            }
        });
    }

    // ---- the thumbnail format

    /** One backdrop card: its picture is loaded when it is near the view and let go when far. */
    private final class Card {
        final Cinemeta.Title t;
        final FrameLayout view;
        final ImageView img;
        final TextView fallback;
        boolean loaded, loadingNow;

        Card(Cinemeta.Title title) {
            t = title;
            view = new FrameLayout(c);
            view.setFocusable(true);
            view.setFocusableInTouchMode(true);
            view.setClipChildren(false);
            GradientDrawable ph = new GradientDrawable();
            ph.setCornerRadius(dp(8));
            ph.setColor(0x26FFFFFF);
            view.setBackground(ph);
            img = new ImageView(c);
            img.setScaleType(ImageView.ScaleType.FIT_XY);
            view.addView(img, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
            // Until the picture is there, the name, so a card is never blank.
            fallback = text(shownName(t), 14, SUB);
            fallback.setGravity(Gravity.CENTER);
            fallback.setPadding(dp(10), dp(6), dp(10), dp(6));
            view.addView(fallback, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
            // Only on the card in focus: on every card it is noise, and it needs a few lines.
            final TextView why = text(t.why, 12, TEXT);
            why.setMaxLines(3);
            why.setEllipsize(TextUtils.TruncateAt.END);
            why.setPadding(dp(8), dp(4), dp(8), dp(4));
            GradientDrawable shade = new GradientDrawable();
            shade.setCornerRadii(new float[] {dp(8), dp(8), dp(8), dp(8), 0, 0, 0, 0});
            shade.setColor(0xB3000000);
            why.setBackground(shade);
            view.addView(why, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP));
            why.setVisibility(View.GONE);
            view.setOnFocusChangeListener(new View.OnFocusChangeListener() {
                public void onFocusChange(View v, boolean has) {
                    why.setVisibility(has && !t.why.isEmpty() ? View.VISIBLE : View.GONE);
                    GradientDrawable ring = new GradientDrawable();
                    ring.setCornerRadius(dp(8));
                    if (has) ring.setStroke(dp(3), 0xF2FFFFFF);
                    view.setForeground(has ? ring : null);
                    view.setScaleX(has ? 1.06f : 1f);
                    view.setScaleY(has ? 1.06f : 1f);
                    view.setTranslationZ(has ? dp(8) : 0f);
                    if (has) maybeLoad();
                }
            });
            view.setOnClickListener(new View.OnClickListener() {
                public void onClick(View v) { open(t); }
            });
        }

        /** Loads the picture if it is not there and the card is within the window of the view. */
        void maybeLoad() {
            if (loaded || loadingNow || !inWindow(view)) return;
            loadingNow = true;
            final int gen = generation;
            FETCH.execute(new Runnable() {
                public void run() {
                    File f = Backdrops.ensure(c, t.id);
                    Bitmap src = f != null ? Recs.decode(f, cardW) : null;
                    final Bitmap tile = src == null ? null : Recs.composeFrom(c, src, shownName(t), cardW, cardH);
                    UI.post(new Runnable() {
                        public void run() {
                            loadingNow = false;
                            if (tile == null || gen != generation || !view.isAttachedToWindow() || !inWindow(view)) return;
                            img.setImageBitmap(tile);
                            fallback.setVisibility(View.GONE);
                            loaded = true;
                        }
                    });
                }
            });
        }

        void release() {
            if (!loaded) return;
            img.setImageDrawable(null);
            fallback.setVisibility(View.VISIBLE);
            loaded = false;
        }
    }

    /** Whether a view lies within a few screens of the part in view. */
    private boolean inWindow(View v) {
        int top = 0;
        View p = v;
        while (p != null && p != content) {
            top += p.getTop();
            p = (View) p.getParent();
        }
        int h = Math.max(scroll.getHeight(), 1);
        int y = scroll.getScrollY();
        return top + v.getHeight() > y - 2 * h && top < y + 3 * h;
    }

    /** The poster of one row of the list: let go when the row is far from the view, loaded again near it. */
    private final class RowThumb {
        final View row;
        final ImageView iv;
        final String url;
        boolean loaded;

        RowThumb(View row, ImageView iv, String url) { this.row = row; this.iv = iv; this.url = url; }

        void load() {
            if (loaded || url == null || url.isEmpty()) return;
            loaded = true;
            loadThumb(iv, url);
        }

        void release() {
            if (!loaded) return;
            iv.setImageDrawable(null);
            loaded = false;
        }
    }

    /** After the scroll settles: load the cards that have come near and free the ones far away. */
    private final Runnable trim = new Runnable() {
        public void run() {
            for (RowThumb r : thumbs) {
                if (inWindow(r.row)) r.load(); else r.release();
            }
            for (Card card : cards) {
                if (inWindow(card.view)) card.maybeLoad(); else card.release();
            }
        }
    };
}
