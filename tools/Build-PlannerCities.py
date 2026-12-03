"""Build the offline city index from the four GeoNames export files in argv[1]."""
import csv
import gzip
import io
import sys
import zipfile
from pathlib import Path

data = Path(sys.argv[1])
assets = Path(__file__).resolve().parents[1] / 'app/src/main/assets'


def rows(archive, member):
    with zipfile.ZipFile(data / archive) as zipped, zipped.open(member) as raw:
        for line in io.TextIOWrapper(raw, encoding='utf-8'):
            yield line.rstrip('\r\n').split('\t')


cities = {r[0]: r for r in rows('cities15000.zip', 'cities15000.txt') if r[6] == 'P' and r[17]}
for r in rows('RU.zip', 'RU.txt'):
    if r[6] == 'P' and r[17] and (int(r[14] or 0) >= 1000 or r[7].startswith('PPLA')):
        cities[r[0]] = r

with (data / 'admin1CodesASCII.txt').open(encoding='utf-8') as source:
    regions = {r[0]: (r[3], r[1]) for r in csv.reader(source, delimiter='\t')}
needed = cities.keys() | {key for key, _ in regions.values()}
russian = {}
for r in rows('alternateNamesV2.zip', 'alternateNamesV2.txt'):
    if r[2] == 'ru' and r[1] in needed and r[3] and not r[6] and not r[7] and not r[9]:
        priority = (r[4] == '1', r[5] != '1')
        if r[1] not in russian or priority > russian[r[1]][0]:
            russian[r[1]] = (priority, r[3])

output = assets / 'planner-cities.gzip'  # AAPT transparently expands files ending in .gz.
with output.open('wb') as raw, gzip.GzipFile(filename='', fileobj=raw, mode='wb', mtime=0) as packed:
    for r in sorted(cities.values(), key=lambda row: (-int(row[14] or 0), int(row[0]))):
        name = russian.get(r[0], (None, r[1]))[1]
        region_id, region_fallback = regions.get(r[8] + '.' + r[10], ('', ''))
        region = russian.get(region_id, (None, region_fallback))[1]
        fields = (name, r[2] if r[2].casefold() != name.casefold() else '', r[8], region,
                  r[17], f'{float(r[4]):.2f}', f'{float(r[5]):.2f}')
        packed.write(('\t'.join(fields) + '\n').encode('utf-8'))
print(f'{len(cities)} places, {output.stat().st_size} bytes')
