/* The home screen widget's ring, played through by the same mercury as the
   desktop's (app/ui/mercury.js) and written down as drawables. A launcher runs
   no code of ours, only animations it is handed ready made.

       node android/mercury.mjs

   Each drawing is turned with a group and changes shape inside it, so that
   what is between two of them is as near a circle as they are. */
import { writeFileSync } from 'node:fs';
import { createRequire } from 'node:module';
import { fileURLToPath } from 'node:url';

const { Mercury, smooth } = createRequire(import.meta.url)('../app/ui/mercury.js');
const into = fileURLToPath(new URL('app/src/main/res/drawable/', import.meta.url));

const HEAD = '<?xml version="1.0" encoding="utf-8"?>\n<!-- Written by android/mercury.mjs: change it there. -->\n';
const NS = 'xmlns:android="http://schemas.android.com/apk/res/android"';
const FRAME = 'android:width="64dp" android:height="64dp" android:viewportWidth="100" android:viewportHeight="100"';
const num = (v) => String(+v.toFixed(3));

const middle = (m) => {
  let sum = 0;
  for (let i = 0; i < m.x.length - 1; i++) sum += m.x[i];
  return sum / (m.x.length - 1);
};
const shot = (m, many = 34) => {
  const turn = middle(m);
  const [ring, moon] = m.parts();
  return { turn, ring: m.outline(ring, many, turn), moon: m.outline(moon, 9, turn) };
};
// Points by angle and distance from the middle. The ring is all round where it
// is turned to, and the moon ahead of that.
const by = (least) => ([x, y]) => {
  const a = Math.atan2(x - 50, 50 - y) * 180 / Math.PI;
  return [a < least ? a + 360 : a, Math.hypot(x - 50, y - 50)];
};
const polar = { ring: by(-180), moon: by(0) };
const flat = ([a, r]) => [50 + r * Math.sin(a * Math.PI / 180), 50 - r * Math.cos(a * Math.PI / 180)];
const path = (s) => smooth(s.ring) + smooth(s.moon);
const run = (m, seconds) => { const n = Math.ceil(seconds / 0.002); for (let i = 0; i < n; i++) m.step(seconds / n); };

const vector = (inner, ns = ` ${NS}`) => `<vector${ns} ${FRAME}>\n${inner}\n</vector>`;
const still = (state) => {
  const m = new Mercury(state);
  const [ring, moon] = m.parts();
  const d = smooth(m.outline(ring, 60)) + smooth(m.outline(moon, 12));
  return HEAD + vector(`    <path android:fillColor="#FFFFFFFF" android:pathData="${d}" />`) + '\n';
};

const inline = (name, body) => `<aapt:attr name="android:${name}">\n${body}\n</aapt:attr>`;
const group = (name, turn, inner) =>
  `<group android:name="${name}" android:pivotX="50" android:pivotY="50" android:rotation="${num(turn)}">\n${inner}\n</group>`;
/* A path through each of these shapes in turn, each by its time. */
const morphs = (shots, times) => shots.slice(1).map((s, i) => `<objectAnimator android:propertyName="pathData" android:valueType="pathType" android:startOffset="${times[i]}" android:duration="${times[i + 1] - times[i]}" android:interpolator="@android:interpolator/linear"
    android:valueFrom="${path(shots[i])}"
    android:valueTo="${path(s)}" />`).join('\n');
const turning = (turns, ms, wait) => {
  const base = turns[0];
  const frames = turns.map((t, i) =>
    `<keyframe android:fraction="${num(i / (turns.length - 1))}" android:value="${num(t)}" />`).join('\n');
  return { base, xml: `<objectAnimator android:duration="${ms}"${wait ? ` android:startOffset="${wait}" android:repeatCount="infinite"` : ''} android:interpolator="@android:interpolator/linear">
<propertyValuesHolder android:propertyName="rotation" android:valueType="floatType">
${frames}
</propertyValuesHolder>
</objectAnimator>` };
};
const file = (drawable, targets) => HEAD
  + `<animated-vector ${NS}\n    xmlns:aapt="http://schemas.android.com/aapt">\n`
  + inline('drawable', drawable) + '\n'
  + targets.map(([name, body]) => `<target android:name="${name}">\n${inline('animation', body)}\n</target>`).join('\n')
  + '\n</animated-vector>\n';

