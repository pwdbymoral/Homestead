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
import android.view.View;
import android.widget.LinearLayout;
import android.widget.ImageView;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

/**
 * Discover: search a title, see which of the installed apps has it, rate it as Vini or Lena,
 * and get recommendations from what each of them liked.
 *
 * Nothing runs until a row here is selected, and nothing stays running after: every lookup is
 * one short job on a small pool, its answer is dropped if the page it was for has been left,
 * and the posters are a few dozen small pictures in a bounded cache.
 */
final class DiscoverPanel {

    private static final ExecutorService WORK = Net.pool(2);
    private static final ExecutorService FETCH = Net.pool(4);
    private static final Handler UI = new Handler(Looper.getMainLooper());

    private DiscoverPanel() { }

    // ------------------------------------------------------------------ names and avatars

    static String name(Context c, String profile) {
        if (profile.equals(Taste.LENA)) return c.getString(R.string.dc_name_lena);
        if (profile.equals(Taste.BOTH)) return c.getString(R.string.dc_name_both);
        return c.getString(R.string.dc_name_vini);
    }

    private static int avatar(String profile) {
        if (profile.equals(Taste.LENA)) return R.drawable.ic_av_lena;
        if (profile.equals(Taste.BOTH)) return R.drawable.ic_av_both;
        return R.drawable.ic_av_vini;
    }

    // ------------------------------------------------------------------ the hub

    static View build(final Context c, final SettingsPanel.Host host) {
        final String prof = Taste.selected(c);
        final Panel p = new Panel(c, c.getString(R.string.dc_title), c.getString(R.string.dc_sub));

        p.addHeader(c.getString(R.string.dc_profile));
        Panel.Row who = p.addRow(name(c, prof),
                c.getString(R.string.dc_profile_next, name(c, Taste.next(prof))), new Runnable() {
                    public void run() {
                        Taste.select(c, Taste.next(prof));
                        host.replacePanel(build(c, host));
                    }
                });
        ImageView av = who.setThumb(44, 44);
        av.setBackground(null);
        av.setScaleType(ImageView.ScaleType.FIT_CENTER);
        av.setImageResource(avatar(prof));
        who.setHelp(c.getString(R.string.dc_profile_help));

        p.addHeader(c.getString(R.string.dc_find));
        p.addRow(c.getString(R.string.dc_now), "", new Runnable() {
            public void run() {
                Cinemeta.Title t = Recs.pick(c, prof);
                if (t == null) Toast.makeText(c, R.string.dc_now_none, Toast.LENGTH_LONG).show();
                else openDetail(c, host, t);
            }
        }).opens().setHelp(c.getString(R.string.dc_now_help));
        p.addRow(c.getString(R.string.dc_recs, name(c, prof)), "", new Runnable() {
            public void run() { openRecs(c, host); }
        }).opens().setHelp(c.getString(R.string.dc_recs_help));
        p.addRow(c.getString(R.string.dc_search), "", new Runnable() {
            public void run() { host.showPanel(searchPanel(c, host, "", null, null).root); }
        }).opens().setHelp(c.getString(R.string.dc_search_help));
        if (!prof.equals(Taste.BOTH)) {
            p.addRow(c.getString(R.string.dc_rated), String.valueOf(Taste.votes(c, prof).size()), new Runnable() {
                public void run() { host.showPanel(ratedPanel(c, host, prof).root); }
            }).opens().setHelp(c.getString(R.string.dc_rated_help));
        }
        p.addRow(c.getString(R.string.dc_home_picks), c.getString(Prefs.homePicks(c) ? R.string.dc_on : R.string.dc_off), new Runnable() {
            public void run() {
                Prefs.setHomePicks(c, !Prefs.homePicks(c));
                host.rebuildGrid();
                host.replacePanel(build(c, host));
            }
        }).setHelp(c.getString(R.string.dc_home_picks_help));
        p.addHeader(c.getString(R.string.dc_sources));
        p.addText(c.getString(Tmdb.available(c) ? R.string.dc_tmdb_on : R.string.dc_tmdb_off));
        p.addText(c.getString(R.string.dc_credits));
        p.addRow(c.getString(R.string.set_back), "", new Runnable() {
            public void run() { host.closePanel(); }
        });
        return p.root;
    }

    /** The search page, from the home screen's search pill. */
    static void showSearch(Context c, SettingsPanel.Host host) {
        host.showPanel(searchPanel(c, host, "", null, null).root);
    }

    /** One title's page (where to watch, trailer, rating), from a tile of the home screen. */
    static void showTitle(Context c, SettingsPanel.Host host, Cinemeta.Title t) {
        openDetail(c, host, t);
    }

