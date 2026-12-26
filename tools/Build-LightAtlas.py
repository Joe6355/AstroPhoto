"""Convert georeferenced VIIRS observations to an offline, relative lighting index.

Usage: python tools/Build-LightAtlas.py <source-directory>
Dependencies: numpy and rasterio. Inputs are never shipped in the APK.
The index ranks local/surrounding light sources. It is not a photometric sky model.
"""
from collections import defaultdict
from hashlib import sha256
import json
import math
from pathlib import Path
import struct
import sys
import zlib

import numpy as np
import rasterio
from rasterio.windows import Window

SOURCE = Path(sys.argv[1])
OUTPUT = Path(__file__).resolve().parents[1] / 'app/src/main/assets/night-lights.bin'
# T. Hengl, 2025, based on Annual VNL V2 (EOG). CC BY 4.0.
# https://zenodo.org/records/17294744 (only the 2024 annual average)
OBSERVATIONS = 'nightlights.average_viirs.v21_m_500m_s_20240101_20241231_go_epsg4326_v20250904.tif'
# Public domain Natural Earth v5.1.2 land and lakes, 1:50m.
# https://github.com/nvkelso/natural-earth-vector/tree/v5.1.2/geojson
FILES = {
    OBSERVATIONS: 'e6edde68952052f8c53050e2ce7082bab08ddd0e15a696f999215e2d57194c53',
    'ne_50m_land.geojson': 'e874b27a51d146452be360cafb3cc50c86001074a67d534113e6534682f9826b',
    'ne_50m_lakes.geojson': 'd350b75978b26fe839b797c2c529b2fb8f47fb3983c03f4964e36d5df9378a52',
}
W, H, TILE = 14400, 7200, 150
PPD = W / 360.0


def verify_sources():
    for name, expected in FILES.items():
        h = sha256()
        with (SOURCE / name).open('rb') as f:
            for chunk in iter(lambda: f.read(1024 * 1024), b''):
                h.update(chunk)
        if h.hexdigest() != expected:
            raise ValueError('Unexpected source: ' + name)


def fill_regions(grid, name, value):
    """Scan horizontal cell centres, clipping to polygon exteriors minus inner rings."""
    regions = json.loads((SOURCE / name).read_text('utf-8'))['features']
    for region in regions:
        geo = region['geometry']
        polygons = [geo['coordinates']] if geo['type'] == 'Polygon' else geo['coordinates']
        for rings in polygons:
            hits = defaultdict(list)
            for ring in rings:
                p = [((lon + 180) * PPD, (90 - lat) * PPD) for lon, lat in ring]
                for (ax, ay), (bx, by) in zip(p, p[1:]):
                    start = max(0, math.ceil(min(ay, by) - .5))
                    end = min(H, math.ceil(max(ay, by) - .5))
                    for y in range(start, end):
                        x = ax + (y + .5 - ay) * (bx - ax) / (by - ay)
                        hits[y].append(max(0, min(W, math.ceil(x - .5))))
            for y, edges in hits.items():
                edges.sort()
                assert len(edges) % 2 == 0
                for a, b in zip(edges[::2], edges[1::2]):
                    grid[y, a:b] = value


def aggregate(grid):
    """Pool 6x6 source pixels into each 0.025 degree cell, using native GeoTIFF windows."""
    light = np.zeros((H, W), np.uint16)
    with rasterio.Env(GDAL_CACHEMAX=64 * 1024 * 1024), rasterio.open(SOURCE / OBSERVATIONS) as src:
        assert src.crs.to_epsg() == 4326 and src.width == W * 6 and src.transform.c == -180
        assert abs(src.transform.a - 1 / 240) < 1e-10 and abs(src.transform.e + 1 / 240) < 1e-10
        assert src.nodata == -32768
        # Snap the northern edge to the nearest native pixel boundary (error < 0.1 km).
        offset = round((90 - src.transform.f) * 240)
        first = math.ceil(offset / 6)
        end = (offset + src.height) // 6
        grid[:first] = 7
        grid[end:] = 7
        for top in range(first, end, 64):
            height = min(64, end - top)
            samples = src.read(1, window=Window(0, top * 6 - offset, src.width, height * 6))
            samples = samples.reshape(height, 6, W, 6)
            missing = (samples == src.nodata).any(axis=(1, 3))
            summed = samples.sum(axis=(1, 3), dtype=np.int32)
            # Keep sub-cell lights. Saturation is far above the brightest displayed class.
            summed[missing] = 0
            light[top:top + height] = np.clip(summed, 0, 65535)
            grid[top:top + height][missing] = 7
    return light


