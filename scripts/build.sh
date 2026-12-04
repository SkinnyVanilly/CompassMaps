#!/usr/bin/env bash
# Builds the map files and publishes them as one GitHub Release with a catalog.json.
# Runs on GitHub Actions (.github/workflows/build-maps.yml); the map data never passes through anyone's computer.
#
# Needs: pmtiles (go-pmtiles), python3 with shapely, gh (logged in through GH_TOKEN), curl, sha256sum.
# Env:   REPO (owner/name), ONLY (optional, space-separated country ids to build, e.g. "no se"), DRY_RUN=1 (sizes only).
set -euo pipefail

REPO="${REPO:?set REPO=owner/name}"
ONLY="${ONLY:-}"
DRY_RUN="${DRY_RUN:-0}"
WORK="${WORK:-$PWD/work}"
NE_URL="https://raw.githubusercontent.com/nvkelso/natural-earth-vector/v5.1.2/geojson/ne_10m_admin_0_countries.geojson"
NE1_URL="https://raw.githubusercontent.com/nvkelso/natural-earth-vector/v5.1.2/geojson/ne_10m_admin_1_states_provinces.geojson"
MAX_ASSET=$((2 * 1024 * 1024 * 1024 - 1)) # GitHub release files must be under 2 GiB

mkdir -p "$WORK/regions" "$WORK/out"
rm -rf "$WORK/prev" "$WORK/prev-latest"

