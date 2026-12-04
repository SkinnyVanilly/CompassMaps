package bridge.core.maps.topo;

import java.io.File;
import java.io.IOException;
import java.io.InterruptedIOException;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import bridge.core.Http;
import bridge.core.Json;
import bridge.core.maps.MapCatalog;
import bridge.core.maps.area.AreaMap;
import bridge.core.maps.area.Feature;
import bridge.core.maps.area.Geo;

/**
 * Contour lines of a big area (MyCompass session 106, owner: "Yes, build option 1"): only the contour lines, every 20 m, of the square
 * around a place, up to MAX_KM out (a "Topographic map of my area" stops at 25 km: it also asks Overpass for the outdoor data). MyCompass
 * draws a topo file over its base map on Navigate, so with a country's street map (CompassMaps: forest, water, paths, summits) under it,
 * this makes a topographic map of a whole region from data the phone already has, plus the heights.
 *
 * The heights are Terrain Tiles' (the same as TopoMap's, about 25 m a pixel where the place is). The area is made one block at a time
 * (BLOCK_TILES × BLOCK_TILES elevation tiles), each block's heights with a ring of one tile around it, so the smoothing and the contour
 * lines on both sides of a seam are the same and the lines, clipped to the block, meet exactly. The lines go into a BigTiler (a spill
 * file in the cache), which writes the map file with little memory. An elevation tile is deleted from the cache once no later block
 * needs it.
 */
public final class ContourMap {
    private ContourMap() {}

    public static final int MIN_KM = 10, MAX_KM = 100, DEFAULT_KM = 50;
    public static final int MIN_ZOOM = 10, MAX_ZOOM = 14, INTERVAL = 20;
    /** A block: 8 × 8 elevation tiles (with its ring 10 × 10: 2560 pixels a side, Dem.MAX_SIDE). */
    static final int BLOCK_SHIFT = 3, BLOCK_TILES = 1 << BLOCK_SHIFT;
    public static final String ATTRIBUTION = Dem.ATTRIBUTION;
    public static final String MADE = "topo-contours";

    public static final class Spec {
        public final double lat, lon;
        public final int km;

        public Spec(double lat, double lon, int km) {
            this.lat = AreaMap.round(lat); this.lon = AreaMap.round(lon);
            this.km = Math.max(MIN_KM, Math.min(MAX_KM, km));
        }

        /** {west, south, east, north}: km out each way (its own: AreaMap.Spec stops at 25 km). */
        public double[] box() {
            double dLat = km / 111.32, dLon = km / (111.32 * Math.max(0.05, Math.cos(Math.toRadians(lat))));
            return new double[] { r5(Math.max(-180, lon - dLon)), r5(Math.max(-Geo.MAX_LAT, lat - dLat)), r5(Math.min(180, lon + dLon)), r5(Math.min(Geo.MAX_LAT, lat + dLat)) };
        }
        private static double r5(double v) { return Math.round(v * 1e5) / 1e5; }

        /** "topo-contours-6964n-1902e-100km": the same place and size made again replaces it; "topo-" marks it a topo map (MapCatalog). */
        public String id() {
            return String.format(Locale.ROOT, "topo-contours-%d%s-%d%s-%dkm", Math.round(Math.abs(lat) * 100), lat < 0 ? "s" : "n", Math.round(Math.abs(lon) * 100), lon < 0 ? "w" : "e", km);
        }
        public String file() { return id() + ".pmtiles"; }
        public String name() { return String.format(Locale.ROOT, "Contour lines: %d km around %.2f, %.2f", km, lat, lon); }

        public String toJson() {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("lat", lat); m.put("lon", lon); m.put("km", km);
            return Json.write(m);
        }

        public static Spec fromJson(String s) {
            Map<String, Object> m = Json.obj(Json.tryParse(s));
            Double lat = Json.num(m, "lat"), lon = Json.num(m, "lon"), km = Json.num(m, "km");
            if (lat == null || lon == null || km == null || !AreaMap.validPlace(lat, lon)) return null;
            return new Spec(lat, lon, km.intValue());
        }
    }

