package bridge.core.maps.topo;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InterruptedIOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

import bridge.core.Http;
import bridge.core.Json;
import bridge.core.maps.MapCatalog;
import bridge.core.maps.MapDownload;
import bridge.core.maps.area.AreaMap;

/**
 * "Topographic map from Kartverket" (session 104; owner: "everything should be in the compassbridge, so every import is done from
 * there"): Norway's official 1:50 000 map data, made into a topographic map file on the phone for a county or a municipality.
 * Geonorge's download service (no account, no e-mail) hands out N50 Kartdata and Turrutebasen (marked foot routes) per municipality
 * as GML; a county is made from its municipalities. The zips are kept in the app's cache until the map is made (a cut-off run goes on
 * where it stopped); the GML is read as a stream (N50Gml) into BigTiler, which makes the map a block at a time. Into topo/.
 * Map data © Kartverket, CC BY 4.0.
 */
public final class Kartverket {
    private Kartverket() {}

    public static final String N50 = "ea192681-d039-42ec-b1bc-f3ce04c189ac";   // N50 Kartdata
    public static final String TUR = "d1422d17-6d95-4ef1-96ab-8af31744dd63";   // Tur- og friluftsruter (Turrutebasen)
    public static final String API = "https://nedlasting.geonorge.no/api/";
    public static final String ATTRIBUTION = "© Kartverket (CC BY 4.0)";
    public static final String MADE = "kartverket";
    public static final int MIN_ZOOM = 9, MAX_ZOOM = 14;

    /** A county (fylke, 2 digits) or a municipality (kommune, 4 digits). */
    public static final class Area {
        public final String type, code, name;
        public Area(String type, String code, String name) { this.type = type; this.code = code; this.name = name; }
        public boolean county() { return "fylke".equals(type); }
        /** "topo-no-55" / "topo-no-5501": made again, it replaces the old one; "topo-" marks it a topo map (MapCatalog). */
        public String id() { return "topo-no-" + code; }
        public String file() { return id() + ".pmtiles"; }
        public String title() { return name + (county() ? " county" : "") + " (Kartverket topographic)"; }
        public String toJson() { Map<String, Object> m = new LinkedHashMap<>(); m.put("type", type); m.put("code", code); m.put("name", name); return Json.write(m); }
        public static Area fromJson(String s) {
            Map<String, Object> m = Json.obj(Json.tryParse(s));
            String t = Json.str(m, "type"), c = Json.str(m, "code"), n = Json.str(m, "name");
            return t != null && c != null && c.matches("\\d{2}|\\d{4}") && n != null ? new Area(t, c, n) : null;
        }
    }

    /** Geonorge's list of N50's areas: the counties and municipalities, by name. */
    public static List<Area> areas(Http http) throws IOException {
        Http.Response r = http.send("GET", API + "codelists/area/" + N50, headers(), null);
        if (!r.ok()) throw new IOException("Kartverket's list of areas answered HTTP " + r.status);
        return parseAreas(r.text());
    }

    /**
     * The municipalities a dataset has at all, or null when the list could not be read (then every one is asked for). Turrutebasen
     * (the marked foot routes) has none for a few: Hasvik, Sula, Smøla and Fedje (5 Dec 2026), and an order for one of them answers
     * with no file, ever: that is what stopped Finnmark, Møre og Romsdal and Vestland in CompassMaps' build (asked again for 8 minutes,
     * then given up), not a busy service.
     */
    static java.util.Set<String> listedMunicipalities(Http http, String uuid) {
        try {
            Http.Response r = http.send("GET", API + "codelists/area/" + uuid, headers(), null);
            if (!r.ok()) return null;
            java.util.Set<String> out = new java.util.HashSet<>();
            for (Area a : parseAreas(r.text())) if (!a.county()) out.add(a.code);
            return out.isEmpty() ? null : out;
        } catch (IOException | RuntimeException e) { return null; } // an unreadable list: every municipality is asked for, as before
    }

    public static List<Area> parseAreas(String json) {
        List<Area> out = new ArrayList<>();
        List<Object> a = Json.arr(Json.tryParse(json));
        if (a != null) for (Object o : a) {
            Map<String, Object> m = Json.obj(o);
            String t = Json.str(m, "type"), c = Json.str(m, "code"), n = Json.str(m, "name");
            if (n == null || c == null) continue;
            if (("fylke".equals(t) && c.matches("\\d{2}")) || ("kommune".equals(t) && c.matches("\\d{4}"))) out.add(new Area(t, c, n));
        }
        out.sort((x, y) -> x.name.compareToIgnoreCase(y.name));
        return out;
    }

    /** The municipalities of a county (their numbers start with its two digits), or the municipality itself. */
    public static List<Area> municipalities(List<Area> all, Area a) {
        List<Area> out = new ArrayList<>();
        if (!a.county()) { out.add(a); return out; }
        for (Area k : all) if (!k.county() && k.code.startsWith(a.code)) out.add(k);
        return out;
    }

