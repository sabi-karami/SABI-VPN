"""The pictures render.py made, cut to the land and small enough to ship, and
where each town is on them: into the app's assets/land. Last of three, see
ground.py.

    python android/land/pack.py WORK [codes]

places.txt has a line for each country, read by Lands in LandArt.kt:

    de 1184 1290|berlin 612 402|frankfurt 251 731

its code, how wide its picture is to how high, and its towns in thousandths of
the picture from the top left, by the name townKey() makes of them.
"""
import json
import os
import sys
from concurrent.futures import ThreadPoolExecutor

from PIL import Image

HERE = os.path.dirname(os.path.abspath(__file__))
OUT = os.path.join(HERE, '..', 'app', 'src', 'main', 'assets', 'land')


def one(work, cc):
    """The two pictures of a country; its line of places.txt, and how much they take."""
    size = 0
    day, night = (Image.open(os.path.join(work, f'{cc}.{n}.png')).convert('RGBA') for n in ('day', 'night'))
    x0, y0, x1, y1 = day.getchannel('A').point(lambda v: 255 if v > 8 else 0).getbbox()
    w, h = x1 - x0, y1 - y0
    # By night there is little to see, and it stays under the day: half as fine will do.
    for name, im, k, q in (('day', day, 1, 72), ('night', night, .6, 62)):
        im = im.crop((x0, y0, x1, y1))
        if k != 1:
            im = im.resize((round(w * k), round(h * k)), Image.LANCZOS)
        to = os.path.join(OUT, f'{cc}.{name}.webp')
        im.save(to, 'WEBP', quality=q, alpha_quality=70, method=6)
        size += os.path.getsize(to)
    with open(os.path.join(work, cc + '.at.json')) as f:
        at = json.load(f)
    W, H = day.size
    towns = sorted((n, round((x * W - x0) / w * 1000), round((y * H - y0) / h * 1000)) for n, (x, y) in at.items() if n)
    return f'{cc} {w} {h}' + ''.join(f'|{n} {x} {y}' for n, x, y in towns), size


def main():
    work = sys.argv[1]
    codes = sys.argv[2:] or sorted(f[:2] for f in os.listdir(work) if f.endswith('.at.json'))
    os.makedirs(OUT, exist_ok=True)
    path = os.path.join(OUT, 'places.txt')
    lines = {}
    if os.path.exists(path):
        with open(path, encoding='ascii') as f:
            lines = {line[:2]: line.rstrip('\n') for line in f if line.strip()}
    with ThreadPoolExecutor(6) as pool:
        made = list(pool.map(lambda cc: one(work, cc), codes))
    lines.update((line[:2], line) for line, _ in made)
    with open(path, 'w', encoding='ascii', newline='\n') as f:
        f.write('\n'.join(lines[c] for c in sorted(lines)) + '\n')
    print(len(codes), 'countries', round(sum(n for _, n in made) / 1e6, 2), 'MB, places', os.path.getsize(path) // 1024, 'KB')


main()
