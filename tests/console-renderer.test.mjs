import assert from 'node:assert/strict';
import test from 'node:test';
import { installConsoleRenderer } from '../web/console-renderer.js';

function fixture(fail = false) {
  let lost;
  let disposed = 0;
  let detached = 0;
  let loads = 0;
  const addon = {
    onContextLoss(callback) {
      lost = callback;
      return {
        dispose() {
          detached++;
        },
      };
    },
    dispose() {
      disposed++;
    },
  };
  const terminal = {
    loadAddon(value) {
      assert.equal(value, addon);
      loads++;
      if (fail) throw new Error('WebGL2 unavailable');
    },
  };
  const renderer = installConsoleRenderer(terminal, () => addon);
  return { renderer, lose: () => lost(), counts: () => ({ loads, disposed, detached }) };
}

test('GPU activation keeps the existing terminal, disposal is idempotent', () => {
  const f = fixture();
  assert.deepEqual(f.counts(), { loads: 1, disposed: 0, detached: 0 });
  f.renderer.dispose();
  f.renderer.dispose();
  assert.deepEqual(f.counts(), { loads: 1, disposed: 1, detached: 1 });
});

test('unsupported WebGL cleans up the partially loaded addon without aborting the console', () => {
  const f = fixture(true);
  f.renderer.dispose();
  assert.deepEqual(f.counts(), { loads: 1, disposed: 1, detached: 1 });
});

test('lost GPU context falls back once instead of recreating the terminal or retrying', () => {
  const f = fixture();
  f.lose();
  f.lose();
  f.renderer.dispose();
  assert.deepEqual(f.counts(), { loads: 1, disposed: 1, detached: 1 });
});

test('addon construction failure still leaves a usable console', () => {
  let loaded = false;
  const renderer = installConsoleRenderer(
    {
      loadAddon() {
        loaded = true;
      },
    },
    () => {
      throw new Error('unsupported GPU');
    },
  );
  renderer.dispose();
  assert.equal(loaded, false);
});
