package bridge.core.maps.topo;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import bridge.core.maps.area.Coast;
import bridge.core.maps.area.Feature;
import bridge.core.maps.area.Geo;
import bridge.core.maps.area.Osm;
import bridge.core.maps.area.Rings;

/**
 * OpenStreetMap's outdoor features -> the layers of a topographic map file, the same layers and fields as CompassMaps' topo files made
 * from Kartverket's data (land, water, road, path, trail, building, peak, name; contour comes from Contours), so MyCompass's Navigate
 * draws a map made here exactly like one made from a national mapping agency's data.
 */
public final class TopoFeatures {
    private TopoFeatures() {}

    public static List<Feature> of(Osm osm, double[] box, boolean buildings) {
        List<Feature> out = new ArrayList<>();
        // the sea from the coastline
        List<double[]> coast = new ArrayList<>();
        for (Osm.Way w : osm.ways.values()) if ("coastline".equals(w.tags.get("natural"))) coast.add(w.pts);
        for (List<double[]> poly : Coast.sea(coast, box)) out.add(new Feature("land", Feature.POLYGON, 0, Feature.project(poly)).put("k", "sea"));

        for (Osm.Relation r : osm.relations.values()) {
            String route = r.tags.get("route");
            if ("hiking".equals(route) || "foot".equals(route)) {
                String name = r.tags.get("name");
                for (double[] l : r.outer) out.add(new Feature("trail", Feature.LINE, 9, new double[][] { Feature.project(l) }).put("marked", "JA").put("name", name));
                continue;
            }
            String k = land(r.tags);
            if (k == null) continue;
            for (List<double[]> poly : Rings.polygons(Rings.join(r.outer), Rings.join(r.inner))) addLand(out, k, r.tags, poly);
        }
        for (Osm.Way w : osm.ways.values()) {
            Map<String, String> t = w.tags;
            String k = w.closed() && !t.containsKey("highway") ? land(t) : null;
            if (k != null) { List<double[]> poly = new ArrayList<>(); poly.add(w.pts); addLand(out, k, t, poly); continue; }
            if (buildings && t.containsKey("building") && !"no".equals(t.get("building")) && w.closed()) {
                double[] p = Rings.labelPoint(w.pts);
                out.add(new Feature("building", Feature.POINT, 14, new double[][] { { Geo.mx(p[0]), Geo.my(p[1]) } }).put("k", "Bygning"));
                continue;
            }
            Feature f = line(t, w.pts);
            if (f != null) out.add(f);
        }
        for (Osm.Node n : osm.nodes.values()) point(out, n);
        return out;
    }

    /** What an area is on a topographic map (the "k" of the land layer), or null. */
    static String land(Map<String, String> t) {
        String natural = t.get("natural"), landuse = t.get("landuse"), waterway = t.get("waterway");
        if ("wood".equals(natural) || "forest".equals(landuse)) return "forest";
        if ("wetland".equals(natural)) return "marsh";
        if ("water".equals(natural) || "reservoir".equals(landuse) || "basin".equals(landuse) || "riverbank".equals(waterway)) return "lake";
        if ("glacier".equals(natural)) return "glacier";
        if ("farmland".equals(landuse) || "meadow".equals(landuse) || "orchard".equals(landuse)) return "farm";
        if ("residential".equals(landuse) || "commercial".equals(landuse) || "retail".equals(landuse)) return "town";
        if ("quarry".equals(landuse)) return "quarry";
        return null;
    }

    private static void addLand(List<Feature> out, String k, Map<String, String> t, List<double[]> poly) {
        Feature f = new Feature("land", Feature.POLYGON, 0, Feature.project(poly)).put("k", k);
        out.add(f);
        if ("lake".equals(k) && t.get("name") != null) { // a lake's name inside it, in the water names' style
            double[] p = Rings.labelPoint(poly.get(0));
            double size = Math.max(f.maxX - f.minX, f.maxY - f.minY);
            int z = (int) Math.max(11, Math.min(14, Math.round(Math.log(1.0 / 40 / Math.max(size, 1e-9)) / Math.log(2)) + 2));
            out.add(new Feature("name", Feature.POINT, z, new double[][] { { Geo.mx(p[0]), Geo.my(p[1]) } }).put("name", t.get("name")).put("t", "vann").put("size", 7));
        }
    }

