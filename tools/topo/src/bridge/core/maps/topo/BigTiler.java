package bridge.core.maps.topo;

import java.io.BufferedOutputStream;
import java.io.ByteArrayInputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InterruptedIOException;
import java.io.OutputStream;
import java.io.RandomAccessFile;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import bridge.core.maps.area.AreaMap;
import bridge.core.maps.area.Feature;
import bridge.core.maps.area.Geo;
import bridge.core.maps.area.Mvt;
import bridge.core.maps.area.PmTiles;
import bridge.core.maps.area.Tiler;

/**
 * A map file of a big area (a county of Kartverket's data) made with little memory: the features are first written to a spill file in
 * the app's cache (with a small index of where each is and its box); then the area is made one block at a time (a tile of the lowest
 * zoom, about 27 km across in the north): only the features touching that block are read back, and its tiles at every zoom are written.
 * The tiles come out of order, so the map file is written as "not clustered" (PmTiles anyOrder).
 */
public final class BigTiler implements N50Gml.Sink, AutoCloseable {
    private final File spill;
    private final DataOutputStream out;
    private long pos = 0;
    private final DoubleList boxes = new DoubleList();
    private final LongList offsets = new LongList();
    private double minX = Double.MAX_VALUE, minY = Double.MAX_VALUE, maxX = -Double.MAX_VALUE, maxY = -Double.MAX_VALUE;

    public BigTiler(File spill) throws IOException {
        this.spill = spill;
        this.out = new DataOutputStream(new BufferedOutputStream(new FileOutputStream(spill), 1 << 16));
    }

    public int features() { return offsets.size; }

    /** {west, south, east, north} of everything added. */
    public double[] bounds() { return new double[] { Geo.lon(minX), Geo.lat(maxY), Geo.lon(maxX), Geo.lat(minY) }; }

    @Override public void add(Feature f) throws IOException {
        if (f.parts.length == 0) return;
        byte[] rec = encode(f);
        offsets.add(pos); boxes.add(f.minX); boxes.add(f.minY); boxes.add(f.maxX); boxes.add(f.maxY);
        out.writeInt(rec.length); out.write(rec); pos += 4 + rec.length;
        if (f.layer.equals("land") || f.layer.equals("contour") || f.layer.equals("trail") || f.layer.equals("road") || f.layer.equals("path") || f.layer.equals("water")) {
            minX = Math.min(minX, f.minX); minY = Math.min(minY, f.minY); maxX = Math.max(maxX, f.maxX); maxY = Math.max(maxY, f.maxY);
        }
    }

    static byte[] encode(Feature f) throws IOException {
        java.io.ByteArrayOutputStream b = new java.io.ByteArrayOutputStream();
        DataOutputStream d = new DataOutputStream(b);
        d.writeUTF(f.layer); d.writeByte(f.type); d.writeByte(f.minZoom);
        d.writeByte(f.props.size());
        for (Map.Entry<String, Object> e : f.props.entrySet()) {
            d.writeUTF(e.getKey());
            Object v = e.getValue();
            if (v instanceof Integer) { d.writeByte(1); d.writeInt((Integer) v); }
            else if (v instanceof Long) { d.writeByte(2); d.writeLong((Long) v); }
            else if (v instanceof Double) { d.writeByte(3); d.writeDouble((Double) v); }
            else if (v instanceof Boolean) { d.writeByte(4); d.writeBoolean((Boolean) v); }
            else { d.writeByte(0); d.writeUTF(String.valueOf(v)); }
        }
        d.writeInt(f.parts.length);
        for (double[] p : f.parts) { d.writeInt(p.length); for (double v : p) d.writeDouble(v); }
        d.flush();
        return b.toByteArray();
    }

    static Feature decode(byte[] rec) throws IOException {
        DataInputStream d = new DataInputStream(new ByteArrayInputStream(rec));
        String layer = d.readUTF(); int type = d.readByte(), minZoom = d.readByte(), np = d.readByte();
        Map<String, Object> props = new java.util.LinkedHashMap<>();
        for (int i = 0; i < np; i++) {
            String k = d.readUTF(); int t = d.readByte();
            props.put(k, t == 1 ? (Object) d.readInt() : t == 2 ? (Object) d.readLong() : t == 3 ? (Object) d.readDouble() : t == 4 ? (Object) d.readBoolean() : d.readUTF());
        }
        double[][] parts = new double[d.readInt()][];
        for (int i = 0; i < parts.length; i++) { parts[i] = new double[d.readInt()]; for (int j = 0; j < parts[i].length; j++) parts[i][j] = d.readDouble(); }
        Feature f = new Feature(layer, type, minZoom, parts);
        f.props.putAll(props);
        return f;
    }

    @Override public void close() throws IOException { out.close(); }

    public static final class Made { public long tiles, bytes; public double[] bounds; }

