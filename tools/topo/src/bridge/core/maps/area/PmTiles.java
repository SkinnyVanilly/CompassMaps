package bridge.core.maps.area;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.GZIPOutputStream;

/**
 * Writes a PMTiles v3 file (https://github.com/protomaps/PMTiles/blob/main/spec/v3/spec.md), the format of CompassMaps' map files
 * that MyCompass reads. Tiles are added in tile-id order and written straight to a scratch stream as they come (equal tiles, such
 * as open sea, are stored once); {@link #finish} then writes the header, the directories and the metadata, followed by the tiles.
 */
public final class PmTiles {
    private static final int HEADER = 127, ROOT_MAX = 16384 - HEADER;

    static final class Entry {
        final long tileId; long offset; int length; long runLength;
        Entry(long tileId, long offset, int length, long runLength) { this.tileId = tileId; this.offset = offset; this.length = length; this.runLength = runLength; }
    }

    private final OutputStream scratch;
    private final List<Entry> entries = new ArrayList<>();
    private final Map<String, long[]> seen = new HashMap<>();
    private long dataBytes, addressed, lastId = -1;
    private int contents;
    /** Session 104 (big topographic maps, made a part of the area at a time): tiles may come in any order; finish() sorts them. */
    private final boolean anyOrder;

    /** scratch: where the tile data goes while the map is made (a file in the app's cache, or memory in tests). */
    public PmTiles(OutputStream scratch) { this(scratch, false); }

    /** anyOrder: tiles may be added in any order (each id once); the file is then written as "not clustered", which PMTiles allows. */
    public PmTiles(OutputStream scratch, boolean anyOrder) { this.scratch = scratch; this.anyOrder = anyOrder; }

    /** Adds one tile (its bytes already compressed), ids rising (or in any order, each once, when made with anyOrder). */
    public void add(long tileId, byte[] data) throws IOException {
        if (!anyOrder && tileId <= lastId) throw new IllegalArgumentException("tiles must come in rising id order");
        lastId = tileId;
        addressed++;
        String h = sha(data);
        long[] at = seen.get(h);
        if (at == null) {
            at = new long[] { dataBytes, data.length };
            scratch.write(data);
            dataBytes += data.length;
            contents++;
            seen.put(h, at);
        }
        Entry last = entries.isEmpty() ? null : entries.get(entries.size() - 1);
        if (!anyOrder && last != null && last.offset == at[0] && last.length == at[1] && last.tileId + last.runLength == tileId) { last.runLength++; return; }
        entries.add(new Entry(tileId, at[0], (int) at[1], 1));
    }

    /** anyOrder: the entries sorted by id, equal neighbours joined into runs (a tile added twice is an error). */
    private void sortEntries() throws IOException {
        entries.sort((a, b) -> Long.compare(a.tileId, b.tileId));
        List<Entry> out = new ArrayList<>(entries.size());
        for (Entry e : entries) {
            Entry last = out.isEmpty() ? null : out.get(out.size() - 1);
            if (last != null && last.tileId + last.runLength - 1 >= e.tileId) throw new IOException("a tile was made twice");
            if (last != null && last.offset == e.offset && last.length == e.length && last.tileId + last.runLength == e.tileId) { last.runLength++; continue; }
            out.add(e);
        }
        entries.clear(); entries.addAll(out);
    }

    public int tiles() { return (int) addressed; }

    public long dataBytes() { return dataBytes; }

    /** Info for the header. bounds = {west, south, east, north}. */
    public static final class Info {
        public int minZoom, maxZoom, centerZoom;
        public double[] bounds;
        public String metadataJson;
    }