    // ------------------------------------------------------------------ helpers

    /** A page held while an answer is on its way: a skeleton of what will replace it. */
    private static Panel waiting(final Context c, final SettingsPanel.Host host, String title, boolean detail) {
        Panel p = new Panel(c, title, null);
        p.addCustom(detail ? Skeleton.detail(c) : Skeleton.listRows(c, 6), 4, 8);
        p.addRow(c.getString(R.string.set_back), "", new Runnable() {
            public void run() { host.closePanel(); }
        });
        return p;
    }

    /** Whether a page is still on screen, i.e. its answer is still wanted. */
    private static boolean wanted(Panel p) {
        return p.root.isAttachedToWindow();
    }

    private static void loadThumb(final ImageView iv, final String url) {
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

    private static String label(Cinemeta.Title t) {
        return t.year.isEmpty() ? t.name : t.name + " (" + t.year + ")";
    }

    private static String kind(Context c, Cinemeta.Title t) {
        String k = c.getString(t.series() ? R.string.dc_type_series : R.string.dc_type_movie);
        return t.rating > 0 ? k + "   ★ " + t.rating : k;
    }

    /**
     * Fills the explanation pane for the focused row with the Portuguese title and synopsis.
     * Fetched only once the row has kept focus for a moment, one title at a time, and kept for
     * the next time.
     */
    private static void showInfo(final Context c, final Panel.Row r, final Cinemeta.Title t) {
        Where.Info hit = Where.cachedInfo(t.id);
        if (hit != null) { applyInfo(c, r, t, hit); return; }
        r.setHelp(c.getString(R.string.dc_loading_syn));
        UI.postDelayed(new Runnable() {
            public void run() {
                if (!r.isFocused()) return;
                FETCH.execute(new Runnable() {
                    public void run() {
                        Where.Info info = null;
                        try { info = Where.info(c, t.id, t.name); } catch (Exception ignored) { }
                        final Where.Info got = info;
                        UI.post(new Runnable() { public void run() { applyInfo(c, r, t, got); } });
                    }
                });
            }
        }, 350);
    }

    /**
     * Fetches the Portuguese title and synopsis of the first titles of a list, a few at a time,
     * so the list is drawn already in Portuguese rather than changing as it is scrolled. Waits
     * at most a few seconds; what did not arrive is filled in later, on focus.
     */
    static void prefetch(final Context c, List<Cinemeta.Title> list) {
        Where.load(c);
        List<Future<?>> jobs = new ArrayList<Future<?>>();
        // TMDB answers exactly and without a quota to speak of; JustWatch, the reserve, is asked less.
        int most = Tmdb.available(c) ? 20 : 6;
        for (int i = 0; i < list.size() && i < most; i++) {
            final Cinemeta.Title t = list.get(i);
            if (Where.cachedInfo(t.id) != null) continue;
            jobs.add(FETCH.submit(new Runnable() {
                public void run() { try { Where.info(c, t.id, t.name); } catch (Exception ignored) { } }
            }));
        }
        long end = System.currentTimeMillis() + 3000;
        for (Future<?> f : jobs) {
            try { f.get(Math.max(1, end - System.currentTimeMillis()), TimeUnit.MILLISECONDS); }
            catch (Exception ignored) { }
        }
    }

    /** The synopsis, led by the original title when the Portuguese one is not the same. */
    private static String withOriginal(Context c, String shown, String original, String desc) {
        if (original == null || original.isEmpty() || shown.equalsIgnoreCase(original)) return desc;
        return c.getString(R.string.dc_original_title, original) + "\n\n" + desc;
    }

    private static void applyInfo(Context c, Panel.Row r, Cinemeta.Title t, Where.Info i) {
        boolean pt = i != null && !i.title.isEmpty();
        String name = pt ? i.title : t.name;
        r.setLabel(t.year.isEmpty() ? name : name + " (" + t.year + ")");
        String desc = i != null && !i.desc.isEmpty() ? i.desc
                : !t.desc.isEmpty() ? t.desc : c.getString(R.string.dc_no_synopsis);
        r.setHelp(withOriginal(c, name, t.name, desc));
    }

    private static void addTitles(final Context c, final SettingsPanel.Host host, Panel p, List<Cinemeta.Title> list) {
        for (int i = 0; i < list.size() && i < 20; i++) {
            final Cinemeta.Title t = list.get(i);
            final Panel.Row r = p.addRow(label(t), kind(c, t), new Runnable() {
                public void run() { openDetail(c, host, t); }
            });
            Where.Info known = Where.cachedInfo(t.id);
            if (known != null) applyInfo(c, r, t, known);
            // Only a title whose text could not be fetched up front is filled in on focus.
            else r.setOnFocus(new Runnable() { public void run() { showInfo(c, r, t); } });
            loadThumb(r.setThumb(36, 54), t.poster);
        }
    }

    // ------------------------------------------------------------------ search

    private static Panel searchPanel(final Context c, final SettingsPanel.Host host, String query,
                                     List<Cinemeta.Title> results, String message) {
        final Panel p = new Panel(c, c.getString(R.string.dc_search), null);
        p.addInput(c.getString(R.string.dc_search_hint), query, new Panel.Submit() {
            public void run(String text) {
                String q = text.trim();
                if (q.isEmpty()) return;
                runSearch(c, host, q);
            }
        });
        if (message != null) p.addText(message);
        if (results == null && message == null) {
            List<String> recent = Taste.recentSearches(c);
            if (!recent.isEmpty()) p.addHeader(c.getString(R.string.dc_recent));
            for (final String q : recent) {
                p.addRow(q, "", new Runnable() { public void run() { runSearch(c, host, q); } });
            }
        }
        if (results != null && !results.isEmpty()) {
            addTitles(c, host, p, results);
            focusResults(p);
        }
        return p;
    }

    /** Lands on the first result once the page has taken its own first focus. */
    private static void focusResults(final Panel p) {
        p.root.post(new Runnable() {
            public void run() {
                p.root.post(new Runnable() { public void run() { p.focusFirstRow(); } });
            }
        });
    }

    private static void runSearch(final Context c, final SettingsPanel.Host host, final String q) {
        Taste.addSearch(c, q);
        final Panel wait = waiting(c, host, c.getString(R.string.dc_search), false);
        host.replacePanel(wait.root);
        WORK.execute(new Runnable() {
            public void run() {
                List<Cinemeta.Title> res = null;
                try { res = Cinemeta.search(q); } catch (Exception ignored) { }
                if (res != null) prefetch(c, res);
                final List<Cinemeta.Title> found = res;
                UI.post(new Runnable() {
                    public void run() {
                        if (!wanted(wait)) return;
                        String msg = found == null ? c.getString(R.string.dc_offline)
                                : found.isEmpty() ? c.getString(R.string.dc_no_results, q) : null;
                        host.replacePanel(searchPanel(c, host, q, found, msg).root);
                    }
                });
            }
        });
    }

    // ------------------------------------------------------------------ recommendations

    private static void openRecs(final Context c, final SettingsPanel.Host host) {
        final String prof = Taste.selected(c);
        final Panel wait = waiting(c, host, c.getString(R.string.dc_recs, name(c, prof)), false);
        host.showPanel(wait.root);
        WORK.execute(new Runnable() {
            public void run() {
                List<String> genres = Taste.topGenres(c, prof, 3);
                List<Future<List<Cinemeta.Title>>> jobs = new ArrayList<Future<List<Cinemeta.Title>>>();
                for (final String type : new String[] {"movie", "series"}) {
                    for (final String g : genres) {
                        jobs.add(FETCH.submit(new Callable<List<Cinemeta.Title>>() {
                            public List<Cinemeta.Title> call() throws Exception { return Cinemeta.top(c, type, g); }
                        }));
                    }
                }
                List<Cinemeta.Title> pool = new ArrayList<Cinemeta.Title>();
                int failed = 0;
                for (Future<List<Cinemeta.Title>> f : jobs) {
                    try { pool.addAll(f.get()); } catch (Exception e) { failed++; }
                }
                final boolean offline = pool.isEmpty() && failed > 0;
                final List<Cinemeta.Title> ranked = alternate(Taste.rank(c, prof, pool));
                prefetch(c, ranked);
                UI.post(new Runnable() {
                    public void run() {
                        if (!wanted(wait)) return;
                        host.replacePanel(recsPanel(c, host, prof, ranked, offline).root);
                    }
                });
            }
        });
    }

    /** Movies and series in turn, each in its own order, so neither kind crowds out the other. */
    static List<Cinemeta.Title> alternate(List<Cinemeta.Title> ranked) {
        List<Cinemeta.Title> movies = new ArrayList<Cinemeta.Title>(), series = new ArrayList<Cinemeta.Title>();
        for (Cinemeta.Title t : ranked) (t.series() ? series : movies).add(t);
        List<Cinemeta.Title> out = new ArrayList<Cinemeta.Title>();
        for (int i = 0; i < Math.max(movies.size(), series.size()); i++) {
            if (i < movies.size()) out.add(movies.get(i));
            if (i < series.size()) out.add(series.get(i));
        }
        return out;
    }

    private static Panel recsPanel(Context c, SettingsPanel.Host host, String prof,
                                   List<Cinemeta.Title> ranked, boolean offline) {
        final Panel p = new Panel(c, c.getString(R.string.dc_recs, name(c, prof)), null);
        if (offline) {
            p.addText(c.getString(R.string.dc_offline));
        } else {
            if (Taste.votes(c, prof.equals(Taste.BOTH) ? Taste.VINI : prof).isEmpty()
                    || (prof.equals(Taste.BOTH) && Taste.votes(c, Taste.LENA).isEmpty())) {
                p.addText(c.getString(R.string.dc_recs_cold));
            }
            addTitles(c, host, p, ranked);
        }
        final SettingsPanel.Host h = host;
        p.addRow(c.getString(R.string.set_back), "", new Runnable() {
            public void run() { h.closePanel(); }
        });
        focusResults(p);
        return p;
    }

    // ------------------------------------------------------------------ what was rated

    private static String ratingLabel(Context c, int r) {
        return c.getString(r == Taste.LOVE ? R.string.dc_love : r == Taste.LIKE ? R.string.dc_like
                : r == Taste.WATCHED ? R.string.dc_seen : R.string.dc_dislike);
    }

    private static Panel ratedPanel(final Context c, final SettingsPanel.Host host, String prof) {
        Panel p = new Panel(c, c.getString(R.string.dc_rated_by, name(c, prof)), null);
        List<Taste.Vote> votes = Taste.votes(c, prof);
        if (votes.isEmpty()) p.addText(c.getString(R.string.dc_rated_none));
        for (final Taste.Vote v : votes) {
            final Cinemeta.Title t = new Cinemeta.Title();
            t.id = v.id; t.name = v.name; t.type = v.type; t.year = v.year; t.genres = v.genres;
            Where.Info known = Where.cachedInfo(v.id);
            String shown = known != null && !known.title.isEmpty()
                    ? (t.year.isEmpty() ? known.title : known.title + " (" + t.year + ")") : label(t);
            p.addRow(shown, ratingLabel(c, v.rating), new Runnable() {
                public void run() { openDetail(c, host, t); }
            });
        }
        p.addRow(c.getString(R.string.set_back), "", new Runnable() {
            public void run() { host.closePanel(); }
        });
        return p;
    }

    // ------------------------------------------------------------------ one title

    private static void openDetail(final Context c, final SettingsPanel.Host host, final Cinemeta.Title base) {
        final Panel wait = waiting(c, host, label(base), true);
        host.showPanel(wait.root);
        WORK.execute(new Runnable() {
            public void run() {
                Cinemeta.Title full = base;
                try {
                    Cinemeta.Title m = Cinemeta.meta(base.type, base.id);
                    if (m.poster.isEmpty()) m.poster = base.poster;
                    full = m;
                } catch (Exception ignored) { }
                Where.Result res = null;
                try { res = Where.lookup(c, base.id, full.name.isEmpty() ? base.name : full.name); }
                catch (Exception ignored) { }
                final Cinemeta.Title title = full;
                final List<Where.Offer> found = res == null ? null : res.offers;
                final Where.Info info = res == null ? Where.cachedInfo(base.id) : res.info;
                UI.post(new Runnable() {
                    public void run() {
                        if (!wanted(wait)) return;
                        host.replacePanel(detailPanel(c, host, title, found, info).root);
                    }
                });
            }
        });
    }

    private static String offerKind(Context c, Where.Offer o) {
        if (o.channel) return c.getString(R.string.dc_offer_channel, o.channelName.replace(" Amazon Channel", ""));
        if (o.kind.equals("RENT")) return c.getString(R.string.dc_offer_rent);
        if (o.kind.equals("BUY")) return c.getString(R.string.dc_offer_buy);
        if (o.kind.equals("FREE") || o.kind.equals("ADS")) return c.getString(R.string.dc_offer_free);
        return c.getString(R.string.dc_offer_sub);
    }

    private static void launch(Context c, String pkg, String appName, String link, Cinemeta.Title t) {
        boolean direct = link != null && !link.isEmpty();
        if (!Where.open(c, pkg, link)) {
            Toast.makeText(c, c.getString(direct ? R.string.dc_open_failed : R.string.dc_open_search, appName, t.name),
                    Toast.LENGTH_LONG).show();
        }
    }

    private static Panel detailPanel(final Context c, final SettingsPanel.Host host,
                                     final Cinemeta.Title t, List<Where.Offer> offers, Where.Info info) {
        final String heading = info != null && !info.title.isEmpty() ? info.title : t.name;
        final String synopsis = withOriginal(c, heading, t.name,
                info != null && !info.desc.isEmpty() ? info.desc : t.desc);
        StringBuilder sub = new StringBuilder(c.getString(t.series() ? R.string.dc_type_series : R.string.dc_type_movie));
        if (!t.year.isEmpty()) sub.append("  ·  ").append(t.year);
        if (!t.runtime.isEmpty()) sub.append("  ·  ").append(t.runtime);
        if (t.rating > 0) sub.append("  ·  ★ ").append(t.rating);
        final Panel p = new Panel(c, heading, sub.toString());
        final String prof = Taste.selected(c);

        p.addHeader(c.getString(R.string.dc_where));
        if (!synopsis.isEmpty()) p.addSectionHelp(synopsis);
        boolean any = false;
        List<String> missing = new ArrayList<String>();
        if (offers != null) {
            for (final Where.Offer o : offers) {
                if (!Where.installed(c, o.pkg)) { missing.add(o.name); continue; }
                any = true;
                p.addRow(o.name, offerKind(c, o), new Runnable() {
                    public void run() { launch(c, o.pkg, o.name, o.url, t); }
                });
            }
        }
        if (offers == null) p.addText(c.getString(R.string.dc_where_failed));
        else if (!any) p.addText(c.getString(R.string.dc_not_in_apps));
        if (!missing.isEmpty()) {
            StringBuilder names = new StringBuilder();
            for (String n : missing) names.append(names.length() == 0 ? "" : ", ").append(n);
            p.addText(c.getString(R.string.dc_also_on, names.toString()));
        }
        if (Where.installed(c, Where.STREMIO_PKG)) {
            p.addRow(c.getString(R.string.dc_open_stremio), c.getString(R.string.dc_stremio_value), new Runnable() {
                public void run() { launch(c, Where.STREMIO_PKG, "Stremio", Where.stremioLink(t), t); }
            });
        }

        if (Where.installed(c, Where.YOUTUBE_PKG)) {
            p.addRow(c.getString(R.string.dc_trailer), "YouTube", new Runnable() {
                public void run() { launch(c, Where.YOUTUBE_PKG, "YouTube", Where.trailerLink(t, heading), t); }
            });
        }

        p.addHeader(c.getString(R.string.dc_rate_header, name(c, prof)));
        if (!synopsis.isEmpty()) p.addSectionHelp(synopsis);
        final int[] marks = {Taste.LOVE, Taste.LIKE, Taste.NO, Taste.WATCHED};
        final int[] glyphs = {R.drawable.ic_rate_love, R.drawable.ic_rate_like, R.drawable.ic_rate_no, R.drawable.ic_rate_seen};
        final int[] colors = {0xFFFF6B9A, 0xFF7BD88F, 0xFFF0B35A, 0xFF8FB8FF};
        final Panel.IconButton[] buttons = new Panel.IconButton[4];
        final Panel.IconButton[] later = new Panel.IconButton[1];
        final Runnable[] refresh = new Runnable[1];
        refresh[0] = new Runnable() {
            public void run() {
                int now = Taste.vote(c, prof, t.id);
                for (int i = 0; i < 4; i++) buttons[i].setOn(i == 3 ? Taste.seen(c, prof, t.id) : now == marks[i]);
                later[0].setOn(Taste.isLater(c, prof, t.id));
            }
        };
        LinearLayout bar = p.addIconBar();
        for (int i = 0; i < 4; i++) {
            final int mark = marks[i];
            buttons[i] = p.addIcon(bar, glyphs[i], ratingLabel(c, mark), colors[i], new Runnable() {
                public void run() {
                    Taste.rate(c, prof, t, mark);
                    refresh[0].run();
                }
            });
        }
        // Not a judgement: a mark to find the title again, which a rating takes off.
        later[0] = p.addIcon(bar, R.drawable.ic_rate_later, c.getString(R.string.dc_later), 0xFFE0C070, new Runnable() {
            public void run() {
                Taste.setLater(c, prof, t, !Taste.isLater(c, prof, t.id));
                refresh[0].run();
            }
        });
        p.addIcon(bar, R.drawable.ic_rate_clear, c.getString(R.string.dc_unrate_short), 0xFFA9BACC, new Runnable() {
            public void run() {
                Taste.rate(c, prof, t, 0);
                refresh[0].run();
            }
        });
        refresh[0].run();
        p.addRow(c.getString(R.string.set_back), "", new Runnable() {
            public void run() { host.closePanel(); }
        });
        return p;
    }
}
