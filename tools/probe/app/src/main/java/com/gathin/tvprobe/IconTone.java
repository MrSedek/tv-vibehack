package com.gathin.tvprobe;

import java.util.Arrays;

/** Turns a coloured app icon into a one-colour stencil: the result says how opaque each pixel should be. */
final class IconTone {

    private static final int OPAQUE = 200;
    /** Colour distance (0..441) at which a pixel starts to count as drawing, and at which it fully does. */
    private static final float NEAR = 28f, FAR = 96f;
    /** The dimmest a pixel of a multi-shade drawing gets, so its outline never disappears. */
    private static final float FLOOR = 0.42f;

    private IconTone() {
    }

    /** @param argb size*size non-premultiplied pixels; returns alpha 0..255 per pixel. */
    static int[] stencil(int[] argb, int size) {
        int[] box = bounds(argb, size);
        if (box == null) return strengthen(argb);
        if (isPlate(argb, size, box)) {
            int[] out = liftFromPlate(argb, size, box);
            float share = coverage(out) / Math.max(1f, coverageOf(argb));
            if (share >= 0.03f && share <= 0.72f) return out;
        }
        return shades(argb);
    }

    /** Square around the visible part of a stencil: left, top, side; the whole icon when it is empty. */
    static int[] visible(int[] alpha, int size) {
        int l = size, t = size, r = 0, b = 0;
        for (int i = 0; i < alpha.length; i++) {
            if (alpha[i] < 40) continue;
            l = Math.min(l, i % size);
            t = Math.min(t, i / size);
            r = Math.max(r, i % size + 1);
            b = Math.max(b, i / size + 1);
        }
        if (r <= l) return new int[]{0, 0, size};
        int side = Math.max(r - l, b - t);
        return new int[]{(l + r - side) / 2, (t + b - side) / 2, side};
    }

    /** A see-through icon (system glyphs) has no solid pixels: make its strongest one solid. */
    private static int[] strengthen(int[] argb) {
        int max = 0;
        for (int p : argb) max = Math.max(max, p >>> 24);
        int[] out = new int[argb.length];
        if (max > 0) for (int i = 0; i < argb.length; i++) out[i] = (argb[i] >>> 24) * 255 / max;
        return out;
    }

    /** Bounding box of the opaque part: left, top, right, bottom (exclusive), or null when empty. */
    private static int[] bounds(int[] argb, int size) {
        int l = size, t = size, r = 0, b = 0;
        for (int i = 0; i < argb.length; i++) {
            if ((argb[i] >>> 24) < OPAQUE) continue;
            int x = i % size, y = i / size;
            l = Math.min(l, x);
            t = Math.min(t, y);
            r = Math.max(r, x + 1);
            b = Math.max(b, y + 1);
        }
        return r <= l || b <= t ? null : new int[]{l, t, r, b};
    }

    /** A plate is an icon with its own background: a circle or (rounded) square with the drawing on top. */
    private static boolean isPlate(int[] argb, int size, int[] box) {
        int w = box[2] - box[0], h = box[3] - box[1], n = 0;
        for (int y = box[1]; y < box[3]; y++) {
            for (int x = box[0]; x < box[2]; x++) if ((argb[y * size + x] >>> 24) >= OPAQUE) n++;
        }
        float squareness = Math.min(w, h) / (float) Math.max(w, h);
        return squareness > 0.8f && n >= 0.74f * w * h;
    }

    /** Keeps what differs from the plate's own colour, taken as the median along its rim. */
    private static int[] liftFromPlate(int[] argb, int size, int[] box) {
        float cx = (box[0] + box[2]) / 2f, cy = (box[1] + box[3]) / 2f;
        float rx = (box[2] - box[0]) / 2f, ry = (box[3] - box[1]) / 2f;
        int n = 0;
        int[] rs = new int[72], gs = new int[72], bs = new int[72];
        for (int k = 0; k < 72; k++) {
            double a = Math.PI * 2 * k / 72;
            int x = clamp((int) (cx + Math.cos(a) * rx * 0.88), size), y = clamp((int) (cy + Math.sin(a) * ry * 0.88), size);
            int p = argb[y * size + x];
            if ((p >>> 24) < OPAQUE) continue;
            rs[n] = p >> 16 & 255;
            gs[n] = p >> 8 & 255;
            bs[n++] = p & 255;
        }
        // A real plate is solid all the way round; a figure (a robot, a letter) has gaps along its rim.
        if (n < 68) return new int[argb.length];
        int mr = median(rs, n), mg = median(gs, n), mb = median(bs, n);
        int[] out = new int[argb.length];
        for (int i = 0; i < argb.length; i++) {
            int p = argb[i];
            float dr = (p >> 16 & 255) - mr, dg = (p >> 8 & 255) - mg, db = (p & 255) - mb;
            float d = (float) Math.sqrt(dr * dr + dg * dg + db * db);
            float k = Math.max(0f, Math.min(1f, (d - NEAR) / (FAR - NEAR)));
            out[i] = onEdge(argb, size, i) ? 0 : Math.round((p >>> 24) * k * k * (3 - 2 * k));
        }
        return out;
    }

    /** The plate's own outline and shadow are not part of the drawing. */
    private static boolean onEdge(int[] argb, int size, int i) {
        int reach = Math.max(1, size / 40), x = i % size, y = i / size;
        for (int dy = -reach; dy <= reach; dy++) {
            for (int dx = -reach; dx <= reach; dx++) {
                int nx = x + dx, ny = y + dy;
                if (nx < 0 || ny < 0 || nx >= size || ny >= size || (argb[ny * size + nx] >>> 24) < OPAQUE) return true;
            }
        }
        return false;
    }

    /** Flat drawings become solid; drawings with several shades keep them as lighter and darker white. */
    private static int[] shades(int[] argb) {
        int[] lum = new int[argb.length];
        int n = 0;
        for (int p : argb) if ((p >>> 24) >= OPAQUE) lum[n++] = luma(p);
        int[] out = new int[argb.length];
        if (n == 0) return out;
        Arrays.sort(lum, 0, n);
        int lo = lum[(int) (n * 0.04f)], hi = lum[Math.min(n - 1, (int) (n * 0.96f))];
        for (int i = 0; i < argb.length; i++) {
            float k = hi - lo < 48 ? 1f
                    : FLOOR + (1 - FLOOR) * Math.max(0f, Math.min(1f, (luma(argb[i]) - lo) / (float) (hi - lo)));
            out[i] = Math.round((argb[i] >>> 24) * k);
        }
        return out;
    }

    private static float coverage(int[] alpha) {
        long s = 0;
        for (int a : alpha) s += a;
        return s / 255f;
    }

    private static float coverageOf(int[] argb) {
        long s = 0;
        for (int p : argb) s += p >>> 24;
        return s / 255f;
    }

    private static int luma(int p) {
        return ((p >> 16 & 255) * 54 + (p >> 8 & 255) * 183 + (p & 255) * 19) >> 8;
    }

    private static int median(int[] v, int n) {
        int[] c = Arrays.copyOf(v, n);
        Arrays.sort(c);
        return c[n / 2];
    }

    private static int clamp(int v, int size) {
        return Math.max(0, Math.min(size - 1, v));
    }
}
