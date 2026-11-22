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
import java.awt.*;
import java.awt.geom.*;
import java.awt.image.BufferedImage;
import java.io.File;
import javax.imageio.ImageIO;

/**
 * Draws the two profile avatars of the Discover page: Vini, a white cat with blue eyes, and
 * Lena, a white poodle with a pink bow, each on a round pastel plate. A third, a pair of
 * small silhouettes, stands for "Juntos" (both).
 *
 * Also the four white glyphs of the rating bar (a heart, a thumb up, a thumb down and a
 * cross), which the page tints to suit the state of each button.
 *
 * Run:  java tools/MakeAvatars.java res/drawable-nodpi
 */
public final class MakeAvatars {

    private static final int S = 512;
    private static final Color LINE = new Color(0xC3CCD9);
    private static final Color WHITE = new Color(0xFFFFFF);

    public static void main(String[] a) throws Exception {
        File out = new File(a.length > 0 ? a[0] : ".");
        out.mkdirs();
        ImageIO.write(vini(), "png", new File(out, "ic_av_vini.png"));
        ImageIO.write(lena(), "png", new File(out, "ic_av_lena.png"));
        ImageIO.write(both(), "png", new File(out, "ic_av_both.png"));
        ImageIO.write(glyph(0), "png", new File(out, "ic_rate_love.png"));
        ImageIO.write(glyph(1), "png", new File(out, "ic_rate_like.png"));
        ImageIO.write(glyph(2), "png", new File(out, "ic_rate_no.png"));
        ImageIO.write(glyph(3), "png", new File(out, "ic_rate_clear.png"));
        ImageIO.write(glyph(4), "png", new File(out, "ic_rate_later.png"));
        ImageIO.write(glyph(5), "png", new File(out, "ic_rate_seen.png"));
        System.out.println("wrote the three avatars and the six rating glyphs to " + out);
    }

    private static Graphics2D g(BufferedImage img) {
        Graphics2D g = img.createGraphics();
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        g.setRenderingHint(RenderingHints.KEY_STROKE_CONTROL, RenderingHints.VALUE_STROKE_PURE);
        return g;
    }

    private static Shape plate(Graphics2D g, Color top, Color bottom) {
        Shape c = new Ellipse2D.Float(16, 16, S - 32, S - 32);
        g.setPaint(new GradientPaint(0, 16, top, 0, S - 16, bottom));
        g.fill(c);
        return c;
    }

