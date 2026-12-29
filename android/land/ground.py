"""The ground of each country, for the television's pictures of them.

First of three: ground.py lays a country's land out, render.py (Blender)
lights it, pack.py puts the pictures and the places on them into the app's
assets/land. Only needed to make those again:

    python android/land/ground.py WORK de jp nl     (no codes: every country)
    blender -b --factory-startup -P android/land/render.py -- WORK de jp nl
    python android/land/pack.py WORK

Read over HTTP, nothing kept but what is made of it, in WORK:

  - heights: Terrain Tiles on AWS (tilezen/joerd), free to use with the
    credits its docs/attribution.md asks for; About on the TV gives them
  - borders and towns: Natural Earth 1:10m, public domain. Ukraine and Russia
    are taken from its Ukrainian point of view, which is the UN's.

Needs numpy and Pillow.
"""
import concurrent.futures as cf
import io
import json
import math
import os
import re
import sys
import unicodedata
import urllib.request

import numpy as np
from PIL import Image, ImageDraw

HERE = os.path.dirname(os.path.abspath(__file__))
FLAGS = os.path.join(HERE, '..', 'app', 'src', 'main', 'assets', 'flags')
NE = 'https://raw.githubusercontent.com/nvkelso/natural-earth-vector/master/geojson/ne_10m_%s.geojson'
TILE = 'https://s3.amazonaws.com/elevation-tiles-prod/terrarium/%d/%d/%d.png'
N = 1300

ISO = {'uk': 'gb'}
# Drawn as one island, or one country, though Natural Earth keeps them apart.
WITH = {'cy': ['Northern Cyprus', 'Cyprus No Mans Area', 'Dhekelia Sovereign Base Area', 'Akrotiri Sovereign Base Area'],
        'so': ['Somaliland']}
# The part to show, where the rest is an ocean away: west, south, east, north.
BOX = {'us': (-126, 24, -66, 50), 'fr': (-6, 41, 10, 52), 'no': (4, 57, 32, 72), 'nl': (3, 50.5, 7.5, 54),
       'sc': (55.1, -4.95, 56.1, -4.1), 'mu': (57, -20.7, 58, -19.8), 'pt': (-10, 36, -6, 43), 'es': (-10, 35.9, 5, 44),
       'nz': (166, -48, 179, -34), 'cl': (-76, -56, -66, -17), 'ec': (-82, -6, -75, 2), 'gu': (144, 13, 145.2, 13.9),
       'tt': (-62.2, 9.9, -60.3, 11.5), 'co': (-80, -5, -66, 13), 'cr': (-86.2, 8, -82, 11.5), 'au': (112, -44, 154, -9),
       # The atolls round Male: of all of them at once there is nothing to be seen.
       'mv': (72.7, 3.6, 73.8, 4.8)}
# Across the 180th meridian.
EAST = {'ru', 'fj'}

