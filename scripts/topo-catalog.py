"""The catalog after a topographic maps' build: the latest catalog (street maps and earlier topographic maps keep their own url and
date) with this run's entries added or replaced, each given its url in this run's release.

Usage: python3 topo-catalog.py <latest-catalog.json or -> <entries-dir> <repo> <tag> <out.json>
"""
import datetime
import glob
import json
import os
import sys

prev, entries_dir, repo, tag, out = sys.argv[1:]
cat = {"format": 1}
by_id = {}
if prev != "-" and os.path.exists(prev):
    cat = json.load(open(prev, encoding="utf-8"))
    for e in cat.get("files", []):
        by_id[e["id"]] = e
added = 0
for f in sorted(glob.glob(os.path.join(entries_dir, "**", "*.json"), recursive=True)):
    e = json.load(open(f, encoding="utf-8"))
    if not e.get("id", "").startswith("topo-") or "file" not in e:
        continue
    e["url"] = f"https://github.com/{repo}/releases/download/{tag}/{e['file']}"
    by_id[e["id"]] = e
    added += 1
cat["files"] = sorted(by_id.values(), key=lambda e: (e["id"] != "world", e.get("kind") == "topo", e["name"]))
cat["release"] = tag
cat["built"] = datetime.datetime.now(datetime.timezone.utc).strftime("%Y-%m-%dT%H:%M:%SZ")
cat.setdefault("attribution", "© OpenStreetMap contributors (ODbL) · Protomaps")
cat.setdefault("copyright", "https://www.openstreetmap.org/copyright")
json.dump(cat, open(out, "w", encoding="utf-8"), indent=1, ensure_ascii=False)
print(f"{added} topographic maps added to the catalog ({len(by_id)} files in all)")
