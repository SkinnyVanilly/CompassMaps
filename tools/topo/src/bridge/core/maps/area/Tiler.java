package bridge.core.maps.area;

import java.util.ArrayList;
import java.util.List;

/**
 * Cuts features into one tile: mercator -> tile units (0-4096 plus a small margin so lines join across tiles), clipped to the tile,
 * simplified to what can be seen at that zoom, rounded to whole units. Shapes too small to see at the zoom are dropped.
 */
public final class Tiler {
    private Tiler() {}

    public static final int BUFFER = 64; // tile units (4096 = one tile) around the tile

    public static List<int[]> cut(Feature f, int z, int x, int y, double tol) { return cut(f, z, x, y, tol, null); }

    /**
     * The feature's shape inside tile (z, x, y), or null when nothing of it is left. tol = simplification in tile units. area = the
     * map's square in mercator {minX, minY, maxX, maxY} (null: none): nothing is drawn outside it, so the map ends cleanly at its edge.
     */
    public static List<int[]> cut(Feature f, int z, int x, int y, double tol, double[] area) {
        double scale = (double) (1L << z) * Mvt.EXTENT, ox = x * (double) Mvt.EXTENT, oy = y * (double) Mvt.EXTENT;
        double[] r = { -BUFFER, -BUFFER, Mvt.EXTENT + BUFFER, Mvt.EXTENT + BUFFER }; // xlo, ylo, xhi, yhi
        if (area != null) {
            r[0] = Math.max(r[0], area[0] * scale - ox); r[1] = Math.max(r[1], area[1] * scale - oy);
            r[2] = Math.min(r[2], area[2] * scale - ox); r[3] = Math.min(r[3], area[3] * scale - oy);
            if (r[0] >= r[2] || r[1] >= r[3]) return null;
        }
        List<int[]> out = new ArrayList<>();
        if (f.type == Feature.POINT) {
            double px = f.parts[0][0] * scale - ox, py = f.parts[0][1] * scale - oy;
            if (px < 0 || py < 0 || px >= Mvt.EXTENT || py >= Mvt.EXTENT) return null; // a name belongs to one tile
            if (px < r[0] || py < r[1] || px > r[2] || py > r[3]) return null;
            out.add(new int[] { (int) Math.round(px), (int) Math.round(py) });
            return out;
        }
        if (f.type == Feature.LINE) {
            double[] t = toTile(f.parts[0], scale, ox, oy);
            for (double[] piece : clipLine(t, r)) {
                int[] q = round(simplify(piece, tol), false);
                if (q != null && q.length >= 4) out.add(q);
            }
            return out.isEmpty() ? null : out;
        }
        for (int k = 0; k < f.parts.length; k++) {
            double[] t = clipRing(toTile(f.parts[k], scale, ox, oy), r);
            int[] q = t == null ? null : round(simplifyRing(t, tol), true);
            if (q == null || Math.abs(Mvt.area2(q)) < 2 * tol * tol * 4) { if (k == 0) return null; continue; }
            out.add(q);
        }
        return out.isEmpty() ? null : out;
    }

    static double[] toTile(double[] m, double scale, double ox, double oy) {
        double[] t = new double[m.length];
        for (int i = 0; i + 1 < m.length; i += 2) { t[i] = m[i] * scale - ox; t[i + 1] = m[i + 1] * scale - oy; }
        return t;
    }

    // ---- polygons: Sutherland-Hodgman against the four sides ----

    static double[] clipRing(double[] ring, double lo, double hi) { return clipRing(ring, new double[] { lo, lo, hi, hi }); }

    /** rect = {xlo, ylo, xhi, yhi}. */
    static double[] clipRing(double[] ring, double[] rect) {
        double[] r = ring;
        double minX = Double.MAX_VALUE, minY = Double.MAX_VALUE, maxX = -Double.MAX_VALUE, maxY = -Double.MAX_VALUE;
        for (int i = 0; i + 1 < r.length; i += 2) { minX = Math.min(minX, r[i]); maxX = Math.max(maxX, r[i]); minY = Math.min(minY, r[i + 1]); maxY = Math.max(maxY, r[i + 1]); }
        // wholly inside: no work; wholly outside one side: nothing
        if (minX >= rect[0] && maxX <= rect[2] && minY >= rect[1] && maxY <= rect[3]) return r;
        if (maxX < rect[0] || minX > rect[2] || maxY < rect[1] || minY > rect[3]) return null;
        for (int side = 0; side < 4 && r != null; side++) r = clipSide(r, side, rect[side]);
        return r;
    }

    /** side 0: x >= v, 1: y >= v, 2: x <= v, 3: y <= v. The ring open (no repeated point) inside, closed on return. */
    private static double[] clipSide(double[] ring, int side, double v) {
        int n = ring.length / 2;
        if (n > 1 && ring[0] == ring[2 * n - 2] && ring[1] == ring[2 * n - 1]) n--; // drop the repeated point
        DList out = new DList();
        for (int i = 0; i < n; i++) {
            int j = (i + 1) % n;
            double ax = ring[2 * i], ay = ring[2 * i + 1], bx = ring[2 * j], by = ring[2 * j + 1];
            boolean ain = in(ax, ay, side, v), bin = in(bx, by, side, v);
            if (ain) out.add(ax, ay);
            if (ain != bin) {
                double t = side % 2 == 0 ? (v - ax) / (bx - ax) : (v - ay) / (by - ay);
                out.add(ax + t * (bx - ax), ay + t * (by - ay));
            }
        }
        if (out.n < 6) return null;
        out.add(out.a[0], out.a[1]);
        return out.toArray();
    }

