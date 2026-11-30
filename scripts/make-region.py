"""Write one country's outline, widened a little, as a GeoJSON region for `pmtiles extract --region`.

Usage: python3 make-region.py <natural-earth-countries.geojson> <ADM0_A3> <out.geojson> [margin_km] [part parts]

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

parts = [shape(ft["geometry"]) for ft in data["features"] if ft["properties"].get("ADM0_A3") == code]
if not parts:
    sys.exit(f"no country with ADM0_A3 = {code} in {src}")

geom = unary_union(parts)
deg = margin_km / 111.0  # about 111 km per degree; wide enough for a margin, also in the north
geom = geom.buffer(deg, resolution=4).simplify(deg / 4)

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
    json.dump({"type": "Feature", "properties": {"ADM0_A3": code}, "geometry": mapping(geom)}, f)

minx, miny, maxx, maxy = geom.bounds
print(json.dumps({"bounds": [round(minx, 4), round(miny, 4), round(maxx, 4), round(maxy, 4)]}))
