package bridge.core.maps.topo;

import java.io.IOException;
import java.io.InputStream;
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
import bridge.core.maps.area.Mvt;
import bridge.core.maps.area.Osm;
import bridge.core.maps.area.PmTiles;
import bridge.core.maps.area.Tiler;

/**
 * "Topographic map of an area" (MyCompass's navigation plan, session 104; owner: "import the code from compassmaps into compassbridge,
 * and have it as its own function"): a topographic map of the square around one place, anywhere in the world, made on the phone:
 * OpenStreetMap's outdoor features (forest, marsh, lakes, sea, streams, roads, paths, marked hiking routes, summits, huts, names; from
 * Overpass, like "Map of my area") and contour lines every 20 m traced from Terrain Tiles' heights. Written in the layers of CompassMaps'
 * topo files into the folder's topo/ (never maps/: MyCompass draws it on its Navigate map only).
 */
public final class TopoMap {
    private TopoMap() {}

    public static final int MIN_KM = 2, MAX_KM = 25, DEFAULT_KM = 10, BUILDINGS_MAX_KM = 10;
    public static final int MIN_ZOOM = 10, MAX_ZOOM = 14, INTERVAL = 20;
    public static final String ATTRIBUTION = "© OpenStreetMap contributors · " + Dem.ATTRIBUTION;
    public static final String MADE = "topo-area";

    /** What to make: the centre (rounded to about 1 km, as "Map of my area" sends it), the radius, and whether buildings are drawn. */
    public static final class Spec {
        public final double lat, lon;
        public final int km;
        public final boolean buildings;

        public Spec(double lat, double lon, int km, boolean buildings) {
            this.lat = AreaMap.round(lat); this.lon = AreaMap.round(lon);
            this.km = Math.max(MIN_KM, Math.min(MAX_KM, km));
            this.buildings = buildings && this.km <= BUILDINGS_MAX_KM;
        }

        public double[] box() { return new AreaMap.Spec(lat, lon, km, false).box(); }

        /** "topo-area-6964n-1902e-10km": the same place and size made again replaces it; "topo-" marks it a topo map (MapCatalog). */
        public String id() {
            return String.format(Locale.ROOT, "topo-area-%d%s-%d%s-%dkm", Math.round(Math.abs(lat) * 100), lat < 0 ? "s" : "n", Math.round(Math.abs(lon) * 100), lon < 0 ? "w" : "e", km);
        }
        public String file() { return id() + ".pmtiles"; }
        public String name() { return String.format(Locale.ROOT, "Topographic: %d km around %.2f, %.2f", km, lat, lon); }

        public String toJson() {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("lat", lat); m.put("lon", lon); m.put("km", km); m.put("buildings", buildings);
            return Json.write(m);
        }

        public static Spec fromJson(String s) {
            Map<String, Object> m = Json.obj(Json.tryParse(s));
            Double lat = Json.num(m, "lat"), lon = Json.num(m, "lon"), km = Json.num(m, "km");
            if (lat == null || lon == null || km == null || !AreaMap.validPlace(lat, lon)) return null;
            return new Spec(lat, lon, km.intValue(), Boolean.TRUE.equals(m.get("buildings")));
        }
    }

    private static String bbox(double[] b) { return String.format(Locale.ROOT, "%.5f,%.5f,%.5f,%.5f", b[1], b[0], b[3], b[2]); }

    /** The box in parts small enough for one Overpass request each. */
    public static List<double[]> parts(Spec s) {
        double[] b = s.box();
        double side = s.buildings ? 0.06 : 0.12, sideLon = side / Math.max(0.2, Math.cos(Math.toRadians(s.lat)));
        int nx = Math.max(1, (int) Math.ceil((b[2] - b[0]) / sideLon - 1e-9)), ny = Math.max(1, (int) Math.ceil((b[3] - b[1]) / side - 1e-9));
        List<double[]> out = new ArrayList<>();
        for (int j = 0; j < ny; j++) for (int i = 0; i < nx; i++)
            out.add(new double[] { b[0] + (b[2] - b[0]) * i / nx, b[1] + (b[3] - b[1]) * j / ny, b[0] + (b[2] - b[0]) * (i + 1) / nx, b[1] + (b[3] - b[1]) * (j + 1) / ny });
        return out;
    }

    /** The outdoor ways, summits, huts and place names of one part. */
    public static String waysQuery(double[] part, boolean buildings) {
        String b = "(" + bbox(part) + ")";
        return "[out:json][timeout:180];\n(\n"
            + "  way[highway~\"^(motorway|trunk|primary|secondary|tertiary|motorway_link|trunk_link|primary_link|secondary_link|tertiary_link|residential|unclassified|living_street|road|service|track|path|footway|bridleway|steps|cycleway)$\"]" + b + ";\n"
            + "  way[waterway~\"^(river|canal|stream|ditch|drain|riverbank)$\"]" + b + ";\n"
            + "  way[natural~\"^(water|wood|wetland|glacier|coastline)$\"]" + b + ";\n"
            + "  way[landuse~\"^(forest|farmland|meadow|orchard|residential|commercial|retail|quarry|reservoir|basin)$\"]" + b + ";\n"
            + (buildings ? "  way[building]" + b + ";\n" : "")
            + "  node[natural~\"^(peak|hill|volcano)$\"]" + b + ";\n"
            + "  node[tourism~\"^(alpine_hut|wilderness_hut)$\"]" + b + ";\n"
            + "  node[place~\"^(city|town|village|hamlet|locality|isolated_dwelling|farm)$\"][name]" + b + ";\n"
            + ");\nout geom qt;\n";
    }

