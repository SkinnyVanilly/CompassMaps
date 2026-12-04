"""Which topographic maps to build: the workflow's matrix (.github/workflows/build-topo.yml).

Usage: python3 topo-plan.py <countries.json> <norway-counties.jsonl> <latest-catalog.json or -> > matrix.json
Env:   ONLY (optional, space-separated: country ids as in countries.json, "no" for all of Norway's counties, "no-<county>" for one),
       MISSING_ONLY=1 (only those the latest catalog has no topographic map of: a country added to countries.json gets its own
       automatically after the street maps' build).

Every country in countries.json gets the contour lines of its outline ("topo-contours-<id>"), automatically, so a country added there
gets its topographic map too; Norway instead gets Kartverket's full map, one file a county ("topo-no-<county>", MyCompass session 109,
owner: "Kartverket, full").
"""
import json
import os
import sys

countries = json.load(open(sys.argv[1], encoding="utf-8"))["countries"]
counties = [json.loads(l) for l in open(sys.argv[2], encoding="utf-8") if l.strip()]
have = set()
if sys.argv[3] != "-" and os.path.exists(sys.argv[3]):
    have = {e["id"] for e in json.load(open(sys.argv[3], encoding="utf-8")).get("files", [])}
only = os.environ.get("ONLY", "").split()
missing_only = os.environ.get("MISSING_ONLY", "0") == "1"


def wanted(*keys):
    return not only or any(k in only for k in keys)


items = []
for c in countries:
    if c["ne"] == "NOR":
        continue  # Kartverket's map, below
    if not wanted(c["id"]):
        continue
    tid = "topo-contours-" + c["id"]
    if missing_only and tid in have:
        continue
    items.append({"kind": "contours", "id": c["id"], "tid": tid, "name": c.get("area") or c["name"], "label": c.get("area") or c["name"],
                  "ne": c["ne"], "adm1": c.get("adm1", "-"), "area": c.get("area", "-")})
for k in counties:
    tid = "topo-no-" + k["code"]
    if not wanted("no", "no-" + k["code"]):
        continue
    if missing_only and tid in have:
        continue
    items.append({"kind": "kartverket", "id": "no-" + k["code"], "tid": tid, "name": k["name"], "label": k["name"] + " (Kartverket)",
                  "ne": "NOR", "adm1": "-", "area": k["name"], "code": k["code"]})

if len(items) > 256:
    sys.exit(f"{len(items)} maps: over the 256 jobs one run can take; build some with ONLY")
print(json.dumps({"include": items}, ensure_ascii=False))