# The newest Protomaps world build (OpenStreetMap data, ODbL)
BUILD_KEY=$(curl -fsS https://build-metadata.protomaps.dev/builds.json | python3 -c 'import json,sys; print(json.load(sys.stdin)[-1]["key"])')
SRC="https://build.protomaps.com/${BUILD_KEY}"
DATA_DATE="${BUILD_KEY%.pmtiles}"                                  # e.g. 20261107
DATA_DATE="${DATA_DATE:0:4}-${DATA_DATE:4:2}-${DATA_DATE:6:2}"     # e.g. 2026-11-07
TAG="maps-${DATA_DATE}"
echo "Source: $SRC  ->  release $TAG"

[ -f "$WORK/ne.geojson" ] || curl -fsSL -o "$WORK/ne.geojson" "$NE_URL"
# states and provinces (the USA and Canada are made one state / province a file), fetched only when one is wanted
if ONLY="$ONLY" python3 -c 'import json,os,sys; o=os.environ.get("ONLY","").split(); sys.exit(0 if any(c.get("adm1") and (not o or c["id"] in o) for c in json.load(open("countries.json"))["countries"]) else 1)'; then
  [ -f "$WORK/ne1.geojson" ] || curl -fsSL -o "$WORK/ne1.geojson" "$NE1_URL"
fi

ENTRIES="$WORK/entries.jsonl"; : > "$ENTRIES"

if [ "$DRY_RUN" != 1 ]; then
  if gh release view "$TAG" --repo "$REPO" >/dev/null 2>&1; then
    echo "Release $TAG already exists: adding / replacing files in it"
    rm -rf "$WORK/prev"; mkdir -p "$WORK/prev"
    gh release download "$TAG" --repo "$REPO" --pattern catalog.json --dir "$WORK/prev" 2>/dev/null || true
    # and the latest release's list (the topographic maps' build, build-topo.yml, publishes its own release): kept too
    mkdir -p "$WORK/prev-latest"
    gh release download --repo "$REPO" --pattern catalog.json --dir "$WORK/prev-latest" 2>/dev/null || true
  else
    # a new release: the files of the latest one stay in the list (a run that builds only some files must not drop the others;
    # their entries keep their own url and dataDate) until a later run makes them anew
    mkdir -p "$WORK/prev"
    gh release download --repo "$REPO" --pattern catalog.json --dir "$WORK/prev" 2>/dev/null || true
    gh release create "$TAG" --repo "$REPO" --title "Maps from OpenStreetMap data of $DATA_DATE" \
      --notes "Offline map files for My Training Compass. Map data © OpenStreetMap contributors (ODbL), built with Protomaps. See LICENSE." \
      --draft
  fi
fi

# build_one <id> <name> <file> <maxzoom> <bounds-json> [extract args...]
build_one() {
  local id="$1" name="$2" file="$3" maxzoom="$4" bounds="$5"; shift 5
  local out="$WORK/out/$file"
  echo "::group::$name ($file, detail $maxzoom)"
  if [ "$DRY_RUN" = 1 ]; then
    pmtiles extract "$SRC" "$out" --maxzoom="$maxzoom" --download-threads=4 --dry-run "$@" 2>&1 | tail -1
    echo "::endgroup::"; return
  fi
  pmtiles extract "$SRC" "$out" --maxzoom="$maxzoom" --download-threads=4 "$@" 2>&1 | tail -2
  local bytes sha
  bytes=$(stat -c %s "$out")
  if [ "$bytes" -gt "$MAX_ASSET" ]; then
    echo "::error::$name is $bytes bytes, over GitHub's 2 GiB limit: split it into parts or lower its maxzoom in countries.json"
    rm -f "$out"; echo "::endgroup::"; return 1
  fi
  pmtiles verify "$out" >/dev/null
  sha=$(sha256sum "$out" | cut -d' ' -f1)
  gh release upload "$TAG" "$out" --repo "$REPO" --clobber
  rm -f "$out"
  python3 - "$id" "$name" "$file" "$maxzoom" "$bounds" "$bytes" "$sha" "$DATA_DATE" "$REPO" "$TAG" "${NE:-}" "${ADM1:-}" "${AREA:-}" >> "$ENTRIES" <<'PY'
import json, sys
i, name, file, mz, bounds, size, sha, date, repo, tag, ne, adm1, area = sys.argv[1:]
e = {"id": i, "name": name, "file": file, "maxzoom": int(mz), "bounds": json.loads(bounds),
     "bytes": int(size), "sha256": sha, "dataDate": date,
     "url": f"https://github.com/{repo}/releases/download/{tag}/{file}"}
if ne: e["ne"] = ne  # the country's Natural Earth code (ADM0_A3): CompassBridge matches a chosen country to this file by it
if adm1:             # one state / province of a country made that way (the USA, Canada): CompassBridge lets you pick which
    e["adm1"] = adm1; e["area"] = area
print(json.dumps(e, ensure_ascii=False))
PY
  echo "::endgroup::"
}

wanted() { [ -z "$ONLY" ] || [[ " $ONLY " == *" $1 "* ]]; }

# World backdrop
W_FILE=$(python3 -c 'import json; print(json.load(open("countries.json"))["world"]["file"])')
W_ZOOM=$(python3 -c 'import json; print(json.load(open("countries.json"))["world"]["maxzoom"])')
if wanted world; then build_one world "World backdrop" "$W_FILE" "$W_ZOOM" '[-180,-85.05,180,85.05]'; fi

# Countries
# (tab-separated, as a name has spaces; adm1 and area are "-" for a whole country)
python3 -c 'import json; [print("\t".join(str(x) for x in (c["id"], c["ne"], c["maxzoom"], c.get("split", 1), c.get("adm1", "-"), c.get("area", "-"), c["name"]))) for c in json.load(open("countries.json"))["countries"]]' |
while IFS=$'\t' read -r id ne mz split adm1 area name; do
  wanted "$id" || continue
  # a state or province (the USA, Canada): its own outline, from Natural Earth's admin-1 file
  src="$WORK/ne.geojson"; code="$ne"
  if [ "$adm1" != "-" ]; then src="$WORK/ne1.geojson"; code="$adm1"; else adm1=""; area=""; fi
  # one over GitHub's 2 GiB a file is made in parts (countries.json "split"): <id>-1 … <id>-n, each a band of latitude
  for part in $(seq 1 "$split"); do
    pid="$id"; pname="$name"
    if [ "$split" -gt 1 ]; then pid="$id-$part"; pname="$name (part $part of $split)"; fi
    region="$WORK/regions/$pid.geojson"
    bounds=$(python3 scripts/make-region.py "$src" "$code" "$region" 5 "$part" "$split" | python3 -c 'import json,sys; print(json.dumps(json.load(sys.stdin)["bounds"]))')
    NE="$ne" ADM1="$adm1" AREA="$area" build_one "$pid" "$pname" "$pid.pmtiles" "$mz" "$bounds" --region="$region"
  done
done

[ "$DRY_RUN" = 1 ] && exit 0

# catalog.json: what the app lists (fetched from releases/latest/download/catalog.json)
python3 - "$ENTRIES" "$DATA_DATE" "$TAG" "$WORK/out/catalog.json" "$WORK/prev/catalog.json" "$WORK/prev-latest/catalog.json" <<'PY'
import json, os, sys, datetime
by_id = {}
for prev in (sys.argv[6], sys.argv[5]):  # a re-run that built only some files keeps the others in the list (the latest's, then this tag's)
    if os.path.exists(prev):
        for e in json.load(open(prev)).get("files", []): by_id[e["id"]] = e
for l in open(sys.argv[1]):
    if l.strip():
        e = json.loads(l); by_id[e["id"]] = e
entries = sorted(by_id.values(), key=lambda e: (e["id"] != "world", e["name"]))
cat = {"format": 1, "release": sys.argv[3], "dataDate": sys.argv[2],
       "built": datetime.datetime.now(datetime.timezone.utc).strftime("%Y-%m-%dT%H:%M:%SZ"),
       "attribution": "© OpenStreetMap contributors (ODbL) · Protomaps",
       "copyright": "https://www.openstreetmap.org/copyright",
       "files": entries}
json.dump(cat, open(sys.argv[4], "w"), indent=1, ensure_ascii=False)
PY
gh release upload "$TAG" "$WORK/out/catalog.json" --repo "$REPO" --clobber
gh release edit "$TAG" --repo "$REPO" --draft=false --latest
echo "Published $TAG with $(wc -l < "$ENTRIES") map files"
