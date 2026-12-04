package bridge.core.maps.area;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import bridge.core.Json;

/**
 * The OpenStreetMap data of one area, read from Overpass answers ("out geom": every way and relation member with its points). The
 * answer is read one element at a time and kept as plain arrays, so a large answer does not become millions of small objects. The same
 * element from two parts of the area (a road over the border between two requests) is kept once.
 */
public final class Osm {
    /** A point (a place name): lat, lon, tags. */
    public static final class Node {
        public final long id;
        public final double lat, lon;
        public final Map<String, String> tags;
        Node(long id, double lat, double lon, Map<String, String> tags) { this.id = id; this.lat = lat; this.lon = lon; this.tags = tags; }
    }

    /** A way: its points as {lon0, lat0, lon1, lat1, ...}. */
    public static final class Way {
        public final long id;
        public final double[] pts;
        public final Map<String, String> tags;
        Way(long id, double[] pts, Map<String, String> tags) { this.id = id; this.pts = pts; this.tags = tags; }
        public boolean closed() { int n = pts.length; return n >= 8 && pts[0] == pts[n - 2] && pts[1] == pts[n - 1]; }
    }

    /** A multipolygon relation: its outer and inner member ways' points. */
    public static final class Relation {
        public final long id;
        public final List<double[]> outer = new ArrayList<>(), inner = new ArrayList<>();
        public final Map<String, String> tags;
        Relation(long id, Map<String, String> tags) { this.id = id; this.tags = tags; }
    }

    public final Map<Long, Node> nodes = new LinkedHashMap<>();
    public final Map<Long, Way> ways = new LinkedHashMap<>();
    public final Map<Long, Relation> relations = new LinkedHashMap<>();

    /** Adds one Overpass JSON answer. Throws when it is not one (an error page, a cut-off answer, Overpass's own error remark). */
    public void add(String answer) {
        int i = answer.indexOf("\"elements\"");
        if (i < 0) throw new IllegalArgumentException("not an Overpass answer");
        i = answer.indexOf('[', i);
        if (i < 0) throw new IllegalArgumentException("not an Overpass answer");
        int n = answer.length();
        i++;
        boolean closed = false;
        while (i < n) {
            char c = answer.charAt(i);
            if (c == ']') { closed = true; break; }
            if (c == '{') {
                int end = objectEnd(answer, i);
                if (end < 0) throw new IllegalArgumentException("the Overpass answer was cut off");
                element(Json.obj(Json.parse(answer.substring(i, end + 1))));
                i = end + 1;
            } else i++;
        }
        if (!closed) throw new IllegalArgumentException("the Overpass answer was cut off");
        String remark = remark(answer.substring(i));
        if (remark != null && remark.toLowerCase(java.util.Locale.ROOT).contains("error")) throw new IllegalArgumentException("Overpass: " + remark);
    }

    /** Why an answer is no use (not an Overpass answer, cut off, or Overpass's own error), or null when it looks whole. */
    public static String problem(String answer) {
        if (answer == null) return "no answer";
        int i = answer.indexOf("\"elements\"");
        if (i < 0) return "not an Overpass answer";
        int end = answer.lastIndexOf(']');
        if (end < i) return "the Overpass answer was cut off";
        String remark = remark(answer.substring(end));
        if (remark != null && remark.toLowerCase(java.util.Locale.ROOT).contains("error")) return "Overpass: " + remark;
        return null;
    }

    /** Overpass puts a "remark" after the elements when a query ran out of time or memory. */
    static String remark(String answer) {
        int r = answer.lastIndexOf("\"remark\"");
        if (r < 0) return null;
        int q1 = answer.indexOf('"', answer.indexOf(':', r) + 1);
        if (q1 < 0) return null;
        StringBuilder sb = new StringBuilder();
        for (int k = q1 + 1; k < answer.length(); k++) {
            char c = answer.charAt(k);
            if (c == '\\' && k + 1 < answer.length()) { sb.append(answer.charAt(++k)); continue; }
            if (c == '"') break;
            sb.append(c);
        }
        return sb.toString();
    }

    /** The index of the '}' closing the object that starts at i (strings skipped), or -1. */
    static int objectEnd(String s, int i) {
        int depth = 0, n = s.length();
        boolean str = false;
        for (int k = i; k < n; k++) {
            char c = s.charAt(k);
            if (str) {
                if (c == '\\') k++;
                else if (c == '"') str = false;
                continue;
            }
            if (c == '"') str = true;
            else if (c == '{' || c == '[') depth++;
            else if (c == '}' || c == ']') { depth--; if (depth == 0) return c == '}' ? k : -1; }
        }
        return -1;
    }

    private void element(Map<String, Object> e) {
        if (e == null) return;
        String type = Json.str(e, "type");
        Double idd = Json.num(e, "id");
        if (type == null || idd == null) return;
        long id = idd.longValue();
        Map<String, String> tags = tags(Json.obj(e, "tags"));
        switch (type) {
            case "node": {
                if (nodes.containsKey(id)) return;
                Double lat = Json.num(e, "lat"), lon = Json.num(e, "lon");
                if (lat != null && lon != null) nodes.put(id, new Node(id, lat, lon, tags));
                return;
            }
            case "way": {
                if (ways.containsKey(id)) return;
                double[] pts = points(Json.arr(e, "geometry"));
                if (pts != null && pts.length >= 4) ways.put(id, new Way(id, pts, tags));
                return;
            }
            case "relation": {
                if (relations.containsKey(id)) return;
                Relation r = new Relation(id, tags);
                List<Object> members = Json.arr(e, "members");
                if (members != null) for (Object o : members) {
                    Map<String, Object> m = Json.obj(o);
                    if (m == null || !"way".equals(Json.str(m, "type"))) continue;
                    double[] pts = points(Json.arr(m, "geometry"));
                    if (pts == null || pts.length < 4) continue;
                    ("inner".equals(Json.str(m, "role")) ? r.inner : r.outer).add(pts);
                }
                if (!r.outer.isEmpty()) relations.put(id, r);
                return;
            }
            default:
        }
    }

    private static Map<String, String> tags(Map<String, Object> t) {
        if (t == null || t.isEmpty()) return java.util.Collections.emptyMap();
        Map<String, String> out = new HashMap<>();
        for (Map.Entry<String, Object> x : t.entrySet()) if (x.getValue() instanceof String) out.put(x.getKey(), (String) x.getValue());
        return out;
    }

    /** [{lat, lon}, ...] -> {lon, lat, lon, lat ...}; a missing point (null) is skipped. */
    private static double[] points(List<Object> g) {
        if (g == null) return null;
        double[] out = new double[g.size() * 2];
        int k = 0;
        for (Object o : g) {
            Map<String, Object> p = Json.obj(o);
            Double lat = Json.num(p, "lat"), lon = Json.num(p, "lon");
            if (lat == null || lon == null) continue;
            out[k++] = lon; out[k++] = lat;
        }
        return k == out.length ? out : java.util.Arrays.copyOf(out, k);
    }
}
