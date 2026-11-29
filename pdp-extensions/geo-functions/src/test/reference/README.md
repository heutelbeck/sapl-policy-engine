# Reference cases for the function library geo

`geo_reference.py` writes `src/test/resources/conformance/geo-natural-earth.cases`: calls of the library functions on real country polygons and what they must return. The expectations do not come from the library. Planar ones are computed with GEOS through Shapely. Geodesic ones are computed with the inverse formulae of Vincenty on WGS 84, over densely sampled edges that are straight in longitude and latitude.

## Data

Natural Earth 5.1.2, public domain (https://www.naturalearthdata.com/about/terms-of-use/). The files are not part of the repository. The script refuses any other version.

| File | SHA-256 |
| --- | --- |
| `ne_10m_admin_0_countries.geojson` | `239eec57ac17f100a11e2536cffc56752c318b50ae765b0918ff7aab4ce8f255` |
| `ne_50m_admin_0_countries.geojson` | `3e458fc036ad0a66411f2c1e6cac49c5d7bfb81cb1123bc513b22511a2b7fdeb` |
| `ne_110m_admin_0_countries.geojson` | `6866c877d39cba9c357620878839b336d569f8c662d3cfab4cb1dbe2d39c977f` |
| `ne_10m_populated_places_simple.geojson` | `fd3fa867a320cbd5c5b6bb5bc550afeec2939fb2cef688e508007282a55ac42f` |

Each file is at `https://raw.githubusercontent.com/nvkelso/natural-earth-vector/v5.1.2/geojson/<file>`.

## Writing the cases

Needed: Python 3.14 with Shapely 2.2.0 on GEOS 3.14.1. Run from the module directory, with the downloaded files in `/tmp/natural-earth`:

```
nix-shell -p "python3.withPackages (packages: [ packages.shapely ])" --run "python3 src/test/reference/geo_reference.py /tmp/natural-earth src/test/resources/conformance/geo-natural-earth.cases"
```

The same data always gives the same file.
