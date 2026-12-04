package bridge.core.maps.topo;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Contour lines from a grid of heights (marching squares): for each height, every grid cell the line passes through gives a short
 * segment between two cell edges; the segments are joined into whole lines (closed around a hilltop, open where they leave the grid).
 * Cells are put into buckets by the heights they span first, so each height looks only at its own cells.
 */
public final class Contours {
    private Contours() {}

    /** One contour line: its height and its points in mercator {x0, y0, x1, y1, ...}. */
    public static final class Line {
        public final int ele;
        public final double[] pts;
        Line(int ele, double[] pts) { this.ele = ele; this.pts = pts; }
    }

    /** The lines every `interval` metres, from `interval` up (none at sea level or below); lines shorter than minPoints are dropped. */
    public static List<Line> trace(Dem.Grid g, int interval, int minPoints) {
        int cw = g.w - 1, ch = g.h - 1;
        // cells by the levels they span
        Map<Integer, IntList> buckets = new HashMap<>();
        for (int j = 0; j < ch; j++) for (int i = 0; i < cw; i++) {
            float a = g.at(i, j), b = g.at(i + 1, j), c = g.at(i + 1, j + 1), d = g.at(i, j + 1);
            if (Float.isNaN(a) || Float.isNaN(b) || Float.isNaN(c) || Float.isNaN(d)) continue;
            float lo = Math.min(Math.min(a, b), Math.min(c, d)), hi = Math.max(Math.max(a, b), Math.max(c, d));
            int l0 = Math.max(1, (int) Math.floor(lo / interval) + 1), l1 = (int) Math.floor(hi / interval);
            for (int l = l0; l <= l1; l++) buckets.computeIfAbsent(l, k -> new IntList()).add(j * cw + i); // lo < level <= hi
        }
        List<Line> out = new ArrayList<>();
        List<Integer> levels = new ArrayList<>(buckets.keySet());
        java.util.Collections.sort(levels);
        for (int l : levels) level(g, l * interval, buckets.get(l), minPoints, out);
        return out;
    }

    // An edge's key: horizontal edge from pixel (i, j) to (i + 1, j) = 2 * (j * w + i); vertical edge (i, j) to (i, j + 1) = that + 1.
    private static long hKey(Dem.Grid g, int i, int j) { return 2L * ((long) j * g.w + i); }
    private static long vKey(Dem.Grid g, int i, int j) { return 2L * ((long) j * g.w + i) + 1; }

    private static void level(Dem.Grid g, float v, IntList cells, int minPoints, List<Line> out) {
        int cw = g.w - 1;
        LongList segA = new LongList(), segB = new LongList();
        for (int n = 0; n < cells.size; n++) {
            int cell = cells.a[n], i = cell % cw, j = cell / cw;
            float a = g.at(i, j), b = g.at(i + 1, j), c = g.at(i + 1, j + 1), d = g.at(i, j + 1);
            int k = (a >= v ? 8 : 0) | (b >= v ? 4 : 0) | (c >= v ? 2 : 0) | (d >= v ? 1 : 0);
            long top = hKey(g, i, j), right = vKey(g, i + 1, j), bottom = hKey(g, i, j + 1), left = vKey(g, i, j);
            switch (k) {
                case 0: case 15: break;
                case 1: case 14: segA.add(left); segB.add(bottom); break;
                case 2: case 13: segA.add(bottom); segB.add(right); break;
                case 3: case 12: segA.add(left); segB.add(right); break;
                case 4: case 11: segA.add(top); segB.add(right); break;
                case 6: case 9: segA.add(top); segB.add(bottom); break;
                case 7: case 8: segA.add(left); segB.add(top); break;
                case 5: case 10: {
                    // a saddle: the cell's middle decides which corners the line keeps together
                    boolean midHigh = (a + b + c + d) / 4 >= v;
                    boolean ac = k == 10; // a and c high
                    if (ac == midHigh) { segA.add(left); segB.add(bottom); segA.add(top); segB.add(right); }
                    else { segA.add(left); segB.add(top); segA.add(bottom); segB.add(right); }
                    break;
                }
                default:
            }
        }
        int n = segA.size;
        if (n == 0) return;
        // each edge is shared by at most two segments: find the other one at each end
        Map<Long, Integer> first = new HashMap<>(n * 2);
        int[] nextA = new int[n], nextB = new int[n];
        java.util.Arrays.fill(nextA, -1); java.util.Arrays.fill(nextB, -1);
        for (int s = 0; s < n; s++) {
            link(first, segA.a[s], s, segA, segB, nextA, nextB);
            link(first, segB.a[s], s, segA, segB, nextA, nextB);
        }
        boolean[] used = new boolean[n];
        // open lines first (from an end with no neighbour), then the closed loops
        for (int pass = 0; pass < 2; pass++) for (int s = 0; s < n; s++) {
            if (used[s]) continue;
            boolean openA = nextA[s] < 0, openB = nextB[s] < 0;
            if (pass == 0 && !openA && !openB) continue;
            LongList keys = new LongList();
            int cur = s; long from;
            // start at the open end (pass 0), or anywhere on a loop
            if (pass == 0 && !openA) { keys.add(segB.a[s]); from = segB.a[s]; }
            else { keys.add(segA.a[s]); from = segA.a[s]; }
            while (cur >= 0 && !used[cur]) {
                used[cur] = true;
                long to = segA.a[cur] == from ? segB.a[cur] : segA.a[cur];
                keys.add(to);
                int nx = segA.a[cur] == to ? nextA[cur] : nextB[cur];
                from = to; cur = nx;
            }
            if (keys.size < minPoints) continue;
            double[] pts = new double[keys.size * 2];
            for (int q = 0; q < keys.size; q++) point(g, keys.a[q], v, pts, q * 2);
            out.add(new Line(Math.round(v), pts));
        }
    }

    private static void link(Map<Long, Integer> first, long key, int s, LongList segA, LongList segB, int[] nextA, int[] nextB) {
        Integer o = first.get(key);
        if (o == null) { first.put(key, s); return; }
        if (segA.a[s] == key) nextA[s] = o; else nextB[s] = o;
        if (segA.a[o] == key) nextA[o] = s; else nextB[o] = s;
    }

    /** Where the line crosses an edge (between its two pixels, by height) -> mercator. */
    private static void point(Dem.Grid g, long key, float v, double[] out, int at) {
        long cell = key >> 1;
        int i = (int) (cell % g.w), j = (int) (cell / g.w);
        boolean vertical = (key & 1) == 1;
        float h1 = g.at(i, j), h2 = vertical ? g.at(i, j + 1) : g.at(i + 1, j);
        double t = h2 == h1 ? 0.5 : Math.max(0, Math.min(1, (v - h1) / (h2 - h1)));
        out[at] = g.mx(vertical ? i : i + t);
        out[at + 1] = g.my(vertical ? j + t : j);
    }

    static final class IntList {
        int[] a = new int[64]; int size;
        void add(int v) { if (size == a.length) a = java.util.Arrays.copyOf(a, size * 2); a[size++] = v; }
    }

    static final class LongList {
        long[] a = new long[64]; int size;
        void add(long v) { if (size == a.length) a = java.util.Arrays.copyOf(a, size * 2); a[size++] = v; }
    }
}
