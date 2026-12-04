package bridge.core.maps.area;

import java.io.ByteArrayOutputStream;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * One vector tile (Mapbox Vector Tile 2.1, the format inside PMTiles map files): layers of features with integer coordinates in a
 * 4096 square, each feature's properties as indexes into its layer's keys and values. Polygons: the outer ring clockwise on screen
 * (positive area with y down), holes the other way, as the format asks.
 */
public final class Mvt {
    public static final int EXTENT = 4096;

    private final Map<String, LayerB> layers = new LinkedHashMap<>();

    public boolean isEmpty() { return layers.isEmpty(); }

    /**
     * Adds a feature. geom: for a point one {x, y}; for a line one array of points; for a polygon its rings (outer first, then holes),
     * each closed (first point repeated last). Coordinates are integers in tile units.
     */
    public void add(String layer, int type, Map<String, Object> props, List<int[]> geom) {
        int[] g = geometry(type, geom);
        if (g == null) return;
        LayerB l = layers.computeIfAbsent(layer, LayerB::new);
        l.add(type, props, g);
    }

    public byte[] encode() {
        Pb tile = new Pb();
        for (LayerB l : layers.values()) tile.bytes(3, l.encode());
        return tile.toByteArray();
    }

    // ---- geometry commands ----

    static int zig(int v) { return (v << 1) ^ (v >> 31); }

    private static int cmd(int id, int count) { return (id & 7) | (count << 3); }

    static int[] geometry(int type, List<int[]> parts) {
        IntList out = new IntList();
        int[] cur = { 0, 0 };
        if (type == Feature.POINT) {
            int[] p = parts.get(0);
            out.add(cmd(1, 1)); out.add(zig(p[0] - cur[0])); out.add(zig(p[1] - cur[1]));
            return out.toArray();
        }
        if (type == Feature.LINE) {
            for (int[] p : parts) {
                int n = p.length / 2;
                if (n < 2) continue;
                out.add(cmd(1, 1)); move(out, cur, p, 0);
                out.add(cmd(2, n - 1));
                for (int i = 1; i < n; i++) move(out, cur, p, i);
            }
            return out.size() == 0 ? null : out.toArray();
        }
        // polygon: each ring closed; the outer ring needs positive area (y down), holes negative
        boolean any = false;
        for (int r = 0; r < parts.size(); r++) {
            int[] ring = parts.get(r);
            int n = ring.length / 2 - 1; // without the repeated first point
            if (n < 3) { if (r == 0) return null; continue; }
            long a = area2(ring);
            if (a == 0) { if (r == 0) return null; continue; }
            boolean outer = r == 0;
            if ((outer && a < 0) || (!outer && a > 0)) ring = reverse(ring);
            out.add(cmd(1, 1)); move(out, cur, ring, 0);
            out.add(cmd(2, n - 1));
            for (int i = 1; i < n; i++) move(out, cur, ring, i);
            out.add(cmd(7, 1));
            any = true;
        }
        return any ? out.toArray() : null;
    }

    private static void move(IntList out, int[] cur, int[] p, int i) {
        int x = p[2 * i], y = p[2 * i + 1];
        out.add(zig(x - cur[0])); out.add(zig(y - cur[1]));
        cur[0] = x; cur[1] = y;
    }

    /** Twice the area of a closed ring (shoelace, as the format computes it: positive = clockwise on screen). */
    static long area2(int[] r) {
        long s = 0;
        int n = r.length / 2;
        for (int i = 0; i + 1 < n; i++) s += (long) r[2 * i] * r[2 * i + 3] - (long) r[2 * i + 2] * r[2 * i + 1];
        return s;
    }

    static int[] reverse(int[] r) {
        int[] o = new int[r.length];
        int n = r.length / 2;
        for (int i = 0; i < n; i++) { o[2 * i] = r[2 * (n - 1 - i)]; o[2 * i + 1] = r[2 * (n - 1 - i) + 1]; }
        return o;
    }

    // ---- a layer being built ----

    private static final class LayerB {
        final String name;
        final List<String> keys = new ArrayList<>();
        final Map<String, Integer> keyIx = new HashMap<>();
        final List<Object> values = new ArrayList<>();
        final Map<Object, Integer> valIx = new HashMap<>();
        final List<byte[]> features = new ArrayList<>();

        LayerB(String name) { this.name = name; }

        void add(int type, Map<String, Object> props, int[] geom) {
            IntList tags = new IntList();
            for (Map.Entry<String, Object> e : props.entrySet()) {
                Object v = e.getValue();
                if (v == null) continue;
                if (v instanceof Integer) v = ((Integer) v).longValue();
                Integer k = keyIx.get(e.getKey());
                if (k == null) { k = keys.size(); keys.add(e.getKey()); keyIx.put(e.getKey(), k); }
                Object vk = v instanceof String ? "s" + v : v instanceof Long ? "i" + v : v instanceof Boolean ? "b" + v : "d" + v;
                Integer vi = valIx.get(vk);
                if (vi == null) { vi = values.size(); values.add(v); valIx.put(vk, vi); }
                tags.add(k); tags.add(vi);
            }
            Pb f = new Pb();
            if (tags.size() > 0) f.packed(2, tags.toArray());
            f.varint(3, type);
            f.packed(4, geom);
            features.add(f.toByteArray());
        }

        byte[] encode() {
            Pb l = new Pb();
            l.varint(15, 2);
            l.string(1, name);
            for (byte[] f : features) l.bytes(2, f);
            for (String k : keys) l.string(3, k);
            for (Object v : values) {
                Pb vb = new Pb();
                if (v instanceof String) vb.string(1, (String) v);
                else if (v instanceof Long) { long x = (Long) v; if (x >= 0) vb.varint(5, x); else vb.varint(6, (x << 1) ^ (x >> 63)); }
                else if (v instanceof Boolean) vb.varint(7, (Boolean) v ? 1 : 0);
                else vb.double64(3, ((Number) v).doubleValue());
                l.bytes(4, vb.toByteArray());
            }
            l.varint(5, EXTENT);
            return l.toByteArray();
        }
    }

    // ---- protobuf writing ----

    static final class Pb {
        private final ByteArrayOutputStream b = new ByteArrayOutputStream();

        void raw(long v) { while ((v & ~0x7FL) != 0) { b.write((int) ((v & 0x7F) | 0x80)); v >>>= 7; } b.write((int) v); }
        void key(int field, int wire) { raw(((long) field << 3) | wire); }
        void varint(int field, long v) { key(field, 0); raw(v); }
        void bytes(int field, byte[] d) { key(field, 2); raw(d.length); b.write(d, 0, d.length); }
        void string(int field, String s) { bytes(field, s.getBytes(java.nio.charset.StandardCharsets.UTF_8)); }
        void double64(int field, double d) { key(field, 1); long x = Double.doubleToLongBits(d); for (int i = 0; i < 8; i++) b.write((int) (x >>> (8 * i)) & 0xFF); }
        void packed(int field, int[] vs) {
            Pb inner = new Pb();
            for (int v : vs) inner.raw(v & 0xFFFFFFFFL);
            bytes(field, inner.toByteArray());
        }
        byte[] toByteArray() { return b.toByteArray(); }
    }

    static final class IntList {
        int[] a = new int[16]; int n;
        void add(int v) { if (n == a.length) a = java.util.Arrays.copyOf(a, n * 2); a[n++] = v; }
        int size() { return n; }
        int[] toArray() { return java.util.Arrays.copyOf(a, n); }
    }
}
