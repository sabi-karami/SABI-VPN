"""A country's ground as a thin slab, once by night and once with a low sun on
it. Second of three, see ground.py. Run by Blender (made with 5.2):

    blender -b --factory-startup -P android/land/render.py -- WORK [codes]

Beside the two pictures it writes where each town came to stand in them.
"""
import json
import math
import os
import sys
import time

import bpy
import numpy as np
from mathutils import Vector

W, H, SAMPLES = 1440, 1120, 32
YAW, TILT = math.radians(-8), math.radians(36)
SIDE = .016  # how far down the slab's edge goes


def blur(x, s):
    r = int(3 * s + .5)
    k = np.exp(-np.arange(-r, r + 1) ** 2 / (2 * s * s))
    k /= k.sum()
    for ax in (0, 1):
        p, n = np.pad(x, [(r, r) if i == ax else (0, 0) for i in (0, 1)], 'edge'), x.shape[ax]
        x = sum(w * (p[i:i + n] if ax == 0 else p[:, i:i + n]) for i, w in enumerate(k))
    return x


def heights(z):
    """The land in units of half the picture. Low countries are raised more
    than high ones, or they would be flat; and smoothed more, or their dykes,
    woods and towers would be what is seen."""
    h, land = z['h'].astype(np.float64), z['m'] > .5
    lo, hi = np.percentile(h[land], [2, 99.5])
    rise = max(hi - lo, 1)
    amp = min(.13, max(.115 * min(1.1, (rise / 2500) ** .42), rise / float(z['half'])))
    e = np.where(land, np.clip((h - lo) / rise, -.05, 1.6), 0)
    fine = 1.4 + 2.2 * min(1, max(0, (450 - rise) / 350))
    return land, (.65 * blur(e, fine) + .35 * blur(e, fine * 3)) * amp


def slab(land, e, m):
    n = land.shape[0]
    z = np.where(land, e, -SIDE)
    s = np.linspace(-1, 1, n)
    x, y = np.meshgrid(s, -s)
    co = np.stack([x, y, z], -1).reshape(-1, 3).astype(np.float32)
    near, i = blur(m.astype(np.float64), 1.0) > .02, np.arange(n * n).reshape(n, n)
    ok = near[:-1, :-1] & near[1:, :-1] & near[:-1, 1:] & near[1:, 1:]
    q = np.stack([i[:-1, :-1][ok], i[1:, :-1][ok], i[1:, 1:][ok], i[:-1, 1:][ok]], -1)
    used = np.unique(q)
    to = np.full(n * n, -1)
    to[used] = np.arange(len(used))
    return z, co[used], to[q]


def card():
    """The graphics card, if there is one. Factory settings forget it, so it is asked for each time."""
    pr = bpy.context.preferences.addons['cycles'].preferences
    for kind in ('OPTIX', 'CUDA', 'HIP', 'METAL', 'ONEAPI'):
        try:
            pr.compute_device_type = kind
            pr.get_devices()
            if any(d.type == kind for d in pr.devices):
                break
        except TypeError:
            pass
    for d in pr.devices:
        d.use = d.type != 'CPU'


def scene(co, q):
    bpy.ops.wm.read_factory_settings(use_empty=True)
    card()
    sc = bpy.context.scene
    sc.render.engine = 'CYCLES'
    sc.cycles.device, sc.cycles.samples, sc.cycles.use_denoising = 'GPU', SAMPLES, True
    sc.cycles.denoising_use_gpu = True
    sc.render.resolution_x, sc.render.resolution_y, sc.render.film_transparent = W, H, True
    sc.render.use_persistent_data = True
    sc.view_settings.view_transform = 'AgX'
    sc.render.image_settings.file_format, sc.render.image_settings.color_mode = 'PNG', 'RGBA'
    me = bpy.data.meshes.new('land')
    me.vertices.add(len(co))
    me.vertices.foreach_set('co', co.ravel())
    me.loops.add(len(q) * 4)
    me.loops.foreach_set('vertex_index', q.ravel().astype(np.int32))
    me.polygons.add(len(q))
    me.polygons.foreach_set('loop_start', np.arange(0, len(q) * 4, 4, dtype=np.int32))
    me.update(calc_edges=True)
    ob = bpy.data.objects.new('land', me)
    ob.rotation_euler = (0, 0, YAW)
    sc.collection.objects.link(ob)
    mt = bpy.data.materials.new('stone')
    mt.use_nodes = True
    b = next(n for n in mt.node_tree.nodes if n.type == 'BSDF_PRINCIPLED')
    b.inputs['Base Color'].default_value = (.42, .40, .37, 1)
    b.inputs['Roughness'].default_value = .85
    me.materials.append(mt)
    return sc