/* Going round. It has found its stride after some laps, and from then on one
   is like the next; what little is left between them is spread over the lap.
   An animation of a path has two ends and no middle, so the lap is as many
   paths as there are pieces, each shown for its own and repeated with it.
   Before the first of them it gets going from where it rests, once. */
function lap(pieces, before) {
  const m = new Mercury('off');
  m.set('busy');
  run(m, 14);
  // Of many laps, the one that ends most nearly as it began.
  let best = null;
  for (let tries = 0; tries < 80; tries++) {
    const from = Mercury.copy(m), start = middle(m), rel = (q) => Array.from(q.x, (x) => x - middle(q));
    const was = rel(from), speeds = Array.from(m.v);
    let steps = 0;
    while (middle(m) < start + 360) { m.step(0.002); steps++; }
    const apart = Math.max(...rel(m).map((x, i) => Math.abs(x - was[i]) + 0.05 * Math.abs(m.v[i] - speeds[i])));
    if (!best || apart < best.apart) best = { apart, from, seconds: steps * 0.002 };
    run(m, 0.11);
  }
  const { from, seconds } = best;
  const shots = [];
  for (let i = 0; i <= pieces; i++) { shots.push(shot(from, 26)); run(from, seconds / pieces); }
  const first = shots[0], end = shots[pieces];
  const off = (a, b) => a.map((p, i) => [b[i][0] - p[0], b[i][1] - p[1]]);
  const dr = off(first.ring, end.ring), dm = off(first.moon, end.moon);
  const worst = Math.max(...dr.concat(dm).map(([x, y]) => Math.hypot(x, y)));
  const back = end.turn - first.turn - 360;
  shots.forEach((s, i) => {
    const u = i / pieces;
    s.turn -= back * u;
    s.ring = s.ring.map((p, k) => [p[0] - dr[k][0] * u, p[1] - dr[k][1] * u]);
    s.moon = s.moon.map((p, k) => [p[0] - dm[k][0] * u, p[1] - dm[k][1] * u]);
  });
  console.log(`lap ${seconds.toFixed(3)} s, seam ${worst.toFixed(2)} and ${back.toFixed(1)} degrees`);

  // The run-up: from rest to where the lap begins, its last third drawn over
  // to be exactly there.
  const start = new Mercury('off');
  start.set('busy');
  const probe = Mercury.copy(start);
  let steps = 0;
  const goal = first.turn - Math.floor(first.turn / 360) * 360 + 360;
  while (middle(probe) < goal) { probe.step(0.002); steps++; }
  const upSeconds = steps * 0.002, ups = [shot(start, 26)];
  for (let i = 1; i <= before; i++) { run(start, upSeconds / before); ups.push(shot(start, 26)); }
  const last = ups[before], rest = first.turn - goal;
  const part = ['ring', 'moon'], far = {};
  for (const k of part) far[k] = off(last[k].map(polar[k]), first[k].map(polar[k]));
  ups.forEach((s, i) => {
    const u = Math.max(0, (i / before - 0.4) / 0.6), w = u * u * (3 - 2 * u);
    s.turn += w * (goal - last.turn);
    for (const k of part) s[k] = s[k].map(polar[k]).map((p, i) => flat([p[0] + far[k][i][0] * w, p[1] + far[k][i][1] * w]));
  });
  console.log(`run-up ${upSeconds.toFixed(3)} s, drawn over by ${Math.max(...part.flatMap((k) => far[k]).map(([a]) => Math.abs(a))).toFixed(1)} degrees`);

  const ms = Math.round(seconds * 1000), wait = Math.round(upSeconds * 1000);
  const turn = turning(shots.map((s) => s.turn - rest), ms, wait);
  const up = turning(ups.map((s) => s.turn), wait);
  // Out of sight until its turn: Android shows what an animation begins with
  // while it is still waiting to.
  const targets = [['start', up.xml], ['orbit', turn.xml],
    ['lap', `<objectAnimator android:propertyName="scaleX" android:valueType="floatType" android:valueFrom="0" android:valueTo="1" android:startOffset="${wait}" android:duration="1" />`],
    ['up', `<set android:ordering="together">
${morphs(ups, ups.map((_, i) => Math.round(wait * i / before)))}
<objectAnimator android:propertyName="fillAlpha" android:valueType="floatType" android:valueFrom="1" android:valueTo="0" android:startOffset="${wait}" android:duration="1" />
</set>`]];
  const paths = [];
  for (let i = 0; i < pieces; i++) {
    const a = i / pieces, b = (i + 1) / pieces, lip = 0.012;
    paths.push(`<path android:name="p${i}" android:fillColor="#FFFFFFFF" android:fillAlpha="0" android:pathData="${path(shots[i])}" />`);
    const seen = [[0, i ? 0 : 1], ...(i ? [[a - lip, 0], [a, 1]] : []), [b, 1], ...(i < pieces - 1 ? [[b + lip, 0], [1, 0]] : [])];
    targets.push([`p${i}`, `<set android:ordering="together">
<objectAnimator android:propertyName="pathData" android:valueType="pathType" android:startOffset="${wait}" android:duration="${ms}" android:repeatCount="infinite"
    android:valueFrom="${path(shots[i])}"
    android:valueTo="${path(shots[i + 1])}">
${inline('interpolator', `<pathInterpolator android:pathData="M0,0${i ? `L${num(a)},0` : ''}L${num(b)},1${i < pieces - 1 ? 'L1,1' : ''}" />`)}
</objectAnimator>
<objectAnimator android:startOffset="${wait}" android:duration="${ms}" android:repeatCount="infinite" android:interpolator="@android:interpolator/linear">
<propertyValuesHolder android:propertyName="fillAlpha" android:valueType="floatType">
${seen.map(([t, v]) => `<keyframe android:fraction="${num(t)}" android:value="${v}" />`).join('\n')}
</propertyValuesHolder>
</objectAnimator>
</set>`]);
  }
  return file(vector(group('start', up.base, `<path android:name="up" android:fillColor="#FFFFFFFF" android:pathData="${path(ups[0])}" />`)
    + `\n<group android:name="lap" android:scaleX="0">\n${group('orbit', turn.base, paths.join('\n'))}\n</group>`, ''), targets);
}

