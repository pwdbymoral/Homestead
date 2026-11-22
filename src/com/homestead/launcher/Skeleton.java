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

import android.animation.ObjectAnimator;
import android.content.Context;
import android.graphics.drawable.GradientDrawable;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;

/**
 * Grey placeholders in the shape of what is on its way, shown while a page waits for the
 * network, in place of a line of text. Each group pulses as one, with a single animator that
 * runs only while the group is on screen, so a skeleton costs next to nothing.
 */
final class Skeleton {

    private static final int FILL = 0x2AFFFFFF, ROW = 0x14FFFFFF;

    private Skeleton() { }

    /** Makes a view pulse while it is attached to a window. */
    static void pulse(final View v) {
        final ObjectAnimator a = ObjectAnimator.ofFloat(v, View.ALPHA, 0.45f, 1f);
        a.setDuration(850);
        a.setRepeatMode(ObjectAnimator.REVERSE);
        a.setRepeatCount(ObjectAnimator.INFINITE);
        v.addOnAttachStateChangeListener(new View.OnAttachStateChangeListener() {
            public void onViewAttachedToWindow(View view) { a.start(); }
            public void onViewDetachedFromWindow(View view) { a.cancel(); view.setAlpha(1f); }
        });
        if (v.isAttachedToWindow()) a.start();
    }

    private static int dp(Context c, int v) { return AppModel.dp(c, v); }

    private static GradientDrawable shape(Context c, int color, int radiusDp) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(color);
        d.setCornerRadius(dp(c, radiusDp));
        return d;
    }

    /** One solid block. */
    private static View block(Context c, int wPx, int hPx, int radiusDp) {
        View v = new View(c);
        v.setBackground(shape(c, FILL, radiusDp));
        v.setLayoutParams(new LinearLayout.LayoutParams(wPx, hPx));
        return v;
    }

    /** A single card of a given size (a tile of the picks row, a thumbnail), pulsing on its own. */
    static View card(Context c, int w, int h) {
        View v = new View(c);
        v.setBackground(shape(c, FILL, 8));
        v.setLayoutParams(new ViewGroup.LayoutParams(w, h));
        pulse(v);
        return v;
    }

    /** A grid of cards, rows by columns, pulsing together. */
    static LinearLayout cardGrid(Context c, int rows, int cols, int w, int h, int gap) {
        LinearLayout all = new LinearLayout(c);
        all.setOrientation(LinearLayout.VERTICAL);
        for (int r = 0; r < rows; r++) {
            LinearLayout row = new LinearLayout(c);
            row.setOrientation(LinearLayout.HORIZONTAL);
            for (int i = 0; i < cols; i++) {
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(w, h);
                if (i > 0) lp.leftMargin = gap;
                View b = new View(c);
                b.setBackground(shape(c, FILL, 8));
                row.addView(b, lp);
            }
            LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            rlp.bottomMargin = gap;
            all.addView(row, rlp);
        }
        pulse(all);
        return all;
    }

    /** Rows like those of a list of titles: a poster and three lines of text. */
    static LinearLayout listRows(Context c, int n) {
        LinearLayout all = new LinearLayout(c);
        all.setOrientation(LinearLayout.VERTICAL);
        for (int i = 0; i < n; i++) {
            LinearLayout row = new LinearLayout(c);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(android.view.Gravity.CENTER_VERTICAL);
            row.setPadding(dp(c, 14), dp(c, 10), dp(c, 16), dp(c, 10));
            row.setBackground(shape(c, ROW, 12));

            LinearLayout.LayoutParams plp = new LinearLayout.LayoutParams(dp(c, 54), dp(c, 81));
            plp.rightMargin = dp(c, 16);
            row.addView(block(c, dp(c, 54), dp(c, 81), 6), plp);

            LinearLayout col = new LinearLayout(c);
            col.setOrientation(LinearLayout.VERTICAL);
            col.addView(bar(c, 320, 18, 0));
            col.addView(bar(c, 190, 13, 9));
            col.addView(bar(c, 560, 13, 9));
            row.addView(col, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.bottomMargin = dp(c, 8);
            all.addView(row, lp);
        }
        pulse(all);
        return all;
    }

    private static View bar(Context c, int wDp, int hDp, int topDp) {
        View v = block(c, dp(c, wDp), dp(c, hDp), 4);
        ((LinearLayout.LayoutParams) v.getLayoutParams()).topMargin = dp(c, topDp);
        return v;
    }

    /** The shape of a title's page: a few option rows, a heading and a bar of four buttons. */
    static LinearLayout detail(Context c) {
        LinearLayout all = new LinearLayout(c);
        all.setOrientation(LinearLayout.VERTICAL);
        all.addView(bar(c, 150, 12, 6));
        for (int i = 0; i < 3; i++) {
            LinearLayout row = new LinearLayout(c);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(android.view.Gravity.CENTER_VERTICAL);
            row.setPadding(dp(c, 18), dp(c, 12), dp(c, 16), dp(c, 12));
            row.setMinimumHeight(dp(c, 54));
            row.setBackground(shape(c, ROW, 12));
            row.addView(block(c, dp(c, 190), dp(c, 16), 4));
            View gap = new View(c);
            row.addView(gap, new LinearLayout.LayoutParams(0, 1, 1f));
            row.addView(block(c, dp(c, 110), dp(c, 14), 4));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.topMargin = dp(c, 8);
            all.addView(row, lp);
        }
        LinearLayout.LayoutParams hlp = new LinearLayout.LayoutParams(dp(c, 170), dp(c, 12));
        hlp.topMargin = dp(c, 30);
        all.addView(block(c, dp(c, 170), dp(c, 12), 4), hlp);
        LinearLayout buttons = new LinearLayout(c);
        buttons.setOrientation(LinearLayout.HORIZONTAL);
        for (int i = 0; i < 4; i++) {
            View b = new View(c);
            b.setBackground(shape(c, ROW, 12));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, dp(c, 82), 1f);
            lp.leftMargin = dp(c, 3);
            lp.rightMargin = dp(c, 3);
            buttons.addView(b, lp);
        }
        LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        blp.topMargin = dp(c, 12);
        all.addView(buttons, blp);
        pulse(all);
        return all;
    }
}
