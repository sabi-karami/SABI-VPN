/* Moving the window. app.js marks what it may be dragged by, on every press;
   on Windows pywebview then moves the window under the pointer. Here the move
   is handed to the window manager once the pointer has really moved, so that
   a click stays a click and the edges of the screen do what they always do. */
(() => {
  const CONTROL = 'button, input, textarea, select, a, [role="button"], [role="switch"]';
  let from = null;
  window.addEventListener('mousedown', (e) => {
    const t = e.target;
    from = e.button === 0 && t instanceof Element && !t.closest(CONTROL)
      && t.closest('.pywebview-drag-region') ? [e.screenX, e.screenY] : null;
  });
  window.addEventListener('mousemove', (e) => {
    if (!from) return;
    if (!(e.buttons & 1)) { from = null; return; }
    if (Math.hypot(e.screenX - from[0], e.screenY - from[1]) < 4) return;
    from = null;
    window.pywebview.api.startWindowDrag();
    // The window manager has the button from here, so the page is never told
    // it came up. app.js takes its mark off the element on this.
    window.dispatchEvent(new MouseEvent('mouseup'));
  });
  window.addEventListener('mouseup', () => { from = null; });
})();
