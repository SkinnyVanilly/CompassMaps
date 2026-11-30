#!/usr/bin/env bash
# One Norwegian topographic map file from Kartverket's open data (CC BY 4.0): N50 Kartdata (land cover, contours, water, roads,
# paths, buildings, heights, names) and Turrutebasen (marked foot routes with their names), for one county (fylke) or municipality
# (kommune). Layers: land, contour, water, road, path, trail, building, peak, name (README, "Topographic maps"). Drawn by MyCompass's
# Navigate (js/nav/), not by the base maps.
# Usage: make-topo-no.sh <fylke|kommune> <area code, e.g. 55> <out.pmtiles> [work dir]
# Needs: curl, python3, unzip, ogr2ogr (GDAL 3.6+, OpenFileGDB), tippecanoe 2.17+ (writes .pmtiles).
set -euo pipefail
TYPE="$1"; CODE="$2"; OUT="$(realpath -m "$3")"; WORK="$(realpath -m "${4:-$PWD/work-topo-$CODE}")"
HERE="$(cd "$(dirname "$0")" && pwd)"
N50=ea192681-d039-42ec-b1bc-f3ce04c189ac   # N50 Kartdata
TUR=d1422d17-6d95-4ef1-96ab-8af31744dd63   # Tur- og friluftsruter (Turrutebasen)
mkdir -p "$WORK/dl" "$WORK/gj"

# Geonorge's download API: an order with no e-mail, answered with ready files
order() { # <metadata uuid> <dir>
  python3 - "$1" "$TYPE" "$CODE" "$WORK/dl/$2" <<'PY'
import json, os, subprocess, sys
uuid, typ, code, out = sys.argv[1:]
body = {"email": "", "orderLines": [{"metadataUuid": uuid, "areas": [{"code": code, "type": typ}],
        "projections": [{"code": "25833"}], "formats": [{"name": "FGDB"}]}]}
r = subprocess.run(["curl", "-fsSL", "--max-time", "300", "-X", "POST", "-H", "Content-Type: application/json",
                    "-d", json.dumps(body), "https://nedlasting.geonorge.no/api/order"], capture_output=True, text=True, check=True)
ready = [f for f in json.loads(r.stdout).get("files", []) if f.get("status") == "ReadyForDownload"]
if not ready:
    sys.exit("Geonorge has no ready file for %s %s %s: %s" % (uuid, typ, code, r.stdout[:300]))
os.makedirs(out, exist_ok=True)
for f in ready:
    z = os.path.join(out, f["name"])
    subprocess.run(["curl", "-fsSL", "--retry", "3", "--max-time", "1800", "-o", z, f["downloadUrl"]], check=True)
    subprocess.run(["unzip", "-oq", z, "-d", out], check=True)
    os.remove(z)
PY
}
[ -d "$WORK/dl/n50" ] || order "$N50" n50
[ -d "$WORK/dl/tur" ] || order "$TUR" tur
G=$(ls -d "$WORK"/dl/n50/*.gdb | head -1); T=$(ls -d "$WORK"/dl/tur/*.gdb | head -1)

O=(-f GeoJSONSeq -t_srs EPSG:4326 -lco COORDINATE_PRECISION=6 -dialect sqlite)
quiet() { grep -v organizePolygons || true; }
cd "$WORK/gj"; rm -f ./*.geojsons
ogr2ogr "${O[@]}" contour.geojsons "$G" -sql "select SHAPE, hoyde as ele, cast(hoyde as text) as el, case when hoyde % 100 = 0 then 1 else 0 end as idx, case objtype when 'Forsenkningskurve' then 'dep' when 'Hjelpekurve' then 'aux' else 'c' end as k from \"N50_Høyde_senterlinje\""
ogr2ogr "${O[@]}" land.geojsons "$G" -sql "select SHAPE, case objtype when 'Skog' then 'forest' when 'Myr' then 'marsh' when 'Innsjø' then 'lake' when 'Elv' then 'lake' when 'Havflate' then 'sea' when 'SnøIsbre' then 'glacier' when 'DyrketMark' then 'farm' when 'Tettbebyggelse' then 'town' else 'quarry' end as k from N50_Arealdekke_omrade where objtype in ('Skog','Myr','Innsjø','Elv','Havflate','SnøIsbre','DyrketMark','Tettbebyggelse','Steinbrudd')" 2>&1 | quiet
ogr2ogr "${O[@]}" water.geojsons "$G" -sql "select SHAPE, 'stream' as k from N50_Arealdekke_senterlinje where objtype = 'ElvBekk'"
ogr2ogr "${O[@]}" road.geojsons "$G" -sql "select SHAPE, typeveg as k, vegkategori as cat from N50_Samferdsel_senterlinje where typeveg not in ('sti','traktorveg')"
ogr2ogr "${O[@]}" path.geojsons "$G" -sql "select SHAPE, typeveg as k from N50_Samferdsel_senterlinje where typeveg in ('sti','traktorveg')"
ogr2ogr "${O[@]}" building.geojsons "$G" -sql "select SHAPE, objtype as k from N50_BygningerOgAnlegg_posisjon where objtype in ('Bygning','Turisthytte','Kirke')"
ogr2ogr "${O[@]}" peak.geojsons "$G" -sql "select SHAPE, hoyde as ele, cast(hoyde as text) as el from \"N50_Høyde_posisjon\" where hoyde is not null"
ogr2ogr "${O[@]}" name-parts.geojsons "$G" -sql "select ST_PointOnSurface(SHAPE) as geom, TextString as name, coalesce(navneobjekttype,'') as t, cast(FontSize as int) as size from N50_Stedsnavn_tekstplassering where TextString is not null and TextString <> ''" 2>&1 | quiet
python3 "$HERE/join-names.py" name-parts.geojsons name.geojsons
ogr2ogr "${O[@]}" trail.geojsons "$T" -sql "select f.SHAPE, f.merking as marked, (select i.rutenavn from fotruteinfo_tabell i where i.fotrute_fk = f.lokalid limit 1) as name from fotrute_senterlinje f"

# Detail 9-14 (the app draws past 14); -r1 keeps every point (names, heights) where tippecanoe would thin them at lower zooms
rm -f "$OUT"
tippecanoe -q -o "$OUT" -n "Topo $TYPE $CODE" -N "Kartverket N50 Kartdata and Turrutebasen" -A "© Kartverket (CC BY 4.0)" \
  -Z9 -z14 -r1 --no-tile-size-limit --no-feature-limit --simplification=4 --detect-shared-borders \
  -L'{"file":"land.geojsons","layer":"land"}' -L'{"file":"contour.geojsons","layer":"contour","minzoom":11}' \
  -L'{"file":"water.geojsons","layer":"water","minzoom":12}' -L'{"file":"road.geojsons","layer":"road"}' \
  -L'{"file":"path.geojsons","layer":"path","minzoom":12}' -L'{"file":"trail.geojsons","layer":"trail"}' \
  -L'{"file":"building.geojsons","layer":"building","minzoom":14}' -L'{"file":"peak.geojsons","layer":"peak","minzoom":12}' \
  -L'{"file":"name.geojsons","layer":"name","minzoom":10}' \
  -j '{"contour":["any",["==","idx",1],[">=","$zoom",13]],"name":["any",[">=","size",10],["all",[">=","size",8],[">=","$zoom",12]],["all",[">=","size",7],[">=","$zoom",13]],[">=","$zoom",14]]}'
echo "$OUT: $(stat -c %s "$OUT") bytes"