    /** The big forests, lakes and marshes of the whole box (whole shapes, asked once). */
    public static String relationsQuery(double[] box) {
        return "[out:json][timeout:180];\n(\n  relation[type=multipolygon][~\"^(natural|landuse|waterway)$\"~\".\"](" + bbox(box) + ");\n);\nout geom qt;\n";
    }

    /** The marked hiking routes crossing the box, their paths only inside it (a long-distance route is not fetched whole). */
    public static String routesQuery(double[] box) {
        String b = bbox(box);
        return "[out:json][timeout:180];\n(\n  relation[route~\"^(hiking|foot)$\"](" + b + ");\n);\nout geom(" + b + ") qt;\n";
    }

    /** Fetches what is not fetched yet: the OpenStreetMap parts, the routes, the multipolygons, then the elevation tiles. */
    public static Osm fetch(Http http, Spec s, AreaMap.Store store, AreaMap.Progress p, long pauseMs) throws IOException {
        List<double[]> parts = parts(s);
        int total = parts.size() + 2 + Dem.tiles(s.box(), Dem.zoomFor(s.box())).length;
        Osm osm = new Osm();
        int done = 0;
        boolean[] asked = { false };
        for (int i = 0; i < parts.size(); i++) { osmPart(http, store, p, pauseMs, osm, "topo-ways-" + i, waysQuery(parts.get(i), s.buildings), asked); p.at("fetch", ++done, total); }
        osmPart(http, store, p, pauseMs, osm, "topo-relations", relationsQuery(s.box()), asked); p.at("fetch", ++done, total);
        osmPart(http, store, p, pauseMs, osm, "topo-routes", routesQuery(s.box()), asked); p.at("fetch", ++done, total);
        int z = Dem.zoomFor(s.box());
        for (int[] t : Dem.tiles(s.box(), z)) {
            demTile(http, store, p, z, t[0], t[1]);
            p.at("fetch", ++done, total);
        }
        return osm;
    }

    private static void osmPart(Http http, AreaMap.Store store, AreaMap.Progress p, long pauseMs, Osm osm, String key, String query, boolean[] asked) throws IOException {
        if (p.stopped()) throw new InterruptedIOException("stopped");
        String text = store.get(key);
        if (text == null) {
            if (asked[0] && pauseMs > 0) { try { Thread.sleep(pauseMs); } catch (InterruptedException e) { throw new InterruptedIOException("stopped"); } }
            asked[0] = true;
            try { text = AreaMap.ask(http, query); }
            catch (AreaMap.TooBig e) { throw new IOException("too much map data here: try a smaller area" + (key.startsWith("topo-ways") ? " or no buildings" : "")); }
            store.put(key, text);
        }
        try { osm.add(text); }
        catch (IllegalArgumentException e) { store.put(key, null); throw new IOException(e.getMessage()); }
    }

    static String demKey(int z, int x, int y) { return "topo-dem-" + z + "-" + x + "-" + y; }

    /** One elevation tile into the store (as base64; "none" when the server has no tile there). */
    private static void demTile(Http http, AreaMap.Store store, AreaMap.Progress p, int z, int x, int y) throws IOException {
        if (p.stopped()) throw new InterruptedIOException("stopped");
        String key = demKey(z, x, y);
        if (store.get(key) != null) return;
        Map<String, String> h = new HashMap<>();
        h.put("User-Agent", AreaMap.USER_AGENT);
        Http.Response r = http.send("GET", String.format(Locale.ROOT, Dem.TERRARIUM, z, x, y), h, null);
        if (r.status == 404 || r.status == 403) { store.put(key, "none"); return; }
        if (!r.ok()) throw new IOException("the elevation server answered HTTP " + r.status);
        byte[] png = r.body;
        Png.rgb(png, new int[2]); // throws when it is not a readable tile
        store.put(key, Base64.getEncoder().encodeToString(png));
    }

    /** The heights from the store (fetch() put them there). */
    public static Dem.Grid heights(Spec s, AreaMap.Store store) throws IOException {
        int z = Dem.zoomFor(s.box());
        return Dem.grid(s.box(), z, (zz, x, y) -> {
            String t = store.get(demKey(zz, x, y));
            return t == null || "none".equals(t) ? null : Base64.getDecoder().decode(t);
        });
    }

