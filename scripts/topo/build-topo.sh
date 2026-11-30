#!/usr/bin/env bash
# Builds the topographic map files in topo.json and publishes them in the release "topo" (files replaced in place) with
# topo-catalog.json, which CompassBridge lists (releases/download/topo/topo-catalog.json). That release is never marked "latest":
# releases/latest must stay the base maps' release (the bridge reads catalog.json from there).
#
# Needs: curl, python3, unzip, ogr2ogr (GDAL), tippecanoe 2.17+, gh (logged in through GH_TOKEN), sha256sum.
# Env:   REPO (owner/name), ONLY (optional, space-separated ids), DRY_RUN=1 (build and print sizes, upload nothing).
set -euo pipefail
REPO="${REPO:?set REPO=owner/name}"; ONLY="${ONLY:-}"; DRY_RUN="${DRY_RUN:-0}"
WORK="${WORK:-$PWD/work-topo}"; TAG=topo
HERE="$(cd "$(dirname "$0")" && pwd)"; ROOT="$(cd "$HERE/../.." && pwd)"
MAX_ASSET=$((2 * 1024 * 1024 * 1024 - 1))
mkdir -p "$WORK/out" "$WORK/prev"; ENTRIES="$WORK/entries.jsonl"; : > "$ENTRIES"
TODAY=$(date -u +%Y-%m-%d)

if [ "$DRY_RUN" != 1 ]; then
  if gh release view "$TAG" --repo "$REPO" >/dev/null 2>&1; then
    gh release download "$TAG" --repo "$REPO" --pattern topo-catalog.json --dir "$WORK/prev" --clobber 2>/dev/null || true
  else
    gh release create "$TAG" --repo "$REPO" --latest=false --title "Topographic maps" \
      --notes "Topographic map files for My Training Compass's Navigate. Norway: © Kartverket (CC BY 4.0), N50 Kartdata and Turrutebasen. See LICENSE."
  fi
fi

wanted() { [ -z "$ONLY" ] || [[ " $ONLY " == *" $1 "* ]]; }
python3 -c 'import json,sys; [print(r["id"], r["source"], r["area"], r["code"], r["maxzoom"]) for r in json.load(open(sys.argv[1]))["regions"]]' "$ROOT/topo.json" |
while read -r id source area code mz; do
  wanted "$id" || continue
  out="$WORK/out/$id.pmtiles"
  echo "::group::$id ($source $area $code)"
  case "$source" in
    kartverket) bash "$HERE/make-topo-no.sh" "$area" "$code" "$out" "$WORK/src-$id" ;;
    *) echo "::error::unknown source $source"; exit 1 ;;
  esac
  bytes=$(stat -c %s "$out")
  if [ "$bytes" -gt "$MAX_ASSET" ]; then echo "::error::$id is over GitHub's 2 GiB limit"; exit 1; fi
  sha=$(sha256sum "$out" | cut -d' ' -f1)
  if [ "$DRY_RUN" != 1 ]; then gh release upload "$TAG" "$out" --repo "$REPO" --clobber; fi
  python3 - "$ROOT/topo.json" "$id" "$out" "$bytes" "$sha" "$TODAY" "$REPO" "$TAG" >> "$ENTRIES" <<'PY'
import json, struct, sys
cfg, rid, path, size, sha, date, repo, tag = sys.argv[1:]
r = next(x for x in json.load(open(cfg))["regions"] if x["id"] == rid)
h = open(path, "rb").read(127)                       # PMTiles v3 header: zooms at 100-101, the box (e7 degrees) at 102-117
assert h[:7] == b"PMTiles" and h[7] == 3, "not a PMTiles v3 file"
w, s, e, n = (v / 1e7 for v in struct.unpack_from("<iiii", h, 102))
f = rid + ".pmtiles"
print(json.dumps({"id": rid, "name": r["name"], "kind": "topo", "file": f, "maxzoom": h[101], "bounds": [round(w, 5), round(s, 5), round(e, 5), round(n, 5)],
                  "bytes": int(size), "sha256": sha, "dataDate": date, "attribution": r["attribution"],
                  "url": f"https://github.com/{repo}/releases/download/{tag}/{f}"}, ensure_ascii=False))
PY
  [ "$DRY_RUN" = 1 ] || rm -f "$out"
  echo "::endgroup::"
done

python3 - "$ENTRIES" "$WORK/out/topo-catalog.json" "$WORK/prev/topo-catalog.json" <<'PY'
import datetime, json, os, sys
by = {}
if os.path.exists(sys.argv[3]):                      # a run that built only some regions keeps the others in the list
    for e in json.load(open(sys.argv[3])).get("files", []): by[e["id"]] = e
for l in open(sys.argv[1]):
    if l.strip(): e = json.loads(l); by[e["id"]] = e
cat = {"format": 1, "kind": "topo", "built": datetime.datetime.now(datetime.timezone.utc).strftime("%Y-%m-%dT%H:%M:%SZ"),
       "files": sorted(by.values(), key=lambda e: e["name"])}
json.dump(cat, open(sys.argv[2], "w"), indent=1, ensure_ascii=False)
print(json.dumps(cat, indent=1, ensure_ascii=False))
PY
[ "$DRY_RUN" = 1 ] && exit 0
gh release upload "$TAG" "$WORK/out/topo-catalog.json" --repo "$REPO" --clobber
gh release edit "$TAG" --repo "$REPO" --latest=false
echo "Published the topographic maps in the release $TAG"
