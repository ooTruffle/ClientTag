package com.ootruffle.clienttag.render;

import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.Consumer;
import javax.imageio.ImageIO;
import org.apache.logging.log4j.LogManager;

/**
 * Paints the white icon shapes (tinted at draw time) into {@link ClientIcon#TEXTURE_SIZE}
 * square textures, 4x4 supersampled for smooth edges. Shapes are described in unit
 * coordinates, (0, 0) top-left to (1, 1) bottom-right.
 */
public final class IconArt {

    private static final int SAMPLES = 4;

    @FunctionalInterface
    private interface Shape {
        boolean contains(double x, double y);
    }

    private IconArt() {}

    /**
     * Build-time only (Gradle's generateIconFont task): writes the drawn icons as PNGs into
     * the directory given as the first argument, as the glyph textures of the modern versions'
     * {@code clienttag:icons} font. Doesn't touch ClientIcon, whose color lookups need the game.
     * <p>
     * With {@code --legacy} as the second argument, writes the textures 1.8.9's
     * {@code minecraft:default} font points at instead (only Argentum reads it): every icon,
     * PolyPlus, Cosmetica and Limyrx too, each widened by a ninth with one barely-there pixel in its last
     * column. A bitmap glyph advances by its drawn width plus 1, so that pixel makes every icon
     * advance 10px - 8px of icon and a 2px gap, the same as {@code IconGlyphs.ADVANCE}.
     */
    public static void main(String[] args) throws Exception {
        final boolean legacy = args.length > 1 && "--legacy".equals(args[1]);
        final Map<String, Consumer<int[]>> icons = new LinkedHashMap<>();
        icons.put("lunar", IconArt::crescent);
        icons.put("badlion", IconArt::paw);
        icons.put("dawn", IconArt::sunrise);
        icons.put("essential", IconArt::sparkle);
        icons.put("norisk", IconArt::bolt);
        icons.put("labymod", IconArt::wolf);
        icons.put("alpine", IconArt::mountain);
        icons.put("cmclient", IconArt::cube);
        icons.put("velo", IconArt::chevron);
        icons.put("solar", IconArt::sun);
        // The Solar Tweaks logo from its branding (white, so the icon is tinted like the others).
        icons.put("solartweaks", image("/assets/clienttag/textures/solartweaks.png"));
        icons.put("gala", IconArt::letterG);
        icons.put("luka", IconArt::ringedL);
        icons.put("axolotl", IconArt::axolotl);
        icons.put("sourclient", IconArt::lemonSlice);
        icons.put("clienttag", IconArt::nametag);
        icons.put("flagged", IconArt::warning);
        if (legacy) {
            icons.put("polyplus", image("/assets/clienttag/textures/polyplus_badge.png"));
            icons.put("cosmetica", image("/assets/clienttag/textures/cosmetica_halo.png"));
            icons.put("limyrx", image("/assets/clienttag/textures/limyrx_badge.png"));
        }

        final File dir = new File(args[0]);
        if (!dir.isDirectory() && !dir.mkdirs()) {
            throw new IOException("Couldn't create " + dir);
        }
        final int size = ClientIcon.TEXTURE_SIZE;
        for (Map.Entry<String, Consumer<int[]>> icon : icons.entrySet()) {
            final int[] pixels = new int[size * size];
            icon.getValue().accept(pixels);
            final int width = legacy ? size * 9 / 8 : size;
            final BufferedImage image = new BufferedImage(width, size, BufferedImage.TYPE_INT_ARGB);
            image.setRGB(0, 0, size, size, pixels, 0, size);
            if (legacy) {
                image.setRGB(width - 1, size - 1, 0x01FFFFFF);
            }
            ImageIO.write(image, "png", new File(dir, icon.getKey() + ".png"));
        }
    }

