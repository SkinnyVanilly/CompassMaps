package bridge.core.maps.area;

import java.io.IOException;
import java.io.InputStream;
import java.io.InterruptedIOException;
import java.io.OutputStream;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import bridge.core.Http;
import bridge.core.Json;

/**
 * "Download my area" (MyCompass's plan, step 7): a map file of the area around one place, made on the phone from OpenStreetMap data
 * (fetched from an Overpass server: only the area's box is sent, its centre rounded to about 1 km), in the same form as CompassMaps'
 * country files (PMTiles, vector tiles, zoom 8-14), so MyCompass draws it like any other map in the folder's maps/. For places no
 * country file covers, or a small file instead of a whole country. Map data © OpenStreetMap contributors (ODbL).
 */
public final class AreaMap {
    private AreaMap() {}

    public static final int MIN_KM = 1, MAX_KM = 25, DEFAULT_KM = 5, BUILDINGS_MAX_KM = 10;
    public static final int MIN_ZOOM = 8, MAX_ZOOM = 14;
    public static final String ATTRIBUTION = "© OpenStreetMap contributors";
    /**
     * Overpass servers, tried in turn, both listed on the OpenStreetMap wiki for public use: the main one (FOSSGIS, Germany), then
     * Private.coffee's (a non-profit, Austria). Not maps.mail.ru (the owner, session 80: not a Russian service).
     */
    public static final String[] SERVERS = {
        "https://overpass-api.de/api/interpreter",
        "https://overpass.private.coffee/api/interpreter",
    };
    public static final String USER_AGENT = "CompassBridge/0.7 (offline area map for MyCompass; https://github.com/SkinnyVanilly/CompassBridge)";

    /** What to make: the centre (rounded to 2 decimals, about 1 km), the radius, and whether buildings are drawn. */
    public static final class Spec {
        public final double lat, lon;
        public final int km;
        public final boolean buildings;

        public Spec(double lat, double lon, int km, boolean buildings) {
            this.lat = round(lat); this.lon = round(lon);
            this.km = Math.max(MIN_KM, Math.min(MAX_KM, km));
            this.buildings = buildings && this.km <= BUILDINGS_MAX_KM;
        }

        /** {west, south, east, north}: a square of 2 x radius around the centre. */
        public double[] box() {
            double dLat = km / 111.32, dLon = km / (111.32 * Math.max(0.05, Math.cos(Math.toRadians(lat))));
            return new double[] { r5(Math.max(-180, lon - dLon)), r5(Math.max(-Geo.MAX_LAT, lat - dLat)), r5(Math.min(180, lon + dLon)), r5(Math.min(Geo.MAX_LAT, lat + dLat)) };
        }

        /** "area-5991n-1075e-5km": the same place and size gives the same map (made again, it replaces the old one). */
        public String id() {
            return String.format(Locale.ROOT, "area-%d%s-%d%s-%dkm", Math.round(Math.abs(lat) * 100), lat < 0 ? "s" : "n", Math.round(Math.abs(lon) * 100), lon < 0 ? "w" : "e", km);
        }

        public String file() { return id() + ".pmtiles"; }

        public String name() { return String.format(Locale.ROOT, "My area: %d km around %.2f, %.2f", km, lat, lon); }

        public String toJson() {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("lat", lat); m.put("lon", lon); m.put("km", km); m.put("buildings", buildings);
            return Json.write(m);
        }

        public static Spec fromJson(String s) {
            Map<String, Object> m = Json.obj(Json.tryParse(s));
            Double lat = Json.num(m, "lat"), lon = Json.num(m, "lon"), km = Json.num(m, "km");
            if (lat == null || lon == null || km == null || !validPlace(lat, lon)) return null;
            return new Spec(lat, lon, km.intValue(), Boolean.TRUE.equals(m.get("buildings")));
        }
    }

    public static double round(double v) { return Math.round(v * 100) / 100.0; }

    private static double r5(double v) { return Math.round(v * 1e5) / 1e5; }

    public static boolean validPlace(double lat, double lon) { return lat >= -85 && lat <= 85 && lon >= -180 && lon <= 180 && !(lat == 0 && lon == 0); }

