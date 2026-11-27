# Terrain-dependent routing weights

These dimensionless values are author-selected experimental penalties, not monetary installation costs.

Each processed feature exports `layer_type`, `openbaar`, `terrain_type`, `terrain_detail`, and `function`.
`FaceRecord.getTerrainAttributes()` exposes type, detail and function; `isOpenbaar()` exposes the access flag.
Attributes follow the winning source layer through overlay, simplification, parsing, weight transformations and triangulation.
`terrain_detail` and `function` are retained for inspection and future scenarios; the baseline weight uses `terrain_type`.

| Layer | Terrain type | Openbaar | Not openbaar |
|---|---|---:|---:|
| ONBEGROEID | onverhard, zand | 1 | 5 |
| ONBEGROEID | half verhard | 2 | 6 |
| ONBEGROEID | open verharding | 4 | 8 |
| ONBEGROEID | gesloten verharding | 8 | 12 |
| ONBEGROEID | erf, missing or other | 4 | 8 |
| BEGROEID | grasland agrarisch, grasland overig, grasland | 1.5 | 5.5 |
| BEGROEID | bouwland | 2 | 6 |
| BEGROEID | groenvoorziening | 2.5 | 6.5 |
| BEGROEID | struiken, houtwal | 4 | 8 |
| BEGROEID | loofbos, naaldbos, gemengd bos, bos, fruitteelt, boomteelt | 5 | 9 |
| BEGROEID | moeras, rietland | 8 | 12 |
| BEGROEID | missing or other (including heide and transitie) | 4 | 8 |
| WEGEN | onverhard, zand | 2 | 2 |
| WEGEN | half verhard | 3 | 3 |
| WEGEN | open verharding | 5 | 5 |
| WEGEN | gesloten verharding, missing or other | 8 | 8 |
| WATER | greppel, droge sloot (also greppel/droge sloot or droge sloot) | 4 | 4 |
| WATER | any other or missing | 12 | 12 |
| SPOREN | any | 15 | 15 |
| BAG_GEBOUWEN | any | 500 | 500 |
| PERCELEN | fallback area | 1 | 1 |

Semi-paved surfaces use intermediate scenario values (2 for terrain, 3 for roads).
Buildings retain the existing finite penalty of 500; they are not forbidden obstacles.
Unknown layer labels or missing/invalid layer_type/openbaar fail explicitly.

## Source fields

Terrain and road type: `bgt-fysiekVoorkomen`, `fysiek_voorkomen`, `fysiekVoorkomen`, or `class`.
Water and rail type: `bgt-type`, `type`, or `class`.
Detail: `plus-fysiekVoorkomen` / `plus_fysiek_voorkomen`, or `plus-type` / `plus_type` for water and rail.
Function: `functie`, `bgt-functie`, or `function`.
Empty values and known missing-value markers are skipped. Missing classifications use the documented layer fallback.

## Openbaar and overlay

Parcel fallback cells are always labelled openbaar. Buildings and railways are labelled non-public. Other cells are labelled openbaar when they cover a point from `openbaar.geojson`, including a point on the boundary.
Only BEGROEID and ONBEGROEID receive the non-public +4 surcharge.
This remains a point-label proxy, not proof of ownership or installation permission.
Layer precedence is SPOREN, BAG_GEBOUWEN, WATER, BEGROEID, ONBEGROEID, WEGEN, PERCELEN.

## Map and cache versions

Prepared runs use maps produced by `SpatialDataProcessor` from the eight spatial inputs. The map version is `coverage_jts_1.20_terrain_v2` and the graph cache version is `full_geometry_terrain_v2`. Prepared graphs are stored under `experiments/experiment_terrain_v2` in each dataset. Normal, equal and inverse weighting retain each face's terrain and access labels.
