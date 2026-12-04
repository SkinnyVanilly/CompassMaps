import java.io.BufferedOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.security.DigestOutputStream;
import java.security.MessageDigest;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import bridge.core.JdkHttp;
import bridge.core.Json;
import bridge.core.maps.MapCatalog;
import bridge.core.maps.MapDownload;
import bridge.core.maps.area.AreaMap;
import bridge.core.maps.street.Region;
import bridge.core.maps.topo.BigTiler;
import bridge.core.maps.topo.ContourMap;
import bridge.core.maps.topo.Kartverket;

/**
 * Makes CompassMaps' topographic maps of whole countries (MyCompass session 109, owner: "just have topomaps for whole countries";
 * Norway: Kartverket's full map; the others: contour lines, automatic for every country in countries.json). The map-making code under
 * src/ is CompassBridge's own (bridge.core, AGPL-3.0, copied unchanged: see tools/topo/README.md), so a file made here is the same as one
 * the phone made.
 *
 *   java BuildTopo counties                                      Norway's counties, one JSON line each: {"code","name"}
 *   java BuildTopo contours <id> <name> <ne> <adm1|-> <area|-> <region.geojson> <outdir>
 *   java BuildTopo kartverket <county code> <outdir>
 *
 * Each build writes <outdir>/<file>.pmtiles and <outdir>/<file>.json, the file's catalog entry without its url (the workflow adds it).
 */
public final class BuildTopo {
    public static void main(String[] a) throws Exception {
        if (a.length == 0) { usage(); return; }
        switch (a[0]) {
            case "counties": counties(); break;
            case "contours": if (a.length != 8) usage(); else contours(a[1], a[2], a[3], dash(a[4]), dash(a[5]), new File(a[6]), new File(a[7])); break;
            case "kartverket": if (a.length != 3) usage(); else kartverket(a[1], new File(a[2])); break;
            default: usage();
        }
    }

    static String dash(String s) { return "-".equals(s) ? null : s; }

    static void usage() {
        System.err.println("BuildTopo counties | contours <id> <name> <ne> <adm1|-> <area|-> <region.geojson> <outdir> | kartverket <county> <outdir>");
        System.exit(2);
    }

    static void counties() throws IOException {
        for (Kartverket.Area k : Kartverket.areas(new JdkHttp(60_000))) if (k.county()) {
            Map<String, Object> m = new LinkedHashMap<>(); m.put("code", k.code); m.put("name", k.name);
            System.out.println(Json.write(m));
        }
    }

    /** The contour lines of a country (or a state / province) inside its outline (make-region.py's, widened so each tile's ring is in). */
    static void contours(String id, String name, String ne, String adm1, String area, File regionFile, File outDir) throws Exception {
        Region.Country c = Region.outline(ne, name, new String(Files.readAllBytes(regionFile.toPath()), StandardCharsets.UTF_8));
        if (c == null) throw new IOException("no outline in " + regionFile);
        Region region = Region.of(c, 0);
        String today = LocalDate.now().toString(), tid = "topo-contours-" + id, title = "Contour lines of " + name;
        Map<String, Object> what = new LinkedHashMap<>(); what.put("ne", ne); if (adm1 != null) what.put("adm1", adm1);
        File work = new File(outDir, tid + ".work"); work.mkdirs();
        File out = new File(outDir, tid + ".pmtiles");
        MessageDigest sha = MessageDigest.getInstance("SHA-256");
        BigTiler.Made made;
        File scratch = new File(work, "tiles.bin");
        try (OutputStream o = new DigestOutputStream(new BufferedOutputStream(new FileOutputStream(out), 1 << 16), sha);
             OutputStream sc = new BufferedOutputStream(new FileOutputStream(scratch), 1 << 16)) {
            made = ContourMap.build(new JdkHttp(120_000), region.bounds, region, ContourMap.metadata(title, "country", what, today), new DirStore(work),
                new File(work, "lines.bin"), o, sc, () -> new FileInputStream(scratch), progress(title));
        }
        deleteAll(work);
        Map<String, Object> e = entry(tid, title, out, made, hex(sha.digest()), today, ContourMap.ATTRIBUTION, ContourMap.MADE);
        e.put("topoNe", ne); // not "ne": a CompassBridge before 0.13.0 would take a file with the country's "ne" for a part of its street map
        if (adm1 != null) { e.put("adm1", adm1); e.put("area", area); }
        writeEntry(outDir, tid, e);
    }