    // ---- what is asked of Overpass ----

    /** The box cut into parts small enough for one Overpass request each (smaller with buildings: a town has many). */
    public static List<double[]> parts(Spec s) {
        double[] b = s.box();
        double side = s.buildings ? 0.045 : 0.1; // degrees of latitude (about 5 / 11 km)
        double sideLon = side / Math.max(0.2, Math.cos(Math.toRadians(s.lat)));
        int nx = Math.max(1, (int) Math.ceil((b[2] - b[0]) / sideLon - 1e-9)), ny = Math.max(1, (int) Math.ceil((b[3] - b[1]) / side - 1e-9));
        List<double[]> out = new ArrayList<>();
        for (int j = 0; j < ny; j++) for (int i = 0; i < nx; i++) {
            out.add(new double[] { r5(b[0] + (b[2] - b[0]) * i / nx), r5(b[1] + (b[3] - b[1]) * j / ny), r5(b[0] + (b[2] - b[0]) * (i + 1) / nx), r5(b[1] + (b[3] - b[1]) * (j + 1) / ny) });
        }
        return out;
    }

    private static String bbox(double[] b) { return String.format(Locale.ROOT, "%.5f,%.5f,%.5f,%.5f", b[1], b[0], b[3], b[2]); }

    /**
     * The ways and town names in one part of the box, each way with all its points. The box goes on each statement, not as the global
     * [bbox:] setting, so "out geom" gives whole shapes (a lake across the part's edge stays a closed ring).
     */
    public static String waysQuery(double[] part, boolean buildings) {
        String b = "(" + bbox(part) + ")";
        return "[out:json][timeout:180];\n(\n"
            + "  way[highway]" + b + ";\n"
            + "  way[railway~\"^(rail|light_rail|subway|tram|narrow_gauge|monorail|funicular)$\"]" + b + ";\n"
            + "  way[aeroway~\"^(runway|taxiway|aerodrome)$\"]" + b + ";\n"
            + "  way[man_made=pier]" + b + ";\n"
            + "  way[waterway~\"^(river|canal|stream|ditch|drain|riverbank|dock)$\"]" + b + ";\n"
            + "  way[natural~\"^(water|wood|scrub|heath|grassland|beach|sand|glacier|coastline)$\"]" + b + ";\n"
            + "  way[landuse~\"^(forest|grass|meadow|recreation_ground|cemetery|allotments|village_green|industrial|military|reservoir|basin)$\"]" + b + ";\n"
            + "  way[leisure~\"^(park|garden|nature_reserve|golf_course|playground)$\"]" + b + ";\n"
            + "  way[amenity~\"^(hospital|school|university|college|grave_yard)$\"]" + b + ";\n"
            + "  way[tourism=zoo]" + b + ";\n"
            + "  way[boundary~\"^(national_park|protected_area)$\"]" + b + ";\n"
            + (buildings ? "  way[building]" + b + ";\n" : "")
            + "  node[place~\"^(city|town|village|hamlet)$\"][name]" + b + ";\n"
            + ");\nout geom qt;\n";
    }

    /** The multipolygons (big forests, lakes, parks) of the whole box, with all their members' points (asked once). */
    public static String relationsQuery(double[] box, boolean buildings) {
        String b = "(" + bbox(box) + ")";
        return "[out:json][timeout:180];\n(\n"
            + "  relation[type=multipolygon][~\"^(natural|landuse|leisure|amenity|waterway|aeroway|tourism|man_made|boundary" + (buildings ? "|building" : "") + ")$\"~\".\"]" + b + ";\n"
            + "  relation[type=boundary][boundary~\"^(national_park|protected_area)$\"]" + b + ";\n"
            + ");\nout geom qt;\n";
    }

    /** Overpass asked to wait (busy, or too many requests from here): try again later. */
    public static final class Busy extends IOException {
        public Busy(String m) { super(m); }
    }

    /** Overpass gave up on the request (out of time or memory): ask for smaller parts. */
    public static final class TooBig extends IOException {
        public TooBig(String m) { super(m); }
    }

