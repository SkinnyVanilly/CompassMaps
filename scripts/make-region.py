"""Write one country's (or one state's / province's) outline, widened a little, as a GeoJSON region for `pmtiles extract --region`.

Usage: python3 make-region.py <natural-earth-countries.geojson> <ADM0_A3> <out.geojson> [margin_km] [part parts]
       python3 make-region.py <natural-earth-states-provinces.geojson> <ISO 3166-2, e.g. US-CA> <out.geojson> [margin_km] [part parts]

A code with a dash (US-CA, CA-ON) is a state or province: its outline comes from Natural Earth's admin-1 file
(ne_10m_admin_1_states_provinces), matched by `iso_3166_2`. Neighbouring states overlap by twice the margin, so a path on a
state line is in both files.

The outline comes from Natural Earth (public domain). It is widened by margin_km (default 5) so paths and
coast near the border are not cut off, then simplified to keep the file small.

part / parts (e.g. 1 2): only one band of the country, for a country over GitHub's 2 GiB a file. The bands are equal
slices of latitude over the country's largest landmass (France: the mainland, not its overseas territories); the
first band reaches down to the south pole and the last up to the north pole, so every part of the country is in one
band. Neighbouring bands overlap by 2 km, so nothing at a seam is left out.
"""
import json
import sys

from shapely.geometry import box, mapping, shape
from shapely.ops import unary_union

src, code, out = sys.argv[1], sys.argv[2], sys.argv[3]
margin_km = float(sys.argv[4]) if len(sys.argv) > 4 else 5.0
part, nparts = (int(sys.argv[5]), int(sys.argv[6])) if len(sys.argv) > 6 else (1, 1)

with open(src, encoding="utf-8") as f:
    data = json.load(f)

key = "iso_3166_2" if "-" in code else "ADM0_A3"
parts = [shape(ft["geometry"]) for ft in data["features"] if ft["properties"].get(key) == code]
if not parts:
    sys.exit(f"nothing with {key} = {code} in {src}")

geom = unary_union(parts)
deg = margin_km / 111.0  # about 111 km per degree; wide enough for a margin, also in the north
geom = geom.buffer(deg, resolution=4).simplify(deg / 4)

# Across the date line (Alaska's last Aleutian islands): only the side with the most land, so the file's box is not the whole globe
minx, _, maxx, _ = geom.bounds
if maxx - minx > 180:
    west, east = geom.intersection(box(-180, -90, 0, 90)), geom.intersection(box(0, -90, 180, 90))
    geom = west if west.area >= east.area else east

if nparts > 1:
    polys = list(geom.geoms) if hasattr(geom, "geoms") else [geom]
    main = max(polys, key=lambda p: p.area)
    _, s, _, n = main.bounds
    step, seam = (n - s) / nparts, 2.0 / 111.0
    lo = -90.0 if part == 1 else s + (part - 1) * step - seam
    hi = 90.0 if part == nparts else s + part * step + seam
    geom = geom.intersection(box(-180, lo, 180, hi))
    if geom.is_empty:
        sys.exit(f"part {part} of {nparts} of {code} is empty")

with open(out, "w", encoding="utf-8") as f:
    json.dump({"type": "Feature", "properties": {key: code}, "geometry": mapping(geom)}, f)

minx, miny, maxx, maxy = geom.bounds
print(json.dumps({"bounds": [round(minx, 4), round(miny, 4), round(maxx, 4), round(maxy, 4)]}))
