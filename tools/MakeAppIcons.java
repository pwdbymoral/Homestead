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
 * Draws icons for system apps that ship none (Android would show its green robot):
 * "What should I watch?", Fire TV's profile picker, System Tracing and the System Status
 * Monitor (whose own icon is a stretched, opaque-edged picture). Each is a rounded
 * square with a transparent margin, which is how AppModel.iconTile sits an icon whole on a
 * neutral card rather than stretching its edges.
 *
 * Run:  java tools/MakeAppIcons.java res/drawable-nodpi
 */
public final class MakeAppIcons {

    private static final int S = 512;

    public static void main(String[] a) throws Exception {
        File out = new File(a.length > 0 ? a[0] : ".");
        out.mkdirs();
        ImageIO.write(watch(), "png", new File(out, "ic_app_wsiw.png"));
        ImageIO.write(profile(), "png", new File(out, "ic_app_profile.png"));
        ImageIO.write(trace(), "png", new File(out, "ic_app_trace.png"));
        ImageIO.write(status(), "png", new File(out, "ic_app_ssm.png"));
        ImageIO.write(discover(), "png", new File(out, "ic_app_discover.png"));
        System.out.println("wrote ic_app_wsiw.png, ic_app_profile.png, ic_app_trace.png, ic_app_ssm.png and ic_app_discover.png to " + out);
    }

    private static Graphics2D g(BufferedImage img) {
        Graphics2D g = img.createGraphics();
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        g.setRenderingHint(RenderingHints.KEY_STROKE_CONTROL, RenderingHints.VALUE_STROKE_PURE);
        return g;
    }

    /** The rounded square every icon sits on; returns it so the art can be clipped to it. */
    private static Shape plate(Graphics2D g, Color a, Color b) {
        Shape r = new RoundRectangle2D.Float(40, 40, S - 80, S - 80, 110, 110);
        g.setPaint(new GradientPaint(40, S - 40, a, S - 40, 40, b));
        g.fill(r);
        return r;
    }

    private static BufferedImage watch() {
        BufferedImage img = new BufferedImage(S, S, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = g(img);
        plate(g, new Color(0x5B3DF5), new Color(0x2F8CFF));
        g.setColor(Color.WHITE);
        // The TV: a rounded screen on a short stand.
        g.setStroke(new BasicStroke(22, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
        g.draw(new RoundRectangle2D.Float(118, 160, 276, 176, 40, 40));
        g.draw(new Line2D.Float(206, 380, 306, 380));
        // Play.
        Path2D p = new Path2D.Float();
        p.moveTo(228, 214);
        p.lineTo(228, 282);
        p.lineTo(286, 248);
        p.closePath();
        g.fill(p);
        // A sparkle: "something to watch".
        Path2D s = new Path2D.Float();
        float cx = 392, cy = 124, r = 38, in = 9;
        s.moveTo(cx, cy - r);
        s.quadTo(cx + in, cy - in, cx + r, cy);
        s.quadTo(cx + in, cy + in, cx, cy + r);
        s.quadTo(cx - in, cy + in, cx - r, cy);
        s.quadTo(cx - in, cy - in, cx, cy - r);
        g.fill(s);
        g.dispose();
        return img;
    }

    private static BufferedImage profile() {
        BufferedImage img = new BufferedImage(S, S, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = g(img);
        Shape plate = plate(g, new Color(0xFF7043), new Color(0xFFB74D));
        g.setClip(plate);
        // Two profiles behind, one in front.
        g.setColor(new Color(255, 255, 255, 150));
        person(g, 150, 226, 38, 78);
        person(g, 362, 226, 38, 78);
        g.setColor(Color.WHITE);
        person(g, 256, 196, 64, 142);
        g.dispose();
        return img;
    }

    /** A head with shoulders below it, the shoulders running off the bottom of the plate. */
    private static void person(Graphics2D g, float cx, float cy, float head, float shoulders) {
        g.fill(new Ellipse2D.Float(cx - head, cy - head, 2 * head, 2 * head));
        float top = cy + head + head * 0.28f;
        g.fill(new Ellipse2D.Float(cx - shoulders, top, 2 * shoulders, 2 * shoulders * 1.1f));
    }

    private static BufferedImage trace() {
        BufferedImage img = new BufferedImage(S, S, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = g(img);
        plate(g, new Color(0x263238), new Color(0x4B6A78));
        // Faint grid, like a scope.
        g.setColor(new Color(255, 255, 255, 28));
        g.setStroke(new BasicStroke(4));
        for (int i = 1; i < 4; i++) {
            g.draw(new Line2D.Float(40 + i * 108, 90, 40 + i * 108, 422));
            g.draw(new Line2D.Float(90, 40 + i * 108, 422, 40 + i * 108));
        }
        // The trace.
        g.setColor(Color.WHITE);
        g.setStroke(new BasicStroke(24, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
        Path2D p = new Path2D.Float();
        p.moveTo(92, 288);
        p.lineTo(170, 288);
        p.lineTo(214, 168);
        p.lineTo(262, 372);
        p.lineTo(308, 222);
        p.lineTo(342, 288);
        p.lineTo(420, 288);
        g.draw(p);
        g.setColor(new Color(0x7CFFB2));
        g.fill(new Ellipse2D.Float(420 - 20, 288 - 20, 40, 40));
        g.dispose();
        return img;
    }

    private static BufferedImage status() {
        BufferedImage img = new BufferedImage(S, S, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = g(img);
        plate(g, new Color(0x0B8F6B), new Color(0x1CC8D8));
        g.setColor(Color.WHITE);
        // A gauge: a half circle, its ticks and a needle.
        g.setStroke(new BasicStroke(26, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
        float cx = 256, cy = 292, r = 150;
        g.draw(new Arc2D.Float(cx - r, cy - r, 2 * r, 2 * r, 0, 180, Arc2D.OPEN));
        g.setStroke(new BasicStroke(14, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
        for (int i = 1; i < 6; i++) {
            double a = Math.PI * i / 6.0;
            float x1 = (float) (cx - Math.cos(a) * (r - 40)), y1 = (float) (cy - Math.sin(a) * (r - 40));
            float x2 = (float) (cx - Math.cos(a) * (r - 66)), y2 = (float) (cy - Math.sin(a) * (r - 66));
            g.draw(new Line2D.Float(x1, y1, x2, y2));
        }
        g.setStroke(new BasicStroke(22, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
        g.draw(new Line2D.Float(cx, cy, cx + 74, cy - 80));
        g.fill(new Ellipse2D.Float(cx - 28, cy - 28, 56, 56));
        // A check mark: the system is fine.
        g.setColor(new Color(0xB9F6CA));
        g.setStroke(new BasicStroke(24, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
        Path2D c = new Path2D.Float();
        c.moveTo(198, 392);
        c.lineTo(236, 428);
        c.lineTo(314, 350);
        g.draw(c);
        g.dispose();
        return img;
    }

    /** The Discover tile: a magnifier with a play button in its lens. */
    private static BufferedImage discover() {
        BufferedImage img = new BufferedImage(S, S, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = g(img);
        plate(g, new Color(0xE0457B), new Color(0xFF9A5C));
        g.setColor(Color.WHITE);
        g.setStroke(new BasicStroke(28, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
        g.draw(new Ellipse2D.Float(120, 112, 214, 214));
        g.draw(new Line2D.Float(312, 306, 398, 392));
        Path2D p = new Path2D.Float();
        p.moveTo(197, 166);
        p.lineTo(197, 272);
        p.lineTo(285, 219);
        p.closePath();
        g.fill(p);
        g.dispose();
        return img;
    }
}