    /** Paints a PNG from the mod jar, scaled to fit and centered; left blank if it can't be read. */
    static Consumer<int[]> image(String resource) {
        return pixels -> {
            final int size = ClientIcon.TEXTURE_SIZE;
            try (InputStream in = IconArt.class.getResourceAsStream(resource)) {
                final BufferedImage source = in == null ? null : ImageIO.read(in);
                if (source == null) {
                    throw new IllegalStateException("missing " + resource);
                }
                final double scale = Math.min((double) size / source.getWidth(), (double) size / source.getHeight());
                final int w = (int) Math.round(source.getWidth() * scale), h = (int) Math.round(source.getHeight() * scale);
                final BufferedImage scaled = new BufferedImage(size, size, BufferedImage.TYPE_INT_ARGB);
                final Graphics2D g = scaled.createGraphics();
                g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC);
                g.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY);
                g.drawImage(source, (size - w) / 2, (size - h) / 2, w, h, null);
                g.dispose();
                scaled.getRGB(0, 0, size, size, pixels, 0, size);
            } catch (Exception e) {
                LogManager.getLogger("ClientTag").warn("Couldn't load icon {}: {}", resource, e.toString());
            }
        };
    }

    /** A crescent: a full disc minus an offset disc. */
    static void crescent(int[] pixels) {
        paint(pixels, (x, y) -> inDisc(x, y, 0.5, 0.5, 0.46) && !inDisc(x, y, 0.68, 0.36, 0.36));
    }

    /** A paw print, for Badlion: a rounded triangular pad under an arc of four tilted toe beans. */
    static void paw(int[] pixels) {
        // {cx, cy, rx, ry, tilt in degrees}: the outer toes sit lower and lean outwards. The beans
        // stay clear of the pad and of each other, so the 8px icon keeps its notches.
        final double[][] toes = {
                {0.120, 0.43, 0.090, 0.125, -30},
                {0.345, 0.19, 0.100, 0.140, -10},
                {0.655, 0.19, 0.100, 0.140, 10},
                {0.880, 0.43, 0.090, 0.125, 30},
        };
        final double[] padXs = {0.50, 0.33, 0.67};
        final double[] padYs = {0.60, 0.81, 0.81};
        paint(pixels, (x, y) -> {
            if (inRoundedPolygon(x, y, padXs, padYs, 0.15)) {
                return true;
            }
            for (double[] toe : toes) {
                if (inRotatedEllipse(x, y, toe[0], toe[1], toe[2], toe[3], toe[4])) {
                    return true;
                }
            }
            return false;
        });
    }

    /** A rising sun: a half disc with three rays above a horizon bar. */
    static void sunrise(int[] pixels) {
        final double cx = 0.5, cy = 0.66;
        paint(pixels, (x, y) -> {
            if (x >= 0.04 && x <= 0.96 && y >= 0.74 && y <= 0.88) {
                return true;
            }
            if (y <= cy && inDisc(x, y, cx, cy, 0.27)) {
                return true;
            }
            for (double angle : new double[]{45, 90, 135}) {
                final double dx = Math.cos(Math.toRadians(angle)), dy = -Math.sin(Math.toRadians(angle));
                if (nearSegment(x, y, cx + dx * 0.37, cy + dy * 0.37, cx + dx * 0.52, cy + dy * 0.52, 0.065)) {
                    return true;
                }
            }
            return false;
        });
    }

    /** A full sun, for Solar Client: a disc ringed by eight short rays (unlike Dawn's half sun on a horizon). */
    static void sun(int[] pixels) {
        final double c = 0.5;
        paint(pixels, (x, y) -> {
            if (inDisc(x, y, c, c, 0.22)) {
                return true;
            }
            for (int i = 0; i < 8; i++) {
                final double angle = Math.toRadians(45 * i);
                final double dx = Math.cos(angle), dy = Math.sin(angle);
                if (nearSegment(x, y, c + dx * 0.34, c + dy * 0.34, c + dx * 0.45, c + dy * 0.45, 0.055)) {
                    return true;
                }
            }
            return false;
        });
    }

    /**
     * A bold rounded "G", for Gala Client: a thick ring open on the upper right, with a bar
     * from the middle of its right side towards the centre.
     */
    static void letterG(int[] pixels) {
        final double c = 0.5, outer = 0.44, inner = 0.25;
        paint(pixels, (x, y) -> {
            final double dx = x - c, dy = y - c, d2 = dx * dx + dy * dy;
            // Angle from the right, counter-clockwise (screen y points down).
            final double angle = Math.toDegrees(Math.atan2(-dy, dx));
            final boolean ring = d2 <= sq(outer) && d2 >= sq(inner) && !(angle > 0 && angle < 42);
            // The bar: from the ring's right edge in to just past the centre, at its middle.
            final boolean bar = x >= c - 0.02 && x <= c + outer && y >= c - 0.08 && y <= c + 0.08;
            // The ring's right side below the bar, so the bar reads as part of the letter.
            final boolean spur = x >= c + inner && x <= c + outer && y >= c && d2 <= sq(outer);
            return ring || (bar && d2 <= sq(outer)) || spur;
        });
    }

    /**
     * A ringed "L", for Luka Client: a ring with a bold "L" inside, a little left of centre like
     * luka's own mark. The ring is drawn thicker than luka's so it survives at 8px.
     */
    static void ringedL(int[] pixels) {
        final double c = 0.5, outer = 0.48, inner = 0.36;
        paint(pixels, (x, y) -> {
            final double d2 = sq(x - c) + sq(y - c);
            final boolean ring = d2 <= sq(outer) && d2 >= sq(inner);
            final boolean stem = x >= 0.36 && x <= 0.50 && y >= 0.26 && y <= 0.72;
            final boolean foot = x >= 0.36 && x <= 0.66 && y >= 0.59 && y <= 0.72;
            return ring || stem || foot;
        });
    }

    /**
     * A lemon slice, for SourClient: a round rind around the flesh, which is split into six
     * segments by spokes through a small hollow core.
     */
    static void lemonSlice(int[] pixels) {
        final double c = 0.5, rind = 0.48, flesh = 0.38, core = 0.07, spoke = 0.045;
        paint(pixels, (x, y) -> {
            final double d2 = sq(x - c) + sq(y - c);
            if (d2 > sq(rind)) {
                return false;
            }
            if (d2 >= sq(flesh + 0.03)) {
                return true;
            }
            if (d2 > sq(flesh) || d2 < sq(core)) {
                return false;
            }
            // Three spokes through the centre, 60 degrees apart, cut the flesh into six segments.
            for (int i = 0; i < 3; i++) {
                final double a = Math.PI / 2 + i * Math.PI / 3;
                if (Math.abs((x - c) * Math.sin(a) - (y - c) * Math.cos(a)) < spoke) {
                    return false;
                }
            }
            return true;
        });
    }

    /**
     * A front-facing axolotl head, for AxolotlClient: a wide round head with three gill fronds
     * fanning out on each side, and the eyes cut out.
     */
    static void axolotl(int[] pixels) {
        // {x1, y1, x2, y2} of the left fronds, from the head out; the right ones are mirrored.
        final double[][] fronds = {
                {0.28, 0.50, 0.10, 0.18},
                {0.24, 0.58, 0.03, 0.46},
                {0.26, 0.68, 0.06, 0.78},
        };
        paint(pixels, (x, y) -> {
            if (inEllipse(x, y, 0.5, 0.62, 0.30, 0.25)) {
                return !inDisc(x, y, 0.37, 0.60, 0.08) && !inDisc(x, y, 0.63, 0.60, 0.08);
            }
            for (double[] f : fronds) {
                if (nearSegment(x, y, f[0], f[1], f[2], f[3], 0.065)
                        || nearSegment(x, y, 1 - f[0], f[1], 1 - f[2], f[3], 0.065)) {
                    return true;
                }
            }
            return false;
        });
    }

    /** A four-pointed sparkle: an astroid star, sqrt|dx| + sqrt|dy| <= sqrt(r). */
    static void sparkle(int[] pixels) {
        final double r = Math.sqrt(0.47);
        paint(pixels, (x, y) -> Math.sqrt(Math.abs(x - 0.5)) + Math.sqrt(Math.abs(y - 0.5)) <= r);
    }

    /** A lightning bolt: a slanted zigzag from a flat top edge down to a point. */
    static void bolt(int[] pixels) {
        final double[] xs = {0.56, 0.74, 0.56, 0.86, 0.36, 0.46, 0.14};
        final double[] ys = {0.02, 0.02, 0.40, 0.40, 0.98, 0.58, 0.58};
        paint(pixels, (x, y) -> inPolygon(x, y, xs, ys));
    }

    /** A front-facing wolf head: pointed ears, wide cheeks and a muzzle, with the eyes cut out. */
    static void wolf(int[] pixels) {
        final double[] xs = {0.14, 0.36, 0.64, 0.86, 0.92, 0.72, 0.50, 0.28, 0.08};
        final double[] ys = {0.06, 0.28, 0.28, 0.06, 0.54, 0.74, 0.96, 0.74, 0.54};
        paint(pixels, (x, y) -> inPolygon(x, y, xs, ys)
                && !inDisc(x, y, 0.36, 0.52, 0.065) && !inDisc(x, y, 0.64, 0.52, 0.065));
    }

    /** Two mountain peaks, the taller one in front, with its snow cap cut off by a gap. */
    static void mountain(int[] pixels) {
        final double[] bigXs = {0.40, 0.80, 0.00};
        final double[] bigYs = {0.10, 0.90, 0.90};
        final double[] smallXs = {0.72, 1.00, 0.44};
        final double[] smallYs = {0.38, 0.90, 0.90};
        paint(pixels, (x, y) -> {
            if (inPolygon(x, y, bigXs, bigYs)) {
                // A gap below the peak's snow cap.
                return y < 0.36 || y > 0.45;
            }
            return inPolygon(x, y, smallXs, smallYs);
        });
    }

    /** A cube seen corner-on: a hexagon with its three inner edges cut out as a Y. */
    static void cube(int[] pixels) {
        final double cx = 0.5, cy = 0.5, r = 0.47;
        final double[] xs = new double[6], ys = new double[6];
        for (int i = 0; i < 6; i++) {
            final double angle = Math.toRadians(90 + 60 * i);
            xs[i] = cx + r * Math.cos(angle);
            ys[i] = cy - r * Math.sin(angle);
        }
        // Inner edges run from the middle to the upper-left (150°), upper-right (30°) and bottom corners.
        final double ux = r * Math.cos(Math.toRadians(30)), uy = r * Math.sin(Math.toRadians(30));
        paint(pixels, (x, y) -> inPolygon(x, y, xs, ys)
                && !nearSegment(x, y, cx, cy, cx - ux, cy - uy, 0.035)
                && !nearSegment(x, y, cx, cy, cx + ux, cy - uy, 0.035)
                && !nearSegment(x, y, cx, cy, cx, cy + r, 0.035));
    }

    /** A bold V: two thick strokes meeting at a point near the bottom. */
    static void chevron(int[] pixels) {
        paint(pixels, (x, y) -> nearSegment(x, y, 0.15, 0.17, 0.5, 0.82, 0.12)
                || nearSegment(x, y, 0.85, 0.17, 0.5, 0.82, 0.12));
    }

    /**
     * A name tag plate: a rounded bar with a diamond badge and a name line cut out. It's the
     * OneConfig icon (assets/clienttag/oneconfig_icon.svg) filled in, as its thin outlines blur
     * away at 8px.
     */
    static void nametag(int[] pixels) {
        // Rounding this inset rectangle by 0.17 grows the plate to 0.02-0.98 by 0.20-0.80.
        final double[] plateXs = {0.19, 0.81, 0.81, 0.19};
        final double[] plateYs = {0.37, 0.37, 0.63, 0.63};
        final double[] badgeXs = {0.30, 0.45, 0.30, 0.15};
        final double[] badgeYs = {0.35, 0.50, 0.65, 0.50};
        paint(pixels, (x, y) -> inRoundedPolygon(x, y, plateXs, plateYs, 0.17)
                && !inPolygon(x, y, badgeXs, badgeYs)
                && !nearSegment(x, y, 0.56, 0.50, 0.80, 0.50, 0.065));
    }

    /** A warning sign: a triangle standing on its base, with an exclamation mark cut out. */
    static void warning(int[] pixels) {
        final double[] xs = {0.50, 0.98, 0.02};
        final double[] ys = {0.04, 0.92, 0.92};
        paint(pixels, (x, y) -> inPolygon(x, y, xs, ys)
                && !nearSegment(x, y, 0.5, 0.40, 0.5, 0.60, 0.09) && !inDisc(x, y, 0.5, 0.80, 0.09));
    }

    private static void paint(int[] pixels, Shape shape) {
        final int size = ClientIcon.TEXTURE_SIZE;
        for (int y = 0; y < size; y++) {
            for (int x = 0; x < size; x++) {
                int hits = 0;
                for (int sy = 0; sy < SAMPLES; sy++) {
                    for (int sx = 0; sx < SAMPLES; sx++) {
                        if (shape.contains((x + (sx + 0.5) / SAMPLES) / size, (y + (sy + 0.5) / SAMPLES) / size)) {
                            hits++;
                        }
                    }
                }
                final int alpha = hits * 255 / (SAMPLES * SAMPLES);
                pixels[y * size + x] = alpha << 24 | 0xFFFFFF;
            }
        }
    }

    /** Even-odd point-in-polygon test. */
    private static boolean inPolygon(double x, double y, double[] xs, double[] ys) {
        boolean inside = false;
        for (int i = 0, j = xs.length - 1; i < xs.length; j = i++) {
            if ((ys[i] > y) != (ys[j] > y) && x < (xs[j] - xs[i]) * (y - ys[i]) / (ys[j] - ys[i]) + xs[i]) {
                inside = !inside;
            }
        }
        return inside;
    }

    private static boolean inDisc(double x, double y, double cx, double cy, double r) {
        return sq(x - cx) + sq(y - cy) <= sq(r);
    }

    private static boolean inEllipse(double x, double y, double cx, double cy, double rx, double ry) {
        return sq((x - cx) / rx) + sq((y - cy) / ry) <= 1;
    }

    /** Inside the polygon, or within {@code radius} of its outline: a polygon with rounded corners. */
    private static boolean inRoundedPolygon(double x, double y, double[] xs, double[] ys, double radius) {
        if (inPolygon(x, y, xs, ys)) {
            return true;
        }
        for (int i = 0, j = xs.length - 1; i < xs.length; j = i++) {
            if (nearSegment(x, y, xs[j], ys[j], xs[i], ys[i], radius)) {
                return true;
            }
        }
        return false;
    }

    /** An ellipse turned clockwise by {@code degrees} about its centre. */
    private static boolean inRotatedEllipse(double x, double y, double cx, double cy, double rx, double ry, double degrees) {
        final double angle = Math.toRadians(degrees), cos = Math.cos(angle), sin = Math.sin(angle);
        final double dx = x - cx, dy = y - cy;
        return sq((dx * cos + dy * sin) / rx) + sq((dy * cos - dx * sin) / ry) <= 1;
    }

    /** Within {@code radius} of the segment (x1, y1)-(x2, y2), i.e. a line with round caps. */
    private static boolean nearSegment(double x, double y, double x1, double y1, double x2, double y2, double radius) {
        final double vx = x2 - x1, vy = y2 - y1;
        final double t = Math.max(0, Math.min(1, ((x - x1) * vx + (y - y1) * vy) / (vx * vx + vy * vy)));
        return inDisc(x, y, x1 + vx * t, y1 + vy * t, radius);
    }

    private static double sq(double v) {
        return v * v;
    }

}