    static Map<String, String> headers() {
        Map<String, String> h = new HashMap<>();
        h.put("User-Agent", "CompassBridge (topographic maps for MyCompass)");
        return h;
    }

    /** One order (no e-mail): the download links of a dataset for a municipality, as GML in UTM 33. */
    public static List<String> order(Http http, String uuid, String kommune) throws IOException {
        Map<String, Object> line = new LinkedHashMap<>();
        line.put("metadataUuid", uuid);
        List<Object> areas = new ArrayList<>(); Map<String, Object> ar = new LinkedHashMap<>(); ar.put("code", kommune); ar.put("type", "kommune"); areas.add(ar);
        List<Object> pr = new ArrayList<>(); Map<String, Object> p = new LinkedHashMap<>(); p.put("code", "25833"); pr.add(p);
        List<Object> fm = new ArrayList<>(); Map<String, Object> f = new LinkedHashMap<>(); f.put("name", "GML"); fm.add(f);
        line.put("areas", areas); line.put("projections", pr); line.put("formats", fm);
        Map<String, Object> body = new LinkedHashMap<>();
        List<Object> lines = new ArrayList<>(); lines.add(line);
        body.put("email", ""); body.put("orderLines", lines);
        Map<String, String> h = headers(); h.put("Content-Type", "application/json");
        Http.Response r = http.send("POST", API + "order", h, Json.write(body).getBytes(StandardCharsets.UTF_8));
        if (r.status == 429 || r.status >= 500) throw new NotReady("Kartverket's download service answered HTTP " + r.status);
        if (!r.ok()) throw new IOException("Kartverket's download service answered HTTP " + r.status);
        return parseOrder(r.text());
    }

    /** An answer worth asking again a little later: no file ready yet, or HTTP 429 / 5xx. */
    public static final class NotReady extends IOException { NotReady(String m) { super(m); } }

    /**
     * While many orders come at once Kartverket sometimes answers one without a ready file (CompassMaps' build of 5 Dec 2026: Finnmark,
     * Møre og Romsdal and Vestland stopped at their first municipality with "no file ready", and the same orders were ready minutes
     * later). So an order is asked again after these waits (7.75 minutes in all) before the map gives up.
     */
    static final long[] ORDER_WAITS_MS = { 15_000, 30_000, 60_000, 120_000, 240_000 };
    interface Sleeper { void sleep(long ms) throws InterruptedException; }
    static Sleeper sleeper = Thread::sleep;

    static List<String> orderPatiently(Http http, String uuid, String kommune, AreaMap.Progress p) throws IOException {
        for (int i = 0; ; i++) {
            try { return order(http, uuid, kommune); }
            catch (NotReady e) {
                if (i >= ORDER_WAITS_MS.length) throw e;
                if (p.stopped()) throw new InterruptedIOException("stopped");
                try { sleeper.sleep(ORDER_WAITS_MS[i]); } catch (InterruptedException ie) { Thread.currentThread().interrupt(); throw new InterruptedIOException("stopped"); }
                if (p.stopped()) throw new InterruptedIOException("stopped");
            }
        }
    }

    static List<String> parseOrder(String json) throws IOException {
        List<String> urls = new ArrayList<>();
        List<Object> files = Json.arr(Json.obj(Json.tryParse(json)), "files");
        if (files != null) for (Object o : files) {
            Map<String, Object> m = Json.obj(o);
            String url = Json.str(m, "downloadUrl"), st = Json.str(m, "status");
            if (url != null && url.startsWith(API) && "ReadyForDownload".equals(st)) urls.add(url);
        }
        if (urls.isEmpty()) throw new NotReady("Kartverket has no file ready for this area");
        return urls;
    }

    /**
     * Fetches what is not in dir yet: for each municipality N50 and the foot routes (a zip each; a finished one is renamed from
     * .part, so a cut-off download starts that file again; no foot-route file for a municipality Turrutebasen does not have).
     * Progress: "fetch" (files done of all).
     */
    public static void fetch(Http http, MapDownload.Net net, List<Area> kommuner, File dir, AreaMap.Progress p) throws IOException {
        if (!dir.isDirectory() && !dir.mkdirs()) throw new IOException("could not keep Kartverket's files on the phone");
        java.util.Set<String> withTrails = listedMunicipalities(http, TUR); // a municipality with no marked foot routes: N50 alone
        int total = 0, done = 0;
        for (Area k : kommuner) total += hasTrails(withTrails, k) ? 2 : 1;
        for (Area k : kommuner) for (String uuid : new String[] { N50, TUR }) {
            if (p.stopped()) throw new InterruptedIOException("stopped");
            if (TUR.equals(uuid) && !hasTrails(withTrails, k)) continue;
            File z = zipFile(dir, k, uuid);
            if (!z.isFile()) {
                List<String> urls = orderPatiently(http, uuid, k.code, p);
                File part = new File(dir, z.getName() + ".part");
                MapDownload.Opened o = net.open(urls.get(0), 0);
                try {
                    if (o.status != 200) throw new IOException("Kartverket's file answered HTTP " + o.status);
                    try (InputStream in = o.body; OutputStream os = new FileOutputStream(part)) {
                        byte[] buf = new byte[256 * 1024]; int n;
                        while ((n = in.read(buf)) > 0) { os.write(buf, 0, n); if (p.stopped()) throw new InterruptedIOException("stopped"); }
                    }
                } finally { if (o.close != null) o.close.run(); }
                if (!part.renameTo(z)) throw new IOException("could not keep Kartverket's file on the phone");
            }
            p.at("fetch", ++done, total);
        }
    }