# Towns the providers name that Natural Earth has not, or has under another name.
TOWNS = {
    'us': {'Ashburn': (39.04, -77.49), 'Latham': (42.75, -73.76), 'Secaucus': (40.79, -74.06), 'Bend': (44.06, -121.31),
           'McAllen': (26.20, -98.23), 'Manassas': (38.75, -77.48), 'New York City': (40.71, -74.01), 'Santa Clara': (37.35, -121.96),
           'Nashua': (42.77, -71.47), 'New Jersey': (40.74, -74.17), 'Saint Louis': (38.63, -90.20)},
    'uk': {'London': (51.51, -.13)}, 'de': {'Frankfurt am Main': (50.11, 8.68), 'Frankfurt': (50.11, 8.68)},
    'mo': {'Macao': (22.19, 113.54), 'Macau': (22.19, 113.54)}, 'hk': {'Hong Kong': (22.30, 114.17)},
    'bn': {'Begawan': (4.89, 114.94)}, 'pa': {'Panama': (8.98, -79.52), 'Panama City': (8.98, -79.52)},
    'bs': {'Bahamas': (25.05, -77.35)}, 'mc': {'Monte Carlo': (43.74, 7.43), 'Monaco': (43.73, 7.42)},
    'ua': {'Kyiv': (50.45, 30.52)}, 'li': {'Vaduz': (47.14, 9.52)}, 'im': {'Douglas': (54.15, -4.48)},
    'je': {'Saint Helier': (49.19, -2.11), 'St. Helier': (49.19, -2.11)}, 'mt': {'Valletta': (35.90, 14.51)},
    'sg': {'Singapore': (1.29, 103.85)}, 'il': {'Tel Aviv': (32.08, 34.78), 'Ashdod': (31.80, 34.65)}, 'vn': {'Ho Chi Minh City': (10.78, 106.70), 'Hanoi': (21.03, 105.85)},
    'in': {'Delhi': (28.65, 77.22), 'New Delhi': (28.61, 77.21), 'Mumbai': (19.08, 72.88), 'Bangalore': (12.97, 77.59)},
    'kz': {'Oral': (51.23, 51.37), 'Astana': (51.17, 71.43)}, 'mm': {'Naypyidaw': (19.76, 96.08), 'Yangon': (16.84, 96.17)},
    'mx': {'Queretaro': (20.59, -100.39), 'Mexico': (19.43, -99.13)}, 'ch': {'Zurich': (47.37, 8.54)}, 'lk': {'Colombo': (6.93, 79.86)},
    'ad': {'Les Escaldes': (42.51, 1.54)}, 'ag': {'Saint John': (17.12, -61.85)}, 'ba': {'Novi Travnik': (44.17, 17.66)},
    'lu': {'Steinsel': (49.68, 6.12)},
    'aq': {'Troll': (-72.01, 2.53)}, 'gu': {'Hagatna': (13.48, 144.75)}, 'bm': {'Hamilton': (32.29, -64.78)},
}


def get(url):
    for left in (3, 2, 1, 0):
        try:
            with urllib.request.urlopen(url, timeout=40) as r:
                return r.read()
        except OSError:
            if not left:
                raise


def key(name):
    """A town's name as the app looks it up (LandArt.kt, townKey)."""
    s = unicodedata.normalize('NFD', name.lower())
    return re.sub('[^a-z]', '', ''.join(c for c in s if not unicodedata.combining(c)))


def spread(ring):
    a = np.array(ring)[:, :2]
    x, y = a[:, 0] * np.cos(np.radians(a[:, 1])), a[:, 1]
    return abs(np.dot(x, np.roll(y, 1)) - np.dot(y, np.roll(x, 1))) / 2


def lands(cc, countries, ukraine):
    code = ISO.get(cc, cc).upper()
    out = []
    for f in (ukraine if cc in ('ua', 'ru') else countries)['features']:
        p, geo = f['properties'], f['geometry']
        if code in (p.get('ISO_A2_EH'), p.get('ISO_A2')) or p.get('ADMIN') in WITH.get(cc, []) or p.get('NAME_LONG') in WITH.get(cc, []):
            out += geo['coordinates'] if geo['type'] == 'MultiPolygon' else [geo['coordinates']]
    if cc in EAST:
        out = [[[(q[0] + 360 if q[0] < 0 else q[0], q[1]) for q in r] for r in p] for p in out]
    if cc in BOX:
        w, s, e, n = BOX[cc]
        inside = lambda p: w < np.mean([q[0] for q in p[0]]) < e and s < np.mean([q[1] for q in p[0]]) < n
        out = [p for p in out if inside(p)]
    out.sort(key=lambda p: spread(p[0]), reverse=True)
    return out