    static Feature line(Map<String, String> t, double[] pts) {
        String hw = t.get("highway"), ww = t.get("waterway");
        double[][] g = { Feature.project(pts) };
        if (ww != null) {
            if ("river".equals(ww) || "canal".equals(ww)) return new Feature("water", Feature.LINE, 10, g).put("k", "river");
            if ("stream".equals(ww) || "ditch".equals(ww) || "drain".equals(ww)) return new Feature("water", Feature.LINE, 12, g).put("k", "stream");
            return null;
        }
        if (hw == null || "yes".equals(t.get("area"))) return null;
        switch (hw) {
            case "path": case "footway": case "bridleway": case "steps": case "cycleway":
                return new Feature("path", Feature.LINE, 12, g).put("k", "sti");
            case "track":
                return new Feature("path", Feature.LINE, 12, g).put("k", "traktorveg");
            case "motorway": case "trunk": case "motorway_link": case "trunk_link":
                return new Feature("road", Feature.LINE, 9, g).put("k", "enkelBilveg").put("cat", "E");
            case "primary": case "primary_link":
                return new Feature("road", Feature.LINE, 9, g).put("k", "enkelBilveg").put("cat", "R");
            case "secondary": case "tertiary": case "secondary_link": case "tertiary_link":
                return new Feature("road", Feature.LINE, 10, g).put("k", "enkelBilveg").put("cat", "F");
            case "residential": case "unclassified": case "living_street": case "road": case "service":
                return new Feature("road", Feature.LINE, 12, g).put("k", "enkelBilveg").put("cat", "K");
            default: return null;
        }
    }

    /** Summits (height, and the name as a mountain's), huts, and place names. */
    static void point(List<Feature> out, Osm.Node n) {
        Map<String, String> t = n.tags;
        double[][] at = { { Geo.mx(n.lon), Geo.my(n.lat) } };
        String natural = t.get("natural"), place = t.get("place"), tourism = t.get("tourism"), name = t.get("name");
        if ("peak".equals(natural) || "hill".equals(natural) || "volcano".equals(natural)) {
            Integer ele = ele(t.get("ele"));
            if (ele != null) out.add(new Feature("peak", Feature.POINT, 12, at).put("ele", ele).put("el", String.valueOf(ele)));
            if (name != null) out.add(new Feature("name", Feature.POINT, 12, at).put("name", name).put("t", "fjell").put("size", 8));
            return;
        }
        if ("alpine_hut".equals(tourism) || "wilderness_hut".equals(tourism)) {
            out.add(new Feature("building", Feature.POINT, 12, at).put("k", "Turisthytte"));
            if (name != null) out.add(new Feature("name", Feature.POINT, 12, at).put("name", name).put("t", "turisthytte").put("size", 8));
            return;
        }
        if (place != null && name != null) {
            int size, z;
            switch (place) {
                case "city": size = 13; z = 9; break;
                case "town": size = 11; z = 10; break;
                case "village": size = 9; z = 11; break;
                case "hamlet": size = 7; z = 13; break;
                case "locality": case "isolated_dwelling": case "farm": size = 6; z = 14; break;
                default: return;
            }
            out.add(new Feature("name", Feature.POINT, z, at).put("name", name).put("t", place).put("size", size));
        }
    }

    /** "1234", "1234 m", "1234.5" -> 1234; anything else -> null. */
    static Integer ele(String s) {
        if (s == null) return null;
        String v = s.trim().replace(',', '.').replaceAll("\\s*m$", "");
        try { double d = Double.parseDouble(v); return d > -500 && d < 9000 ? (int) Math.round(d) : null; } catch (NumberFormatException e) { return null; }
    }
}