    /** One Overpass request; servers tried in turn. */
    public static String ask(Http http, String query) throws IOException {
        Map<String, String> h = new HashMap<>();
        h.put("User-Agent", USER_AGENT);
        h.put("Content-Type", "application/x-www-form-urlencoded; charset=UTF-8");
        byte[] body = ("data=" + URLEncoder.encode(query, "UTF-8")).getBytes(StandardCharsets.UTF_8);
        IOException last = null;
        boolean busy = false, tooBig = false;
        for (String server : SERVERS) {
            try {
                Http.Response r = http.send("POST", server, h, body);
                if (r.ok()) {
                    String t = r.text();
                    String why = Osm.problem(t);
                    if (why == null) return t;
                    if (why.contains("timed out") || why.contains("out of memory") || why.contains("too large")) tooBig = true;
                    last = new IOException(why);
                    continue;
                }
                if (r.status == 429 || r.status == 503 || r.status == 504) busy = true;
                last = new IOException("the map data server answered HTTP " + r.status);
            } catch (InterruptedIOException e) {
                throw e;
            } catch (IOException e) {
                if (e.getMessage() != null && e.getMessage().contains("too large")) tooBig = true;
                last = e;
            }
        }
        if (tooBig) throw new TooBig(last == null ? "too much at once" : last.getMessage());
        if (busy) throw new Busy("the map data servers are busy");
        throw last != null ? last : new IOException("no map data server answered");
    }

    /** Where fetched parts are kept until the map is made, so a cut-off fetch goes on where it stopped. put(key, null) removes. */
    public interface Store {
        String get(String key) throws IOException;
        void put(String key, String text) throws IOException;
    }

    public interface Progress {
        /** stage: "fetch" (done of total parts), "build" (zoom done of total), "write". */
        void at(String stage, int done, int total);
        boolean stopped();
    }

    /**
     * Fetches every part not fetched yet (pausing a little between requests; a part Overpass gives up on is asked again as four
     * smaller ones), then reads them all.
     */
    public static Osm fetch(Http http, Spec s, Store store, Progress p, long pauseMs) throws IOException {
        List<double[]> parts = parts(s);
        int total = parts.size() + 1;
        Osm osm = new Osm();
        int[] asked = { 0 };
        for (int i = 0; i < parts.size(); i++) {
            part(http, s, store, p, pauseMs, osm, "ways-" + i, parts.get(i), false, 0, asked);
            p.at("fetch", i + 1, total);
        }
        part(http, s, store, p, pauseMs, osm, "relations", s.box(), true, 0, asked);
        p.at("fetch", total, total);
        return osm;
    }

    private static void part(Http http, Spec s, Store store, Progress p, long pauseMs, Osm osm, String key, double[] box, boolean relations, int depth, int[] asked) throws IOException {
        if (p.stopped()) throw new InterruptedIOException("stopped");
        if ("split".equals(store.get(key + ".split"))) { split(http, s, store, p, pauseMs, osm, key, box, relations, depth, asked); return; }
        String text = store.get(key);
        if (text == null) {
            if (asked[0]++ > 0 && pauseMs > 0) { try { Thread.sleep(pauseMs); } catch (InterruptedException e) { throw new InterruptedIOException("stopped"); } }
            try { text = ask(http, relations ? relationsQuery(box, s.buildings) : waysQuery(box, s.buildings)); }
            catch (TooBig e) {
                if (depth >= 2) throw new IOException("too much map data here: try a smaller area" + (s.buildings ? " or no buildings" : ""));
                store.put(key + ".split", "split");
                split(http, s, store, p, pauseMs, osm, key, box, relations, depth, asked);
                return;
            }
            store.put(key, text);
        }
        try { osm.add(text); }
        catch (IllegalArgumentException e) { store.put(key, null); throw new IOException(e.getMessage()); }
    }

    private static void split(Http http, Spec s, Store store, Progress p, long pauseMs, Osm osm, String key, double[] b, boolean relations, int depth, int[] asked) throws IOException {
        double mx = r5((b[0] + b[2]) / 2), my = r5((b[1] + b[3]) / 2);
        double[][] q = { { b[0], b[1], mx, my }, { mx, b[1], b[2], my }, { b[0], my, mx, b[3] }, { mx, my, b[2], b[3] } };
        for (int k = 0; k < 4; k++) part(http, s, store, p, pauseMs, osm, key + "-" + k, q[k], relations, depth + 1, asked);
    }

