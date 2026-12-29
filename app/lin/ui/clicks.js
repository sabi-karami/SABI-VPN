/* A click that WebKit loses. It drops the click when the words under the
   pointer were rewritten between the press and the release, which on Windows
   is a click like any other - and a running test rewrites its own button
   ("Testing 1,204/2,141") several times a second, so STOP? took three or four
   presses to come. What the standard says is done here instead: the click
   goes to whatever holds both the place pressed and the place let go. */
(() => {
  let down = null;
  let came = false;
  window.addEventListener('mousedown', (e) => {
    down = e.button === 0 && e.target instanceof Element ? e.target : null;
    came = false;
  }, true);
  window.addEventListener('click', () => { came = true; }, true);
  window.addEventListener('mouseup', (e) => {
    const from = down;
    down = null;
    if (!from || e.button !== 0 || !e.isTrusted || !(e.target instanceof Element)) return;
    // The browser's own click, when there is one, comes before this.
    setTimeout(() => {
      if (came || !from.isConnected) return;
      let to = from;
      while (to && !to.contains(e.target)) to = to.parentElement;
      if (!to || to.closest(':disabled')) return;
      to.dispatchEvent(new MouseEvent('click', {
        bubbles: true, cancelable: true, composed: true, view: window, detail: 1,
        clientX: e.clientX, clientY: e.clientY, screenX: e.screenX, screenY: e.screenY,
        ctrlKey: e.ctrlKey, shiftKey: e.shiftKey, altKey: e.altKey, metaKey: e.metaKey,
      }));
    }, 0);
  }, true);
})();