def aim(sc, co):
    """The camera as near as all of the land still fits, and where a point falls."""
    cam = bpy.data.cameras.new('cam')
    cam.lens = 62
    o = bpy.data.objects.new('cam', cam)
    o.rotation_euler = (TILT, 0, 0)
    sc.collection.objects.link(o)
    sc.camera = o
    up, back = np.array([0, math.cos(TILT), math.sin(TILT)]), np.array([0, -math.sin(TILT), math.cos(TILT)])
    c, s = math.cos(YAW), math.sin(YAW)
    fx = cam.sensor_width / 2 / cam.lens
    fy = fx * H / W

    def flat(p):
        w = np.stack([p[:, 0] * c - p[:, 1] * s, p[:, 0] * s + p[:, 1] * c, p[:, 2]], -1)
        return w[:, 0], w @ up, w @ back
    x, y, near = flat(co[::max(1, len(co) // 6000)].astype(np.float64))
    for dist in np.arange(2.5, 14, .04):
        cx = cy = 0
        for _ in range(6):
            u, v = (x - cx) / ((dist - near) * fx), (y - cy) / ((dist - near) * fy)
            cx += (u.max() + u.min()) / 2 * dist * fx
            cy += (v.max() + v.min()) / 2 * dist * fy
        if max(abs(u).max(), abs(v).max()) < .99:
            break
    o.location = Vector(back * dist + up * cy + np.array([cx, 0, 0]))

    def at(p):
        a, b, n = flat(np.array([p], np.float64))
        return [float(((a[0] - cx) / ((dist - n[0]) * fx) + 1) / 2), float((1 - (b[0] - cy) / ((dist - n[0]) * fy)) / 2)]
    return at


def sun(sc, azimuth, height, power, soft, colour):
    l = bpy.data.lights.new('sun', 'SUN')
    l.energy, l.angle, l.color = power, math.radians(soft), colour
    a, e = math.radians(azimuth), math.radians(height)
    o = bpy.data.objects.new('sun', l)
    o.rotation_euler = Vector((math.sin(a) * math.cos(e), math.cos(a) * math.cos(e), math.sin(e))).to_track_quat('Z', 'Y').to_euler()
    sc.collection.objects.link(o)
    return o


def main():
    args = sys.argv[sys.argv.index('--') + 1:]
    work = args[0]
    todo = args[1:] or sorted(f[:2] for f in os.listdir(work) if f.endswith('.npz')
                              and not os.path.exists(os.path.join(work, f[:2] + '.at.json')))
    for cc in todo:
        t = time.time()
        z = np.load(os.path.join(work, cc + '.npz'))
        land, e = heights(z)
        top, co, q = slab(land, e, z['m'])
        sc = scene(co, q)
        at = aim(sc, co)
        day = sun(sc, -58, 11, 11, 1.4, (1, .83, .62))
        night = sun(sc, 38, 8, 1.5, 3, (.70, .82, 1))
        w = bpy.data.worlds.new('sky')
        sc.world = w
        w.use_nodes = True
        bg = next(n for n in w.node_tree.nodes if n.type == 'BACKGROUND')
        for name, on, off, light, colour in (('day', day, night, .07, (.45, .62, 1, 1)), ('night', night, day, .012, (.6, .72, 1, 1))):
            on.hide_render, off.hide_render = False, True
            bg.inputs[0].default_value, bg.inputs[1].default_value = colour, light
            sc.render.filepath = os.path.join(work, f'{cc}.{name}.png')
            bpy.ops.render.render(write_still=True)
        n = land.shape[0]
        with open(os.path.join(work, cc + '.towns.json')) as f:
            towns = json.load(f)
        out = {}
        for name, (u, v) in towns.items():
            r, c = (int(np.clip(k, 0, n - 1)) for k in ((1 - v) / 2 * (n - 1), (u + 1) / 2 * (n - 1)))
            out[name] = at((u, v, max(0., float(top[r, c]))))
        with open(os.path.join(work, cc + '.at.json'), 'w') as f:
            json.dump(out, f)
        print('LIT', cc, round(time.time() - t, 1), flush=True)


main()