def main_land(polys):
    """The largest land, what lies by it, and then the nearest of the rest
    until next to nothing is left out: all of the Bahamas, but not the
    Canaries at the price of a small Spain."""
    def box(p):
        a = np.array(p[0])[:, :2]
        return [a[:, 0].min(), a[:, 1].min(), a[:, 0].max(), a[:, 1].max()]
    total = sum(spread(p[0]) for p in polys)
    b, keep, rest = box(polys[0]), [polys[0]], [(p, box(p)) for p in polys[1:]]
    have = spread(polys[0][0])
    while rest:
        k = math.cos(math.radians((b[1] + b[3]) / 2))
        far = lambda c: math.hypot(max(0, c[0] - b[2], b[0] - c[2]) * k, max(0, c[1] - b[3], b[1] - c[3]))
        i = min(range(len(rest)), key=lambda i: far(rest[i][1]))
        p, c = rest.pop(i)
        if have >= .95 * total and far(c) > .10 * math.hypot((b[2] - b[0]) * k, b[3] - b[1]):
            break
        keep.append(p)
        have += spread(p[0])
        if have < .97 * total or spread(p[0]) > .01 * total:
            b = [min(b[0], c[0]), min(b[1], c[1]), max(b[2], c[2]), max(b[3], c[3])]
    return keep


