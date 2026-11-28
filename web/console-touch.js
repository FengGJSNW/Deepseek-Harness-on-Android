// xterm 6's virtual viewport handles wheels/scrollbar pointers, but not touch pans.
// Use its public scroll API; never translate a history swipe into shell input.
export function installConsoleTouch(host, terminal, clock = globalThis) {
  let gesture;
  let frame;
  let pending = 0;
  let remainder = 0;
  let speed = 0;
  let lastFrame = 0;
  let cellHeight = 1;
  let suppressClickUntil = 0;
  const now = () => clock.performance.now();
  const stop = () => {
    if (frame !== undefined) clock.cancelAnimationFrame(frame);
    frame = undefined;
    pending = remainder = speed = 0;
    gesture = undefined;
  };
  const schedule = () => {
    if (frame === undefined) frame = clock.requestAnimationFrame(draw);
  };
  const draw = (time) => {
    frame = undefined;
    if (terminal.buffer.active.type !== 'normal') {
      stop();
      return;
    }
    if (!gesture && speed) {
      const dt = Math.min(32, Math.max(0, time - lastFrame));
      pending += speed * dt;
      speed *= Math.exp(-dt / 160);
      if (Math.abs(speed) < 0.02) speed = 0;
    }
    lastFrame = time;
    remainder += pending / cellHeight;
    pending = 0;
    const lines = Math.trunc(remainder);
    if (lines) {
      const buffer = terminal.buffer.active;
      if (
        (lines < 0 && buffer.viewportY === 0) ||
        (lines > 0 && buffer.viewportY === buffer.baseY)
      ) {
        speed = remainder = 0;
      } else {
        terminal.scrollLines(lines);
        remainder -= lines;
      }
    }
    if (!gesture && speed) schedule();
  };
  const start = (event) => {
    stop();
    suppressClickUntil = 0;
    if (
      event.touches.length !== 1 ||
      terminal.hasSelection() ||
      terminal.buffer.active.type !== 'normal' ||
      event.target.closest?.('.scrollbar')
    )
      return;
    const touch = event.touches[0];
    const screen = host.querySelector('.xterm-screen');
    cellHeight = (screen?.clientHeight || host.clientHeight) / terminal.rows;
    if (!(cellHeight > 0)) return;
    gesture = {
      id: touch.identifier,
      x: touch.clientX,
      y: touch.clientY,
      lastY: touch.clientY,
      time: now(),
      started: now(),
      scrolling: false,
    };
  };
  const move = (event) => {
    if (!gesture) return;
    const touch = Array.from(event.touches).find((t) => t.identifier === gesture.id);
    if (!touch || event.touches.length !== 1) {
      stop();
      return;
    }
    if (!gesture.scrolling) {
      const dx = Math.abs(touch.clientX - gesture.x);
      const dy = Math.abs(touch.clientY - gesture.y);
      if (Math.max(dx, dy) < 8) return;
      // Leave horizontal gestures and long-press selection to the existing handlers.
      if (dx >= dy || now() - gesture.started > 400) {
        stop();
        return;
      }
      gesture.scrolling = true;
    }
    event.preventDefault();
    const time = now();
    const delta = gesture.lastY - touch.clientY;
    speed = Math.max(-3, Math.min(3, delta / Math.max(1, time - gesture.time)));
    pending += delta;
    gesture.lastY = touch.clientY;
    gesture.time = time;
    suppressClickUntil = time + 400;
    schedule();
  };
  const end = () => {
    if (!gesture) return;
    const scrolling = gesture.scrolling;
    if (now() - gesture.time > 100) speed = 0;
    gesture = undefined;
    if (scrolling) {
      lastFrame = now();
      schedule();
    } else stop();
  };
  const click = (event) => {
    if (now() < suppressClickUntil) {
      event.preventDefault();
      event.stopImmediatePropagation();
    }
  };
  const resized = terminal.onResize(stop);
  host.addEventListener('touchstart', start, { passive: true });
  host.addEventListener('touchmove', move, { passive: false });
  host.addEventListener('touchend', end, { passive: true });
  host.addEventListener('touchcancel', stop, { passive: true });
  host.addEventListener('click', click, true);
  return {
    dispose() {
      stop();
      resized.dispose();
      host.removeEventListener('touchstart', start);
      host.removeEventListener('touchmove', move);
      host.removeEventListener('touchend', end);
      host.removeEventListener('touchcancel', stop);
      host.removeEventListener('click', click, true);
    },
  };
}