    /**
     * The elevation tiles' zoom: the nearest to 25 m a pixel where the place is (about 25-35 m: Terrain Tiles' own heights are mostly
     * about 30 m), 10-12. Rounded, not up as Dem.zoomFor (a small map): a finer zoom is four times the download for a big area.
     */
    public static int demZoom(double[] box) {
        double lat = (box[1] + box[3]) / 2;
        int z = (int) Math.round(Math.log(156543.03 * Math.cos(Math.toRadians(lat)) / 25.0) / Math.log(2));
        return Math.max(10, Math.min(12, z));
    }

    /** The blocks of box ({bx, by} at zoom demZoom - BLOCK_SHIFT), row by row. */
    public static List<int[]> blocks(double[] box, int zd) {
        int zb = zd - BLOCK_SHIFT, x0 = Geo.tx(box[0], zb), x1 = Geo.tx(box[2], zb), y0 = Geo.ty(box[3], zb), y1 = Geo.ty(box[1], zb);
        List<int[]> out = new ArrayList<>();
        for (int y = y0; y <= y1; y++) for (int x = x0; x <= x1; x++) out.add(new int[] { x, y });
        return out;
    }

    /** The elevation tiles the area takes: its own and a ring of one around them (inside the world): {x0, y0, x1, y1}. */
    static int[] tileRange(double[] box, int zd) {
        int n = 1 << zd;
        return new int[] { Math.max(0, Geo.tx(box[0], zd) - 1), Math.max(0, Geo.ty(box[3], zd) - 1), Math.min(n - 1, Geo.tx(box[2], zd) + 1), Math.min(n - 1, Geo.ty(box[1], zd) + 1) };
    }
    static boolean inside(int[] r, int x, int y) { return x >= r[0] && y >= r[1] && x <= r[2] && y <= r[3]; }

    /** How many elevation tiles the whole area takes (each fetched once), for what the bridge says before it starts. */
    public static int tileCount(double[] box) {
        int[] r = tileRange(box, demZoom(box));
        return (r[2] - r[0] + 1) * (r[3] - r[1] + 1);
    }

    static String demKey(int z, int x, int y) { return "dem-" + z + "-" + x + "-" + y; }

    /** One elevation tile into the store, unless it is there ("none" when the server has none there). */
    static void fetchTile(Http http, AreaMap.Store store, int z, int x, int y) throws IOException {
        String key = demKey(z, x, y);
        if (store.get(key) != null) return;
        Map<String, String> h = new HashMap<>();
        h.put("User-Agent", AreaMap.USER_AGENT);
        Http.Response r = http.send("GET", String.format(Locale.ROOT, Dem.TERRARIUM, z, x, y), h, null);
        if (r.status == 404 || r.status == 403) { store.put(key, "none"); return; }
        if (!r.ok()) throw new IOException("the elevation server answered HTTP " + r.status);
        Png.rgb(r.body, new int[2]); // throws when it is not a readable tile
        store.put(key, Base64.getEncoder().encodeToString(r.body));
    }

    /**
     * The contour lines of one block, clipped to the block (and to box), as map features: the heights of the block's tiles and a ring of
     * one tile around them (from src), smoothed and traced like TopoMap's (every 100 m from data zoom 10, the rest from 12).
     */
    public static List<Feature> blockLines(int bx, int by, int zd, double[] box, Dem.Tiles src) throws IOException {
        int[] r = tileRange(box, zd);
        int tx0 = bx * BLOCK_TILES - 1, ty0 = by * BLOCK_TILES - 1, tx1 = (bx + 1) * BLOCK_TILES, ty1 = (by + 1) * BLOCK_TILES;
        Dem.Tiles ringed = (z, x, y) -> inside(r, x, y) ? src.get(z, x, y) : null;
        Dem.Grid g = Dem.grid(zd, tx0, ty0, tx1, ty1, ringed);
        // the block in mercator, inside the area's box
        double nb = 1L << (zd - BLOCK_SHIFT);
        double cx0 = Math.max(bx / nb, Geo.mx(box[0])), cx1 = Math.min((bx + 1) / nb, Geo.mx(box[2]));
        double cy0 = Math.max(by / nb, Geo.my(box[3])), cy1 = Math.min((by + 1) / nb, Geo.my(box[1]));
        List<Feature> out = new ArrayList<>();
        if (cx0 >= cx1 || cy0 >= cy1) return out;
        for (Contours.Line l : Contours.trace(g, INTERVAL, 4)) {
            boolean idx = l.ele % 100 == 0;
            for (double[] part : clip(l.pts, cx0, cy0, cx1, cy1)) {
                // MyCompass draws a map zoom from the data one below (512-pixel tiles): the 100 m lines from map zoom 11, the rest from 13
                out.add(new Feature("contour", Feature.LINE, idx ? 10 : 12, new double[][] { part })
                    .put("ele", l.ele).put("el", String.valueOf(l.ele)).put("idx", idx ? 1 : 0).put("k", "c"));
            }
        }
        return out;
    }

