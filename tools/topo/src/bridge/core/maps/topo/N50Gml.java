package bridge.core.maps.topo;

import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import javax.xml.parsers.SAXParser;
import javax.xml.parsers.SAXParserFactory;

import org.xml.sax.Attributes;
import org.xml.sax.SAXException;
import org.xml.sax.helpers.DefaultHandler;

import bridge.core.maps.area.Feature;
import bridge.core.maps.area.Geo;

/**
 * Kartverket's N50 Kartdata and Turrutebasen in GML (Geonorge's download, per municipality), read as a stream (a file can be 130 MB)
 * into the layers of a topographic map file, the same layers and fields as CompassMaps' topo files (land, contour, water, road, path,
 * trail, building, peak, name). Coordinates come in ETRS89 / UTM (EPSG:25833 normally); lines and rings are simplified by 1 m (N50's
 * points are closer than its accuracy) before they become Web Mercator. © Kartverket, CC BY 4.0.
 */
public final class N50Gml {
    private N50Gml() {}

    public interface Sink { void add(Feature f) throws IOException; }

    static final double SIMPLIFY_M = 1.0;

    /** Names come in pieces (one per line of map text): they are gathered here and written once, at finish(). */
    public static final class Names {
        final Map<String, double[]> at = new LinkedHashMap<>();   // key -> {sumLon, sumLat, n}
        final Map<String, String[]> what = new HashMap<>();       // key -> {name, type}
        public void finish(Sink sink) throws IOException {
            for (Map.Entry<String, double[]> e : at.entrySet()) {
                double[] s = e.getValue(); String[] w = what.get(e.getKey());
                int size = nameSize(w[1]);
                int z = size >= 10 ? 10 : size >= 8 ? 12 : size >= 7 ? 13 : 14;
                sink.add(new Feature("name", Feature.POINT, z, new double[][] { { Geo.mx(s[0] / s[2]), Geo.my(s[1] / s[2]) } })
                    .put("name", w[0]).put("t", w[1]).put("size", size));
            }
            at.clear(); what.clear();
        }
    }

    /** How big a place name is drawn, by the kind of place (N50's navneobjekttype). */
    static int nameSize(String t) {
        if (t == null) return 6;
        switch (t) {
            case "by": return 13;
            case "tettsted": case "bydel": case "tettbebyggelse": return 11;
            case "fjellområde": case "fjord": case "fjellkjede": case "øyISjø": case "halvøyISjø": case "sund": case "havområde": return 10;
            case "fjell": case "øy": case "halvøy": case "dal": case "innsjø": case "vann": case "isbre": case "tind": return 9;
            case "topp": case "ås": case "hei": case "tjern": case "elv": case "nesISjø": case "vikISjø": case "bukt": case "seter": case "skar": case "grend": case "fjellside": return 7;
            default: return 6;
        }
    }

    /** Reads one GML file (any of N50's themes, or Turrutebasen) into sink; names go to names (finish them after the last file). */
    public static void read(InputStream gml, Sink sink, Names names, Set<String> seenIds) throws IOException {
        try {
            SAXParserFactory f = SAXParserFactory.newInstance();
            f.setNamespaceAware(true);
            SAXParser p = f.newSAXParser();
            p.parse(gml, new Handler(sink, names, seenIds));
        } catch (SAXException e) {
            Throwable c = e.getException();
            if (c instanceof IOException) throw (IOException) c;
            throw new IOException("Kartverket's file could not be read: " + e.getMessage());
        } catch (javax.xml.parsers.ParserConfigurationException e) {
            throw new IOException(e.getMessage());
        }
    }

    private static final class Handler extends DefaultHandler {
        final Sink sink; final Names names; final Set<String> seen;
        int depth = 0, featureDepth = -1, zone = 33;
        String type, id;
        final Map<String, String> vals = new HashMap<>();
        final List<double[]> lines = new ArrayList<>();       // LineString / ring coordinates (easting, northing, …)
        final List<Boolean> exterior = new ArrayList<>();      // for rings: true = a polygon's outer ring
        boolean inExterior, inInterior, inPoint;
        double[] point;
        final StringBuilder text = new StringBuilder();
        boolean keepText;

        Handler(Sink sink, Names names, Set<String> seen) { this.sink = sink; this.names = names; this.seen = seen; }

        @Override public void startElement(String uri, String local, String qName, Attributes a) {
            depth++;
            if (featureDepth < 0) {
                if (uri.startsWith("https://skjema.geonorge.no/") || uri.startsWith("http://skjema.geonorge.no/")) {
                    if (depth == 3) { // FeatureCollection > featureMember > app:Type
                        featureDepth = depth; type = local; id = a.getValue("http://www.opengis.net/gml/3.2", "id");
                        vals.clear(); lines.clear(); exterior.clear(); point = null;
                    }
                }
                return;
            }
            String srs = a.getValue("srsName");
            if (srs != null) { int z = Utm.zoneOf(epsg(srs)); if (z > 0) zone = z; }
            switch (local) {
                case "exterior": inExterior = true; break;
                case "interior": inInterior = true; break;
                case "Point": inPoint = true; break;
                default:
            }
            text.setLength(0);
            keepText = true;
        }

