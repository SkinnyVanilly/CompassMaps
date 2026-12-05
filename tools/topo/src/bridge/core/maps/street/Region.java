package bridge.core.maps.street;

import java.util.ArrayList;
import java.util.BitSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import bridge.core.Json;
import bridge.core.maps.area.Geo;

/**
 * Which tiles a street map of a country takes: the country's outline (Natural Earth, public domain, the same file CompassMaps cut its
 * countries with) drawn on a grid of zoom-12 tiles and widened by a margin (5 km, so paths and coast near the border stay); a tile of a
 * higher zoom is taken when its zoom-12 tile is, one of a lower zoom when any of its zoom-12 tiles is. The whole world: every tile.
 */
public final class Region {
    public static final String COUNTRIES_URL = "https://raw.githubusercontent.com/nvkelso/natural-earth-vector/v5.1.2/geojson/ne_50m_admin_0_countries.geojson";
    public static final int MASK_ZOOM = 12;

    public final String id, name;
    /** {west, south, east, north}. */
    public final double[] bounds;
    private final int x0, y0, w, h;
    private final BitSet mask; // null: the whole box

    private Region(String id, String name, double[] bounds, int x0, int y0, int w, int h, BitSet mask) {
        this.id = id; this.name = name; this.bounds = bounds; this.x0 = x0; this.y0 = y0; this.w = w; this.h = h; this.mask = mask;
    }

    public static Region world() {
        int n = 1 << MASK_ZOOM;
        return new Region("world", "World backdrop", new double[] { -180, -85.05, 180, 85.05 }, 0, 0, n, n, null);
    }

    /** One country of the list. */
    public static final class Country {
        public final String code, name;
        /** The two-letter code (ISO_A2_EH, which has Norway's and France's where ISO_A2 says -99), or null; the place names use it. */
        public final String iso2;
        final List<List<double[]>> polygons; // each: outer ring first, then holes; rings {lon, lat, …}
        Country(String code, String name, List<List<double[]>> polygons) { this(code, name, null, polygons); }
        Country(String code, String name, String iso2, List<List<double[]>> polygons) {
            this.code = code; this.name = name; this.iso2 = iso2 != null && iso2.matches("[A-Z]{2}") ? iso2 : null; this.polygons = polygons;
        }
        /** {west, south, east, north} of its outline (cheap: a first test before Region.of). */
        public double[] box() {
            double w = 180, s = 90, e = -180, n = -90;
            for (List<double[]> poly : polygons) { double[] r = poly.get(0); for (int i = 0; i + 1 < r.length; i += 2) { w = Math.min(w, r[i]); e = Math.max(e, r[i]); s = Math.min(s, r[i + 1]); n = Math.max(n, r[i + 1]); } }
            return new double[] { w, s, e, n };
        }
    }

    /** The countries (with a two-letter code) whose outline comes within the box: whose place names an area needs. */
    public static List<Country> countriesIn(List<Country> all, double w, double s, double e, double n) {
        List<Country> out = new ArrayList<>();
        for (Country c : all) {
            if (c.iso2 == null) continue;
            double[] b = c.box();
            if (b[0] > e || b[2] < w || b[1] > n || b[3] < s) continue;
            if (of(c, 0).touches(w, s, e, n)) out.add(c);
        }
        return out;
    }

    /** How far off an outline a place still counts as that country's (km): Natural Earth's 1:50m outlines leave out small islands. */
    public static final double NEAR_KM = 25;

    /**
     * The country whose outline holds the point (0.13.0, the one map card: "Where?" gives a place, the card names its country), or else
     * the country whose outline comes nearest within NEAR_KM (0.13.1: 1:50m outlines leave out islands such as Tromsøya, so Tromsø,
     * 69.66, 18.97, was "in no country's outline (at sea?)"; Norway's coast there is 2.5 km off), or null (at sea, or far from every
     * outline). Outer rings count, holes do not; when outlines overlap the first wins.
     */
    public static Country countryAt(List<Country> all, double lat, double lon) {
        for (Country c : all) {
            double[] b = c.box();
            if (lon < b[0] || lon > b[2] || lat < b[1] || lat > b[3]) continue;
            for (List<double[]> poly : c.polygons) {
                if (poly.isEmpty() || !inRing(poly.get(0), lon, lat)) continue;
                boolean hole = false;
                for (int i = 1; i < poly.size() && !hole; i++) hole = inRing(poly.get(i), lon, lat);
                if (!hole) return c;
            }
        }
        Country best = null;
        double bestKm = NEAR_KM, k = Math.cos(Math.toRadians(lat)), padLat = NEAR_KM / 111.2, padLon = padLat / Math.max(0.01, k);
        for (Country c : all) {
            double[] b = c.box();
            if (lon < b[0] - padLon || lon > b[2] + padLon || lat < b[1] - padLat || lat > b[3] + padLat) continue;
            for (List<double[]> poly : c.polygons) for (double[] r : poly) {
                double d = ringKm(r, lon, lat, k);
                if (d <= bestKm) { bestKm = d; best = c; }
            }
        }
        return best;
    }