def estimate(light, grid):
    # Approximate square neighbourhoods of ~3, 11 and 33 km half-width,
    # adjusted for longitude convergence. Use stripes to bound peak RAM.
    for y0 in range(0, H, TILE):
        y1 = y0 + TILE
        latitudes = 90 - (np.arange(y0, y1) + .5) / PPD
        weights = np.maximum(.25, np.cos(np.radians(latitudes)))
        region = grid[y0:y1]
        scores = light[y0:y1].astype(np.float32) * (.35 / 36)
        for radius, strength in ((1, 1.0), (4, .65), (12, .15)):
            xspan = np.rint(radius / weights).astype(int)[:, None]
            pad = int(xspan.max())
            rows = light[np.clip(np.arange(y0 - radius, y1 + radius), 0, H - 1)]
            vertical = np.zeros((len(rows) + 1, W), np.int32)
            np.cumsum(rows, axis=0, dtype=np.int32, out=vertical[1:])
            band = vertical[2 * radius + 1:] - vertical[:-2 * radius - 1]
            horizontal = np.zeros((TILE, W + 2 * pad + 1), np.int64)
            np.cumsum(np.pad(band, ((0, 0), (pad, pad)), mode='wrap'), axis=1, dtype=np.int64, out=horizontal[:, 1:])
            x = np.arange(W)[None, :] + pad
            y = np.arange(TILE)[:, None]
            total = horizontal[y, x + xspan + 1] - horizontal[y, x - xspan]
            mean = total * strength / (36 * (2 * radius + 1) * (2 * xspan + 1))
            np.maximum(scores, mean, out=scores)
        levels = np.digitize(scores, [.04, .4, 2, 12, 60]).astype('uint8') + 1
        np.copyto(region, levels, where=region == 1)
        # Exclude polar areas, where absent samples could otherwise look like ideal sites.
        region[(latitudes < -58) | (latitudes > 75)] = 7


def main():
    verify_sources()
    grid = np.zeros((H, W), np.uint8)
    fill_regions(grid, 'ne_50m_land.geojson', 1)
    fill_regions(grid, 'ne_50m_lakes.geojson', 0)
    estimate(aggregate(grid), grid)
    # Index independent compressed tiles. No full-size bitmap is needed on the phone.
    count = (W // TILE) * (H // TILE)
    temporary = OUTPUT.with_suffix('.tmp')
    with temporary.open('wb') as out:
        out.write(struct.pack('>4sIII', b'APL1', W, H, TILE))
        out.write(bytes(4 * (count + 1)))
        offsets = []
        for y in range(0, H, TILE):
            for x in range(0, W, TILE):
                offsets.append(out.tell())
                out.write(zlib.compress(grid[y:y + TILE, x:x + TILE].tobytes(), level=9))
        offsets.append(out.tell())
        out.seek(16)
        out.write(struct.pack('>' + 'I' * len(offsets), *offsets))
    temporary.replace(OUTPUT)
    print('Cell counts for water, levels 1..6 and no data:', np.bincount(grid.ravel()))
    print(OUTPUT.name, OUTPUT.stat().st_size, sha256(OUTPUT.read_bytes()).hexdigest())


if __name__ == '__main__':
    main()
