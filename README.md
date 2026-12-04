# CompassMaps

Offline map files for **My Training Compass**: a world backdrop and one file per country, made from
OpenStreetMap data, so the app's maps work with no internet.

Map data © [OpenStreetMap contributors](https://www.openstreetmap.org/copyright) (ODbL), built with
[Protomaps](https://protomaps.com). See [LICENSE](LICENSE).

## What is here

| File | What it is |
|---|---|
| `countries.json` | The list of files to build: the world backdrop and the countries, with their detail level |
| `scripts/build.sh` | Builds every file and publishes them as one GitHub Release with a `catalog.json` |
| `scripts/make-region.py` | A country's outline (Natural Earth), widened 5 km, used to cut the country out |
| `.github/workflows/build-maps.yml` | Runs the build on GitHub, every third month and on demand |
| `.github/workflows/build-topo.yml`, `scripts/topo-*.py`, `tools/topo/` | The topographic maps of whole countries (below) |

The map files themselves are not in the repository: they are files of a **Release**
(e.g. `maps-2026-11-07`), each under GitHub's 2 GiB limit.

## For the app

- The list: `https://github.com/SkinnyVanilly/CompassMaps/releases/latest/download/catalog.json`
- Each entry: `id`, `name`, `file`, `maxzoom`, `bounds` (west, south, east, north), `bytes`, `sha256`,
  `dataDate`, `url` (the file to download).
- The files are [PMTiles](https://docs.protomaps.com/pmtiles/) v3 archives of the Protomaps basemap
  (vector tiles). The countries go to detail 14, where every footpath and track is in; draw them past it.
- Show "© OpenStreetMap contributors" with the map.

## Building

On GitHub: Actions → **Build map files** → Run workflow (optionally only some ids, e.g. `no se`, or
"sizes only"). It cuts each file straight out of the newest Protomaps world build, so the 139 GB world
file is never downloaded, and nothing passes through anyone's computer.

Locally (needs `pmtiles`, Python with `shapely`, and `gh` logged in):

```sh
REPO=SkinnyVanilly/CompassMaps DRY_RUN=1 bash scripts/build.sh   # sizes only
REPO=SkinnyVanilly/CompassMaps ONLY="no" bash scripts/build.sh   # build and upload Norway
```

## Topographic maps (whole countries)

MyCompass session 109, owner: "just have topomaps for whole countries" (Norway: "Kartverket, full"; the others: contour lines,
"automatic for upcoming countries"). Made by **Build topographic maps** (`.github/workflows/build-topo.yml`), one job a map side by side,
into a release `topo-<date>` whose `catalog.json` is the latest one plus these:

- **Norway**: Kartverket's full 1:50 000 map (N50 Kartdata and the marked trails, Turrutebasen), one file a county,
  `topo-no-<county>` (Troms: about 200 MB). © Kartverket (CC BY 4.0).
- **Every other country in `countries.json`**: its contour lines every 20 m inside its outline (widened 15 km), `topo-contours-<id>`,
  from Terrain Tiles' heights (about 25-35 m a pixel). Andorra: 6 MB in 15 s. A country added to `countries.json` gets its own
  automatically: the workflow runs after each **Build map files** and makes the ones the catalog does not have yet.
- Each entry has `kind: "topo"` and names its country under **`topoNe`** (not `ne`, which marks a street map's file: a CompassBridge
  before 0.13.0 would take a topographic file for a part of the street map); the USA's and Canada's are by state / province
  (`adm1`, `area`) and Norway's by county (`area`). CompassBridge 0.13.0's "Maps for MyCompass" card downloads a country's.
- MyCompass draws them on Navigate over the street map, with its own switch.

The map-making code is CompassBridge's own (`tools/topo/src`, AGPL-3.0, copied unchanged; `tools/topo/sync-from-bridge.sh` copies it
again after it changes there), so a file made here is the same as one the phone made. Run: Actions → Build topographic maps → Run
workflow (optionally only some, e.g. `ad no-55`, or only the missing ones). Once a year (20 January) every one is made anew.

## Adding a country

Add a line to `countries.json` with its Natural Earth code (`ADM0_A3`, e.g. `DEU` for Germany) and run the
workflow with only that id. A country over 2 GiB at detail 14 gets `"split": 2` (or more): it is made in parts, bands of
latitude over its largest landmass (`de-1`, `de-2`; the first and last band reach to the poles, so overseas parts are
in one of them; neighbouring parts overlap by 2 km). Each catalog entry says its country (`ne`), so CompassBridge downloads
every part of a country it is asked for, and cuts a country that is not here straight from Protomaps' world build.

**A country by state or province** (the USA, Canada): a line with `"adm1"`, the state's ISO 3166-2 code (`US-CA`), and
`"area"`, its name, is cut by the state's outline from Natural Earth's admin-1 file (`ne_10m_admin_1_states_provinces`), widened 5 km
(neighbouring states overlap). Its catalog entry keeps the country's `ne` and adds `adm1` and `area`, so CompassBridge offers the
states of a country to pick from instead of downloading all of them. A state across the date line (Alaska) keeps its main side.

**North America** (session 106 of MyCompass; owner: "the USA and Canada split by state / province, not latitude"): the 50 states and
the District of Columbia, Canada's 13 provinces and territories, Greenland, Bermuda, Saint Pierre and Miquelon: 68 files, about 17 GB,
measured from the world build of 2026-12-01. Nunavut is 2.5 GB (mostly sea and ice), so in two parts; the largest after it are Québec
1.4 GB, Ontario 1.1, British Columbia 0.9, the Northwest Territories 0.8, Florida 0.6, California 0.5 GB.

A run that builds only some files on a newer data date makes a new release: the latest release's other files stay in its catalog (with
their own url and date) until a run makes them anew.

**Europe** (session 104 of MyCompass): 49 countries, about 29 GB in all, measured from the world build of 2026-11-30:
Germany 2.7 GB and France 2.7 GB in two parts each (1.5 + 1.2 and 1.4 + 1.3 GB), Poland 1.5, Sweden 1.6, Italy 1.4, the
United Kingdom 1.3, Spain 1.2, Ukraine 1.1 GB, the rest under 1 GB. Russia is left out for now: even as one country it is far
over the limit and needs many parts.

## Sizes (OpenStreetMap data of 2026-11-07)

| File | Size |
|---|---|
| World backdrop (detail 6) | 45 MB |
| Norway (with Svalbard) | 1.7 GB |
| Sweden | 1.4 GB |
| Finland | 993 MB |
| Denmark | 293 MB |
| Iceland | 151 MB |
