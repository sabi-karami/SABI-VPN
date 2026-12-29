/* The line over the orb, and the GitHub mark that takes its place.

   The word says what the relay is doing. Twice it steps aside for the mark
   and the name of whoever made this: for three seconds once a connection is
   up, and for as long as something is coming down fast.

     relayMark.say(word, on)   what the line says, and whether we are connected
     relayMark.feed(bytes)     the download rate, once a second; null when none

   The two ways in are different on purpose. Connecting, the letters run
   together into a drop and the mark opens in it (mercury, as the orb is).
   A download is read out of noise instead (decode), and light runs in along
   both hairlines for as long as it lasts.

   At rest nothing here runs: one layer is in the page and the other is not.
   A motion that has to stop halfway - disconnected, the window put away - is
   not wound back but thrown away: cut() rebuilds the line as it should be. */
window.relayMark = (() => {
  const HANDLE = 'sabi-karami';
  const WAIT = 900;            // RELAYING is read first
  const STAY = 3000;           // then the mark, whole, this long
  // Two marks apart, so a rate that wanders about one of them does not have
  // the line changing back and forth.
  const FAST = 1024 * 1024, FAST_FOR = 2;       // bytes/s, readings
  const CALM = 256 * 1024, CALM_FOR = 3;

  // mark-github-16 from Primer Octicons (OCTICONS-LICENSE.txt)
  const PATH = 'M6.766 11.328c-2.063-.25-3.516-1.734-3.516-3.656 0-.781.281-1.625.75-2.188-.203-.515-.172-1.609.063-2.062.625-.078 1.468.25 1.968.703.594-.187 1.219-.281 1.985-.281.765 0 1.39.094 1.953.265.484-.437 1.344-.765 1.969-.687.218.422.25 1.515.046 2.047.5.593.766 1.39.766 2.203 0 1.922-1.453 3.375-3.547 3.64.531.344.89 1.094.89 1.954v1.625c0 .468.391.734.86.547C13.781 14.359 16 11.53 16 8.03 16 3.61 12.406 0 7.984 0 3.563 0 0 3.61 0 8.031a7.88 7.88 0 0 0 5.172 7.422c.422.156.828-.125.828-.547v-1.25c-.219.094-.5.156-.75.156-1.031 0-1.64-.562-2.078-1.609-.172-.422-.36-.672-.719-.719-.187-.015-.25-.093-.25-.187 0-.188.313-.328.625-.328.453 0 .844.281 1.25.86.313.452.64.655 1.031.655s.641-.14 1-.5c.266-.265.47-.5.657-.656';
  const NS = 'http://www.w3.org/2000/svg';
  const OUT = 'cubic-bezier(0.16, 1, 0.3, 1)', INOUT = 'cubic-bezier(0.7, 0, 0.2, 1)', IN = 'cubic-bezier(0.6, 0, 0.9, 0.3)';

  const slot = document.getElementById('routeSlot');
  const line = document.getElementById('routeLabel');
  const still = matchMedia('(prefers-reduced-motion: reduce)');

  slot.innerHTML = '<span class="sig-run sig-run--l"><b></b></span><span class="sig-run sig-run--r"><b></b></span>'
    + '<span class="sig-clip"><span class="sig-l sig-w"></span><span class="sig-l sig-s"></span></span>';
  const clip = slot.querySelector('.sig-clip');
  const w = slot.querySelector('.sig-w'), s = slot.querySelector('.sig-s');
  const letters = (text) => [...text].map((c) => {
    const i = document.createElement('i');
    i.textContent = c === ' ' ? '\u00a0' : c;
    return i;
  });
  let mark = null;

  const goo = document.createElementNS(NS, 'svg');
  goo.setAttribute('class', 'home-defs');
  goo.setAttribute('aria-hidden', 'true');
  goo.innerHTML = '<filter id="sigGoo" x="-20%" y="-80%" width="140%" height="260%" color-interpolation-filters="sRGB">'
    + '<feGaussianBlur stdDeviation="0"/><feColorMatrix values="1 0 0 0 0  0 1 0 0 0  0 0 1 0 0  0 0 0 1 0"/></filter>';
  document.body.append(goo);
  const blur = goo.querySelector('feGaussianBlur'), hard = goo.querySelector('feColorMatrix');
  const melt = (k) => {
    blur.setAttribute('stdDeviation', (2.3 * k).toFixed(2));
    hard.setAttribute('values', `1 0 0 0 0  0 1 0 0 0  0 0 1 0 0  0 0 0 ${1 + 15 * k} ${-6 * k}`);
  };

  /* ------------------------------------------------------- the machinery */

  let turn = 0;                // one number per motion; a cut one is over
  let playing = [];            // its animations, to be thrown away with it
  let moving = false;
  let shown = 'word';          // or 'mark': what is there, or being brought

  const wide = (el) => el.getBoundingClientRect().width;
  const cx = (el) => { const r = el.getBoundingClientRect(); return r.left + r.width / 2; };
  const go = (el, frames, duration, more = {}) => {
    const a = el.animate(frames, { duration, fill: 'both', easing: OUT, ...more });
    a.finished.catch(() => {});       // cut() cancels, and that is not an error
    playing.push(a);
    return a;
  };
  const all = () => Promise.all(playing.map((a) => a.finished));
  const tween = (ms, step) => new Promise((done, cut) => {
    const mine = turn;
    let t0 = null;
    const frame = (now) => {
      if (mine !== turn) { cut(new Error('cut')); return; }
      if (t0 === null) t0 = now;
      const p = Math.min(1, (now - t0) / ms);
      step(p);
      if (p < 1) requestAnimationFrame(frame); else done();
    };
    requestAnimationFrame(frame);
  });
  const swap = (to) => {
    w.style.visibility = to === w ? '' : 'hidden';
    s.style.visibility = to === s ? '' : 'hidden';
  };

  /* The line as it is when nothing moves. */
  function rest() {
    playing.forEach((a) => a.cancel());
    playing = [];
    w.removeAttribute('style');
    s.removeAttribute('style');
    clip.removeAttribute('style');
    slot.style.width = '';
    clip.replaceChildren(w, s);
    w.replaceChildren(...letters(word));
    s.innerHTML = `<svg viewBox="0 0 16 16"><path d="${PATH}"/></svg>`;
    s.append(...letters(HANDLE));
    mark = s.firstChild;
    melt(0);
    delete slot.dataset.moving;
    slot.dataset.shown = shown;
    moving = false;
  }

  function cut() {
    turn += 1;
    rest();
  }

  /* ----------------------------------------------------------- the ways */

  /* Mercury: the letters run together into a drop, and the mark opens in it. */
  async function mercury(from, to, a, b) {
    const into = to === s, middle = cx(slot);
    const lid = document.createElementNS(NS, 'circle');
    const hold = (r) => lid.setAttribute('r', Math.max(0, r).toFixed(2));
    lid.setAttribute('cx', 8); lid.setAttribute('cy', 8); hold(0);
    clip.style.filter = 'url(#sigGoo)';
    const drop = document.createElement('span');
    drop.className = 'sig-drop';
    clip.append(drop);
    mark.append(lid);
    // On the way back the drop closes over the mark first, where the mark is.
    if (!into) await tween(260, (p) => hold(7.6 * p * p));
    const gather = 'cubic-bezier(0.7, 0, 0.3, 1)';
    [...from.children].map((e) => [e, middle - cx(e)]).forEach(([e, dx]) => {
      go(e, [{ transform: 'none' }, { transform: `translateX(${dx}px) scale(${e === mark ? 1 : 0.5})` }], 460,
        { delay: into ? 60 - Math.min(60, Math.abs(dx)) : 0, easing: gather });
    });
    go(slot, [{ width: a + 'px' }, { width: '14px' }], 480, { easing: gather });
    go(drop, [{ transform: 'scale(0)' }, { transform: 'scale(.55)', offset: 0.5 }, { transform: 'scale(1.12)' }], 420, { easing: 'ease-in' });
    await tween(420, (p) => melt(Math.min(1, p * 1.7)));
    hold(into ? 7.6 : 0);
    swap(to);
    // And pours out into the other one.
    const start = 70;
    [...to.children].map((e) => [e, middle - cx(e)]).forEach(([e, dx], i) => {
      go(e, [{ transform: `translateX(${dx}px) scale(${e === mark ? 1 : 0.4})` }, { transform: 'none' }], 640,
        { delay: start + (into ? i * 16 : Math.max(0, 40 - Math.abs(dx) * 0.6)), easing: 'cubic-bezier(0.25, 1.15, 0.4, 1)' });
    });
    go(slot, [{ width: '14px' }, { width: b + 'px' }], 560, { delay: start });
    go(drop, [{ transform: 'scale(1)' }, { transform: 'scale(0)' }], into ? 160 : 420, { delay: start + (into ? 0 : 40), easing: 'ease-in' });
    await tween(950, (p) => {
      const ms = p * 950, q = Math.min(1, ms / 640);
      melt(q < 0.3 ? 1 : Math.pow(1 - (q - 0.3) / 0.7, 1.8));
      if (q === 1) clip.style.filter = '';
      if (into) { const o = Math.min(1, Math.max(0, (ms - 430) / 520)); hold(7.6 * (o < 0.5 ? 1 - 2 * o * o : 2 * (1 - o) * (1 - o))); }
    });
    await all();
  }

  /* Decode: a signal being read. Noise first, then the letters it was. */
  const NOISE = '01/\\<>=+{}[]';
  async function decode(from, to, a, b) {
    const f = [...from.querySelectorAll('i')], t = [...to.querySelectorAll('i')];
    const real = new Map([...f, ...t].map((e) => [e, [e.textContent, wide(e)]]));
    // Every letter keeps its own room, whatever is standing in it.
    for (const [e, [, width]] of real) {
      e.style.width = width + 'px';
      e.style.letterSpacing = '0';
      e.style.textAlign = 'left';
    }
    const beat = new Map();
    const noisy = (e, k) => {
      if (beat.get(e) === k) return;
      beat.set(e, k);
      e.textContent = NOISE[Math.floor(Math.random() * NOISE.length)];
      e.classList.add('sig-noise');
    };
    if (from === s) go(mark, [{ opacity: 1 }, { opacity: 0 }], 200, { easing: 'linear' });
    await tween(300, (p) => f.forEach((e, i) => { if (p * (f.length + 1) > i) noisy(e, Math.floor(p * 7) + i); }));
    t.forEach((e, i) => { e.style.opacity = i < 3 ? 1 : 0; if (i < 3) noisy(e, -1); });
    swap(to);
    go(slot, [{ width: a + 'px' }, { width: b + 'px' }], 420, { easing: INOUT });
    if (to === s) {
      const pen = mark.firstChild;
      pen.setAttribute('pathLength', 1);
      const drawn = { strokeDasharray: '1 1', stroke: 'currentColor' };
      go(pen, [{ ...drawn, strokeDashoffset: 1, strokeWidth: '0.75px', fillOpacity: 0 },
        { ...drawn, strokeDashoffset: 0, strokeWidth: '0.75px', fillOpacity: 0, offset: 0.72 },
        { ...drawn, strokeDashoffset: 0, strokeWidth: '0px', fillOpacity: 1 }], 900, { easing: 'cubic-bezier(.5, 0, .3, 1)' });
    }
    await tween(760, (p) => t.forEach((e, i) => {
      const born = (i - 2) / t.length * 0.3, read = 0.32 + i / t.length * 0.62;
      e.style.opacity = p >= born ? 1 : 0;
      if (p < read) noisy(e, Math.floor(p * 15) + i * 3);
      else if (e.classList.contains('sig-noise')) {
        e.textContent = real.get(e)[0];
        e.classList.remove('sig-noise');
      }
    }));
    await all();
  }

  /* ------------------------------------------------- when, and which way */

  let word = line.getAttribute('aria-label');
  let on = false;
  let greeting = '';           // '' | 'due' | 'up'
  let greet = 0;               // its timer
  let fast = false, over = 0, under = 0;
  let came = null;             // the way the mark came in; it leaves the same way

  const unseen = () => still.matches || document.hidden
    || document.body.dataset.covered === '1' || !slot.offsetWidth;

  /* While a download runs, light runs in along both hairlines, to the mark. */
  let runs = [];
  function lights(want) {
    if (want === !!runs.length) return;
    slot.dataset.flow = String(want);
    if (want) {
      runs = [...slot.querySelectorAll('.sig-run b')].map((b, i) => b.animate(
        [{ transform: `translateX(${i ? 100 : -100}%)` }, { transform: `translateX(${i ? -100 : 100}%)` }],
        { duration: 950, iterations: Infinity, easing: 'cubic-bezier(.4, 0, .6, 1)' }));
    } else {
      const old = runs;
      runs = [];
      setTimeout(() => old.forEach((a) => a.cancel()), 320);   // once they have faded
    }
  }

  /* Bring the line to what it should be, one motion at a time. */
  async function follow() {
    lights(fast && on && !unseen());
    if (moving) return;
    const want = greeting === 'up' || (fast && greeting !== 'due') ? 'mark' : 'word';
    if (want === shown) return;
    const way = greeting === 'up' || (want === 'word' && came === mercury) ? mercury : decode;
    came = want === 'mark' ? way : null;
    shown = want;
    const mine = ++turn;
    if (unseen()) { rest(); landed(); return; }
    moving = true;
    const [from, to] = want === 'mark' ? [w, s] : [s, w];
    slot.dataset.moving = '';
    slot.classList.remove('fresh');
    swap(from);
    const a = wide(from), b = wide(to);
    slot.style.width = a + 'px';
    try {
      await way(from, to, a, b);
    } catch (err) {
      if (mine !== turn) return;      // cut: the line has been put right already
    }
    if (mine !== turn) return;
    rest();
    landed();
    follow();
  }
  /* The mark is up: its three seconds start now, not when it set out. */
  function landed() {
    if (greeting !== 'up' || shown !== 'mark') return;
    clearTimeout(greet);
    greet = setTimeout(() => {
      greeting = '';
      // A download that kept it here takes it over, and sees it off.
      if (fast) came = decode;
      follow();
    }, STAY);
  }

  function say(next, up) {
    if (next === word && up === on) return;
    const was = on;
    on = up;
    if (next !== word) {
      word = next;
      line.setAttribute('aria-label', word);
      clearTimeout(greet);
      greeting = '';
      shown = 'word';
      cut();
      slot.classList.remove('fresh');
      void slot.offsetWidth;
      slot.classList.add('fresh');
    }
    if (!on) { fast = false; over = under = 0; }
    if (on && !was) {
      greeting = 'due';
      greet = setTimeout(() => { greeting = 'up'; follow(); }, WAIT);
    }
    follow();
  }

  function feed(rate) {
    if (rate === null || !on) { over = under = 0; fast = false; } else {
      over = rate >= FAST ? over + 1 : 0;
      under = rate < CALM ? under + 1 : 0;
      if (!fast && over >= FAST_FOR) fast = true;
      else if (fast && under >= CALM_FOR) fast = false;
    }
    follow();
  }

  // Put away mid-motion, or a sheet opened over it: finish at once, unseen.
  const away = () => {
    if (moving && unseen()) { cut(); landed(); }
    follow();
  };
  document.addEventListener('visibilitychange', away);
  new MutationObserver(away).observe(document.body, { attributes: true, attributeFilter: ['data-covered'] });

  rest();
  return { say, feed, get now() { return { shown, moving, greeting, fast, way: came && came.name }; } };
})();
