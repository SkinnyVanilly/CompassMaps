package bridge.core.maps.topo;

import java.io.IOException;

import bridge.core.maps.area.Geo;

/**
 * Heights for a topographic map: Terrain Tiles (Mapzen's elevation tiles, kept on AWS's open data: free, no account), Terrarium
 * PNGs where a pixel's colour is the height, (R * 256 + G + B / 256) - 32768 metres. The tiles of a box at one zoom are stitched into
 * one grid of heights, smoothed a little so contour lines do not zigzag on the pixels.
 * Sources behind the tiles (SRTM, national elevation models, …) ask to be named: see ATTRIBUTION.
 */
public final class Dem {
    private Dem() {}

    public static final String TERRARIUM = "https://s3.amazonaws.com/elevation-tiles-prod/terrarium/%d/%d/%d.png";
    public static final String ATTRIBUTION = "Elevation: Terrain Tiles (Mapzen, on AWS; sources include SRTM, GMTED2010, national elevation models)";
    /** The widest grid kept in memory (pixels a side); a bigger box gets a coarser zoom. */
    public static final int MAX_SIDE = 2600;

    public interface Tiles {
        /** The PNG of tile z/x/y, or null when there is none (then that part of the grid is left without heights). */
        byte[] get(int z, int x, int y) throws IOException;
    }

    /** Heights over a block of whole tiles: pixel (i, j) is global pixel (px0 + i, py0 + j) at zoom z; NaN = no height. */
    public static final class Grid {
        public final int z, px0, py0, w, h;
        public final float[] ele;
        Grid(int z, int px0, int py0, int w, int h) { this.z = z; this.px0 = px0; this.py0 = py0; this.w = w; this.h = h; this.ele = new float[w * h]; }
        public float at(int i, int j) { return ele[j * w + i]; }
        /** Pixel centre (i may be fractional) -> mercator x / y in [0, 1). */
        public double mx(double i) { return (px0 + i + 0.5) / (256.0 * (1L << z)); }
        public double my(double j) { return (py0 + j + 0.5) / (256.0 * (1L << z)); }
    }

    public static float height(int rgb) { return (((rgb >> 16) & 0xff) * 256 + ((rgb >> 8) & 0xff) + (rgb & 0xff) / 256f) - 32768f; }

    /** About 25 m a pixel where the place is (so 20 m contours are sound), at most MAX_SIDE pixels across the box, zoom 10-13. */
    public static int zoomFor(double[] box) {
        double lat = (box[1] + box[3]) / 2;
        int z = (int) Math.ceil(Math.log(156543.03 * Math.cos(Math.toRadians(lat)) / 25.0) / Math.log(2));
        z = Math.max(10, Math.min(13, z));
        while (z > 10 && side(box, z) > MAX_SIDE) z--;
        return z;
    }

    static int side(double[] box, int z) {
        return Math.max(Geo.tx(box[2], z) - Geo.tx(box[0], z) + 1, Geo.ty(box[1], z) - Geo.ty(box[3], z) + 1) * 256;
    }

    /** The tiles of box at zoom z: {x, y} pairs. */
    public static int[][] tiles(double[] box, int z) {
        int x0 = Geo.tx(box[0], z), x1 = Geo.tx(box[2], z), y0 = Geo.ty(box[3], z), y1 = Geo.ty(box[1], z);
        int[][] out = new int[(x1 - x0 + 1) * (y1 - y0 + 1)][];
        int k = 0;
        for (int y = y0; y <= y1; y++) for (int x = x0; x <= x1; x++) out[k++] = new int[] { x, y };
        return out;
    }

    /** The stitched, lightly smoothed heights of box at zoom z. */
    public static Grid grid(double[] box, int z, Tiles src) throws IOException {
        return grid(z, Geo.tx(box[0], z), Geo.ty(box[3], z), Geo.tx(box[2], z), Geo.ty(box[1], z), src);
    }

    /** The stitched, lightly smoothed heights of the tiles x0..x1, y0..y1 at zoom z (ContourMap: a block with a ring around it). */
    public static Grid grid(int z, int x0, int y0, int x1, int y1, Tiles src) throws IOException {
        Grid g = new Grid(z, x0 * 256, y0 * 256, (x1 - x0 + 1) * 256, (y1 - y0 + 1) * 256);
        java.util.Arrays.fill(g.ele, Float.NaN);
        int[] size = new int[2];
        for (int ty = y0; ty <= y1; ty++) for (int tx = x0; tx <= x1; tx++) {
            byte[] png = src.get(z, tx, ty);
            if (png == null) continue;
            int[] px = Png.rgb(png, size);
            if (size[0] != 256 || size[1] != 256) throw new IOException("an elevation tile is not 256 x 256");
            int ox = (tx - x0) * 256, oy = (ty - y0) * 256;
            for (int j = 0; j < 256; j++) for (int i = 0; i < 256; i++) g.ele[(oy + j) * g.w + ox + i] = height(px[j * 256 + i]);
        }
        smooth(g);
        return g;
    }

    /** One pass of a 3 x 3 average (heights without a value are left out). */
    static void smooth(Grid g) {
        float[] a = g.ele, out = new float[a.length];
        for (int j = 0; j < g.h; j++) for (int i = 0; i < g.w; i++) {
            float c = a[j * g.w + i];
            if (Float.isNaN(c)) { out[j * g.w + i] = c; continue; }
            float s = 0; int n = 0;
            for (int dj = -1; dj <= 1; dj++) for (int di = -1; di <= 1; di++) {
                int x = i + di, y = j + dj;
                if (x < 0 || y < 0 || x >= g.w || y >= g.h) continue;
                float v = a[y * g.w + x];
                if (!Float.isNaN(v)) { s += v; n++; }
            }
            out[j * g.w + i] = s / n;
        }
        System.arraycopy(out, 0, a, 0, a.length);
    }
}