    /** The shortest distance (km) from the point to a ring's edges, on a flat map at the point's latitude (k = cos(lat); fine for 25 km). */
    static double ringKm(double[] r, double x, double y, double k) {
        double best = Double.MAX_VALUE;
        int n = r.length / 2;
        for (int i = 0, j = n - 1; i < n; j = i++) {
            double ax = (r[2 * j] - x) * k, ay = r[2 * j + 1] - y, bx = (r[2 * i] - x) * k, by = r[2 * i + 1] - y, dx = bx - ax, dy = by - ay;
            double len = dx * dx + dy * dy, t = len == 0 ? 0 : Math.max(0, Math.min(1, -(ax * dx + ay * dy) / len));
            best = Math.min(best, Math.hypot(ax + t * dx, ay + t * dy));
        }
        return best * 111.2;
    }

    /** Ray casting on a ring {lon, lat, …}. */
    static boolean inRing(double[] r, double x, double y) {
        boolean in = false;
        int n = r.length / 2;
        for (int i = 0, j = n - 1; i < n; j = i++) {
            double xi = r[2 * i], yi = r[2 * i + 1], xj = r[2 * j], yj = r[2 * j + 1];
            if ((yi > y) != (yj > y) && x < (xj - xi) * (y - yi) / (yj - yi) + xi) in = !in;
        }
        return in;
    }

    /** The countries in Natural Earth's file, by name (the parts of one ADM0_A3 together). */
    public static List<Country> countries(String geojson) {
        Map<String, Object> root = Json.obj(Json.tryParse(geojson));
        List<Object> fs = Json.arr(root, "features");
        java.util.LinkedHashMap<String, Country> by = new java.util.LinkedHashMap<>();
        if (fs != null) for (Object o : fs) {
            Map<String, Object> f = Json.obj(o), p = Json.obj(f, "properties"), g = Json.obj(f, "geometry");
            String code = Json.str(p, "ADM0_A3"), name = Json.str(p, "NAME_EN") != null ? Json.str(p, "NAME_EN") : Json.str(p, "NAME");
            if (code == null || name == null || g == null || code.equals("ATA")) continue; // Antarctica: far over any limit, nobody hikes there with this
            String iso2 = Json.str(p, "ISO_A2_EH") != null && !"-99".equals(Json.str(p, "ISO_A2_EH")) ? Json.str(p, "ISO_A2_EH") : Json.str(p, "ISO_A2");
            Country c = by.computeIfAbsent(code, k -> new Country(k, name, iso2, new ArrayList<>()));
            String type = Json.str(g, "type");
            List<Object> coords = Json.arr(g, "coordinates");
            if (coords == null) continue;
            if ("Polygon".equals(type)) c.polygons.add(rings(coords));
            else if ("MultiPolygon".equals(type)) for (Object poly : coords) c.polygons.add(rings(Json.arr(poly)));
        }
        List<Country> out = new ArrayList<>(by.values());
        out.removeIf(c -> c.polygons.isEmpty());
        out.sort((a, b) -> a.name.compareToIgnoreCase(b.name));
        return out;
    }