    /** Writes the whole file to out: the header, the root directory, the metadata, leaf directories, then the tiles from scratchData. */
    public void finish(Info info, OutputStream out, InputStream scratchData) throws IOException {
        if (entries.isEmpty()) throw new IOException("the map has no tiles");
        if (anyOrder) sortEntries();
        byte[] meta = gzip(info.metadataJson.getBytes(StandardCharsets.UTF_8));
        byte[] root, leaves;
        byte[] all = gzip(directory(entries));
        if (all.length <= ROOT_MAX) { root = all; leaves = new byte[0]; }
        else {
            int per = 4096;
            while (true) {
                ByteArrayOutputStream lb = new ByteArrayOutputStream();
                List<Entry> rootEntries = new ArrayList<>();
                for (int i = 0; i < entries.size(); i += per) {
                    List<Entry> part = entries.subList(i, Math.min(entries.size(), i + per));
                    byte[] leaf = gzip(directory(part));
                    rootEntries.add(new Entry(part.get(0).tileId, lb.size(), leaf.length, 0));
                    lb.write(leaf);
                }
                root = gzip(directory(rootEntries));
                leaves = lb.toByteArray();
                if (root.length <= ROOT_MAX) break;
                per *= 2;
            }
        }
        long rootOff = HEADER, metaOff = rootOff + root.length, leafOff = metaOff + meta.length, dataOff = leafOff + leaves.length;
        ByteBuffer h = ByteBuffer.allocate(HEADER).order(ByteOrder.LITTLE_ENDIAN);
        h.put("PMTiles".getBytes(StandardCharsets.US_ASCII)).put((byte) 3);
        h.putLong(rootOff).putLong(root.length).putLong(metaOff).putLong(meta.length).putLong(leafOff).putLong(leaves.length)
            .putLong(dataOff).putLong(dataBytes).putLong(addressed).putLong(entries.size()).putLong(contents);
        h.put((byte) (anyOrder ? 0 : 1)); // clustered: tiles in id order (not when they were added in any order)
        h.put((byte) 2);   // directories and metadata: gzip
        h.put((byte) 2);   // tiles: gzip
        h.put((byte) 1);   // vector tiles (MVT)
        h.put((byte) info.minZoom).put((byte) info.maxZoom);
        double[] b = info.bounds;
        h.putInt(e7(b[0])).putInt(e7(b[1])).putInt(e7(b[2])).putInt(e7(b[3]));
        h.put((byte) info.centerZoom).putInt(e7((b[0] + b[2]) / 2)).putInt(e7((b[1] + b[3]) / 2));
        out.write(h.array());
        out.write(root);
        out.write(meta);
        out.write(leaves);
        byte[] buf = new byte[65536];
        long copied = 0;
        int n;
        while ((n = scratchData.read(buf)) > 0) { out.write(buf, 0, n); copied += n; }
        if (copied != dataBytes) throw new IOException("the map's tile data is incomplete");
    }

    private static int e7(double d) { return (int) Math.round(d * 1e7); }

    /** A directory: count, then tile id deltas, run lengths, lengths, offsets (0 = right after the one before, else offset + 1). */
    static byte[] directory(List<Entry> es) {
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        varint(o, es.size());
        long last = 0;
        for (Entry e : es) { varint(o, e.tileId - last); last = e.tileId; }
        for (Entry e : es) varint(o, e.runLength);
        for (Entry e : es) varint(o, e.length);
        for (int i = 0; i < es.size(); i++) {
            Entry e = es.get(i);
            if (i > 0 && e.offset == es.get(i - 1).offset + es.get(i - 1).length) varint(o, 0);
            else varint(o, e.offset + 1);
        }
        return o.toByteArray();
    }

    static void varint(ByteArrayOutputStream o, long v) {
        while ((v & ~0x7FL) != 0) { o.write((int) ((v & 0x7F) | 0x80)); v >>>= 7; }
        o.write((int) v);
    }

    public static byte[] gzip(byte[] d) throws IOException {
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        try (GZIPOutputStream g = new GZIPOutputStream(o)) { g.write(d); }
        return o.toByteArray();
    }

    private static String sha(byte[] d) {
        try {
            byte[] h = MessageDigest.getInstance("SHA-256").digest(d);
            StringBuilder s = new StringBuilder();
            for (int i = 0; i < 12; i++) s.append(String.format("%02x", h[i]));
            return s.toString() + ":" + d.length;
        } catch (Exception e) { throw new IllegalStateException(e); }
    }
}