    // ---- making the map ----

    /** What was made. */
    public static final class Made {
        public long tiles, bytes;
        public double[] bounds;
    }

    /** The area's features -> a PMTiles file on out; scratch keeps the tile data meanwhile (scratchIn reads it back). */
    public static Made build(Osm osm, Spec s, String lang, String dataDate, OutputStream out, OutputStream scratch, ScratchReader scratchIn, Progress p) throws IOException {
        double[] box = s.box();
        List<Feature> fs = Features.of(osm, box, lang);
        double[] mbox = { Geo.mx(box[0]), Geo.my(box[3]), Geo.mx(box[2]), Geo.my(box[1]) }; // nothing drawn outside the square
        PmTiles pm = new PmTiles(scratch);
        int zooms = MAX_ZOOM - MIN_ZOOM + 1;
        for (int z = MIN_ZOOM; z <= MAX_ZOOM; z++) {
            if (p.stopped()) throw new InterruptedIOException("stopped");
            int x0 = Geo.tx(box[0], z), x1 = Geo.tx(box[2], z), y0 = Geo.ty(box[3], z), y1 = Geo.ty(box[1], z);
            int w = x1 - x0 + 1;
            // each feature into the tiles its box touches (with the margin)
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
            double tol = z == MAX_ZOOM ? 1.0 : 6.0;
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
        info.centerZoom = Math.max(MIN_ZOOM, Math.min(MAX_ZOOM, s.km <= 3 ? 14 : s.km <= 8 ? 13 : 12));
        info.metadataJson = metadata(s, dataDate);
        p.at("write", 0, 1);
        CountingOut co = new CountingOut(out);
        try (InputStream in = scratchIn.open()) { pm.finish(info, co, in); }
        co.flush();
        Made made = new Made();
        made.tiles = pm.tiles(); made.bytes = co.n; made.bounds = box;
        p.at("write", 1, 1);
        return made;
    }

    public interface ScratchReader { InputStream open() throws IOException; }

    static String metadata(Spec s, String dataDate) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("name", s.name());
        m.put("description", "Made by CompassBridge from OpenStreetMap data (Overpass) on " + dataDate);
        m.put("attribution", ATTRIBUTION);
        m.put("type", "baselayer");
        m.put("format", "pbf");
        m.put("generator", "CompassBridge");
        List<Object> layers = new ArrayList<>();
        for (String l : new String[] { "earth", "water", "landuse", "roads", "buildings", "places" }) {
            Map<String, Object> v = new LinkedHashMap<>(); v.put("id", l); v.put("fields", new LinkedHashMap<String, Object>()); layers.add(v);
        }
        m.put("vector_layers", layers);
        Map<String, Object> area = new LinkedHashMap<>();
        area.put("lat", s.lat); area.put("lon", s.lon); area.put("km", s.km); area.put("buildings", s.buildings); area.put("dataDate", dataDate);
        m.put("area", area);
        return Json.write(m);
    }

    /** The entry for maps/maps.json (MyCompass shows the name and data date). */
    public static Map<String, Object> shelfEntry(Spec s, Made made, String sha256, String dataDate, String madeAt) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", s.id()); m.put("name", s.name()); m.put("file", s.file()); m.put("maxzoom", MAX_ZOOM);
        List<Object> b = new ArrayList<>(); for (double d : made.bounds) b.add(d); m.put("bounds", b);
        m.put("bytes", made.bytes); m.put("sha256", sha256); m.put("dataDate", dataDate);
        m.put("downloaded", madeAt);
        m.put("made", "area");
        m.put("area", Json.parse(s.toJson()));
        return m;
    }

    private static final class CountingOut extends OutputStream {
        final OutputStream o; long n;
        CountingOut(OutputStream o) { this.o = o; }
        @Override public void write(int b) throws IOException { o.write(b); n++; }
        @Override public void write(byte[] b, int off, int len) throws IOException { o.write(b, off, len); n += len; }
        @Override public void flush() throws IOException { o.flush(); }
    }
}
