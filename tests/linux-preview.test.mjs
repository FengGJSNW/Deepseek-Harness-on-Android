import assert from 'node:assert/strict';
import fs from 'node:fs';
import test from 'node:test';
import vm from 'node:vm';

function worker(nodes) {
  const messages = [];
  const files = new Map(nodes.map((n, i) => [i, n]));
  const tree = {
    Search(parent, name) { return files.get(parent)?.children?.[name] ?? -1; },
    GetInode(id) { return files.get(id); },
    async Read(id, offset, count) { return files.get(id).data.subarray(offset, offset + count); },
  };
  const context = vm.createContext({ self: {}, postMessage: (m) => messages.push(m),
    btoa: (s) => Buffer.from(s, 'binary').toString('base64'),
    atob: (s) => Buffer.from(s, 'base64').toString('binary'),
    TextEncoder, TextDecoder, Uint8Array, setTimeout, clearTimeout, queueMicrotask });
  const source = fs.readFileSync(new URL('../web/linux-worker.js', import.meta.url), 'utf8');
  vm.runInContext(source + '\n;globalThis.qa = { setVm(x) { vm = x; }, handle };', context);
  context.qa.setVm({ fs9p: tree });
  return { messages, handle: context.qa.handle };
}

test('sandbox preview binds a regular inode, refuses links, and limits output', async () => {
  const data = new TextEncoder().encode('one\ntwo\nthree\n');
  const env = worker([
    { mode: 16384, children: { alpine: 1 } },
    { mode: 16384, children: { workspace: 2 } },
    { mode: 16384, children: { 'AGENTS.md': 3, link: 4, sub: 5 } },
    { mode: 32768, size: data.length, data },
    { mode: 40960, size: 0 },
    { mode: 40960, size: 0 },
  ]);
  const preview = (path, lines = 2, limit = 64) => env.handle({
    type: 'fs', action: 'preview', path, lines, limit, id: 'fixture',
  });
  await preview('/alpine/workspace/AGENTS.md');
  assert.equal(Buffer.from(env.messages.at(-1).data, 'base64').toString(), 'one\ntwo\n');
  await preview('/alpine/workspace/AGENTS.md', 10, 5);
  assert.equal(env.messages.at(-1).truncated, true);
  await assert.rejects(preview('/alpine/workspace/link'), /regular file/);
  await assert.rejects(preview('/alpine/workspace/sub/AGENTS.md'), /ordinary directories/);
  await assert.rejects(preview('/alpine/workspace/../secret'), /Invalid guest filesystem path/);
  await assert.rejects(preview('/alpine/workspace/AGENTS.md', 101), /Invalid bounded/);
});
