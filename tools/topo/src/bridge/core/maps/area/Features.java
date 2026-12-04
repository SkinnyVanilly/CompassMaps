package bridge.core.maps.area;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * OpenStreetMap tags -> the layers and kinds of the CompassMaps files (Protomaps' basemap), so MyCompass draws an area map with the
 * same colours as a country map. Only what MyCompass's map style draws is kept: land, sea, lakes and rivers, parks / forest / fields
 * and the like, roads and paths, railways, runways, piers, buildings and town names.
 */
public final class Features {
    private Features() {}

    /** The area's features, in mercator. box = {west, south, east, north}; lang = the phone's language ("nb"), for names. */
    public static List<Feature> of(Osm osm, double[] box, String lang) {
        List<Feature> out = new ArrayList<>();
        // land under everything, then the sea from the coastline
        out.add(new Feature("earth", Feature.POLYGON, 0, new double[][] { Feature.project(Coast.boxRing(box)) }).put("kind", "earth"));
        List<double[]> coast = new ArrayList<>();
        for (Osm.Way w : osm.ways.values()) if ("coastline".equals(w.tags.get("natural"))) coast.add(w.pts);
        for (List<double[]> poly : Coast.sea(coast, box))
            out.add(new Feature("water", Feature.POLYGON, 0, Feature.project(poly)).put("kind", "ocean"));

        for (Osm.Relation r : osm.relations.values()) {
            Area a = area(r.tags);
            if (a == null) continue;
            List<double[]> outers = Rings.join(r.outer), inners = Rings.join(r.inner);
            for (List<double[]> poly : Rings.polygons(outers, inners)) addArea(out, a, r.tags, poly, lang);
        }
        for (Osm.Way w : osm.ways.values()) {
            Map<String, String> t = w.tags;
            // a closed road is a loop unless it says area=yes (a square)
            boolean canBeArea = w.closed() && !"no".equals(t.get("area")) && (!t.containsKey("highway") || "yes".equals(t.get("area")));
            Area a = canBeArea ? area(t) : null;
            if (a != null) {
                List<double[]> poly = new ArrayList<>(); poly.add(w.pts);
                addArea(out, a, t, poly, lang);
                continue;
            }
            Feature f = line(t, w.pts);
            if (f != null) { names(f, t, lang); out.add(f); }
        }
        for (Osm.Node n : osm.nodes.values()) {
            Feature f = place(n);
            if (f != null) { names(f, n.tags, lang); out.add(f); }
        }
        return out;
    }

    /** What an area is drawn as. */
    static final class Area {
        final String layer, kind; final int minZoom;
        Area(String layer, String kind, int minZoom) { this.layer = layer; this.kind = kind; this.minZoom = minZoom; }
    }

    static Area area(Map<String, String> t) {
        String natural = t.get("natural"), landuse = t.get("landuse"), leisure = t.get("leisure"), amenity = t.get("amenity"),
            waterway = t.get("waterway"), aeroway = t.get("aeroway"), boundary = t.get("boundary"), highway = t.get("highway");
        if (t.containsKey("building") && !"no".equals(t.get("building"))) return new Area("buildings", "building", 13);
        if ("water".equals(natural) || "reservoir".equals(landuse) || "basin".equals(landuse) || "riverbank".equals(waterway) || "dock".equals(waterway))
            return new Area("water", "water".equals(natural) && "lake".equals(t.get("water")) ? "lake" : "water", 0);
        if ("glacier".equals(natural)) return new Area("landuse", "glacier", 0);
        if ("wood".equals(natural)) return new Area("landuse", "wood", 0);
        if ("forest".equals(landuse)) return new Area("landuse", "forest", 0);
        if ("national_park".equals(boundary)) return new Area("landuse", "national_park", 0);
        if ("protected_area".equals(boundary)) return new Area("landuse", "protected_area", 0);
        if ("nature_reserve".equals(leisure)) return new Area("landuse", "nature_reserve", 0);
        if ("park".equals(leisure) || "garden".equals(leisure)) return new Area("landuse", "park", 0);
        if ("golf_course".equals(leisure)) return new Area("landuse", "golf_course", 0);
        if ("playground".equals(leisure)) return new Area("landuse", "playground", 0);
        if ("cemetery".equals(landuse) || "grave_yard".equals(amenity)) return new Area("landuse", "cemetery", 0);
        if ("allotments".equals(landuse)) return new Area("landuse", "allotments", 0);
        if ("village_green".equals(landuse)) return new Area("landuse", "village_green", 0);
        if ("grass".equals(landuse) || "meadow".equals(landuse) || "recreation_ground".equals(landuse)) return new Area("landuse", "grass", 0);
        if ("grassland".equals(natural)) return new Area("landuse", "grassland", 0);
        if ("scrub".equals(natural) || "heath".equals(natural)) return new Area("landuse", "scrub", 0);
        if ("beach".equals(natural)) return new Area("landuse", "beach", 0);
        if ("sand".equals(natural)) return new Area("landuse", "sand", 0);
        if ("hospital".equals(amenity)) return new Area("landuse", "hospital", 0);
        if ("school".equals(amenity) || "university".equals(amenity) || "college".equals(amenity)) return new Area("landuse", amenity, 0);
        if ("industrial".equals(landuse)) return new Area("landuse", "industrial", 0);
        if ("military".equals(landuse)) return new Area("landuse", "military", 0);
        if ("aerodrome".equals(aeroway)) return new Area("landuse", "aerodrome", 0);
        if ("zoo".equals(t.get("tourism"))) return new Area("landuse", "zoo", 0);
        if ("pedestrian".equals(highway)) return new Area("landuse", "pedestrian", 13);
        if ("pier".equals(t.get("man_made"))) return new Area("landuse", "pier", 13);
        return null;
    }

    private static void addArea(List<Feature> out, Area a, Map<String, String> t, List<double[]> poly, String lang) {
        Feature f = new Feature(a.layer, Feature.POLYGON, a.minZoom, Feature.project(poly)).put("kind", a.kind);
        if ("buildings".equals(a.layer)) f.put("kind_detail", t.get("building"));
        out.add(f);
        // a named lake gets its name at a point inside it
        if ("water".equals(a.layer) && t.get("name") != null) {
            double[] p = Rings.labelPoint(poly.get(0));
            double size = Math.max(f.maxX - f.minX, f.maxY - f.minY); // of the world's width
            int z = (int) Math.max(9, Math.min(15, Math.round(Math.log(1.0 / 40 / Math.max(size, 1e-9)) / Math.log(2)) + 1));
            Feature l = new Feature("water", Feature.POINT, z, new double[][] { { Geo.mx(p[0]), Geo.my(p[1]) } }).put("kind", a.kind).put("min_zoom", z);
            names(l, t, lang);
            out.add(l);
        }
    }

    static Feature line(Map<String, String> t, double[] pts) {
        String hw = t.get("highway"), rw = t.get("railway"), ww = t.get("waterway"), aw = t.get("aeroway");
        String kind = null, detail = null; int z = 99;
        if (hw != null) {
            detail = hw;
            switch (hw) {
                case "motorway": kind = "highway"; z = 5; break;
                case "motorway_link": kind = "highway"; z = 10; break;
                case "trunk": case "primary": kind = "major_road"; z = 7; break;
                case "secondary": kind = "major_road"; z = 9; break;
                case "tertiary": kind = "major_road"; z = 10; break;
                case "trunk_link": case "primary_link": case "secondary_link": case "tertiary_link": kind = "major_road"; z = 12; break;
                case "residential": case "unclassified": case "living_street": case "road": kind = "minor_road"; z = 12; break;
                case "service": kind = "minor_road"; z = 13; break;
                case "pedestrian": case "footway": case "path": case "cycleway": case "bridleway": case "steps": case "track": case "corridor":
                    kind = "path"; z = "track".equals(hw) ? 12 : 13; break;
                default: return null; // proposed, construction, platforms, raceways …
            }
            if ("service".equals(hw) && t.get("service") != null) detail = "service";
        } else if (rw != null) {
            switch (rw) {
                case "rail": case "light_rail": case "subway": case "narrow_gauge": case "monorail": case "funicular": case "tram":
                    kind = "rail"; detail = rw; z = "rail".equals(rw) ? 8 : 12; break;
                default: return null;
            }
        } else if (ww != null) {
            switch (ww) {
                case "river": return lineFeature("water", "river", null, 9, pts, t);
                case "canal": return lineFeature("water", "river", "canal", 10, pts, t);
                case "stream": case "ditch": case "drain": return lineFeature("water", "stream", ww, 13, pts, t);
                default: return null;
            }
        } else if ("runway".equals(aw) || "taxiway".equals(aw)) {
            kind = "aeroway"; detail = aw; z = "runway".equals(aw) ? 9 : 13;
        } else if ("pier".equals(t.get("man_made"))) {
            kind = "path"; detail = "pier"; z = 13;
        }
        if (kind == null) return null;
        return lineFeature("roads", kind, detail, z, pts, t);
    }

    private static Feature lineFeature(String layer, String kind, String detail, int z, double[] pts, Map<String, String> t) {
        if (t.containsKey("area") && "yes".equals(t.get("area"))) return null;
        Feature f = new Feature(layer, Feature.LINE, z, new double[][] { Feature.project(pts) }).put("kind", kind).put("kind_detail", detail).put("min_zoom", z);
        if ("roads".equals(layer)) {
            if (yes(t.get("bridge"))) f.put("is_bridge", true);
            if (yes(t.get("tunnel"))) f.put("is_tunnel", true);
            if (t.get("ref") != null) f.put("ref", t.get("ref"));
        }
        return f;
    }

    private static boolean yes(String v) { return v != null && !"no".equals(v); }

    static Feature place(Osm.Node n) {
        String p = n.tags.get("place");
        if (p == null || n.tags.get("name") == null) return null;
        int z, rank;
        switch (p) {
            case "city": z = 4; rank = 11; break;
            case "town": z = 7; rank = 9; break;
            case "village": z = 10; rank = 6; break;
            case "hamlet": z = 12; rank = 4; break;
            case "suburb": case "quarter": case "neighbourhood": return null; // MyCompass's style names only towns
            default: return null;
        }
        long pop = 0;
        try { String s = n.tags.get("population"); if (s != null) pop = Long.parseLong(s.replaceAll("[ ,.]", "")); } catch (NumberFormatException ignored) {}
        if (pop >= 1_000_000) rank = Math.max(rank, 13); else if (pop >= 200_000) rank = Math.max(rank, 11); else if (pop >= 50_000) rank = Math.max(rank, 10);
        return new Feature("places", Feature.POINT, z, new double[][] { { Geo.mx(n.lon), Geo.my(n.lat) } })
            .put("kind", "locality").put("kind_detail", p).put("min_zoom", z).put("population_rank", rank);
    }

    /** "name", and the phone's language's and English's when the map has them. */
    static void names(Feature f, Map<String, String> t, String lang) {
        String name = t.get("name");
        if (name == null) return;
        f.put("name", name);
        String l = lang == null ? null : lang.toLowerCase(Locale.ROOT);
        for (String k : new String[] { l == null ? null : "name:" + l, "name:en" }) if (k != null && t.get(k) != null) f.put(k, t.get(k));
    }
}
