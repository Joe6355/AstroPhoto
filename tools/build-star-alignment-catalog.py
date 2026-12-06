"""Pack HYG v4.1 J2000 right ascensions and declinations in brightness order."""

import argparse
import csv
import hashlib
from pathlib import Path
import struct


HYG_SHA256 = 'd9f69fd86bbf90a4e4d52b4c5c53eacfa6dfc0bfdef85bfd94f095e0bebe4ebd'
MAX_MAGNITUDE = 7.5


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('hyg_csv', type=Path)
    parser.add_argument('destination', type=Path)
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
                stars.append((magnitude, int(row['id']), ra_hours * 15, dec))
    stars.sort()
    with args.destination.open('wb') as destination:
        destination.write(struct.pack('>i', len(stars)))
        for _, _, ra_degrees, dec in stars:
            destination.write(struct.pack('>ff', ra_degrees, dec))
    print(f'Packed {len(stars)} stars into {args.destination.stat().st_size} bytes.')


if __name__ == '__main__':
    main()
