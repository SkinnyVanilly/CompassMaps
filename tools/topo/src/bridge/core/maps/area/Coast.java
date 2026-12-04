package bridge.core.maps.area;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * The sea of an area from OpenStreetMap's coastline. OpenStreetMap has no sea polygons: the sea is whatever lies on the right of the
 * coastline ways (they run with the land on their left). Inside the area's box (x = lon, y = lat, y up): the coastline is joined into
 * chains and turned round (sea on the left), cut at the box, and each piece leaving the box is followed counter-clockwise along the
 * box's edge to the next piece entering it, until the ring closes. Islands wholly inside the box become holes in the sea; a box with
 * islands but no coastline crossing it is sea around them. A box with no coastline at all is taken as land.
 */
public final class Coast {
    private Coast() {}

    /** The sea polygons (each {outer, holes...}, lon/lat) of box {west, south, east, north}. */
    public static List<List<double[]>> sea(List<double[]> coastWays, double[] box) {
        List<double[]> chains = chains(coastWays);
        List<double[]> islands = new ArrayList<>(), lakesOfSea = new ArrayList<>();
        List<double[]> pieces = new ArrayList<>();
        for (double[] c0 : chains) {
            double[] c = Rings.reverse(c0); // sea on the left
            if (Rings.closed(c) && allInside(c, box)) {
                // turned round: an island runs clockwise now; a ring running counter-clockwise holds sea (rare)
                if (Rings.area2(c) < 0) islands.add(c); else lakesOfSea.add(c);
                continue;
            }
            pieces.addAll(clip(Rings.closed(c) ? rotateOutside(c, box) : c, box));
        }
        List<double[]> seaRings = new ArrayList<>(lakesOfSea);
        if (!pieces.isEmpty()) seaRings.addAll(walk(pieces, box));
        else if (!islands.isEmpty()) seaRings.add(boxRing(box));
        List<double[]> holes = new ArrayList<>();
        for (double[] i : islands) holes.add(Rings.reverse(i)); // holes listed counter-clockwise; the tiles set the winding
        return Rings.polygons(seaRings, holes);
    }

    static double[] boxRing(double[] b) { return new double[] { b[0], b[1], b[2], b[1], b[2], b[3], b[0], b[3], b[0], b[1] }; }

    private static boolean allInside(double[] c, double[] b) {
        for (int i = 0; i + 1 < c.length; i += 2) if (c[i] < b[0] || c[i] > b[2] || c[i + 1] < b[1] || c[i + 1] > b[3]) return false;
        return true;
    }

    private static boolean in(double x, double y, double[] b) { return x > b[0] && x < b[2] && y > b[1] && y < b[3]; }

    /** A closed ring that crosses the box, started at a point outside it (so its pieces come out whole). */
    private static double[] rotateOutside(double[] r, double[] b) {
        int n = r.length / 2 - 1; // without the repeated last point
        int k = -1;
        for (int i = 0; i < n; i++) if (!in(r[2 * i], r[2 * i + 1], b)) { k = i; break; }
        if (k <= 0) return r;
        double[] o = new double[r.length];
        for (int i = 0; i < n; i++) { int j = (i + k) % n; o[2 * i] = r[2 * j]; o[2 * i + 1] = r[2 * j + 1]; }
        o[2 * n] = o[0]; o[2 * n + 1] = o[1];
        return o;
    }