    /**
     * Makes the map: zoom minZoom-maxZoom over box ({west, south, east, north}), one minZoom tile ("block") at a time. scratch keeps the
     * tile data meanwhile (scratchIn reads it back). Progress: "build" (blocks done of all).
     */
    public Made build(double[] box, int minZoom, int maxZoom, int centerZoom, String metadataJson, OutputStream outFile, OutputStream scratch,
                      AreaMap.ScratchReader scratchIn, AreaMap.Progress p) throws IOException {
        out.flush();
        PmTiles pm = new PmTiles(scratch, true);
        int bx0 = Geo.tx(box[0], minZoom), bx1 = Geo.tx(box[2], minZoom), by0 = Geo.ty(box[3], minZoom), by1 = Geo.ty(box[1], minZoom);
        int blocks = (bx1 - bx0 + 1) * (by1 - by0 + 1), done = 0;
        double margin = (double) Tiler.BUFFER / Mvt.EXTENT / (1L << minZoom);
        try (RandomAccessFile raf = new RandomAccessFile(spill, "r")) {
            for (int by = by0; by <= by1; by++) for (int bx = bx0; bx <= bx1; bx++) {
                if (p.stopped()) throw new InterruptedIOException("stopped");
                double n0 = 1L << minZoom, cx0 = bx / n0 - margin, cy0 = by / n0 - margin, cx1 = (bx + 1) / n0 + margin, cy1 = (by + 1) / n0 + margin;
                List<Feature> fs = new ArrayList<>();
                for (int i = 0; i < offsets.size; i++) {
                    if (boxes.a[4 * i] > cx1 || boxes.a[4 * i + 2] < cx0 || boxes.a[4 * i + 1] > cy1 || boxes.a[4 * i + 3] < cy0) continue;
                    raf.seek(offsets.a[i]);
                    byte[] rec = new byte[raf.readInt()];
                    raf.readFully(rec);
                    fs.add(decode(rec));
                }
                if (!fs.isEmpty()) block(fs, box, bx, by, minZoom, maxZoom, pm, p);
                p.at("build", ++done, blocks);
            }
        }
        scratch.flush();
        PmTiles.Info info = new PmTiles.Info();
        info.minZoom = minZoom; info.maxZoom = maxZoom; info.bounds = box; info.centerZoom = centerZoom; info.metadataJson = metadataJson;
        p.at("write", 0, 1);
        long[] n = { 0 };
        OutputStream co = new OutputStream() {
            @Override public void write(int b) throws IOException { outFile.write(b); n[0]++; }
            @Override public void write(byte[] b, int off, int len) throws IOException { outFile.write(b, off, len); n[0] += len; }
            @Override public void flush() throws IOException { outFile.flush(); }
        };
        try (InputStream in = scratchIn.open()) { pm.finish(info, co, in); }
        co.flush();
        Made m = new Made(); m.tiles = pm.tiles(); m.bytes = n[0]; m.bounds = box;
        p.at("write", 1, 1);
        return m;
    }

    /** Every tile inside block (bx, by) at minZoom, from minZoom to maxZoom (and inside box). */
    private static void block(List<Feature> fs, double[] box, int bx, int by, int minZoom, int maxZoom, PmTiles pm, AreaMap.Progress p) throws IOException {
        for (int z = minZoom; z <= maxZoom; z++) {
            int s = 1 << (z - minZoom);
            int x0 = Math.max(bx * s, Geo.tx(box[0], z)), x1 = Math.min((bx + 1) * s - 1, Geo.tx(box[2], z));
            int y0 = Math.max(by * s, Geo.ty(box[3], z)), y1 = Math.min((by + 1) * s - 1, Geo.ty(box[1], z));
            if (x0 > x1 || y0 > y1) continue;
            int w = x1 - x0 + 1;
            Map<Integer, List<Feature>> per = new HashMap<>();
            double n = 1L << z, m = (double) Tiler.BUFFER / Mvt.EXTENT;
            for (Feature f : fs) {
                if (f.minZoom > z) continue;
                int fx0 = Math.max(x0, (int) Math.floor(f.minX * n - m)), fx1 = Math.min(x1, (int) Math.floor(f.maxX * n + m));
                int fy0 = Math.max(y0, (int) Math.floor(f.minY * n - m)), fy1 = Math.min(y1, (int) Math.floor(f.maxY * n + m));
                for (int y = fy0; y <= fy1; y++) for (int x = fx0; x <= fx1; x++) per.computeIfAbsent((y - y0) * w + (x - x0), k -> new ArrayList<>()).add(f);
            }
            double tol = z == maxZoom ? 1.0 : 4.0;
            for (Map.Entry<Integer, List<Feature>> e : per.entrySet()) {
                if (p.stopped()) throw new InterruptedIOException("stopped");
                int x = x0 + e.getKey() % w, y = y0 + e.getKey() / w;
                Mvt tile = new Mvt();
                for (Feature f : e.getValue()) {
                    List<int[]> g = Tiler.cut(f, z, x, y, tol);
                    if (g != null) tile.add(f.layer, f.type, f.props, g);
                }
                if (!tile.isEmpty()) pm.add(Geo.tileId(z, x, y), PmTiles.gzip(tile.encode()));
            }
        }
    }

    static final class DoubleList { double[] a = new double[256]; int size; void add(double v) { if (size == a.length) a = java.util.Arrays.copyOf(a, size * 2); a[size++] = v; } }
    static final class LongList { long[] a = new long[64]; int size; void add(long v) { if (size == a.length) a = java.util.Arrays.copyOf(a, size * 2); a[size++] = v; } }
}