def make(cc, countries, ukraine, towns, work):
    keep = main_land(lands(cc, countries, ukraine))
    lon = np.concatenate([np.array(p[0])[:, 0] for p in keep])
    lat = np.concatenate([np.array(p[0])[:, 1] for p in keep])
    l0, p0 = math.radians((lon.min() + lon.max()) / 2), math.radians((lat.min() + lat.max()) / 2)
    if cc == 'aq':
        l0, p0 = 0, -math.pi / 2

    # Lambert's equal-area projection, round the middle of the country.
    def there(lo, la):
        lo, la = np.radians(lo) - l0, np.radians(la)
        k = np.sqrt(2 / np.maximum(1e-9, 1 + math.sin(p0) * np.sin(la) + math.cos(p0) * np.cos(la) * np.cos(lo)))
        return k * np.cos(la) * np.sin(lo), k * (math.cos(p0) * np.sin(la) - math.sin(p0) * np.cos(la) * np.cos(lo))

    x, y = there(lon, lat)
    cx, cy = (x.min() + x.max()) / 2, (y.min() + y.max()) / 2
    half = max(x.max() - x.min(), y.max() - y.min()) / 2 * 1.03
    s = np.linspace(-half, half, N)
    gx, gy = np.meshgrid(cx + s, cy - s)
    rho = np.maximum(np.hypot(gx, gy), 1e-12)
    c = 2 * np.arcsin(np.clip(rho / 2, 0, 1))
    la = np.arcsin(np.clip(np.cos(c) * math.sin(p0) + gy * np.sin(c) * math.cos(p0) / rho, -1, 1))
    lo = l0 + np.arctan2(gx * np.sin(c), rho * math.cos(p0) * np.cos(c) - gy * math.sin(p0) * np.sin(c))
    la = np.clip(la, -math.radians(85), math.radians(85))

    im = Image.new('L', (N * 4, N * 4))
    d = ImageDraw.Draw(im)

    def ring(r):
        a = np.array(r)[:, :2]
        u, v = there(a[:, 0], a[:, 1])
        return list(zip((u - cx + half) / (2 * half) * N * 4, (cy + half - v) / (2 * half) * N * 4))
    for p in keep:
        d.polygon(ring(p[0]), fill=255)
        for hole in p[1:]:
            d.polygon(ring(hole), fill=0)
    mask = np.asarray(im.resize((N, N), Image.LANCZOS)).astype(np.float32) / 255

    # Tiles about as fine as the grid, and only those with land on them.
    z = int(np.clip(math.ceil(math.log2(2 * math.pi * N / (256 * 2 * half) * math.cos(min(abs(p0), 1.25)))), 3, 14))
    side = 2 ** z * 256
    px, py = (lo / math.pi + 1) / 2 * side - .5, (1 - np.arcsinh(np.tan(la)) / math.pi) / 2 * side - .5
    x0, y0 = int(px.min() // 256), max(0, int(py.min() // 256))
    m = np.zeros(((int(py.max() // 256) - y0 + 1) * 256 + 1, (int(px.max() // 256) - x0 + 1) * 256 + 1), np.float32)
    on = mask > 0
    need = set(zip((px[on] // 256).astype(int), (py[on] // 256).astype(int)))
    need |= {(a + i, b + j) for a, b in need for i, j in ((1, 0), (0, 1), (1, 1))
             if a + i <= px.max() // 256 and b + j <= py.max() // 256}

    def tile(t):
        a = np.asarray(Image.open(io.BytesIO(get(TILE % (z, t[0] % 2 ** z, t[1])))).convert('RGB')).astype(np.float32)
        m[(t[1] - y0) * 256:(t[1] - y0 + 1) * 256, (t[0] - x0) * 256:(t[0] - x0 + 1) * 256] = \
            a[..., 0] * 256 + a[..., 1] + a[..., 2] / 256 - 32768
    with cf.ThreadPoolExecutor(12) as ex:
        list(ex.map(tile, need))
    u, v = np.clip(px - x0 * 256, 0, m.shape[1] - 2), np.clip(py - y0 * 256, 0, m.shape[0] - 2)
    i, j = u.astype(int), v.astype(int)
    fu, fv = u - i, v - j
    h = (m[j, i] * (1 - fu) + m[j, i + 1] * fu) * (1 - fv) + (m[j + 1, i] * (1 - fu) + m[j + 1, i + 1] * fu) * fv

    at = {}
    mine = {n: q for f in towns.get(ISO.get(cc, cc).upper(), []) for n, q in f}
    for name, (a, b) in {**mine, **TOWNS.get(cc, {})}.items():
        u, v = there(np.array([b + 360 if cc in EAST and b < 0 else b]), np.array([a]))
        u, v = float((u[0] - cx) / half), float((v[0] - cy) / half)
        r, q = int(round((1 - v) / 2 * (N - 1))), int(round((u + 1) / 2 * (N - 1)))
        # On the land in the picture, or on its very shore.
        if 0 <= r < N and 0 <= q < N and mask[max(0, r - 14):r + 15, max(0, q - 14):q + 15].max(initial=0) > .5:
            at[key(name)] = [round(u, 4), round(v, 4)]
    np.savez_compressed(os.path.join(work, cc + '.npz'), h=h.astype(np.float32), m=mask, half=half * 6371000)
    with open(os.path.join(work, cc + '.towns.json'), 'w') as f:
        json.dump(at, f)
    print(cc, 'zoom', z, 'tiles', len(need), 'half', round(half * 6371), 'km', 'towns', len(at), flush=True)


def main():
    # Those with a flag are those there may be a server in; Iran is where many who see this are.
    work, ccs = sys.argv[1], sys.argv[2:] or sorted({f[:2] for f in os.listdir(FLAGS) if f.endswith('.webp')} | {'ir'})
    os.makedirs(work, exist_ok=True)
    ccs = [c for c in ccs if sys.argv[2:] or not os.path.exists(os.path.join(work, c + '.npz'))]
    countries = json.loads(get(NE % 'admin_0_countries'))
    ukraine = json.loads(get(NE % 'admin_0_countries_ukr')) if {'ua', 'ru'} & set(ccs) else None
    towns = {}
    for f in json.loads(get(NE % 'populated_places'))['features']:
        p = {k.upper(): v for k, v in f['properties'].items()}
        q = (p['LATITUDE'], p['LONGITUDE'])
        # Largest last: of two towns with one name, the larger is meant.
        towns.setdefault(p['ISO_A2'], []).append((p.get('POP_MAX') or 0, [(n, q) for n in {p['NAME'], p['NAMEASCII'], p.get('NAME_EN') or p['NAME']} if n]))
    towns = {c: [t for _, t in sorted(v, key=lambda e: e[0])] for c, v in towns.items()}
    bad = []
    for cc in ccs:
        try:
            make(cc, countries, ukraine, towns, work)
        except Exception as e:
            bad.append(cc)
            print(cc, 'FAILED', repr(e), flush=True)
    print('done', len(ccs) - len(bad), 'failed', bad)


if __name__ == '__main__':
    main()
