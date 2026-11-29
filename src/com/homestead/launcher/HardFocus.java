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

import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.drawable.Drawable;

/**
 * The compact design's focus: a light border and a hard, unblurred shadow in the accent colour,
 * down and to the right. Drawn as a view's foreground, past its edges, so nothing grows, moves
 * or animates. The inset leaves the caption under a tile outside the border.
 */
final class HardFocus extends Drawable {

    static final int ACCENT = 0xFFFFD23F;

    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final float stroke, shadow, radius;
    private final int insetBottom, border;
    private final Path outer = new Path(), shifted = new Path();

    HardFocus(float stroke, float shadow, float radius, int insetBottom, int border) {
        this.stroke = stroke;
        this.shadow = shadow;
        this.radius = radius;
        this.insetBottom = insetBottom;
        this.border = border;
    }

    @Override public void draw(Canvas cv) {
        android.graphics.Rect b = getBounds();
        RectF r = new RectF(b.left, b.top, b.right, b.bottom - insetBottom);
        // The shadow is only what shows past the tile: the tile itself is cut out of it.
        outer.reset();
        outer.addRoundRect(r, radius, radius, Path.Direction.CW);
        shifted.reset();
        shifted.addRoundRect(new RectF(r.left + shadow, r.top + shadow, r.right + shadow, r.bottom + shadow),
                radius, radius, Path.Direction.CW);
        shifted.op(outer, Path.Op.DIFFERENCE);
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(ACCENT);
        cv.drawPath(shifted, paint);
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(stroke);
        paint.setColor(border);
        r.inset(stroke / 2f, stroke / 2f);
        cv.drawRoundRect(r, radius, radius, paint);
    }

    @Override public void setAlpha(int alpha) { }
    @Override public void setColorFilter(ColorFilter filter) { }
    @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
}
