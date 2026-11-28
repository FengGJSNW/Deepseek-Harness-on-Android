import assert from 'node:assert/strict';
import test from 'node:test';
import { installConsoleTouch } from '../web/console-touch.js';

function fixture() {
  let time = 0;
  let id = 0;
  let reads = 0;
  let selected = false;
  const frames = new Map();
  const handlers = new Map();
  const calls = [];
  const buffer = { type: 'normal', viewportY: 500, baseY: 1000 };
  let onResize;
  const terminal = {
    rows: 30,
    buffer: { active: buffer },
    hasSelection: () => selected,
    scrollLines(lines) {
      calls.push(lines);
      buffer.viewportY = Math.max(0, Math.min(buffer.baseY, buffer.viewportY + lines));
    },
    onResize(callback) {
      onResize = callback;
      return { dispose() {} };
    },
  };
  const host = {
    querySelector() {
      reads++;
      return { clientHeight: 600 };
    },
    addEventListener(name, fn) {
      handlers.set(name, fn);
    },
    removeEventListener(name, fn) {
      if (handlers.get(name) === fn) handlers.delete(name);
    },
  };
  const clock = {
    performance: { now: () => time },
    requestAnimationFrame(fn) {
      frames.set(++id, fn);
      return id;
    },
    cancelAnimationFrame(id) {
      frames.delete(id);
    },
  };
  const controller = installConsoleTouch(host, terminal, clock);
  const event = (name, x, y, count = 1) => {
    time += 10;
    let prevented = false;
    let stopped = false;
    handlers.get(name)?.({
      target: { closest: () => null },
      touches: Array.from({ length: count }, (_, i) => ({ identifier: i, clientX: x, clientY: y })),
      preventDefault() {
        prevented = true;
      },
      stopImmediatePropagation() {
        stopped = true;
      },
    });
    return { prevented, stopped };
  };
  const tick = () => {
    time += 16;
    const pending = [...frames.values()];
    frames.clear();
    pending.forEach((fn) => fn(time));
  };
  return {
    event,
    tick,
    calls,
    buffer,
    controller,
    onResize: () => onResize(),
    selected: () => {
      selected = true;
    },
    wait: (ms) => {
      time += ms;
    },
    state: () => ({ frames: frames.size, reads, handlers: handlers.size }),
  };
}

test('many touch moves perform one scroll per frame, without per-move layout reads', () => {
  const f = fixture();
  f.event('touchstart', 20, 100);
  for (let y = 109; y <= 300; y++) assert.equal(f.event('touchmove', 20, y).prevented, true);
  assert.deepEqual(f.calls, []);
  assert.equal(f.state().frames, 1);
  f.tick();
  assert.deepEqual(f.calls, [-10]);
  assert.equal(f.state().reads, 1);
});

test('release retains pending movement and inertia stops at history bounds', () => {
  const f = fixture();
  f.buffer.viewportY = 1;
  f.event('touchstart', 20, 100);
  f.event('touchmove', 20, 150);
  f.event('touchend', 20, 150, 0);
  for (let i = 0; i < 8; i++) f.tick();
  assert.equal(f.buffer.viewportY, 0);
  assert.equal(f.state().frames, 0);
});

test('a canceled or multi-touch gesture drops queued scrolling', () => {
  for (const cancel of ['touchcancel', 'multi', 'resize']) {
    const f = fixture();
    f.event('touchstart', 20, 100);
    f.event('touchmove', 20, 160);
    if (cancel === 'multi') f.event('touchmove', 20, 180, 2);
    else if (cancel === 'resize') f.onResize();
    else f.event(cancel, 20, 160, 0);
    f.tick();
    assert.deepEqual(f.calls, []);
    assert.equal(f.state().frames, 0);
  }
});

test('tap, long-press, horizontal pan, selected text and alternate screen are not intercepted', () => {
  for (const mode of ['tap', 'long', 'horizontal', 'selection', 'alternate']) {
    const f = fixture();
    if (mode === 'selection') f.selected();
    if (mode === 'alternate') f.buffer.type = 'alternate';
    f.event('touchstart', 20, 100);
    if (mode === 'long') f.wait(500);
    const event = f.event(
      'touchmove',
      mode === 'horizontal' ? 100 : 20,
      mode === 'tap' ? 102 : 130,
    );
    f.event('touchend', 20, 130, 0);
    f.tick();
    assert.equal(event.prevented, false, mode);
    assert.deepEqual(f.calls, [], mode);
  }
});

test('a swipe does not synthesize a focus click, a new deliberate tap still works', () => {
  const f = fixture();
  f.event('touchstart', 20, 100);
  f.event('touchmove', 20, 150);
  f.event('touchend', 20, 150, 0);
  assert.equal(f.event('click').stopped, true);
  f.event('touchstart', 20, 100);
  f.event('touchend', 20, 100, 0);
  assert.equal(f.event('click').stopped, false);
  f.controller.dispose();
  assert.deepEqual(f.state(), { frames: 0, reads: 2, handlers: 0 });
});
