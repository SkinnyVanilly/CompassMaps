#!/usr/bin/env python3
"""N50's map text (Stedsnavn_tekstplassering) splits long names over lines ("Angstaur-" / "veggen"): join each piece that ends in "-"
with the nearest piece below it (same text size, starts in lower case, within 2.5 km), drop the height numbers, write one point per name.
Usage: join-names.py <in.geojsons> <out.geojsons>"""
import json, math, sys

rows = []
for line in open(sys.argv[1], encoding="utf-8"):
    line = line.strip().lstrip("\x1e")
    if not line:
        continue
    f = json.loads(line); p = f["properties"]; name = (p.get("name") or "").strip()
    if not name or name.replace(" ", "").replace("-", "").isdigit():
        continue
    rows.append([name, p.get("t") or "", int(p.get("size") or 0), f["geometry"]["coordinates"], False])


def km(a, b):
    return math.hypot((a[0] - b[0]) * math.cos(math.radians(a[1])) * 111.3, (a[1] - b[1]) * 111.3)


tails = [r for r in rows if r[0][:1].islower()]
for h in sorted((r for r in rows if r[0].endswith("-")), key=lambda r: -r[3][1]):
    cand = [(km(h[3], t[3]), t) for t in tails if not t[4] and t[2] == h[2] and t[3][1] <= h[3][1] + 0.002]
    cand = [c for c in cand if c[0] < 2.5]
    if not cand:
        continue
    _, t = min(cand, key=lambda c: c[0])
    t[4] = True
    h[0] = h[0][:-1] + t[0]
    h[3] = [(h[3][0] + t[3][0]) / 2, (h[3][1] + t[3][1]) / 2]

with open(sys.argv[2], "w", encoding="utf-8") as out:
    for r in rows:
        if not r[4]:
            out.write(json.dumps({"type": "Feature", "properties": {"name": r[0], "t": r[1], "size": r[2]},
                                  "geometry": {"type": "Point", "coordinates": r[3]}}, ensure_ascii=False) + "\n")