    /** Everything drawn: the OpenStreetMap features and the contour lines (every 100 m from zoom 11, the rest from zoom 13). */
    public static List<Feature> features(Osm osm, Dem.Grid heights, Spec s) {
        List<Feature> fs = TopoFeatures.of(osm, s.box(), s.buildings);
        for (Contours.Line l : Contours.trace(heights, INTERVAL, 4)) {
            boolean idx = l.ele % 100 == 0;
            fs.add(new Feature("contour", Feature.LINE, idx ? 11 : 13, new double[][] { l.pts })
                .put("ele", l.ele).put("el", String.valueOf(l.ele)).put("idx", idx ? 1 : 0).put("k", "c"));
        }
        return fs;
    }

    public static final class Made { public long tiles, bytes; public double[] bounds; }

    /** The features -> a PMTiles file on out; scratch keeps the tile data meanwhile (scratchIn reads it back). */
    public static Made build(List<Feature> fs, Spec s, String dataDate, OutputStream out, OutputStream scratch, AreaMap.ScratchReader scratchIn, AreaMap.Progress p) throws IOException {
        double[] box = s.box();
        double[] mbox = { Geo.mx(box[0]), Geo.my(box[3]), Geo.mx(box[2]), Geo.my(box[1]) };
        PmTiles pm = new PmTiles(scratch);
        int zooms = MAX_ZOOM - MIN_ZOOM + 1;
        for (int z = MIN_ZOOM; z <= MAX_ZOOM; z++) {
            if (p.stopped()) throw new InterruptedIOException("stopped");
            int x0 = Geo.tx(box[0], z), x1 = Geo.tx(box[2], z), y0 = Geo.ty(box[3], z), y1 = Geo.ty(box[1], z), w = x1 - x0 + 1;
            Map<Integer, List<Feature>> per = new HashMap<>();
            double n = 1L << z, m = (double) Tiler.BUFFER / Mvt.EXTENT;
            for (Feature f : fs) {
                if (f.minZoom > z) continue;
                int fx0 = Math.max(x0, (int) Math.floor(f.minX * n - m)), fx1 = Math.min(x1, (int) Math.floor(f.maxX * n + m));
                int fy0 = Math.max(y0, (int) Math.floor(f.minY * n - m)), fy1 = Math.min(y1, (int) Math.floor(f.maxY * n + m));
                for (int y = fy0; y <= fy1; y++) for (int x = fx0; x <= fx1; x++) per.computeIfAbsent((y - y0) * w + (x - x0), k -> new ArrayList<>()).add(f);
            }
            List<long[]> order = new ArrayList<>();
            for (int k : per.keySet()) { int x = x0 + k % w, y = y0 + k / w; order.add(new long[] { Geo.tileId(z, x, y), x, y, k }); }
            order.sort((a, b) -> Long.compare(a[0], b[0]));
            double tol = z == MAX_ZOOM ? 1.0 : 4.0;
            for (long[] t : order) {
                if (p.stopped()) throw new InterruptedIOException("stopped");
                Mvt tile = new Mvt();
                for (Feature f : per.get((int) t[3])) {
                    List<int[]> g = Tiler.cut(f, z, (int) t[1], (int) t[2], tol, mbox);
                    if (g != null) tile.add(f.layer, f.type, f.props, g);
                }
                if (!tile.isEmpty()) pm.add(t[0], PmTiles.gzip(tile.encode()));
            }
            p.at("build", z - MIN_ZOOM + 1, zooms);
        }
        scratch.flush();
        PmTiles.Info info = new PmTiles.Info();
        info.minZoom = MIN_ZOOM; info.maxZoom = MAX_ZOOM; info.bounds = box;
        info.centerZoom = s.km <= 5 ? 14 : s.km <= 12 ? 13 : 12;
        info.metadataJson = metadata(s, dataDate);
        p.at("write", 0, 1);
        long[] n = { 0 };
        OutputStream co = new OutputStream() {
            @Override public void write(int b) throws IOException { out.write(b); n[0]++; }
            @Override public void write(byte[] b, int off, int len) throws IOException { out.write(b, off, len); n[0] += len; }
            @Override public void flush() throws IOException { out.flush(); }
        };
        try (InputStream in = scratchIn.open()) { pm.finish(info, co, in); }
        co.flush();
        Made made = new Made();
        made.tiles = pm.tiles(); made.bytes = n[0]; made.bounds = box;
        p.at("write", 1, 1);
        return made;
    }

    static String metadata(Spec s, String dataDate) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("name", s.name());
        m.put("description", "Topographic map made by CompassBridge from OpenStreetMap data (Overpass) and Terrain Tiles' heights on " + dataDate);
        m.put("attribution", ATTRIBUTION);
        m.put("type", "overlay");
        m.put("format", "pbf");
        m.put("generator", "CompassBridge");
        List<Object> layers = new ArrayList<>();
        for (String l : new String[] { "land", "contour", "water", "road", "path", "trail", "building", "peak", "name" }) {
            Map<String, Object> v = new LinkedHashMap<>(); v.put("id", l); v.put("fields", new LinkedHashMap<String, Object>()); layers.add(v);
        }
        m.put("vector_layers", layers);
        m.put("area", Json.parse(s.toJson()));
        return Json.write(m);
    }

    /** The entry for topo/topo.json: a topo map, made here. */
    public static Map<String, Object> shelfEntry(Spec s, Made made, String sha256, String dataDate, String madeAt) {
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
}
