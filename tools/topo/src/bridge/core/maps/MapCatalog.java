package bridge.core.maps;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

import bridge.core.Json;

/**
 * The offline maps MyCompass draws (CompassMaps: https://github.com/SkinnyVanilly/CompassMaps), listed in its catalog.json (format 1):
 * one entry per map file (a world backdrop, countries), each with its size, sha256 and data date. The bridge fetches the catalog only
 * when the user asks for it, downloads the maps they choose into the folder's maps/ and writes maps/maps.json (what is there), which
 * MyCompass reads (docs/compass-daily-format.md, "Maps").
 * Topographic maps (kind "topo") are made in the bridge (bridge.core.maps.topo: from Kartverket's data, or for any place) and go to the
 * folder's topo/ with topo/topo.json: MyCompass draws them on its Navigate map only, never as a base map.
 */
public final class MapCatalog {
    private MapCatalog() {}

    public static final String CATALOG_URL = "https://github.com/SkinnyVanilly/CompassMaps/releases/latest/download/catalog.json";
    /** Map files are fetched from these releases only. */
    public static final String FILES_PREFIX = "https://github.com/SkinnyVanilly/CompassMaps/releases/download/";
    public static final String DIR = "maps";
    public static final String SHELF = "maps.json";
    /** Topographic maps: their folder and shelf. */
    public static final String TOPO_DIR = "topo";
    public static final String TOPO_SHELF = "topo.json";
    public static final String TOPO = "topo", MAP = "map";
    private static final Pattern ID = Pattern.compile("[a-z0-9-]{1,40}");
    private static final Pattern FILE = Pattern.compile("[a-z0-9][a-z0-9._-]{0,80}\\.pmtiles");
    private static final Pattern SHA = Pattern.compile("[0-9a-f]{64}");
    private static final Pattern DATE = Pattern.compile("\\d{4}-\\d{2}-\\d{2}");

    public static final class Entry {
        public final String id, name, file, sha256, dataDate, url, kind, attribution;
        public final int maxzoom;
        public final long bytes;
        public final double[] bounds;

        public Entry(String id, String name, String file, int maxzoom, double[] bounds, long bytes, String sha256, String dataDate, String url) {
            this(id, name, file, maxzoom, bounds, bytes, sha256, dataDate, url, MAP, null);
        }
        public Entry(String id, String name, String file, int maxzoom, double[] bounds, long bytes, String sha256, String dataDate, String url, String kind, String attribution) {
            this.id = id; this.name = name; this.file = file; this.maxzoom = maxzoom; this.bounds = bounds; this.bytes = bytes;
            this.sha256 = sha256; this.dataDate = dataDate; this.url = url; this.kind = TOPO.equals(kind) ? TOPO : MAP; this.attribution = attribution;
        }
        public boolean topo() { return TOPO.equals(kind); }
        /** The folder it goes into: maps/ or topo/. */
        public String dir() { return topo() ? TOPO_DIR : DIR; }