    private static boolean in(double x, double y, int side, double v) {
        switch (side) {
            case 0: return x >= v;
            case 1: return y >= v;
            case 2: return x <= v;
            default: return y <= v;
        }
    }

    // ---- lines: the pieces inside the square ----

    static List<double[]> clipLine(double[] l, double lo, double hi) { return clipLine(l, new double[] { lo, lo, hi, hi }); }

    /** rect = {xlo, ylo, xhi, yhi}. */
    static List<double[]> clipLine(double[] l, double[] rect) {
        List<double[]> out = new ArrayList<>();
        DList cur = null;
        int n = l.length / 2;
        for (int i = 0; i + 1 < n; i++) {
            double x0 = l[2 * i], y0 = l[2 * i + 1], x1 = l[2 * i + 2], y1 = l[2 * i + 3];
            double t0 = 0, t1 = 1, dx = x1 - x0, dy = y1 - y0;
            double[] p = { -dx, dx, -dy, dy }, q = { x0 - rect[0], rect[2] - x0, y0 - rect[1], rect[3] - y0 };
            boolean miss = false;
            for (int k = 0; k < 4 && !miss; k++) {
                if (p[k] == 0) { if (q[k] < 0) miss = true; continue; }
                double r = q[k] / p[k];
                if (p[k] < 0) { if (r > t1) miss = true; else if (r > t0) t0 = r; }
                else { if (r < t0) miss = true; else if (r < t1) t1 = r; }
            }
            if (miss) { if (cur != null) { out.add(cur.toArray()); cur = null; } continue; }
            if (cur == null) { cur = new DList(); cur.add(x0 + t0 * dx, y0 + t0 * dy); }
            cur.add(x0 + t1 * dx, y0 + t1 * dy);
            if (t1 < 1) { out.add(cur.toArray()); cur = null; }
        }
        if (cur != null) out.add(cur.toArray());
        return out;
    }

    // ---- simplifying (Douglas-Peucker) and rounding ----

    static double[] simplify(double[] l, double tol) {
        int n = l.length / 2;
        if (n <= 2 || tol <= 0) return l;
        boolean[] keep = new boolean[n];
        keep[0] = keep[n - 1] = true;
        dp(l, 0, n - 1, tol * tol, keep);
        DList o = new DList();
        for (int i = 0; i < n; i++) if (keep[i]) o.add(l[2 * i], l[2 * i + 1]);
        return o.toArray();
    }

    /** A closed ring simplified as two halves, so its start point does not decide its shape. */
    static double[] simplifyRing(double[] r, double tol) {
        int n = r.length / 2;
        if (n <= 4 || tol <= 0) return r;
        boolean[] keep = new boolean[n];
        int mid = n / 2;
        keep[0] = keep[mid] = keep[n - 1] = true;
        dp(r, 0, mid, tol * tol, keep);
        dp(r, mid, n - 1, tol * tol, keep);
        DList o = new DList();
        for (int i = 0; i < n; i++) if (keep[i]) o.add(r[2 * i], r[2 * i + 1]);
        return o.toArray();
    }

    private static void dp(double[] l, int a, int b, double tol2, boolean[] keep) {
        // iterative, so a ring of many thousand points cannot overflow the stack
        int[] stack = new int[64]; int sp = 0;
        stack[sp++] = a; stack[sp++] = b;
        while (sp > 0) {
            int e = stack[--sp], s = stack[--sp];
            if (e <= s + 1) continue;
            double ax = l[2 * s], ay = l[2 * s + 1], bx = l[2 * e], by = l[2 * e + 1];
            double best = -1; int bi = -1;
            for (int i = s + 1; i < e; i++) {
                double d = seg2(l[2 * i], l[2 * i + 1], ax, ay, bx, by);
                if (d > best) { best = d; bi = i; }
            }
            if (best > tol2) {
                keep[bi] = true;
                if (sp + 4 > stack.length) stack = java.util.Arrays.copyOf(stack, stack.length * 2);
                stack[sp++] = s; stack[sp++] = bi; stack[sp++] = bi; stack[sp++] = e;
            }
        }
    }

    private static double seg2(double px, double py, double ax, double ay, double bx, double by) {
        double dx = bx - ax, dy = by - ay, len = dx * dx + dy * dy;
        double t = len == 0 ? 0 : Math.max(0, Math.min(1, ((px - ax) * dx + (py - ay) * dy) / len));
        double x = ax + t * dx - px, y = ay + t * dy - py;
        return x * x + y * y;
    }

    /** To whole units, repeated points removed; a ring stays closed. */
    static int[] round(double[] l, boolean ring) {
        int n = l.length / 2;
        int[] o = new int[l.length];
        int k = 0;
        for (int i = 0; i < n; i++) {
            int x = (int) Math.round(l[2 * i]), y = (int) Math.round(l[2 * i + 1]);
            if (k >= 2 && o[k - 2] == x && o[k - 1] == y) continue;
            o[k++] = x; o[k++] = y;
        }
        if (ring) {
            if (k < 8) return null;
            if (o[0] != o[k - 2] || o[1] != o[k - 1]) { if (k + 2 > o.length) o = java.util.Arrays.copyOf(o, k + 2); o[k++] = o[0]; o[k++] = o[1]; }
        } else if (k < 4) return null;
        return java.util.Arrays.copyOf(o, k);
    }

    private static final class DList {
        double[] a = new double[32]; int n;
        void add(double x, double y) { if (n + 2 > a.length) a = java.util.Arrays.copyOf(a, a.length * 2); a[n++] = x; a[n++] = y; }
        double[] toArray() { return java.util.Arrays.copyOf(a, n); }
    }
}
