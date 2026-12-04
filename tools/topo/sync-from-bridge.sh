#!/usr/bin/env bash
# Copies CompassBridge's map-making code into src/ again, unchanged (after it changed there), so a map made here stays the same as one
# made on the phone. Usage: bash tools/topo/sync-from-bridge.sh /path/to/CompassBridge
set -euo pipefail
B="${1:?the path of a CompassBridge checkout}"/core/src/main/java
D="$(cd "$(dirname "$0")" && pwd)/src"
FILES=(
  bridge/core/Http.java
  bridge/core/JdkHttp.java
  bridge/core/Json.java
  bridge/core/maps/MapCatalog.java
  bridge/core/maps/MapDownload.java
  bridge/core/maps/area/AreaMap.java
  bridge/core/maps/area/Coast.java
  bridge/core/maps/area/Feature.java
  bridge/core/maps/area/Features.java
  bridge/core/maps/area/Geo.java
  bridge/core/maps/area/Mvt.java
  bridge/core/maps/area/Osm.java
  bridge/core/maps/area/PmTiles.java
  bridge/core/maps/area/Rings.java
  bridge/core/maps/area/Tiler.java
  bridge/core/maps/street/Region.java
  bridge/core/maps/topo/BigTiler.java
  bridge/core/maps/topo/ContourMap.java
  bridge/core/maps/topo/Contours.java
  bridge/core/maps/topo/Dem.java
  bridge/core/maps/topo/Kartverket.java
  bridge/core/maps/topo/N50Gml.java
  bridge/core/maps/topo/Png.java
  bridge/core/maps/topo/TopoFeatures.java
  bridge/core/maps/topo/TopoMap.java
  bridge/core/maps/topo/Utm.java
)
for f in "${FILES[@]}"; do mkdir -p "$D/$(dirname "$f")"; cp "$B/$f" "$D/$f"; done
echo "Copied ${#FILES[@]} files from $B"