    /**
     * One outline as a country: a GeoJSON Feature (or a FeatureCollection, every feature's geometry together) with a Polygon or
     * MultiPolygon, such as CompassMaps' make-region.py writes for a country or a state (already widened). Null when it holds none.
     */
    public static Country outline(String code, String name, String geojson) {
        Map<String, Object> root = Json.obj(Json.tryParse(geojson));
        if (root == null) return null;
        List<Object> fs = Json.arr(root, "features");
        if (fs == null) { fs = new ArrayList<>(); fs.add(root); }
        Country c = new Country(code, name, new ArrayList<>());
        for (Object o : fs) {
            Map<String, Object> f = Json.obj(o), g = f == null ? null : Json.obj(f, "geometry");
            if (g == null) continue;
            List<Object> coords = Json.arr(g, "coordinates");
            if (coords == null) continue;
            String type = Json.str(g, "type");
            if ("Polygon".equals(type)) c.polygons.add(rings(coords));
            else if ("MultiPolygon".equals(type)) for (Object poly : coords) c.polygons.add(rings(Json.arr(poly)));
        }
        return c.polygons.isEmpty() ? null : c;
    }

    private static List<double[]> rings(List<Object> poly) {
        List<double[]> out = new ArrayList<>();
        if (poly == null) return out;
        for (Object r : poly) {
            List<Object> pts = Json.arr(r);
            if (pts == null) continue;
            double[] ring = new double[pts.size() * 2]; int k = 0;
            for (Object pt : pts) { List<Object> xy = Json.arr(pt); if (xy == null || xy.size() < 2) continue; ring[k++] = Json.num(xy.get(0)); ring[k++] = Json.num(xy.get(1)); }
            out.add(k == ring.length ? ring : java.util.Arrays.copyOf(ring, k));
        }
        return out;
    }

    /** The country's outline, widened by marginKm, as zoom-12 tiles. */
    public static Region of(Country c, double marginKm) {
        double w = 180, s = 90, e = -180, n = -90;
        for (List<double[]> poly : c.polygons) { double[] r = poly.get(0); for (int i = 0; i + 1 < r.length; i += 2) { w = Math.min(w, r[i]); e = Math.max(e, r[i]); s = Math.min(s, r[i + 1]); n = Math.max(n, r[i + 1]); } }
        double latMid = Math.max(-80, Math.min(80, (s + n) / 2));
        double dLat = marginKm / 111.0, dLon = marginKm / (111.0 * Math.cos(Math.toRadians(latMid)));
        w = Math.max(-180, w - dLon); e = Math.min(180, e + dLon); s = Math.max(-85, s - dLat); n = Math.min(85, n + dLat);
        int z = MASK_ZOOM, x0 = Geo.tx(w, z), x1 = Geo.tx(e, z), y0 = Geo.ty(n, z), y1 = Geo.ty(s, z), gw = x1 - x0 + 1, gh = y1 - y0 + 1;
        BitSet m = new BitSet(gw * gh);
        double tiles = 1 << z;
        for (List<double[]> poly : c.polygons) fill(poly, m, x0, y0, gw, gh, tiles);
        // the margin: every tile within marginKm of a filled one (measured at the country's middle latitude)
        double tileKm = 40075.0 * Math.cos(Math.toRadians(latMid)) / tiles;
        int r = (int) Math.ceil(marginKm / Math.max(0.5, tileKm));
        BitSet grown = (BitSet) m.clone();
        for (int i = m.nextSetBit(0); i >= 0; i = m.nextSetBit(i + 1)) {
            int x = i % gw, y = i / gw;
            for (int dy = -r; dy <= r; dy++) for (int dx = -r; dx <= r; dx++) {
                int xx = x + dx, yy = y + dy;
                if (xx >= 0 && yy >= 0 && xx < gw && yy < gh) grown.set(yy * gw + xx);
            }
        }
        double[] bounds = { round(w), round(s), round(e), round(n) };
        return new Region(c.code.toLowerCase(Locale.ROOT), c.name, bounds, x0, y0, gw, gh, grown);
    }

    private static double round(double v) { return Math.round(v * 1e4) / 1e4; }

