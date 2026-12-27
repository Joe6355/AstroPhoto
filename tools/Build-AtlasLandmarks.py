"""Pack Natural Earth 1:10m linework for the offline light atlas (standard library).

python tools/Build-AtlasLandmarks.py <source-directory>
Source: https://github.com/nvkelso/natural-earth-vector/tree/v5.1.2/geojson
Public domain: https://www.naturalearthdata.com/about/terms-of-use/
Only generalised visual references. No routing or position claims.
"""
import hashlib
import json
import math
from pathlib import Path
import struct
import sys

FILES = {
    'ne_10m_roads.geojson': '66a0c7b438e92fd124822cc5921cfa11042f48c294ade5e0f03f2c6640fd0248',
    'ne_10m_rivers_lake_centerlines.geojson': 'bb854a900ecbd3b408df46d5e16e3e0f974ba55993f9d8b5c26e855273c0905a',
}
OUTPUT = Path(__file__).resolve().parents[1] / 'app/src/main/assets/atlas-landmarks.bin'
SIDE = 5
COLS = 360 // SIDE
ROWS = 180 // SIDE


def simplify(points):
    """Retain endpoints and bends at roughly 0.6 km tolerance."""
    keep = {0, len(points) - 1}
    stack = [(0, len(points) - 1)]
    while stack:
        first, last = stack.pop()
        x0, y0 = points[first]
        x1, y1 = points[last]
        scale = max(.2, math.cos(math.radians((y0 + y1) / 2)))
        dx, dy = (x1 - x0) * scale, y1 - y0
        length2 = max(1e-14, dx * dx + dy * dy)
        limit = .0055 ** 2
        split = None
        for index in range(first + 1, last):
            x, y = points[index]
            ax, ay = (x - x0) * scale, y - y0
            t = max(0, min(1, (ax * dx + ay * dy) / length2))
            error = (ax - dx * t) ** 2 + (ay - dy * t) ** 2
            if error > limit:
                limit, split = error, index
        if split is not None:
            keep.add(split)
            stack.extend(((first, split), (split, last)))
    return [points[i] for i in sorted(keep)]


def add_path(tiles, kind, points):
    # Assign segments by midpoint, splitting long ones first. A 0.5 degree halo
    # at query time then guarantees uninterrupted joins at tile boundaries.
    previous = None
    run = []

    def flush():
        if run:
            tiles[previous].extend(struct.pack('>H', (kind << 14) | len(run)))
            for x, y in run:
                tiles[previous].extend(struct.pack('>hh', x, y))
            run.clear()

    path = simplify(points)
    for (x0, y0), (x1, y1) in zip(path, path[1:]):
        dx = (x1 - x0 + 180) % 360 - 180
        dy = y1 - y0
        steps = max(1, math.ceil(max(abs(dx), abs(dy))))
        for i in range(steps):
            mx = x0 + dx * (i + .5) / steps
            my = y0 + dy * (i + .5) / steps
            col = math.floor((mx + 180) / SIDE)
            row = min(ROWS - 1, math.floor((90 - my) / SIDE))
            index = row * COLS + col % COLS

            def local(t):
                return (round((x0 + dx * t / steps + 180 - col * SIDE) * 1000),
                        round((90 - y0 - dy * t / steps - row * SIDE) * 1000))

            a, b = local(i), local(i + 1)
            if a == b:
                continue
            if index != previous or len(run) == 16383 or (run and run[-1] != a):
                flush()
            previous = index
            if not run:
                run.append(a)
            run.append(b)
    flush()


def main(folder):
    tiles = [bytearray() for _ in range(COLS * ROWS)]
    for name, digest in FILES.items():
        raw = (folder / name).read_bytes()
        if hashlib.sha256(raw).hexdigest() != digest:
            raise ValueError(f'Unexpected Natural Earth data: {name}')
        for feature in json.loads(raw)['features']:
            attrs = feature['properties']
            if attrs['featurecla'] == 'River':
                kind = 0
            elif attrs['featurecla'] == 'Road' and not attrs['type'].startswith('Ferry'):
                kind = 1 if attrs['scalerank'] <= 5 else 2
            else:
                continue
            geom = feature['geometry']
            lines = geom['coordinates']
            if geom['type'] == 'LineString':
                lines = [lines]
            for line in lines:
                if len(line) > 1:
                    add_path(tiles, kind, line)
    offset = 4 + 4 * (len(tiles) + 1)
    with OUTPUT.open('wb') as out:
        out.write(b'APG1')
        for tile in tiles:
            out.write(struct.pack('>I', offset))
            offset += len(tile)
        out.write(struct.pack('>I', offset))
        for tile in tiles:
            out.write(tile)
    print(OUTPUT.name, offset, hashlib.sha256(OUTPUT.read_bytes()).hexdigest())


if __name__ == '__main__':
    main(Path(sys.argv[1]))
