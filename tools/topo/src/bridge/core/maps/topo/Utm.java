package bridge.core.maps.topo;

/**
 * UTM (on the GRS80 / WGS84 ellipsoid, as EPSG:25832-25835, ETRS89 / UTM zones 32-35 that Kartverket delivers) -> longitude, latitude.
 * Krüger's series (Karney 2011), good to well under a millimetre within a zone.
 */
public final class Utm {
    private Utm() {}

    private static final double A = 6378137.0, F = 1 / 298.257222101, K0 = 0.9996, E0 = 500000.0;
    private static final double N = F / (2 - F), AA = A / (1 + N) * (1 + N * N / 4 + N * N * N * N / 64);
    private static final double[] BETA = {
        N / 2 - 2 * N * N / 3 + 37 * N * N * N / 96,
        N * N / 48 + N * N * N / 15,
        17 * N * N * N / 480,
    };
    private static final double[] DELTA = {
        2 * N - 2 * N * N / 3 - 2 * N * N * N,
        7 * N * N / 3 - 8 * N * N * N / 5,
        56 * N * N * N / 15,
    };

    /** The zone of an EPSG code 25832-25835 (also 32632-32635, WGS84 / UTM north), or 0. */
    public static int zoneOf(int epsg) {
        if (epsg >= 25828 && epsg <= 25838) return epsg - 25800;
        if (epsg >= 32601 && epsg <= 32660) return epsg - 32600;
        return 0;
    }

    /** {lon, lat} of easting / northing in zone (north). */
    public static double[] toLonLat(int zone, double easting, double northing) {
        double xi = northing / (K0 * AA), eta = (easting - E0) / (K0 * AA);
        double xi1 = xi, eta1 = eta;
        for (int j = 1; j <= 3; j++) {
            xi1 -= BETA[j - 1] * Math.sin(2 * j * xi) * Math.cosh(2 * j * eta);
            eta1 -= BETA[j - 1] * Math.cos(2 * j * xi) * Math.sinh(2 * j * eta);
        }
        double chi = Math.asin(Math.sin(xi1) / Math.cosh(eta1));
        double lat = chi;
        for (int j = 1; j <= 3; j++) lat += DELTA[j - 1] * Math.sin(2 * j * chi);
        double lon0 = Math.toRadians(zone * 6 - 183);
        double lon = lon0 + Math.atan(Math.sinh(eta1) / Math.cos(xi1));
        return new double[] { Math.toDegrees(lon), Math.toDegrees(lat) };
    }
}