        @Override public void characters(char[] ch, int start, int length) { if (keepText) text.append(ch, start, length); }

        @Override public void endElement(String uri, String local, String qName) throws SAXException {
            try {
                if (featureDepth > 0 && depth == featureDepth) { feature(); featureDepth = -1; }
                else if (featureDepth > 0) {
                    switch (local) {
                        case "posList": {
                            double[] c = numbers(text);
                            if (inPoint && c.length >= 2) point = c;
                            else if (c.length >= 4) { lines.add(c); exterior.add(inExterior ? Boolean.TRUE : inInterior ? Boolean.FALSE : null); }
                            break;
                        }
                        case "pos": { double[] c = numbers(text); if (c.length >= 2) point = c; break; }
                        case "exterior": inExterior = false; break;
                        case "interior": inInterior = false; break;
                        case "Point": inPoint = false; break;
                        default: {
                            String t = text.toString().trim();
                            if (!t.isEmpty() && t.length() < 200) vals.put(local, t);
                        }
                    }
                }
            } catch (IOException e) { throw new SAXException(e); }
            keepText = false; text.setLength(0);
            depth--;
        }

        void feature() throws IOException {
            if (id != null && seen != null && !seen.add(id)) return; // the same object in two municipalities' files
            switch (type) {
                case "Høydekurve": case "Forsenkningskurve": case "Hjelpekurve": {
                    Integer h = num(vals.get("høyde"));
                    if (h == null) return;
                    boolean idx = h % 100 == 0;
                    for (double[] l : lines) sink.add(new Feature("contour", Feature.LINE, idx ? 11 : 13, new double[][] { line(l) })
                        .put("ele", h).put("el", String.valueOf(h)).put("idx", idx ? 1 : 0)
                        .put("k", "Forsenkningskurve".equals(type) ? "dep" : "Hjelpekurve".equals(type) ? "aux" : "c"));
                    return;
                }
                case "Skog": area("forest"); return;
                case "Myr": area("marsh"); return;
                case "Innsjø": case "InnsjøRegulert": case "Elv": area("lake"); return;
                case "Havflate": area("sea"); return;
                case "SnøIsbre": area("glacier"); return;
                case "DyrketMark": area("farm"); return;
                case "Tettbebyggelse": area("town"); return;
                case "Steinbrudd": area("quarry"); return;
                case "ElvBekk":
                    for (double[] l : lines) sink.add(new Feature("water", Feature.LINE, 12, new double[][] { line(l) }).put("k", "stream"));
                    return;
                case "Veglenke": {
                    String tv = vals.get("typeVeg");
                    if (tv == null) return;
                    if ("sti".equals(tv) || "traktorveg".equals(tv)) {
                        for (double[] l : lines) sink.add(new Feature("path", Feature.LINE, 12, new double[][] { line(l) }).put("k", tv));
                        return;
                    }
                    String cat = vals.get("vegkategori");
                    boolean main = cat != null && "ERF".contains(cat) && cat.length() == 1;
                    for (double[] l : lines) sink.add(new Feature("road", Feature.LINE, main ? 9 : 11, new double[][] { line(l) }).put("k", tv).put("cat", cat));
                    return;
                }
                case "Bygning": case "Turisthytte": case "Kirke":
                    if (point != null) sink.add(new Feature("building", Feature.POINT, "Bygning".equals(type) ? 14 : 12, new double[][] { pt(point) }).put("k", type));
                    return;
                case "Terrengpunkt": case "TrigonometriskPunkt": {
                    Integer h = num(vals.get("høyde"));
                    if (h != null && point != null) sink.add(new Feature("peak", Feature.POINT, 12, new double[][] { pt(point) }).put("ele", h).put("el", String.valueOf(h)));
                    return;
                }
                case "StedsnavnTekst": {
                    String name = vals.get("fulltekst");
                    if (name == null || lines.isEmpty()) return;
                    String key = vals.getOrDefault("stedsnummer", name) + "/" + vals.getOrDefault("skrivemåtenummer", "1") + "/" + name;
                    double[] ll = Utm.toLonLat(zone, lines.get(0)[0], lines.get(0)[1]);
                    double[] s = names.at.computeIfAbsent(key, k -> new double[3]);
                    s[0] += ll[0]; s[1] += ll[1]; s[2]++;
                    names.what.putIfAbsent(key, new String[] { name, vals.getOrDefault("navneobjekttype", "") });
                    return;
                }
                case "Fotrute":
                    for (double[] l : lines) sink.add(new Feature("trail", Feature.LINE, 9, new double[][] { line(l) })
                        .put("marked", vals.get("merking")).put("name", vals.get("rutenavn")));
                    return;
                default:
            }
        }

