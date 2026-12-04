package bridge.core.maps.area;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** Polygon helpers on {x0, y0, x1, y1, ...} arrays (lon/lat or mercator; closed rings repeat the first point at the end). */
public final class Rings {
    private Rings() {}

    /** Twice the signed area (shoelace; positive = counter-clockwise with y up). */
    public static double area2(double[] r) {
        double s = 0;
        int n = r.length / 2;
        for (int i = 0; i < n; i++) {
            int j = (i + 1) % n;
            s += r[2 * i] * r[2 * j + 1] - r[2 * j] * r[2 * i + 1];
        }
        return s;
    }

    public static double[] reverse(double[] r) {
        double[] o = new double[r.length];
        int n = r.length / 2;
        for (int i = 0; i < n; i++) { o[2 * i] = r[2 * (n - 1 - i)]; o[2 * i + 1] = r[2 * (n - 1 - i) + 1]; }
        return o;
    }

    public static boolean closed(double[] r) { int n = r.length; return n >= 8 && r[0] == r[n - 2] && r[1] == r[n - 1]; }

    /** Even-odd test: is (x, y) inside ring r? */
    public static boolean inside(double[] r, double x, double y) {
        boolean in = false;
        int n = r.length / 2;
        for (int i = 0, j = n - 1; i < n; j = i++) {
            double xi = r[2 * i], yi = r[2 * i + 1], xj = r[2 * j], yj = r[2 * j + 1];
            if ((yi > y) != (yj > y) && x < (xj - xi) * (y - yi) / (yj - yi) + xi) in = !in;
        }
        return in;
    }

    private static String key(double x, double y) { return Double.doubleToLongBits(x) + ":" + Double.doubleToLongBits(y); }

    /**
     * Joins way pieces that share end points into closed rings (a multipolygon's members); pieces may run either way. Pieces that do
     * not close into a ring (members missing from the answer) are left out.
     */
    public static List<double[]> join(List<double[]> parts) {
        List<double[]> out = new ArrayList<>(), open = new ArrayList<>();
        for (double[] p : parts) { if (p.length < 4) continue; if (closed(p)) out.add(p); else open.add(p); }
        Map<String, List<Integer>> byEnd = new HashMap<>();
        for (int i = 0; i < open.size(); i++) {
            double[] p = open.get(i);
            byEnd.computeIfAbsent(key(p[0], p[1]), k -> new ArrayList<>()).add(i);
            byEnd.computeIfAbsent(key(p[p.length - 2], p[p.length - 1]), k -> new ArrayList<>()).add(i);
        }
        boolean[] used = new boolean[open.size()];
        for (int s = 0; s < open.size(); s++) {
            if (used[s]) continue;
            used[s] = true;
            double[] first = open.get(s);
            Growing g = new Growing(first);
            int guard = open.size() + 1;
            while (!g.closed() && guard-- > 0) {
                List<Integer> cand = byEnd.get(key(g.endX(), g.endY()));
                int next = -1;
                if (cand != null) for (int c : cand) if (!used[c]) { next = c; break; }
                if (next < 0) break;
                used[next] = true;
                double[] q = open.get(next);
                if (q[0] == g.endX() && q[1] == g.endY()) g.append(q); else g.append(reverse(q));
            }
            if (g.closed()) out.add(g.toArray());
        }
        return out;
    }

    private static final class Growing {
        double[] a; int n;
        Growing(double[] first) { a = first.clone(); n = first.length; }
        double endX() { return a[n - 2]; }
        double endY() { return a[n - 1]; }
        boolean closed() { return n >= 8 && a[0] == a[n - 2] && a[1] == a[n - 1]; }
        void append(double[] q) {
            if (n + q.length > a.length) a = java.util.Arrays.copyOf(a, Math.max(a.length * 2, n + q.length));
            System.arraycopy(q, 2, a, n, q.length - 2); // the shared point once
            n += q.length - 2;
        }
        double[] toArray() { return java.util.Arrays.copyOf(a, n); }
    }

    /** Outer and inner rings -> polygons, each {outer, holes...}; an inner ring goes to the smallest outer ring holding it. */
    public static List<List<double[]>> polygons(List<double[]> outers, List<double[]> inners) {
        List<List<double[]>> out = new ArrayList<>();
        List<double[]> os = new ArrayList<>(outers);
        os.sort((p, q) -> Double.compare(Math.abs(area2(p)), Math.abs(area2(q))));
        for (double[] o : os) { List<double[]> poly = new ArrayList<>(); poly.add(o); out.add(poly); }
        for (double[] in : inners) {
            for (List<double[]> poly : out) {
                if (inside(poly.get(0), in[0], in[1])) { poly.add(in); break; }
            }
        }
        return out;
    }

    /**
     * A point well inside a polygon's outer ring, for its name: on the horizontal line through the middle of its box, the middle of
     * the widest stretch inside the ring.
     */
    public static double[] labelPoint(double[] r) {
        double minY = Double.MAX_VALUE, maxY = -Double.MAX_VALUE;
        for (int i = 1; i < r.length; i += 2) { minY = Math.min(minY, r[i]); maxY = Math.max(maxY, r[i]); }
        double y = (minY + maxY) / 2;
        List<Double> xs = new ArrayList<>();
        int n = r.length / 2;
        for (int i = 0, j = n - 1; i < n; j = i++) {
            double xi = r[2 * i], yi = r[2 * i + 1], xj = r[2 * j], yj = r[2 * j + 1];
            if ((yi > y) != (yj > y)) xs.add((xj - xi) * (y - yi) / (yj - yi) + xi);
        }
        if (xs.size() < 2) return new double[] { r[0], r[1] };
        xs.sort(null);
        double best = -1, bx = xs.get(0);
        for (int i = 0; i + 1 < xs.size(); i += 2) { double w = xs.get(i + 1) - xs.get(i); if (w > best) { best = w; bx = (xs.get(i) + xs.get(i + 1)) / 2; } }
        return new double[] { bx, y };
    }
}