    /** A line {x0, y0, x1, y1, …} clipped to a rectangle: the pieces inside it (each at least two points). */
    static List<double[]> clip(double[] p, double x0, double y0, double x1, double y1) {
        List<double[]> out = new ArrayList<>();
        DoubleBuf cur = new DoubleBuf();
        for (int i = 0; i + 3 < p.length; i += 2) {
            double ax = p[i], ay = p[i + 1], bx = p[i + 2], by = p[i + 3];
            // Liang-Barsky: the part of segment a-b inside the rectangle, as t0..t1
            double t0 = 0, t1 = 1, dx = bx - ax, dy = by - ay;
            double[] pp = { -dx, dx, -dy, dy }, qq = { ax - x0, x1 - ax, ay - y0, y1 - ay };
            boolean in = true;
            for (int k = 0; k < 4 && in; k++) {
                if (pp[k] == 0) { if (qq[k] < 0) in = false; continue; }
                double t = qq[k] / pp[k];
                if (pp[k] < 0) { if (t > t1) in = false; else if (t > t0) t0 = t; }
                else { if (t < t0) in = false; else if (t < t1) t1 = t; }
            }
            if (!in || t0 >= t1) { if (cur.size >= 4) out.add(cur.toArray()); cur = new DoubleBuf(); continue; }
            double sx = ax + t0 * dx, sy = ay + t0 * dy, ex = ax + t1 * dx, ey = ay + t1 * dy;
            if (cur.size == 0 || t0 > 0) { if (cur.size >= 4) out.add(cur.toArray()); cur = new DoubleBuf(); cur.add(sx); cur.add(sy); }
            cur.add(ex); cur.add(ey);
            if (t1 < 1) { if (cur.size >= 4) out.add(cur.toArray()); cur = new DoubleBuf(); }
        }
        if (cur.size >= 4) out.add(cur.toArray());
        return out;
    }

    /**
     * Makes the map: block by block, the elevation tiles fetched (into store; each deleted once no later block needs it), the lines
     * traced into a BigTiler (spill file), then the map file written on out. Progress: "contours" (blocks done of all), then BigTiler's
     * "build" and "write".
     */
    public static BigTiler.Made build(Http http, Spec s, AreaMap.Store store, File spill, String dataDate, OutputStream out, OutputStream scratch,
                                      AreaMap.ScratchReader scratchIn, AreaMap.Progress p) throws IOException {
        return build(http, s.box(), null, metadata(s, dataDate), store, spill, out, scratch, scratchIn, p);
    }