    /** Coastline ways joined end to start into chains (a chain may close into a ring). */
    static List<double[]> chains(List<double[]> ways) {
        Map<String, Integer> byStart = new HashMap<>();
        List<double[]> ws = new ArrayList<>();
        for (double[] w : ways) if (w.length >= 4) ws.add(w);
        for (int i = 0; i < ws.size(); i++) byStart.putIfAbsent(key(ws.get(i)[0], ws.get(i)[1]), i);
        boolean[] used = new boolean[ws.size()];
        boolean[] hasPrev = new boolean[ws.size()];
        for (int i = 0; i < ws.size(); i++) {
            double[] w = ws.get(i);
            Integer nx = byStart.get(key(w[w.length - 2], w[w.length - 1]));
            if (nx != null && nx != i) hasPrev[nx] = true;
        }
        List<double[]> out = new ArrayList<>();
        // chains with a start first, then what is left (rings)
        for (int pass = 0; pass < 2; pass++) {
            for (int s = 0; s < ws.size(); s++) {
                if (used[s] || (pass == 0 && hasPrev[s])) continue;
                used[s] = true;
                List<double[]> parts = new ArrayList<>();
                parts.add(ws.get(s));
                double[] cur = ws.get(s);
                int guard = ws.size();
                while (guard-- > 0) {
                    Integer nx = byStart.get(key(cur[cur.length - 2], cur[cur.length - 1]));
                    if (nx == null || used[nx]) break;
                    used[nx] = true;
                    cur = ws.get(nx);
                    parts.add(cur);
                }
                out.add(concat(parts));
            }
        }
        return out;
    }

    private static String key(double x, double y) { return Double.doubleToLongBits(x) + ":" + Double.doubleToLongBits(y); }

    private static double[] concat(List<double[]> parts) {
        int n = 2;
        for (double[] p : parts) n += p.length - 2;
        double[] o = new double[n];
        o[0] = parts.get(0)[0]; o[1] = parts.get(0)[1];
        int k = 2;
        for (double[] p : parts) { System.arraycopy(p, 2, o, k, p.length - 2); k += p.length - 2; }
        return o;
    }

    /**
     * The stretches of a line inside the box, each starting and ending on the box's edge. An end that stops inside the box (the
     * coastline's data missing there) is moved straight out to the nearest edge.
     */
    static List<double[]> clip(double[] c, double[] b) {
        List<double[]> out = new ArrayList<>();
        List<Double> cur = null;
        int n = c.length / 2;
        for (int i = 0; i + 1 < n; i++) {
            double x0 = c[2 * i], y0 = c[2 * i + 1], x1 = c[2 * i + 2], y1 = c[2 * i + 3];
            double[] t = liangBarsky(x0, y0, x1, y1, b);
            if (t == null) { if (cur != null) { out.add(finish(cur, b)); cur = null; } continue; }
            double ax = x0 + t[0] * (x1 - x0), ay = y0 + t[0] * (y1 - y0), bx = x0 + t[1] * (x1 - x0), by = y0 + t[1] * (y1 - y0);
            if (cur == null) { cur = new ArrayList<>(); cur.add(ax); cur.add(ay); }
            cur.add(bx); cur.add(by);
            if (t[1] < 1) { out.add(finish(cur, b)); cur = null; }
        }
        if (cur != null) out.add(finish(cur, b));
        return out;
    }

    private static double[] finish(List<Double> l, double[] b) {
        double[] a = new double[l.size()];
        for (int i = 0; i < a.length; i++) a[i] = l.get(i);
        if (a.length < 4) return a;
        snap(a, 0, b); snap(a, a.length - 2, b);
        return a;
    }

    /** Moves point i onto the nearest edge when it is inside the box. */
    private static void snap(double[] a, int i, double[] b) {
        double x = a[i], y = a[i + 1];
        if (!in(x, y, b)) return;
        double dw = x - b[0], de = b[2] - x, ds = y - b[1], dn = b[3] - y, m = Math.min(Math.min(dw, de), Math.min(ds, dn));
        if (m == dw) a[i] = b[0]; else if (m == de) a[i] = b[2]; else if (m == ds) a[i + 1] = b[1]; else a[i + 1] = b[3];
    }

    /** The part of the segment inside the box as {t0, t1}, or null. */
    private static double[] liangBarsky(double x0, double y0, double x1, double y1, double[] b) {
        double t0 = 0, t1 = 1, dx = x1 - x0, dy = y1 - y0;
        double[] p = { -dx, dx, -dy, dy }, q = { x0 - b[0], b[2] - x0, y0 - b[1], b[3] - y0 };
        for (int k = 0; k < 4; k++) {
            if (p[k] == 0) { if (q[k] < 0) return null; continue; }
            double r = q[k] / p[k];
            if (p[k] < 0) { if (r > t1) return null; if (r > t0) t0 = r; }
            else { if (r < t0) return null; if (r < t1) t1 = r; }
        }
        if (t0 == t1 && (t0 == 0 || t0 == 1)) return null; // touches at one end only
        return new double[] { t0, t1 };
    }

