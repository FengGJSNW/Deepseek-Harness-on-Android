import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import test from 'node:test';
import vm from 'node:vm';

const source = readFileSync(new URL('../web/linux-worker.js', import.meta.url), 'utf8');

test('guest reads bound requested chunks and retain legacy default', async () => {
  const bytes = Buffer.alloc(600000, 71);
  const outputs = [];
  const instance = {
    fs9p: {
      SearchPath: () => ({ id: 1 }),
      GetInode: () => ({ mode: 32768, size: bytes.length }),
      Read: async (_id, offset, length) => bytes.subarray(offset, offset + length),
    },
  };
  const worker = vm.createContext({
    self: {},
    instance,
    btoa,
    setTimeout,
    clearTimeout,
    postMessage: (message) => outputs.push(message),
  });
  vm.runInContext(source + '\nvm = instance;', worker);
  const read = (offset, length) =>
    worker.handle({ type: 'fs', action: 'read', path: '/a', id: 'x', offset, length });
  await read(0, undefined);
  assert.equal(Buffer.from(outputs.pop().data, 'base64').length, 196608);
  await read(196608, 393216);
  assert.equal(Buffer.from(outputs.pop().data, 'base64').length, 393216);
  await read(589824, 393216);
  assert.equal(Buffer.from(outputs.pop().data, 'base64').length, 10176);
  await assert.rejects(read(0, 393217), /Invalid guest file chunk length/);
  await assert.rejects(read(-1, 1), /Invalid guest file offset/);
});

test('binary file frames carry a bounded token, offset, size and exact bytes', async () => {
  const bytes = Buffer.alloc(900000, 83),
    outputs = [];
  const instance = {
    fs9p: {
      SearchPath: () => ({ id: 1 }),
      GetInode: () => ({ mode: 32768, size: bytes.length }),
      Read: async (_id, offset, length) => bytes.subarray(offset, offset + length),
    },
  };
  const worker = vm.createContext({
    self: {},
    instance,
    btoa,
    setTimeout,
    clearTimeout,
    postMessage: (message) => outputs.push(message),
  });
  vm.runInContext(source + '\nvm = instance;', worker);
  const read = (token, offset, length) =>
    worker.handle({
      type: 'fs',
      action: 'read',
      path: '/a',
      id: 'file:' + token,
      token,
      binary: true,
      offset,
      length,
    });
  await read(3, 100, 786432);
  const message = outputs.pop(),
    frame = Buffer.from(message.frame);
  assert.equal(message.type, 'fileBinary');
  assert.equal(frame.readUInt32LE(0), 3);
  assert.equal(frame.readUInt32LE(4), 100);
  assert.equal(frame.readUInt32LE(8), bytes.length);
  assert.deepEqual(frame.subarray(12), bytes.subarray(100, 786532));
  await assert.rejects(read(0, 0, 1), /Invalid guest file binary request/);
  await assert.rejects(read(3, 0, 786433), /Invalid guest file chunk length/);
});

test('page identifies a missing binary file bridge without hiding worker file failures', async () => {
  const page = readFileSync(new URL('../web/linux-page.js', import.meta.url), 'utf8');
  const events = [];
  let worker;
  const context = vm.createContext({
    window: {},
    Blob,
    URL: { createObjectURL: () => 'blob:worker' },
    Worker: class {
      constructor() {
        worker = this;
      }
      postMessage() {}
    },
    AndroidVM: { event: (message) => events.push(JSON.parse(message)) },
    fetch: async () => ({
      ok: true,
      text: async () => '',
      arrayBuffer: async () => new ArrayBuffer(1),
    }),
  });
  vm.runInContext(page, context);
  await context.window.vmSend({ type: 'boot' });
  events.length = 0;
  worker.onmessage({ data: { type: 'fileBinary', id: 'file:7', frame: new ArrayBuffer(12) } });
  assert.equal(events[0].id, 'file:7');
  assert.match(events[0].error, /^BINARY_BRIDGE_UNAVAILABLE: /);
  worker.onmessage({ data: { type: 'fault', id: 'file:8', error: 'Guest file does not exist' } });
  assert.equal(events[1].error, 'Guest file does not exist');
});
