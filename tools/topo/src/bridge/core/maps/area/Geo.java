package bridge.core.maps.area;

/** Web Mercator and tile numbers (the same tiles every web map uses), and the PMTiles tile id (a Hilbert curve per zoom). */
public final class Geo {
    private Geo() {}

    public static final double MAX_LAT = 85.0511287798066;

    /** Longitude -> x in [0, 1) across the world. */
    public static double mx(double lon) { return (lon + 180.0) / 360.0; }

    /** Latitude -> y in [0, 1) from the top (north). */
    public static double my(double lat) {
        double l = Math.max(-MAX_LAT, Math.min(MAX_LAT, lat));
        double s = Math.sin(Math.toRadians(l));
        return 0.5 - Math.log((1 + s) / (1 - s)) / (4 * Math.PI);
    }

    public static double lon(double mx) { return mx * 360.0 - 180.0; }

    public static double lat(double my) { return Math.toDegrees(Math.atan(Math.sinh(Math.PI * (1 - 2 * my)))); }

    /** The tile column holding longitude lon at zoom z. */
    public static int tx(double lon, int z) { int n = 1 << z; return Math.max(0, Math.min(n - 1, (int) Math.floor(mx(lon) * n))); }

    /** The tile row holding latitude lat at zoom z. */
    public static int ty(double lat, int z) { int n = 1 << z; return Math.max(0, Math.min(n - 1, (int) Math.floor(my(lat) * n))); }

    /** Distance in metres between two points (haversine). */
    public static double metres(double lat1, double lon1, double lat2, double lon2) {
        double r = 6371008.8, p1 = Math.toRadians(lat1), p2 = Math.toRadians(lat2), dp = p2 - p1, dl = Math.toRadians(lon2 - lon1);
        double a = Math.sin(dp / 2) * Math.sin(dp / 2) + Math.cos(p1) * Math.cos(p2) * Math.sin(dl / 2) * Math.sin(dl / 2);
        return 2 * r * Math.asin(Math.min(1, Math.sqrt(a)));
    }

    /** PMTiles v3 tile id: the tiles of all lower zooms, then the Hilbert curve position of (x, y) at zoom z. */
    public static long tileId(int z, long x, long y) {
        if (z > 26) throw new IllegalArgumentException("zoom too large");
        long n = 1L << z;
        if (x < 0 || y < 0 || x >= n || y >= n) throw new IllegalArgumentException("tile outside zoom " + z);
        long acc = ((1L << (2 * z)) - 1) / 3;
        long tx = x, ty = y, d = 0;
        for (long s = n / 2; s > 0; s /= 2) {
            long rx = (tx & s) > 0 ? 1 : 0, ry = (ty & s) > 0 ? 1 : 0;
            d += s * s * ((3 * rx) ^ ry);
            if (ry == 0) {
                if (rx == 1) { tx = s - 1 - (tx & (s - 1)); ty = s - 1 - (ty & (s - 1)); }
                else { tx &= s - 1; ty &= s - 1; }
                long t = tx; tx = ty; ty = t;
            } else { tx &= s - 1; ty &= s - 1; }
        }
        return acc + d;
    }
}