        /** The entry as written into maps/maps.json (plus when it was downloaded). */
        public Map<String, Object> toJson(String downloadedAt) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", id); m.put("name", name); m.put("file", file); m.put("maxzoom", maxzoom);
            List<Object> b = new ArrayList<>(); for (double d : bounds) b.add(d); m.put("bounds", b);
            m.put("bytes", bytes); m.put("sha256", sha256); m.put("dataDate", dataDate);
            if (topo()) { m.put("kind", TOPO); if (attribution != null) m.put("attribution", attribution); }
            if (downloadedAt != null) m.put("downloaded", downloadedAt);
            return m;
        }
    }

    /** The catalog's map files; entries that do not hold together (a name, a url outside CompassMaps' releases …) are left out. */
    public static List<Entry> parse(String json) throws IOException {
        Map<String, Object> root = Json.obj(Json.tryParse(json));
        if (root == null) throw new IOException("the map list is not JSON");
        Double fmt = Json.num(root, "format");
        if (fmt == null || fmt.intValue() != 1) throw new IOException("unknown map list format " + fmt);
        List<Object> files = Json.arr(root, "files");
        List<Entry> out = new ArrayList<>();
        if (files == null) return out;
        for (Object o : files) {
            Entry e = entry(Json.obj(o));
            if (e != null) out.add(e);
        }
        return out;
    }

    static Entry entry(Map<String, Object> m) {
        if (m == null) return null;
        String id = Json.str(m, "id"), name = Json.str(m, "name"), file = Json.str(m, "file"), sha = Json.str(m, "sha256"), date = Json.str(m, "dataDate"), url = Json.str(m, "url");
        String kind = Json.str(m, "kind"), attr = Json.str(m, "attribution");
        if (kind != null && !TOPO.equals(kind) && !MAP.equals(kind)) return null;
        // a topo map's id starts with "topo-", so it never shares a download's state with a base map
        if (TOPO.equals(kind) != (id != null && id.startsWith("topo-"))) return null;
        if (attr != null && (attr.length() > 120 || attr.contains("<"))) attr = null;
        Double z = Json.num(m, "maxzoom"), bytes = Json.num(m, "bytes");
        List<Object> b = Json.arr(m, "bounds");
        if (id == null || !ID.matcher(id).matches() || file == null || !FILE.matcher(file).matches() || sha == null || !SHA.matcher(sha).matches()
            || date == null || !DATE.matcher(date).matches() || url == null || !url.startsWith(FILES_PREFIX) || !url.endsWith("/" + file)
            || z == null || z < 0 || z > 16 || bytes == null || bytes <= 0 || b == null || b.size() != 4) return null;
        double[] bounds = new double[4];
        for (int i = 0; i < 4; i++) { Double d = Json.num(b.get(i)); if (d == null) return null; bounds[i] = d; }
        return new Entry(id, name == null ? id : name, file, z.intValue(), bounds, bytes.longValue(), sha, date, url, kind, attr);
    }

    /** What a look at the folder finds, beside the bridge's own record of its downloads (its shelf). */
    public static final class Look {
        /** Maps in the folder the record did not know (from before: another install, the folder chosen again …): id -> shelf entry. */
        public final Map<String, Map<String, Object>> adopt = new LinkedHashMap<>();
        /** A catalog map's file in maps/ of another size than the catalog's, so of unknown data date: id -> its size. */
        public final Map<String, Long> found = new java.util.TreeMap<>();
        /** Ids in the record whose file is no longer in the folder (deleted by hand, or another folder chosen). */
        public final List<String> gone = new ArrayList<>();
    }

    /**
     * Compares the bridge's record (shelf) with the folder: folderShelf = the entries of the folder's maps/maps.json and topo/topo.json
     * (written by an earlier install, or by this one), mapFiles / topoFiles = the files in maps/ and topo/ with their sizes. A map in the
     * folder that the record lacks is taken in: with its folder entry when the folder lists it; else, for a catalog map whose file has
     * exactly the catalog's size, with the catalog's entry (the same file); else it is "found" (there, data date unknown: Update
     * replaces it). A recorded map whose file is gone is dropped from the record.
     */
    public static Look look(List<Entry> catalog, Map<String, Map<String, Object>> shelf, List<Map<String, Object>> folderShelf,
                            Map<String, Long> mapFiles, Map<String, Long> topoFiles) {
        Look l = new Look();
        for (Map.Entry<String, Map<String, Object>> s : shelf.entrySet()) {
            String file = Json.str(s.getValue(), "file");
            Map<String, Long> in = TOPO.equals(Json.str(s.getValue(), "kind")) || s.getKey().startsWith("topo-") ? topoFiles : mapFiles;
            if (file == null || !in.containsKey(file)) l.gone.add(s.getKey());
        }
        if (folderShelf != null) for (Map<String, Object> m : folderShelf) {
            String id = Json.str(m, "id"), file = Json.str(m, "file");
            if (id == null || file == null || shelf.containsKey(id) || l.adopt.containsKey(id)) continue;
            Map<String, Long> in = TOPO.equals(Json.str(m, "kind")) || id.startsWith("topo-") ? topoFiles : mapFiles;
            if (in.containsKey(file)) l.adopt.put(id, new LinkedHashMap<>(m));
        }
        for (Entry e : catalog) {
            if (e.topo() || shelf.containsKey(e.id) || l.adopt.containsKey(e.id)) continue;
            Long size = mapFiles.get(e.file);
            if (size == null) continue;
            if (size == e.bytes) l.adopt.put(e.id, e.toJson(null));
            else l.found.put(e.id, size);
        }
        return l;
    }

    /** What the user has of a map: "none", "current", or "update" (the catalog has newer data than the downloaded file). */
    public static String state(Entry e, Map<String, String> downloadedDates) {
        String have = downloadedDates.get(e.id);
        if (have == null) return "none";
        return have.compareTo(e.dataDate) < 0 ? "update" : "current";
    }

    /** maps/maps.json: {"format":1,"maps":[...]} sorted by id, for MyCompass. */
    public static String shelf(List<Map<String, Object>> maps) {
        List<Map<String, Object>> s = new ArrayList<>(maps);
        Collections.sort(s, (a, b) -> String.valueOf(a.get("id")).compareTo(String.valueOf(b.get("id"))));
        Map<String, Object> root = new LinkedHashMap<>();
        root.put("format", 1); root.put("maps", new ArrayList<Object>(s));
        return Json.write(root);
    }

    /** topo/topo.json: {"format":1,"topo":[...]} sorted by id, for MyCompass's Navigate. */
    public static String topoShelf(List<Map<String, Object>> maps) {
        List<Map<String, Object>> s = new ArrayList<>(maps);
        Collections.sort(s, (a, b) -> String.valueOf(a.get("id")).compareTo(String.valueOf(b.get("id"))));
        Map<String, Object> root = new LinkedHashMap<>();
        root.put("format", 1); root.put("topo", new ArrayList<Object>(s));
        return Json.write(root);
    }

    public static String size(long b) {
        return b >= 1_000_000_000L ? String.format(java.util.Locale.ROOT, "%.1f GB", b / 1e9) : b >= 1_000_000L ? Math.round(b / 1e6) + " MB" : Math.max(1, Math.round(b / 1e3)) + " kB";
    }
}
