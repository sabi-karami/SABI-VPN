/* Moving the widget. On Windows pywebview takes the window along with the
   pointer; here the page says where it should be, one step at a time and
   always the newest, so a slow step is skipped rather than caught up with. */
const relayCarry = (() => {
  let hold = null, next = null, going = null;
  async function go() {
    while (next) {
      const at = next;
      next = null;
      await window.pywebview.api.carry(at[0], at[1]);
    }
    going = null;
  }
  window.addEventListener('mousedown', (e) => {
    hold = e.button === 0 && e.target.id === 'ground'
      ? { x: e.clientX, y: e.clientY, moved: false } : null;
  });
  window.addEventListener('mousemove', (e) => {
    if (!hold) return;
    if (!(e.buttons & 1)) { hold = null; return; }
    if (!hold.moved && Math.hypot(e.clientX - hold.x, e.clientY - hold.y) <= 4) return;
    hold.moved = true;
    next = [e.screenX - hold.x, e.screenY - hold.y];
    if (!going) going = go();
  });
  window.addEventListener('mouseup', () => { hold = null; });
  return {
    /* Let go of: once the last step is taken, the place is kept. */
    async drop() {
      await going;
      window.pywebview.api.moved();
    },
  };
})();