        /** The polygons of an area feature: each outer ring with the inner rings after it. */
        void area(String k) throws IOException {
            List<double[]> rings = new ArrayList<>();
            for (int i = 0; i < lines.size(); i++) {
                Boolean ext = exterior.get(i);
                if (ext == null) continue;
                if (ext && !rings.isEmpty()) { emit(k, rings); rings = new ArrayList<>(); }
                if (!ext && rings.isEmpty()) continue; // a hole without its outline
                double[] r = ring(lines.get(i));
                if (r != null) rings.add(r);
                else if (ext) rings = new ArrayList<>(); // an outline simplified away: drop its holes too
            }
            if (!rings.isEmpty()) emit(k, rings);
        }

        void emit(String k, List<double[]> rings) throws IOException {
            sink.add(new Feature("land", Feature.POLYGON, 0, rings.toArray(new double[0][])).put("k", k));
        }

        double[] line(double[] en) { return merc(simplify(en, false)); }

        double[] ring(double[] en) { double[] s = simplify(en, true); return s.length >= 8 ? merc(s) : null; }

        double[] pt(double[] en) { double[] ll = Utm.toLonLat(zone, en[0], en[1]); return new double[] { Geo.mx(ll[0]), Geo.my(ll[1]) }; }

        double[] merc(double[] en) {
            double[] out = new double[en.length];
            for (int i = 0; i + 1 < en.length; i += 2) { double[] ll = Utm.toLonLat(zone, en[i], en[i + 1]); out[i] = Geo.mx(ll[0]); out[i + 1] = Geo.my(ll[1]); }
            return out;
        }
    }

    static int epsg(String srs) {
        int i = srs.lastIndexOf(':');
        if (i < 0) i = srs.lastIndexOf('/');
        try { return Integer.parseInt(srs.substring(i + 1).trim()); } catch (NumberFormatException e) { return 0; }
    }

    static Integer num(String s) {
        if (s == null) return null;
        try { return (int) Math.round(Double.parseDouble(s.trim())); } catch (NumberFormatException e) { return null; }
    }

    /** "x1 y1 x2 y2 …" -> numbers. */
    static double[] numbers(CharSequence t) {
        double[] out = new double[16]; int n = 0, i = 0, len = t.length();
        while (i < len) {
            while (i < len && Character.isWhitespace(t.charAt(i))) i++;
            int s = i;
            while (i < len && !Character.isWhitespace(t.charAt(i))) i++;
            if (i > s) {
                if (n == out.length) out = java.util.Arrays.copyOf(out, n * 2);
                out[n++] = Double.parseDouble(t.subSequence(s, i).toString());
            }
        }
        return java.util.Arrays.copyOf(out, n);
    }

    /** Douglas-Peucker in metres (UTM), keeping the ends (a ring keeps its closing point). */
    static double[] simplify(double[] l, boolean ring) {
        int n = l.length / 2;
        if (n <= 2) return l;
        boolean[] keep = new boolean[n];
        keep[0] = keep[n - 1] = true;
        if (ring) keep[n / 2] = true; // a closed ring has equal ends: keep a far point so it does not collapse
        int[] stack = new int[2 * n]; int sp = 0;
        int mid = ring ? n / 2 : n - 1;
        stack[sp++] = 0; stack[sp++] = mid;
        if (ring) { stack[sp++] = mid; stack[sp++] = n - 1; }
        double tol2 = SIMPLIFY_M * SIMPLIFY_M;
        while (sp > 0) {
            int b = stack[--sp], a = stack[--sp];
            double best = -1; int at = -1;
            for (int k = a + 1; k < b; k++) {
                double d = seg2(l[2 * k], l[2 * k + 1], l[2 * a], l[2 * a + 1], l[2 * b], l[2 * b + 1]);
                if (d > best) { best = d; at = k; }
            }
            if (at >= 0 && best > tol2) { keep[at] = true; stack[sp++] = a; stack[sp++] = at; stack[sp++] = at; stack[sp++] = b; }
        }
        int m = 0; for (boolean k : keep) if (k) m++;
        double[] out = new double[m * 2]; int j = 0;
        for (int k = 0; k < n; k++) if (keep[k]) { out[j++] = l[2 * k]; out[j++] = l[2 * k + 1]; }
        return out;
    }

    private static double seg2(double px, double py, double ax, double ay, double bx, double by) {
        double dx = bx - ax, dy = by - ay, l2 = dx * dx + dy * dy;
        double t = l2 == 0 ? 0 : Math.max(0, Math.min(1, ((px - ax) * dx + (py - ay) * dy) / l2));
        double x = ax + t * dx - px, y = ay + t * dy - py;
        return x * x + y * y;
    }
}
