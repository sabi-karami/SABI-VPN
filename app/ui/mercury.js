/* The widget's ring as a drop of mercury in a round groove.

   A row of small masses held together by springs, and one larger one, the
   mark's moon, that goes ahead of them. They have weight, so they gather speed
   on the way down and lose it on the way up; what is between them stretches
   and draws in, and the ring is thinner where it is stretched, because there
   is only so much of it. The moon keeps its place in front as it does in the
   mark, apart from the ring, and is gone before the ring shuts over its place.

   The desktop widget (widget.html) runs this as it is. A launcher cannot, so
   android/mercury.mjs plays it through and writes down what it did, for the
   widget on the home screen.

   Angles are in degrees, clockwise from the top, and keep counting past 360.
   Lengths are in hundredths of the disc's side. */
(function (out) {
  'use strict';
  const R = 43;                      // the groove
  const N = 40;                      // masses in the ring; the moon is one more
  const DEG = Math.PI / 180;
  const ARC = R * DEG;               // one degree along the groove
  const HALF = 1.6;                  // half the line's thickness at rest
  const MOON = 4.6;                  // the moon's radius at rest
  const SHUT = 360 / (N + 1);        // between two masses with the ring shut
  const OPEN = 7.65;                 // and with it broken
  const BULK = HALF * HALF * OPEN;   // thickness squared times length: what is kept
  const TIP = 1.7;                   // how far the ring goes on past its last mass
  const K = 5200, C = 30;            // the springs between them, and what tires them
  const LEAD = 405 - 225 - (N - 1) / 2 * OPEN;      // from its front to the moon

  /* What each state asks for. `apart` is how far from each other the masses
     want to be, `drive` how fast it is sent round, `weight` how heavy it is,
     `hold` how firmly it is drawn to where it rests. */
  const STATES = {
    off:  { apart: OPEN, drive: 0,   weight: 0,   hold: 60, moon: 1, shut: 0 },
    fail: { apart: OPEN, drive: 0,   weight: 0,   hold: 62, moon: 1, shut: 0 },
    busy: { apart: 4.9,  drive: 330, weight: 560, hold: 0,  moon: 1, shut: 0 },
    on:   { apart: SHUT, drive: 0,   weight: 0,   hold: 62, moon: 0, shut: 1 },
  };

  class Mercury {
    constructor(state = 'off') {
      this.x = new Float64Array(N + 1);      // the last one is the moon
      this.v = new Float64Array(N + 1);
      this.f = new Float64Array(N + 1);
      this.turn = 0;
      this.pushX = 0; this.pushY = 0;        // from outside: the card pulled about
      this.set(state);
      this.rest();
    }

    home(i) {
      return i === N ? 405 + this.turn : 225 + (i - (N - 1) / 2) * this.want.apart + this.turn;
    }

    static copy(m) {
      const c = Object.assign(new Mercury(m.state), m);
      for (const k of ['x', 'v', 'f']) c[k] = m[k].slice();
      return c;
    }

    /* At rest in this state, at once. */
    rest() {
      Object.assign(this, { apart: this.want.apart, weight: this.want.weight,
        moon: this.want.moon, shut: this.want.shut, still: true });
      for (let i = 0; i <= N; i++) { this.x[i] = this.home(i); this.v[i] = 0; }
    }

    set(state) {
      this.state = state;
      this.want = STATES[state] || STATES.off;
      this.still = false;
      if (!this.want.hold) {
        // Sent off with a push, the back of it more than the front: it draws
        // together towards the moon, and not away from it.
        for (let i = 0; i <= N; i++) this.v[i] += 90 + 420 * (1 - i / N);
        return;
      }
      // On round to where it rests, never back to it.
      let mid = 0, speed = 0;
      for (let i = 0; i < N; i++) { mid += this.x[i] / N; speed += this.v[i] / N; }
      if (mid) this.turn = 360 * Math.ceil((mid + speed * 0.12 - 225 - 25) / 360);
    }

    /* On by `dt` seconds. */
    step(dt) {
      const n = Math.max(1, Math.ceil(dt / 0.002));
      for (let k = 0; k < n; k++) this.tick(dt / n);
      if (this.want.hold && !this.pushX && !this.pushY) {
        let worst = Math.abs(this.moon - this.want.moon) * 20;
        for (let i = 0; i <= N; i++) {
          worst = Math.max(worst, Math.abs(this.x[i] - this.home(i)), Math.abs(this.v[i]) / 12);
        }
        if (worst < 0.12) this.rest();
      }
    }

    tick(dt) {
      const { x, v, f, want } = this;
      const near = (from, to, time) => from + (to - from) * (1 - Math.exp(-dt / time));
      this.apart = near(this.apart, want.apart, want.shut ? 0.13 : 0.11);
      this.weight = near(this.weight, want.weight, 0.12);
      this.moon = near(this.moon, want.moon, want.shut ? 0.045 : 0.14);
      this.shut = near(this.shut, want.shut, want.shut ? 0.05 : 0.1);

      // Its weight, and whatever the card is being put through: more of that
      // with the ring shut, when it has nowhere to go but into itself.
      const give = 1 + 2 * this.shut;
      for (let i = 0; i <= N; i++) {
        const a = x[i] * DEG;
        f[i] = (this.weight + give * this.pushY) * Math.sin(a) + give * this.pushX * Math.cos(a);
        if (want.hold) {
          const off = Math.max(-25, Math.min(25, this.home(i) - x[i]));
          f[i] += want.hold * off - (i === N ? 11 : 5.5) * v[i];
        } else {
          f[i] += (i === N ? 2 : 2.6) * (want.drive - v[i]);
        }
      }
      const pull = (a, b, apart, k, c) => {
        // Two ends a long way off are not hauled together: they are drawn
        // on a little, and meet when there is enough between them to.
        const far = Math.min(5, x[b] - x[a] + (b < a ? 360 : 0) - apart);
        return k * far + c * (v[b] - v[a]) * (far < 5 ? 1 : 0);
      };
      for (let i = 1; i < N; i++) {
        const p = pull(i - 1, i, this.apart, K, C);
        f[i - 1] += p; f[i] -= p;
      }
      // The moon goes ahead of the front by as much as it does in the mark,
      // on a spring: a little further on the way down, a little nearer on the
      // way up, and neither left on its own nor run into.
      const heavy = 1.6;
      const lead = this.apart + (LEAD - this.apart) * Math.cbrt(Math.max(0, this.moon));
      let p = 340 * (x[N] - x[N - 1] - lead) + 26 * (v[N] - v[N - 1]);
      // Shut, it is one more link of the ring, and so is the one behind it.
      p = p * (1 - this.shut) + this.shut * pull(N - 1, N, this.apart, K, C);
      f[N - 1] += p; f[N] -= p / heavy * (1 - this.shut) + p * this.shut;
      if (this.shut > 0.01) {
        const q = this.shut * pull(N, 0, this.apart, K, C);
        f[N] += q; f[0] -= q;
      }
      for (let i = 0; i <= N; i++) { v[i] += f[i] * dt; x[i] += v[i] * dt; }
    }

    /* How thick it is at each mass, squared, from how far its neighbours are. */
    weigh() {
      const { x } = this;
      const link = (i) => {
        const j = Math.max(1, Math.min(N - 1, i));
        return Math.max(1.2, x[j] - x[j - 1]);
      };
      this.fat = this.fat || new Float64Array(N);
      for (let i = 0; i < N; i++) {
        this.fat[i] = BULK * (1 + 0.12 * this.shut) / ((link(i - 1) + 2 * link(i) + 2 * link(i + 1) + link(i + 2)) / 6);
      }
      // Shut, it goes on over the place the moon had, and meets its own end.
      const over = this.shut * (x[N] - x[N - 1]);
      const tip = (TIP + 4 * this.shut) / ARC;
      this.from = x[0] - tip;
      this.to = x[N - 1] + over + tip;
      this.radius = MOON * this.moon;
    }

    /* The ring's thickness, squared, at `a`; less than nothing past its end. */
    ring(a) {
      const { x, fat } = this;
      let i = Math.floor((a - x[0]) / (x[N - 1] - x[0]) * (N - 1));
      i = Math.max(0, Math.min(N - 2, i));
      while (i > 0 && x[i] > a) i--;
      while (i < N - 2 && x[i + 1] < a) i++;
      const u = Math.max(0, Math.min(1, (a - x[i]) / (x[i + 1] - x[i] || 1)));
      const full = fat[i] + (fat[i + 1] - fat[i]) * u;
      const round = Math.sqrt(full) * 1.25;          // as long as it is thick
      const d = Math.min(a - this.from, this.to - a) * ARC / round;
      return d >= 1 ? full : full * (1 - (1 - d) * (1 - d));
    }

    /* All of it at `a`, squared: the ring, its other end, and the moon. */
    thick(a) {
      const near = a - 360 * Math.round((a - (this.from + this.to) / 2) / 360);
      let h = this.ring(near);
      const other = this.ring(near < (this.from + this.to) / 2 ? near + 360 : near - 360);
      h = Math.max(h, other);
      if (this.radius > 0.05) {
        let s = a - this.x[N];
        s = (s - 360 * Math.round(s / 360)) * ARC;
        h = Math.max(h, this.radius * this.radius - s * s);
      }
      return h;
    }

    /* The ring and the moon, each from where to where. Where they touch, both
       end at the narrowest place between them. */
    parts() {
      this.weigh();
      const { x } = this;
      const moon = this.radius / ARC;
      // From `p` in one to `q` in the next: where the first ends and the second starts.
      const between = (p, q) => {
        let at = p, least = Infinity;
        for (let k = 1; k < 32; k++) {
          const t = p + (q - p) * k / 32, h = this.thick(t);
          if (h < least) { least = h; at = t; }
        }
        if (least > 0.02) return [at + 0.3, at - 0.3];
        const edge = (inside, outside) => {
          for (let k = 0; k < 14; k++) {
            const m = (inside + outside) / 2;
            if (this.thick(m) > 0) inside = m; else outside = m;
          }
          return inside;
        };
        return [edge(p, at), edge(q, at)];
      };
      if (moon < 0.3) return [[this.from, this.to], [x[N] - 0.2, x[N] + 0.2]];
      const [b, c] = between(x[N - 1], x[N]);
      const [d, a] = between(x[N], x[0] + 360);
      return [[a - 360, b], [c, d]];
    }

    /* One part's outline, as points: out along the far side, back along the
       near one. Closer together towards the ends, where it is round. */
    outline([a, b], many, turned = 0) {
      const far = [], near = [];
      for (let k = 0; k <= many; k++) {
        const u = k / many;
        const t = a + (b - a) * (0.35 * u + 0.65 * (1 - Math.cos(Math.PI * u)) / 2);
        const h = Math.min(5.6, Math.sqrt(Math.max(0, this.thick(t))));
        const s = Math.sin((t - turned) * DEG), c = -Math.cos((t - turned) * DEG);
        far.push([50 + (R + h) * s, 50 + (R + h) * c]);
        near.push([50 + (R - h) * s, 50 + (R - h) * c]);
      }
      return far.concat(near.reverse());
    }

    /* The whole of it as an SVG path. */
    path() {
      const [ring, moon] = this.parts();
      return smooth(this.outline(ring, 72)) + smooth(this.outline(moon, 14));
    }
  }

  /* A closed curve through the middles of the sides of these points. */
  function smooth(points, digits = 2) {
    const n = points.length;
    const mid = (i) => [(points[i][0] + points[(i + 1) % n][0]) / 2, (points[i][1] + points[(i + 1) % n][1]) / 2];
    const say = (p) => p.map((v) => +v.toFixed(digits)).join(',');
    let d = 'M' + say(mid(n - 1));
    for (let i = 0; i < n; i++) d += 'Q' + say(points[i]) + ' ' + say(mid(i));
    return d + 'Z';
  }

  out.Mercury = Mercury;
  out.smooth = smooth;
})(typeof module === 'object' ? module.exports : window);