    /** Kartverket's full topographic map (N50 and the marked trails) of one Norwegian county. */
    static void kartverket(String code, File outDir) throws Exception {
        JdkHttp http = new JdkHttp(120_000);
        List<Kartverket.Area> all = Kartverket.areas(http);
        Kartverket.Area a = null;
        for (Kartverket.Area k : all) if (k.county() && k.code.equals(code)) a = k;
        if (a == null) throw new IOException("no county " + code + " in Kartverket's list");
        List<Kartverket.Area> ks = Kartverket.municipalities(all, a);
        String today = LocalDate.now().toString();
        File work = new File(outDir, a.id() + ".work"); work.mkdirs();
        AreaMap.Progress p = progress(a.title());
        Kartverket.fetch(http, MapDownload.JDK, ks, work, p);
        File spill = new File(work, "spill.bin"), scratch = new File(work, "tiles.bin"), out = new File(outDir, a.file());
        BigTiler tiler = new BigTiler(spill);
        Kartverket.read(ks, work, tiler, p);
        MessageDigest sha = MessageDigest.getInstance("SHA-256");
        BigTiler.Made made;
        try (OutputStream o = new DigestOutputStream(new BufferedOutputStream(new FileOutputStream(out), 1 << 16), sha);
             OutputStream sc = new BufferedOutputStream(new FileOutputStream(scratch), 1 << 16)) {
            made = Kartverket.build(a, tiler, today, o, sc, () -> new FileInputStream(scratch), p);
        }
        deleteAll(work);
        Map<String, Object> e = entry(a.id(), a.title(), out, made, hex(sha.digest()), today, Kartverket.ATTRIBUTION, Kartverket.MADE);
        e.put("topoNe", "NOR");
        e.put("area", a.name); // CompassBridge offers Norway's counties to pick from, as the states of a country
        e.put("kartverket", Json.parse(a.toJson()));
        writeEntry(outDir, a.id(), e);
    }

    static Map<String, Object> entry(String id, String name, File out, BigTiler.Made made, String sha, String date, String attribution, String madeBy) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", id); m.put("name", name); m.put("file", out.getName()); m.put("maxzoom", 14);
        List<Object> b = new ArrayList<>(); for (double d : made.bounds) b.add(Math.round(d * 1e5) / 1e5); m.put("bounds", b);
        m.put("bytes", out.length()); m.put("sha256", sha); m.put("dataDate", date);
        m.put("kind", MapCatalog.TOPO); m.put("attribution", attribution); m.put("made", madeBy);
        return m;
    }

    static void writeEntry(File outDir, String id, Map<String, Object> e) throws IOException {
        Files.write(new File(outDir, id + ".json").toPath(), Json.write(e).getBytes(StandardCharsets.UTF_8));
        System.out.println("Made " + e.get("name") + ": " + MapCatalog.size((Long) e.get("bytes")));
    }

    /** One line a minute at most, so the build log shows where it is without filling up. */
    static AreaMap.Progress progress(String what) {
        long[] last = { 0 };
        return new AreaMap.Progress() {
            @Override public void at(String stage, int done, int total) {
                long now = System.currentTimeMillis();
                if (now - last[0] < 60_000 && done != total) return;
                last[0] = now;
                System.out.println(what + ": " + stage + " " + done + " of " + total);
            }
            @Override public boolean stopped() { return false; }
        };
    }

    /** The elevation tiles, one file a key, while they are needed. */
    static final class DirStore implements AreaMap.Store {
        final File dir;
        DirStore(File dir) { this.dir = dir; }
        File f(String key) { return new File(dir, key.replaceAll("[^A-Za-z0-9._-]", "_")); }
        @Override public String get(String key) throws IOException {
            File f = f(key); return f.isFile() ? new String(Files.readAllBytes(f.toPath()), StandardCharsets.US_ASCII) : null;
        }
        @Override public void put(String key, String text) throws IOException {
            if (text == null) { f(key).delete(); return; }
            Files.write(f(key).toPath(), text.getBytes(StandardCharsets.US_ASCII));
        }
    }

    static void deleteAll(File d) {
        File[] fs = d.listFiles();
        if (fs != null) for (File f : fs) { if (f.isDirectory()) deleteAll(f); else f.delete(); }
        d.delete();
    }

    static String hex(byte[] b) { StringBuilder s = new StringBuilder(); for (byte x : b) s.append(String.format("%02x", x)); return s.toString(); }
}