    /** Where a point on the box's edge lies going counter-clockwise from the south-west corner: 0-1 south, 1-2 east, 2-3 north, 3-4 west. */
    static double perim(double x, double y, double[] b) {
        double w = b[2] - b[0], h = b[3] - b[1], eps = 1e-12 * Math.max(1, Math.max(Math.abs(w), Math.abs(h)));
        if (Math.abs(y - b[1]) <= eps && x < b[2]) return (x - b[0]) / w;
        if (Math.abs(x - b[2]) <= eps && y < b[3]) return 1 + (y - b[1]) / h;
        if (Math.abs(y - b[3]) <= eps && x > b[0]) return 2 + (b[2] - x) / w;
        if (Math.abs(x - b[0]) <= eps) return 3 + (b[3] - y) / h;
        // not exactly on an edge (rounding): the nearest edge
        double dw = Math.abs(x - b[0]), de = Math.abs(b[2] - x), ds = Math.abs(y - b[1]), dn = Math.abs(b[3] - y), m = Math.min(Math.min(dw, de), Math.min(ds, dn));
        if (m == ds) return Math.max(0, Math.min(1, (x - b[0]) / w));
        if (m == de) return 1 + Math.max(0, Math.min(1, (y - b[1]) / h));
        if (m == dn) return 2 + Math.max(0, Math.min(1, (b[2] - x) / w));
        return 3 + Math.max(0, Math.min(1, (b[3] - y) / h)) % 4;
    }

    /** Pieces (sea on their left) closed into rings along the box's edge, counter-clockwise. */
    static List<double[]> walk(List<double[]> pieces, double[] b) {
        List<double[]> ps = new ArrayList<>();
        for (double[] p : pieces) if (p.length >= 4) ps.add(p);
        int n = ps.size();
        double[] entry = new double[n], exit = new double[n];
        for (int i = 0; i < n; i++) {
            double[] p = ps.get(i);
            entry[i] = perim(p[0], p[1], b);
            exit[i] = perim(p[p.length - 2], p[p.length - 1], b);
        }
        double[][] corner = { { b[2], b[1] }, { b[2], b[3] }, { b[0], b[3] }, { b[0], b[1] } }; // at 1, 2, 3, 4(=0)
        boolean[] used = new boolean[n];
        List<double[]> rings = new ArrayList<>();
        for (int s = 0; s < n; s++) {
            if (used[s]) continue;
            List<Double> ring = new ArrayList<>();
            int cur = s, guard = n + 1;
            while (guard-- > 0) {
                used[cur] = true;
                double[] p = ps.get(cur);
                for (double v : p) ring.add(v);
                // the next entry counter-clockwise from this exit
                double from = exit[cur];
                int best = -1; double bestD = Double.MAX_VALUE;
                for (int j = 0; j < n; j++) {
                    double d = entry[j] - from;
                    if (d < 0) d += 4;
                    if (d < bestD) { bestD = d; best = j; }
                }
                if (best < 0) break;
                // the box's corners passed on the way, in order (corner k sits at perimeter k + 1)
                List<double[]> passed = new ArrayList<>();
                for (int k = 0; k < 4; k++) {
                    double d = (k + 1) - from;
                    while (d <= 0) d += 4;
                    while (d > 4) d -= 4;
                    if (d < bestD) passed.add(new double[] { d, k });
                }
                passed.sort((u, v) -> Double.compare(u[0], v[0]));
                for (double[] c : passed) { ring.add(corner[(int) c[1]][0]); ring.add(corner[(int) c[1]][1]); }
                if (used[best]) break; // back at the start (or a piece already in a ring: stop)
                cur = best;
            }
            if (ring.size() >= 6) {
                double[] r = new double[ring.size() + 2];
                for (int i = 0; i < ring.size(); i++) r[i] = ring.get(i);
                r[ring.size()] = r[0]; r[ring.size() + 1] = r[1];
                rings.add(r);
            }
        }
        return rings;
    }
}