    /** Scanline fill of one polygon (outer ring minus holes, even-odd) on the grid, plus every tile its outline passes through. */
    private static void fill(List<double[]> poly, BitSet m, int x0, int y0, int gw, int gh, double tiles) {
        for (int y = 0; y < gh; y++) {
            double py = (y0 + y + 0.5) / tiles;
            List<Double> xs = new ArrayList<>();
            for (double[] r : poly) for (int i = 0; i + 3 < r.length; i += 2) {
                double ay = Geo.my(r[i + 1]), by = Geo.my(r[i + 3]);
                if ((ay <= py) == (by <= py)) continue;
                double ax = Geo.mx(r[i]), bx = Geo.mx(r[i + 2]);
                xs.add(ax + (py - ay) / (by - ay) * (bx - ax));
            }
            java.util.Collections.sort(xs);
            for (int k = 0; k + 1 < xs.size(); k += 2) {
                int a = (int) Math.floor(xs.get(k) * tiles) - x0, b = (int) Math.floor(xs.get(k + 1) * tiles) - x0;
                for (int x = Math.max(0, a); x <= Math.min(gw - 1, b); x++) m.set(y * gw + x);
            }
        }
        for (double[] r : poly) for (int i = 0; i + 1 < r.length; i += 2) {
            int x = (int) Math.floor(Geo.mx(r[i]) * tiles) - x0, y = (int) Math.floor(Geo.my(r[i + 1]) * tiles) - y0;
            if (x >= 0 && y >= 0 && x < gw && y < gh) m.set(y * gw + x);
        }
    }

    /** Is tile z/x/y in the region? */
    public boolean has(int z, int x, int y) {
        if (z >= MASK_ZOOM) { int s = z - MASK_ZOOM; return at(x >> s, y >> s); }
        int s = MASK_ZOOM - z, ax = x << s, ay = y << s, n = 1 << s;
        // any of its zoom-12 tiles
        int gx0 = Math.max(ax, x0), gx1 = Math.min(ax + n - 1, x0 + w - 1), gy0 = Math.max(ay, y0), gy1 = Math.min(ay + n - 1, y0 + h - 1);
        if (gx0 > gx1 || gy0 > gy1) return false;
        if (mask == null) return true;
        for (int yy = gy0; yy <= gy1; yy++) {
            int from = (yy - y0) * w + (gx0 - x0), to = (yy - y0) * w + (gx1 - x0);
            int hit = mask.nextSetBit(from);
            if (hit >= 0 && hit <= to) return true;
        }
        return false;
    }

    /** Does the region have any of its zoom-12 tiles in this box (degrees)? For the route data's 5° squares (RouteData). */
    public boolean touches(double west, double south, double east, double north) {
        int z = MASK_ZOOM, ax = Geo.tx(west, z), bx = Geo.tx(Math.min(179.999999, east) - 1e-9, z), ay = Geo.ty(Math.min(85.05, north), z), by = Geo.ty(Math.max(-85.05, south) + 1e-9, z);
        int gx0 = Math.max(ax, x0), gx1 = Math.min(bx, x0 + w - 1), gy0 = Math.max(ay, y0), gy1 = Math.min(by, y0 + h - 1);
        if (gx0 > gx1 || gy0 > gy1) return false;
        if (mask == null) return true;
        for (int yy = gy0; yy <= gy1; yy++) {
            int from = (yy - y0) * w + (gx0 - x0), to = (yy - y0) * w + (gx1 - x0);
            int hit = mask.nextSetBit(from);
            if (hit >= 0 && hit <= to) return true;
        }
        return false;
    }

    private boolean at(int gx, int gy) {
        if (gx < x0 || gy < y0 || gx >= x0 + w || gy >= y0 + h) return false;
        return mask == null || mask.get((gy - y0) * w + (gx - x0));
    }

    /** The tiles of the region at zoom z, as tile ids (rising). */
    public long[] tileIds(int z) {
        int x0z, x1z, y0z, y1z;
        if (z >= MASK_ZOOM) { int s = z - MASK_ZOOM; x0z = x0 << s; y0z = y0 << s; x1z = ((x0 + w) << s) - 1; y1z = ((y0 + h) << s) - 1; }
        else { int s = MASK_ZOOM - z; x0z = x0 >> s; y0z = y0 >> s; x1z = (x0 + w - 1) >> s; y1z = (y0 + h - 1) >> s; }
        long[] ids = new long[1024]; int n = 0;
        for (int y = y0z; y <= y1z; y++) for (int x = x0z; x <= x1z; x++) {
            if (!has(z, x, y)) continue;
            if (n == ids.length) ids = java.util.Arrays.copyOf(ids, n * 2);
            ids[n++] = Geo.tileId(z, x, y);
        }
        ids = java.util.Arrays.copyOf(ids, n);
        java.util.Arrays.sort(ids);
        return ids;
    }
}