/* From one state to rest in another, once. */
function once(m, state, pieces, seconds) {
  m.set(state);
  // More drawings at first, where most of it happens.
  const at = (i) => seconds * (i / pieces) ** 1.5;
  const shots = [shot(m)];
  for (let i = 1; i <= pieces; i++) { run(m, at(i) - at(i - 1)); shots.push(shot(m)); }
  const rest = new Mercury(state);
  const base = Math.round((shots[pieces].turn - middle(rest)) / 360) * 360;
  shots[pieces] = { ...shot(rest), turn: middle(rest) + base };
  const ms = Math.round(seconds * 1000);
  const times = shots.map((_, i) => Math.round(at(i) * 1000));
  const frames = shots.map((s, i) => `<keyframe android:fraction="${num(times[i] / ms)}" android:value="${num(s.turn - base)}" />`).join('\n');
  return file(vector(group('orbit', shots[0].turn - base, `<path android:name="drop" android:fillColor="#FFFFFFFF" android:pathData="${path(shots[0])}" />`), ''), [
    ['orbit', `<objectAnimator android:duration="${ms}" android:interpolator="@android:interpolator/linear">
<propertyValuesHolder android:propertyName="rotation" android:valueType="floatType">
${frames}
</propertyValuesHolder>
</objectAnimator>`],
    ['drop', `<set android:ordering="together">\n${morphs(shots, times)}\n</set>`]]);
}

const write = (name, text) => {
  writeFileSync(into + name + '.xml', text);
  console.log(name, Math.round(text.length / 1024) + ' KB');
};
write('widget_ring_open', still('off'));
write('widget_ring_whole', still('on'));
write('widget_turn', lap(20, 18));
// Landing begins low on the left, on the way up: from there it goes most of a
// turn further before it is home.
const going = new Mercury('off');
going.set('busy');
run(going, 14);
while (Math.abs(middle(going) % 360 - 285) > 3) run(going, 0.002);
write('widget_close', once(going, 'on', 22, 1.3));
write('widget_open', once(new Mercury('on'), 'off', 16, 1.1));