    /** A white shape with a thin grey outline, so it reads on any plate. */
    private static void outlined(Graphics2D g, Shape s) {
        g.setColor(WHITE);
        g.fill(s);
        g.setColor(LINE);
        g.setStroke(new BasicStroke(6, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
        g.draw(s);
    }

    private static Shape tri(float x1, float y1, float x2, float y2, float x3, float y3) {
        Path2D p = new Path2D.Float();
        p.moveTo(x1, y1);
        p.lineTo(x2, y2);
        p.lineTo(x3, y3);
        p.closePath();
        return p;
    }

    // ------------------------------------------------------------------ Vini, the cat

    private static BufferedImage vini() {
        BufferedImage img = new BufferedImage(S, S, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = g(img);
        Shape plate = plate(g, new Color(0xD6ECFF), new Color(0x9CC9F5));
        g.setClip(plate);

        // Ears, then the head over their base.
        outlined(g, tri(116, 252, 142, 96, 238, 176));
        outlined(g, tri(396, 252, 370, 96, 274, 176));
        g.setColor(new Color(0xF7B8C6));
        g.fill(tri(150, 220, 160, 140, 212, 182));
        g.fill(tri(362, 220, 352, 140, 300, 182));
        outlined(g, new Ellipse2D.Float(100, 160, 312, 262));

        // Eyes: blue, with a slit pupil and two highlights.
        for (int side = -1; side <= 1; side += 2) {
            float cx = 256 + side * 82, cy = 276;
            g.setColor(new Color(0x1F6FD6));
            g.fill(new Ellipse2D.Float(cx - 46, cy - 40, 92, 80));
            g.setPaint(new GradientPaint(cx, cy - 40, new Color(0x7CC4FF), cx, cy + 40, new Color(0x2E8BEA)));
            g.fill(new Ellipse2D.Float(cx - 40, cy - 34, 80, 68));
            g.setColor(new Color(0x10213A));
            g.fill(new Ellipse2D.Float(cx - 11, cy - 28, 22, 56));
            g.setColor(Color.WHITE);
            g.fill(new Ellipse2D.Float(cx - 30, cy - 26, 20, 20));
            g.fill(new Ellipse2D.Float(cx + 12, cy + 6, 10, 10));
        }

        // Blush, nose, mouth and whiskers.
        g.setColor(new Color(0xFF9DB4, false));
        g.setComposite(AlphaComposite.getInstance(AlphaComposite.SRC_OVER, 0.35f));
        g.fill(new Ellipse2D.Float(130, 318, 56, 34));
        g.fill(new Ellipse2D.Float(326, 318, 56, 34));
        g.setComposite(AlphaComposite.SrcOver);
        g.setColor(new Color(0xF28CA4));
        g.fill(tri(236, 322, 276, 322, 256, 346));
        g.setColor(new Color(0x8A93A6));
        g.setStroke(new BasicStroke(5, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
        g.draw(new Line2D.Float(256, 346, 256, 358));
        g.draw(new Arc2D.Float(220, 344, 36, 28, 200, 140, Arc2D.OPEN));
        g.draw(new Arc2D.Float(256, 344, 36, 28, 200, 140, Arc2D.OPEN));
        g.setColor(new Color(0xB4BDCC));
        g.setStroke(new BasicStroke(4, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
        for (int side = -1; side <= 1; side += 2) {
            g.draw(new Line2D.Float(256 + side * 96, 336, 256 + side * 170, 318));
            g.draw(new Line2D.Float(256 + side * 96, 350, 256 + side * 172, 354));
        }
        g.dispose();
        return img;
    }

    // ------------------------------------------------------------------ Lena, the poodle

    /** A fluffy blob: circles drawn first as an outline, then as white, so they merge. */
    private static void fluff(Graphics2D g, float[][] circles) {
        g.setColor(LINE);
        for (float[] c : circles) g.fill(new Ellipse2D.Float(c[0] - c[2] - 5, c[1] - c[2] - 5, 2 * c[2] + 10, 2 * c[2] + 10));
        g.setColor(WHITE);
        for (float[] c : circles) g.fill(new Ellipse2D.Float(c[0] - c[2], c[1] - c[2], 2 * c[2], 2 * c[2]));
    }

    private static BufferedImage lena() {
        BufferedImage img = new BufferedImage(S, S, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = g(img);
        Shape plate = plate(g, new Color(0xFFE3EC), new Color(0xFFB9CF));
        g.setClip(plate);

        // Ears: long, curly, hanging at both sides.
        fluff(g, new float[][] {
                {118, 262, 50}, {104, 322, 52}, {112, 384, 48}, {138, 424, 38},
                {394, 262, 50}, {408, 322, 52}, {400, 384, 48}, {374, 424, 38}});
        // Head.
        fluff(g, new float[][] { {256, 300, 128}, {196, 222, 54}, {316, 222, 54}, {256, 214, 62} });
        // Topknot: the poodle's pompom.
        fluff(g, new float[][] { {256, 126, 52}, {208, 150, 40}, {304, 150, 40}, {256, 82, 34}, {222, 104, 30}, {290, 104, 30} });

        // Face: muzzle, eyes, nose.
        g.setColor(new Color(0xF4F6FA));
        g.fill(new Ellipse2D.Float(196, 316, 120, 92));
        g.setColor(new Color(0x1B1F2B));
        for (int side = -1; side <= 1; side += 2) {
            float cx = 256 + side * 66;
            g.fill(new Ellipse2D.Float(cx - 19, 276 - 21, 38, 42));
            g.setColor(Color.WHITE);
            g.fill(new Ellipse2D.Float(cx - 11, 276 - 15, 13, 13));
            g.setColor(new Color(0x1B1F2B));
        }
        g.fill(new RoundRectangle2D.Float(226, 322, 60, 40, 30, 26));
        g.setColor(new Color(0x5B6577));
        g.fill(new Ellipse2D.Float(240, 328, 22, 9));
        g.setColor(new Color(0x1B1F2B));
        g.setStroke(new BasicStroke(6, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
        g.draw(new Line2D.Float(256, 362, 256, 376));
        g.draw(new Arc2D.Float(222, 366, 34, 26, 200, 140, Arc2D.OPEN));
        g.draw(new Arc2D.Float(256, 366, 34, 26, 200, 140, Arc2D.OPEN));
        g.setColor(new Color(0xFF8FB1));
        g.fill(new Ellipse2D.Float(244, 384, 24, 22));
        // Blush.
        g.setComposite(AlphaComposite.getInstance(AlphaComposite.SRC_OVER, 0.35f));
        g.setColor(new Color(0xFF7FA6));
        g.fill(new Ellipse2D.Float(160, 322, 44, 28));
        g.fill(new Ellipse2D.Float(308, 322, 44, 28));
        g.setComposite(AlphaComposite.SrcOver);

        // The pink bow, tucked at the left of the topknot.
        float bx = 168, by = 112;
        Color bow = new Color(0xFF5C9A), bowDark = new Color(0xD83C7C);
        g.setColor(bow);
        g.fill(tri(bx, by, bx - 62, by - 42, bx - 62, by + 38));
        g.fill(tri(bx, by, bx + 62, by - 42, bx + 62, by + 38));
        g.setColor(bowDark);
        g.setStroke(new BasicStroke(5, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
        g.draw(tri(bx, by, bx - 62, by - 42, bx - 62, by + 38));
        g.draw(tri(bx, by, bx + 62, by - 42, bx + 62, by + 38));
        g.setColor(bow);
        g.fill(new Ellipse2D.Float(bx - 20, by - 20, 40, 40));
        g.setColor(bowDark);
        g.draw(new Ellipse2D.Float(bx - 20, by - 20, 40, 40));
        g.dispose();
        return img;
    }

    // ------------------------------------------------------------------ both

    private static BufferedImage both() {
        BufferedImage img = new BufferedImage(S, S, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = g(img);
        Shape plate = plate(g, new Color(0xE6DDFF), new Color(0xB9A8F2));
        g.setClip(plate);
        g.setColor(new Color(255, 255, 255, 170));
        g.fill(new Ellipse2D.Float(104, 166, 120, 120));
        g.fill(new Ellipse2D.Float(40, 296, 248, 260));
        g.setColor(Color.WHITE);
        g.fill(new Ellipse2D.Float(288, 150, 128, 128));
        g.fill(new Ellipse2D.Float(228, 292, 272, 280));
        g.dispose();
        return img;
    }

    // ------------------------------------------------------------------ rating glyphs

    /** 0 heart, 1 thumb up, 2 thumb down, 3 cross, 4 bookmark, 5 check: white on transparent. */
    private static BufferedImage glyph(int kind) {
        BufferedImage img = new BufferedImage(S, S, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = g(img);
        g.setColor(Color.WHITE);
        if (kind == 0) {
            Path2D h = new Path2D.Float();
            h.moveTo(256, 438);
            h.curveTo(256, 438, 58, 305, 58, 187);
            h.curveTo(58, 112, 118, 72, 175, 72);
            h.curveTo(215, 72, 245, 94, 256, 128);
            h.curveTo(267, 94, 297, 72, 337, 72);
            h.curveTo(394, 72, 454, 112, 454, 187);
            h.curveTo(454, 305, 256, 438, 256, 438);
            h.closePath();
            g.fill(h);
        } else if (kind == 1 || kind == 2) {
            if (kind == 2) { g.translate(0, S); g.scale(1, -1); }
            g.fill(new RoundRectangle2D.Float(58, 232, 92, 212, 22, 22));
            Path2D t = new Path2D.Float();
            t.moveTo(176, 252);
            t.lineTo(236, 132);
            t.curveTo(256, 94, 322, 108, 312, 166);
            t.lineTo(294, 226);
            t.lineTo(410, 226);
            t.curveTo(446, 226, 472, 256, 464, 292);
            t.lineTo(440, 402);
            t.curveTo(432, 432, 406, 446, 376, 446);
            t.lineTo(176, 446);
            t.closePath();
            g.fill(t);
        } else if (kind == 4) {
            Path2D b = new Path2D.Float();
            b.moveTo(140, 64);
            b.lineTo(372, 64);
            b.lineTo(372, 450);
            b.lineTo(256, 350);
            b.lineTo(140, 450);
            b.closePath();
            g.fill(b);
        } else if (kind == 5) {
            g.setStroke(new BasicStroke(58, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
            Path2D k = new Path2D.Float();
            k.moveTo(100, 272);
            k.lineTo(214, 386);
            k.lineTo(414, 142);
            g.draw(k);
        } else {
            g.setStroke(new BasicStroke(54, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
            g.draw(new Line2D.Float(130, 130, 382, 382));
            g.draw(new Line2D.Float(382, 130, 130, 382));
        }
        g.dispose();
        return img;
    }
}
