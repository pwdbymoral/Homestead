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
        p.addRow(c.getString(R.string.dc_hidden), String.valueOf(Taste.hidden(c, prof).size()), new Runnable() {
            public void run() { host.showPanel(hiddenPanel(c, host, prof).root); }
        }).opens().setHelp(c.getString(R.string.dc_hidden_help));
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
    private static Panel waiting(final Context c, final SettingsPanel.Host host, String title) {
        Panel p = new Panel(c, title, null);
        p.addCustom(Skeleton.listRows(c, 6), 4, 8);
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
        final Panel wait = waiting(c, host, c.getString(R.string.dc_search));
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
        final Panel wait = waiting(c, host, c.getString(R.string.dc_recs, name(c, prof)));
        host.showPanel(wait.root);
        WORK.execute(new Runnable() {
            public void run() {
                List<Cinemeta.Title> ranked = new ForYou(c, prof, Explore.ALL, "").next();
                boolean offline = false;
                if (ranked.isEmpty()) {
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
                    offline = pool.isEmpty() && failed > 0;
                    ranked = alternate(Taste.rank(c, prof, pool));
                }
                final List<Cinemeta.Title> shown = ranked;
                final boolean failedAll = offline;
                prefetch(c, ranked);
                UI.post(new Runnable() {
                    public void run() {
                        if (!wanted(wait)) return;
                        host.replacePanel(recsPanel(c, host, prof, shown, failedAll).root);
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

    static String ratingLabel(Context c, int r) {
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

    /** What a profile said it is not interested in; selecting one brings it back. */
    private static Panel hiddenPanel(final Context c, final SettingsPanel.Host host, final String prof) {
        Panel p = new Panel(c, c.getString(R.string.dc_hidden), c.getString(R.string.dc_hidden_help));
        List<Taste.Vote> all = Taste.hidden(c, prof);
        if (all.isEmpty()) p.addText(c.getString(R.string.dc_hidden_none));
        for (Taste.Vote v : all) {
            final Cinemeta.Title t = Lists.toTitle(v);
            p.addRow(shownName(t), c.getString(R.string.dc_unhide), new Runnable() {
                public void run() {
                    Taste.setHidden(c, prof, t, false);
                    host.replacePanel(hiddenPanel(c, host, prof).root);
                }
            });
        }
        p.addRow(c.getString(R.string.set_back), "", new Runnable() {
            public void run() { host.closePanel(); }
        });
        return p;
    }

    static String shownName(Cinemeta.Title t) {
        Where.Info i = Where.cachedInfo(t.id);
        return i != null && !i.title.isEmpty() ? i.title : t.name;
    }

    // ------------------------------------------------------------------ the menu of a title

    /** Menu on a title: rate it, keep it for later, see the trailer or hide it, over the page it is on. */
    static void showMenu(final Context c, final SettingsPanel.Host host, final Cinemeta.Title t, final Runnable after) {
        Where.load(c);
        final String prof = Taste.selected(c), name = shownName(t);
        final int now = Taste.vote(c, prof, t.id);
        final Panel p = new Panel(c, name, t.year.isEmpty() ? null : t.year, Panel.SHEET);
        for (final int mark : new int[] {Taste.LOVE, Taste.LIKE, Taste.NO, Taste.WATCHED}) {
            final boolean on = mark == Taste.WATCHED ? Taste.seen(c, prof, t.id) : now == mark;
            menuRow(c, p, host, ratingLabel(c, mark), on, after, new Runnable() {
                public void run() {
                    if (!on) Taste.rate(c, prof, t, mark);
                    // "Watched" kept beside a rating is not undone here: that would drop the rating.
                    else if (now == mark) Taste.rate(c, prof, t, 0);
                }
            });
        }
        final boolean later = Taste.isLater(c, prof, t.id);
        menuRow(c, p, host, c.getString(R.string.dc_later), later, after, new Runnable() {
            public void run() { Taste.setLater(c, prof, t, !later); }
        });
        if (Where.installed(c, Where.YOUTUBE_PKG)) {
            p.addRow(c.getString(R.string.dc_trailer), "", new Runnable() {
                public void run() {
                    host.closePanel();
                    trailer(c, t, name);
                }
            });
        }
        // A rated title is out of the picks already.
        if (now == 0) {
            menuRow(c, p, host, c.getString(R.string.dc_hide), false, after, new Runnable() {
                public void run() { Taste.setHidden(c, prof, t, true); }
            }).setHelp(c.getString(R.string.dc_hide_help));
        }
        p.addRow(c.getString(R.string.set_close), "", new Runnable() {
            public void run() { host.closePanel(); }
        });
        host.showPanel(p.root);
    }

    /** Opens a title's trailer, looking its id up first: YouTube on the TV opens a search link on its home page. */
    static void trailer(final Context c, final Cinemeta.Title t, final String name) {
        FETCH.execute(new Runnable() {
            public void run() {
                if (t.trailer.isEmpty()) {
                    try { t.trailer = Cinemeta.meta(t.type, t.id).trailer; } catch (Exception ignored) { }
                }
                UI.post(new Runnable() {
                    public void run() {
                        if (t.trailer.isEmpty()) Toast.makeText(c, R.string.dc_no_trailer, Toast.LENGTH_LONG).show();
                        else launch(c, Where.YOUTUBE_PKG, "YouTube", Where.trailerLink(t, name), t);
                    }
                });
            }
        });
    }

    private static Panel.Row menuRow(Context c, Panel p, final SettingsPanel.Host host, String label, boolean on,
                                     final Runnable after, final Runnable act) {
        return p.addRow(label, on ? "✓" : "", new Runnable() {
            public void run() {
                act.run();
                host.closePanel();
                if (after != null) after.run();
            }
        });
    }

    // ------------------------------------------------------------------ one title

    private static void openDetail(Context c, SettingsPanel.Host host, Cinemeta.Title t) {
        SeenPicks.opened(c, Taste.selected(c), t.id);
        TitlePage.open(c, host, t);
    }

    static String offerKind(Context c, Where.Offer o) {
        if (o.channel) return c.getString(R.string.dc_offer_channel, o.channelName.replace(" Amazon Channel", ""));
        if (o.kind.equals("RENT")) return c.getString(R.string.dc_offer_rent);
        if (o.kind.equals("BUY")) return c.getString(R.string.dc_offer_buy);
        if (o.kind.equals("FREE") || o.kind.equals("ADS")) return c.getString(R.string.dc_offer_free);
        return c.getString(R.string.dc_offer_sub);
    }

    static void launch(Context c, String pkg, String appName, String link, Cinemeta.Title t) {
        boolean direct = link != null && !link.isEmpty();
        if (!Where.open(c, pkg, link)) {
            Toast.makeText(c, c.getString(direct ? R.string.dc_open_failed : R.string.dc_open_search, appName, t.name),
                    Toast.LENGTH_LONG).show();
        }
    }
}
