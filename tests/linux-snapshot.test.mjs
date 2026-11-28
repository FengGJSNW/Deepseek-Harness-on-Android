import assert from 'node:assert/strict';
import { randomBytes } from 'node:crypto';
import { readFileSync } from 'node:fs';
import test from 'node:test';
import vm from 'node:vm';
import { gunzipSync } from 'node:zlib';

const source = readFileSync(new URL('../web/linux-worker.js', import.meta.url), 'utf8');

test('snapshot transfer reproduces the raw state with and without WebView compression', async () => {
  const blockSize = 768 * 1024;
  const state = Buffer.concat([Buffer.alloc(blockSize), randomBytes(blockSize), Buffer.from('end')]);
  for (const [binary, compression] of [[true, CompressionStream], [false, CompressionStream], [false, undefined]]) {
    const blocks = [];
    const worker = vm.createContext({
      self: {}, Blob, Response, CompressionStream: compression, btoa, setTimeout, clearTimeout,
      postMessage(message) {
        blocks.push(message);
        worker.onmessage({ data: { id: message.id, type: 'rpc' } });
      },
    });
    vm.runInContext(source, worker);
    await worker.transferSnapshot(state, binary);
    let offset = 0;
    const decoded = blocks.map((block) => {
      assert.equal(block.type, binary ? 'stateBinary' : 'stateChunk');
      assert.equal(block.offset, offset);
      if (binary) {
        const raw = Buffer.from(block.frame, 8);
        assert.ok(raw.length > 0 && raw.length <= blockSize);
        offset += raw.length;
        return raw;
      }
      const payload = Buffer.from(block.data, 'base64');
      const raw = block.rawSize ? gunzipSync(payload) : payload;
      assert.ok(block.rawSize ? payload.length <= 512 * 1024 : payload.length <= 192 * 1024);
      if (block.rawSize) assert.equal(raw.length, block.rawSize);
      offset += raw.length;
      return raw;
    });
    assert.deepEqual(Buffer.concat(decoded), state);
    assert.equal(blocks.some((block) => block.rawSize), !binary && Boolean(compression));
  }
});

test('unavailable binary bridge mid-transfer restarts with text transfer', async () => {
  const state = randomBytes(768 * 1024 + 64);
  const parts = [];
  const worker = vm.createContext({
    self: {}, btoa, setTimeout, clearTimeout,
    postMessage({ id, type, offset, data }) {
      const error = type === 'stateBinary' && offset > 0 ? 'BINARY_BRIDGE_UNAVAILABLE: unavailable' : undefined;
      if (type === 'stateChunk') {
        if (!parts.length) assert.equal(offset, 0);
        parts.push(Buffer.from(data, 'base64'));
      }
      worker.onmessage({ data: { type: 'rpc', id, error } });
    },
  });
  vm.runInContext(source, worker);
  await worker.transferSnapshot(state, true);
  assert.deepEqual(Buffer.concat(parts), state);
});


test('binary write failures never restart a completed prefix', async () => {
  const state = randomBytes(768 * 1024 + 64);
  const messages = [];
  const worker = vm.createContext({
    self: {}, btoa, setTimeout, clearTimeout,
    postMessage(message) {
      messages.push(message);
      const error = message.type === 'stateBinary' && message.offset > 0 ? 'disk full' : undefined;
      worker.onmessage({ data: { type: 'rpc', id: message.id, error } });
    },
  });
  vm.runInContext(source, worker);
  await assert.rejects(worker.transferSnapshot(state, true), /disk full/);
  assert.equal(messages.some((message) => message.type === 'stateChunk'), false);
});


test('snapshot negotiates size and aborts failed writes before resuming VM', async () => {
  const calls = [];
  const instance = {
    stop: async () => calls.push('stop'),
    run: async () => calls.push('run'),
    save_state: async () => new Uint8Array([1, 2, 3]).buffer,
  };
  const worker = vm.createContext({
    self: {}, btoa, setTimeout, clearTimeout, instance,
    postMessage(message) {
      calls.push(message.type);
      if (message.id) worker.onmessage({ data: { type: 'rpc', id: message.id,
        error: message.type === 'stateChunk' ? 'disk full' : undefined } });
    },
  });
  vm.runInContext(source + '\nvm = instance;', worker);
  await assert.rejects(worker.handle({ type: 'snapshot', id: 'snapshot' }), /disk full/);
  assert.deepEqual(calls, ['stop', 'stateBegin', 'stateChunk', 'stateAbort', 'run']);
});

test('restore releases its input buffer while the VM remains running', async () => {
  const state = new ArrayBuffer(1024);
  const boot = { type: 'boot', state, wasm: new ArrayBuffer(8), bios: new ArrayBuffer(1),
    vgabios: new ArrayBuffer(1), kernel: new ArrayBuffer(1) };
  let restored, run = false;
  class V86 {
    constructor(options) { this.options = options; }
    add_listener(name, fn) { if (name === 'emulator-loaded') queueMicrotask(fn); }
    async restore_state(input) { restored = input; }
    async run() { run = true; }
  }
  const worker = vm.createContext({ self: {}, V86, queueMicrotask, setTimeout, clearTimeout,
    postMessage() {} });
  vm.runInContext(source, worker);
  await worker.handle(boot);
  assert.equal(restored, state);
  assert.equal(boot.state, undefined);
  assert.equal(run, true);
});

test('restore does not fetch initial guest payloads and transfers its snapshot', async () => {
  const page = readFileSync(new URL('../web/linux-page.js', import.meta.url), 'utf8');
  const fetched = [], sent = [];
  const buffers = new Map();
  const context = vm.createContext({
    window: {}, Blob, URL: { createObjectURL() { return 'blob:worker'; } },
    Worker: class { postMessage(message, transfer) { sent.push({ message, transfer }); } },
    AndroidVM: { event() {} },
    async fetch(url) {
      fetched.push(url);
      const buffer = new ArrayBuffer(8); buffers.set(url, buffer);
      return { ok: true, headers: { get: () => null }, text: async () => '', arrayBuffer: async () => buffer };
    },
  });
  vm.runInContext(page, context);
  await context.window.vmSend({ type: 'boot', restore: true });
  assert.ok(fetched.includes('/runtime/state.bin'));
  assert.ok(!fetched.includes('/runtime/alpine.tar.gz'));
  assert.ok(!fetched.includes('/runtime/dsha-guest'));
  assert.equal(sent[0].message.state, buffers.get('/runtime/state.bin'));
  assert.ok(sent[0].transfer.includes(sent[0].message.state));
  assert.equal(sent[0].transfer.includes(undefined), false);
});


test('state reads stream into one sized buffer and rejects a mismatched length', async () => {
  const page = readFileSync(new URL('../web/linux-page.js', import.meta.url), 'utf8');
  async function read(length, chunks) {
    const context = vm.createContext({
      window: {}, AndroidVM: { event() {} },
      fetch: async () => ({ ok: true, headers: { get: () => String(length) },
        body: { getReader() { let index = 0; return {
          async read() { return index < chunks.length ? { value: new Uint8Array(chunks[index++]), done: false } : { done: true }; },
          releaseLock() {},
        }; } },
        arrayBuffer() { throw new Error('unexpected buffering'); },
      }),
    });
    vm.runInContext(page, context);
    return vm.runInContext("bytes('state.bin')", context);
  }
  assert.deepEqual([...new Uint8Array(await read(4, [[1, 2], [3, 4]]))], [1, 2, 3, 4]);
  await assert.rejects(read(3, [[1, 2]]), /shorter/);
  await assert.rejects(read(1, [[1, 2]]), /exceeds/);
});
