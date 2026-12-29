/* Read before sphere.js, netring.js and app.js, whose endless loops ask for
   their next frame here (lin/wording.py, FRAMES).

   Where there is no graphics chip to draw with - over remote desktop, in most
   virtual machines - the processor draws every frame of the window, and the
   orb, the globe round it and the meter between them kept two of its cores
   busy and clicks waiting for seconds. gtkwin.py finds that out and sets
   relaySoft before anything here is read. The three then share one frame,
   ten times a second. */
const relayFrames = (() => {
  if (!window.relaySoft) {
    return {
      next: (call) => requestAnimationFrame(call),
      drop: (id) => cancelAnimationFrame(id),
    };
  }
  const EVERY = 100;
  let waiting = new Map(), ids = 0, asked = false, last = 0;
  function run(now) {
    asked = false;
    last = now;
    const due = waiting;
    waiting = new Map();
    for (const call of due.values()) call(now);
  }
  return {
    next(call) {
      waiting.set(++ids, call);
      if (!asked) {
        asked = true;
        setTimeout(() => requestAnimationFrame(run),
                   Math.max(0, EVERY - (performance.now() - last)));
      }
      return ids;
    },
    drop(id) { waiting.delete(id); },
  };
})();