    /**
     * The contour lines of a whole country (CompassMaps makes them once on GitHub; MyCompass session 109, owner: "just have topomaps for
     * whole countries"): box is the country's, and only the blocks and elevation tiles that its outline (widened, so a tile's ring is in:
     * Region) has are fetched and traced, so a box full of neighbouring countries costs nothing. region null: the whole box.
     */
    public static BigTiler.Made build(Http http, double[] box, bridge.core.maps.street.Region region, String metadata, AreaMap.Store store, File spill,
                                      OutputStream out, OutputStream scratch, AreaMap.ScratchReader scratchIn, AreaMap.Progress p) throws IOException {
        int zd = demZoom(box);
        int[] r = tileRange(box, zd);
        List<int[]> blocks = blocks(box, zd);
        if (region != null) blocks.removeIf(b -> !region.has(zd - BLOCK_SHIFT, b[0], b[1]));
        java.util.function.BiPredicate<Integer, Integer> wanted = (x, y) -> inside(r, x, y) && (region == null || region.has(zd, x, y));
        Dem.Tiles src = (z, x, y) -> {
            String t = store.get(demKey(z, x, y));
            return t == null || "none".equals(t) ? null : Base64.getDecoder().decode(t);
        };
        try (BigTiler t = new BigTiler(spill)) {
            int done = 0, row = blocks.isEmpty() ? 0 : blocks.get(0)[1];
            for (int[] b : blocks) {
                if (p.stopped()) throw new InterruptedIOException("stopped");
                if (b[1] != row) { // a new row of blocks: the tiles above its ring are not needed again
                    for (int[] q : blocks) if (q[1] == row) for (int y = q[1] * BLOCK_TILES - 1; y < (q[1] + 1) * BLOCK_TILES - 1; y++)
                        for (int x = q[0] * BLOCK_TILES - 1; x <= (q[0] + 1) * BLOCK_TILES; x++) if (inside(r, x, y)) store.put(demKey(zd, x, y), null);
                    row = b[1];
                }
                for (int y = b[1] * BLOCK_TILES - 1; y <= (b[1] + 1) * BLOCK_TILES; y++)
                    for (int x = b[0] * BLOCK_TILES - 1; x <= (b[0] + 1) * BLOCK_TILES; x++) {
                        if (!wanted.test(x, y)) continue;
                        if (p.stopped()) throw new InterruptedIOException("stopped");
                        fetchTile(http, store, zd, x, y);
                    }
                for (Feature f : blockLines(b[0], b[1], zd, box, src)) t.add(f);
                p.at("contours", ++done, blocks.size());
            }
            if (t.features() == 0) throw new IOException("no contour lines here (sea, or flat land under " + INTERVAL + " m)");
            return t.build(box, MIN_ZOOM, MAX_ZOOM, 12, metadata, out, scratch, scratchIn, p);
        }
    }

    static String metadata(Spec s, String dataDate) { return metadata(s.name(), "area", Json.parse(s.toJson()), dataDate); }

    /** The map file's metadata: its name, and what it covers under key (a place's square: "area"; a country: "country"). */
    public static String metadata(String name, String key, Object what, String dataDate) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("name", name);
        m.put("description", "Contour lines every " + INTERVAL + " m made by CompassBridge from Terrain Tiles' heights on " + dataDate
            + "; drawn over the base map (a street map of the country gives the forest, water and paths)");
        m.put("attribution", ATTRIBUTION);
        m.put("type", "overlay");
        m.put("format", "pbf");
        m.put("generator", "CompassBridge");
        List<Object> layers = new ArrayList<>();
        Map<String, Object> v = new LinkedHashMap<>(); v.put("id", "contour"); v.put("fields", new LinkedHashMap<String, Object>()); layers.add(v);
        m.put("vector_layers", layers);
        m.put(key, what);
        return Json.write(m);
    }

    /** The entry for topo/topo.json. */
    public static Map<String, Object> shelfEntry(Spec s, BigTiler.Made made, String sha256, String dataDate, String madeAt) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", s.id()); m.put("name", s.name()); m.put("file", s.file()); m.put("maxzoom", MAX_ZOOM);
        List<Object> b = new ArrayList<>(); for (double d : made.bounds) b.add(d); m.put("bounds", b);
        m.put("bytes", made.bytes); m.put("sha256", sha256); m.put("dataDate", dataDate);
        m.put("kind", MapCatalog.TOPO); m.put("attribution", ATTRIBUTION);
        m.put("downloaded", madeAt);
        m.put("made", MADE);
        m.put("area", Json.parse(s.toJson()));
        return m;
    }

    static final class DoubleBuf {
        double[] a = new double[64]; int size;
        void add(double v) { if (size == a.length) a = java.util.Arrays.copyOf(a, size * 2); a[size++] = v; }
        double[] toArray() { return java.util.Arrays.copyOf(a, size); }
    }
}
