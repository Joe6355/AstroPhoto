"""Pack HYG v4.1 coordinates and the optional offline JPEG recognition index."""

import argparse
import csv
import hashlib
from itertools import combinations
import math
from pathlib import Path
import struct


HYG_SHA256 = 'd9f69fd86bbf90a4e4d52b4c5c53eacfa6dfc0bfdef85bfd94f095e0bebe4ebd'
MAX_MAGNITUDE = 7.5
PATTERN_MAGNITUDE = 5.8
VERIFICATION_MAGNITUDE = 6.5
BRIGHT_CHECK_MAGNITUDE = 4.9
PATTERN_NEIGHBOURS = 27
RUSSIAN_NAMES = {
    'Alkaid': 'Алькаид', 'Alioth': 'Алиот', 'Dubhe': 'Дубхе', 'Merak': 'Мерак',
    'Phecda': 'Фекда', 'Megrez': 'Мегрец', 'Mizar': 'Мицар',
    'Polaris': 'Полярная', 'Arcturus': 'Арктур', 'Vega': 'Вега', 'Deneb': 'Денеб',
    'Altair': 'Альтаир', 'Sirius': 'Сириус', 'Capella': 'Капелла', 'Betelgeuse': 'Бетельгейзе',
    'Rigel': 'Ригель', 'Aldebaran': 'Альдебаран', 'Antares': 'Антарес',
    'Procyon': 'Процион', 'Spica': 'Спика', 'Regulus': 'Регул', 'Fomalhaut': 'Фомальгаут',
}


def write_photo_assets(stars, directory):
    count = sum(magnitude <= PATTERN_MAGNITUDE for magnitude, *_ in stars)
    verification_count = sum(magnitude <= VERIFICATION_MAGNITUDE for magnitude, *_ in stars)
    bright_count = sum(magnitude <= BRIGHT_CHECK_MAGNITUDE for magnitude, *_ in stars)
    directions = []
    for _, _, ra, dec, *_ in stars[:count]:
        ra, dec = math.radians(ra), math.radians(dec)
        directions.append((math.cos(dec) * math.cos(ra), math.cos(dec) * math.sin(ra), math.sin(dec)))
    max_dot = math.cos(math.radians(2.5))
    min_dot = math.cos(math.radians(29.0))
    # Store each nearby pair once. The triangles below only visit increasing catalogue indices.
    edges = [{} for _ in directions]
    neighbours = [[] for _ in directions]
    for first, (x, y, z) in enumerate(directions):
        for second in range(first + 1, count):
            nx, ny, nz = directions[second]
            dot = x * nx + y * ny + z * nz
            if min_dot <= dot <= max_dot:
                angle = math.degrees(math.acos(dot))
                edges[first][second] = angle
                neighbours[first].append((angle, second))
                neighbours[second].append((angle, first))

    patterns = []
    for first, nearby in enumerate(neighbours):
        nearby = sorted(second for _, second in sorted(nearby)[:PATTERN_NEIGHBOURS] if second > first)
        for second, third in combinations(nearby, 2):
            other_angle = edges[second].get(third)
            if other_angle is None:
                continue
            opposite = sorted(((other_angle, first), (edges[first][third], second), (edges[first][second], third)))
            (short, a), (mid, b), (long, c) = opposite
            if short + mid - long < 1.0 or min(mid - short, long - mid) < 0.5:
                continue
            key = (int(long * 2) << 14) | (int(mid * 2) << 7) | int(short * 2)
            patterns.append((key, a, b, c))

    index_path = directory / 'photo-star-patterns.bin'
    with index_path.open('wb') as index:
        index.write(struct.pack('>4siiii', b'APS2', count, verification_count, bright_count, len(patterns)))
        for pattern in sorted(patterns):
            index.write(struct.pack('>IHHH', *pattern))

    with (directory / 'photo-star-names.tsv').open('w', encoding='utf-8', newline='\n') as names:
        for index, (_, _, _, _, proper, hip, *_) in enumerate(stars):
            label = RUSSIAN_NAMES.get(proper, proper) if proper else f'HIP {hip}' if hip else ''
            if label:
                names.write(f'{index}\t{label}\n')
    print(f'Packed {len(patterns)} triangles from {count} stars into {index_path.stat().st_size} bytes.')


def write_details(stars, path):
    # One fixed-size record per coordinate, including unlabelled rows. Preserve the
    # exact alignment/recognition order so individual cards can seek by index.
    with path.open('wb') as details:
        details.write(struct.pack('>4sI', b'HYG4', len(stars)))
        for mag, _, _, _, _, _, distance, constellation, spectrum in stars:
            pc = float(distance or 0)
            details.write(struct.pack('>fh3sc', pc if 0 < pc < 100000 else 0,
                                      round(mag * 100), constellation.encode('ascii'),
                                      (spectrum[:1] or '?').encode('ascii')))


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('hyg_csv', type=Path)
    parser.add_argument('destination', type=Path)
    parser.add_argument('--photo-assets', type=Path, help='Write the offline photo index and names in this directory.')
    parser.add_argument('--details', type=Path, help='Write photo-star-details.bin in catalogue order.')
    args = parser.parse_args()
    with args.hyg_csv.open('rb') as source:
        if hashlib.file_digest(source, 'sha256').hexdigest() != HYG_SHA256:
            parser.error('The source must be the pinned HYG v4.1 file in the catalogue attribution.')

    stars = []
    with args.hyg_csv.open(encoding='utf-8-sig', newline='') as source:
        for row in csv.DictReader(source):
            if row['id'] == '0' or not all(row[key] for key in ('mag', 'ra', 'dec')):
                continue
            magnitude, ra_hours, dec = (float(row[key]) for key in ('mag', 'ra', 'dec'))
            if magnitude <= MAX_MAGNITUDE and 0 <= ra_hours < 24 and -90 <= dec <= 90:
                stars.append((magnitude, int(row['id']), ra_hours * 15, dec, row['proper'].strip(), row['hip'].strip(),
                              row['dist'], row['con'], row['spect']))
    stars.sort()
    with args.destination.open('wb') as destination:
        destination.write(struct.pack('>i', len(stars)))
        for _, _, ra_degrees, dec, *_ in stars:
            destination.write(struct.pack('>ff', ra_degrees, dec))
    print(f'Packed {len(stars)} stars into {args.destination.stat().st_size} bytes.')
    if args.photo_assets:
        write_photo_assets(stars, args.photo_assets)
    if args.details:
        write_details(stars, args.details)


if __name__ == '__main__':
    main()
