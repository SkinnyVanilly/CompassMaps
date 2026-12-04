package bridge.core.maps.area;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * One thing drawn on the map: its layer and properties as the map files from CompassMaps have them (Protomaps' basemap layers:
 * earth, water, landuse, roads, buildings, places, with "kind", "kind_detail", "name", "min_zoom"), the zoom it shows from, and its
 * shape in Web Mercator (x, y in [0, 1)): a point, a line, or a polygon (the outer ring first, then its holes).
 */
public final class Feature {
    public static final int POINT = 1, LINE = 2, POLYGON = 3;

    public final String layer;
    public final int type;
    public final int minZoom;
    public final Map<String, Object> props = new LinkedHashMap<>();
    /** Mercator {x0, y0, x1, y1, ...}: one array for a point or a line; the rings of a polygon (outer first). */
    public final double[][] parts;
    public final double minX, minY, maxX, maxY;

    public Feature(String layer, int type, int minZoom, double[][] parts) {
        this.layer = layer; this.type = type; this.minZoom = minZoom; this.parts = parts;
        double a = Double.MAX_VALUE, b = Double.MAX_VALUE, c = -Double.MAX_VALUE, d = -Double.MAX_VALUE;
        for (double[] p : parts) for (int i = 0; i + 1 < p.length; i += 2) {
            a = Math.min(a, p[i]); c = Math.max(c, p[i]); b = Math.min(b, p[i + 1]); d = Math.max(d, p[i + 1]);
        }
        minX = a; minY = b; maxX = c; maxY = d;
    }

    public Feature put(String k, Object v) { if (v != null) props.put(k, v); return this; }

    /** {lon, lat, ...} -> mercator {x, y, ...}. */
    public static double[] project(double[] lonLat) {
        double[] out = new double[lonLat.length];
        for (int i = 0; i + 1 < lonLat.length; i += 2) { out[i] = Geo.mx(lonLat[i]); out[i + 1] = Geo.my(lonLat[i + 1]); }
        return out;
    }

    public static double[][] project(List<double[]> rings) {
        double[][] out = new double[rings.size()][];
        for (int i = 0; i < out.length; i++) out[i] = project(rings.get(i));
        return out;
    }
}