    static boolean hasTrails(java.util.Set<String> withTrails, Area k) { return withTrails == null || withTrails.contains(k.code); }

    static File zipFile(File dir, Area k, String uuid) { return new File(dir, k.code + (N50.equals(uuid) ? "-n50" : "-tur") + ".zip"); }

    /** Reads every municipality's GML into tiler (names last). */
    public static void read(List<Area> kommuner, File dir, BigTiler tiler, AreaMap.Progress p) throws IOException {
        N50Gml.Names names = new N50Gml.Names();
        int total = kommuner.size(), done = 0;
        for (Area k : kommuner) {
            for (String uuid : new String[] { N50, TUR }) {
                if (TUR.equals(uuid) && !zipFile(dir, k, uuid).isFile()) continue; // no marked foot routes there (fetch left it out)
                try (ZipInputStream zin = new ZipInputStream(new FileInputStream(zipFile(dir, k, uuid)))) {
                    ZipEntry e;
                    while ((e = zin.getNextEntry()) != null) {
                        if (p.stopped()) throw new InterruptedIOException("stopped");
                        String n = e.getName().toLowerCase(Locale.ROOT);
                        if (!n.endsWith(".gml") || n.contains("administrative") || n.contains("restriksjon")) continue;
                        N50Gml.read(new FilterInputStream(zin) { @Override public void close() {} }, tiler, names, null);
                    }
                }
            }
            p.at("read", ++done, total);
        }
        names.finish(tiler);
    }

    static String metadata(Area a, String dataDate) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("name", a.title());
        m.put("description", "Topographic map made by CompassBridge from Kartverket's N50 Kartdata and Turrutebasen (Geonorge) on " + dataDate);
        m.put("attribution", ATTRIBUTION);
        m.put("type", "overlay"); m.put("format", "pbf"); m.put("generator", "CompassBridge");
        List<Object> layers = new ArrayList<>();
        for (String l : new String[] { "land", "contour", "water", "road", "path", "trail", "building", "peak", "name" }) {
            Map<String, Object> v = new LinkedHashMap<>(); v.put("id", l); v.put("fields", new LinkedHashMap<String, Object>()); layers.add(v);
        }
        m.put("vector_layers", layers);
        m.put("kartverket", Json.parse(a.toJson()));
        return Json.write(m);
    }

    /** Makes the map from what tiler holds. */
    public static BigTiler.Made build(Area a, BigTiler tiler, String dataDate, OutputStream out, OutputStream scratch, AreaMap.ScratchReader scratchIn, AreaMap.Progress p) throws IOException {
        if (tiler.features() == 0) throw new IOException("Kartverket's files held no map data");
        tiler.close();
        return tiler.build(tiler.bounds(), MIN_ZOOM, MAX_ZOOM, a.county() ? 10 : 11, metadata(a, dataDate), out, scratch, scratchIn, p);
    }

    /** The entry for topo/topo.json. */
    public static Map<String, Object> shelfEntry(Area a, BigTiler.Made made, String sha256, String dataDate, String madeAt) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", a.id()); m.put("name", a.title()); m.put("file", a.file()); m.put("maxzoom", MAX_ZOOM);
        List<Object> b = new ArrayList<>(); for (double d : made.bounds) b.add(Math.round(d * 1e5) / 1e5); m.put("bounds", b);
        m.put("bytes", made.bytes); m.put("sha256", sha256); m.put("dataDate", dataDate);
        m.put("kind", MapCatalog.TOPO); m.put("attribution", ATTRIBUTION);
        m.put("downloaded", madeAt); m.put("made", MADE);
        m.put("kartverket", Json.parse(a.toJson()));
        return m;
    }

    /** Copies a file (tests, and the app's scratch reader). */
    static void copy(File f, OutputStream o) throws IOException {
        try (InputStream in = new FileInputStream(f)) { byte[] b = new byte[65536]; int n; while ((n = in.read(b)) > 0) o.write(b, 0, n); }
    }
}
