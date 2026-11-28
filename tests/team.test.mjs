import assert from 'node:assert/strict';
import test from 'node:test';
import { build } from 'esbuild';

const compiled = await build({
  entryPoints: ['web/team.ts'],
  bundle: true,
  write: false,
  format: 'esm',
  platform: 'node',
});
const { createTeam } = await import(
  `data:text/javascript;base64,${Buffer.from(compiled.outputFiles[0].text + '\n//# sourceURL=team-regression.bundle.mjs').toString('base64')}`
);
const deferred = () => Promise.withResolvers();
const flush = () => new Promise((resolve) => setImmediate(resolve));

async function fixture({ holdSend = false, holdRelease = false } = {}) {
  let delegate;
  const sent = [];
  const sendGate = deferred();
  const releaseGate = deferred();
  const releasing = deferred();
  const leases = new Set();
  const team = await createTeam(
    async (_rpc, _notify, cfg) => {
      if (!cfg.isSubagent) delegate = cfg.delegate;
      return {
        async send(text) {
          sent.push(text);
          if (holdSend) await sendGate.promise;
        },
        async stop() {
          sendGate.resolve();
        },
        async dispose() {},
        cancelFromNative() {
          sendGate.resolve();
        },
      };
    },
    async (method, args) => {
      if (method === 'schedule_worker' || method === 'start_worker') {
        assert.ok(leases.size < 1, 'native worker lease is still occupied');
        if (method === 'start_worker') leases.add(args.worker);
        return { model: 'test', ref: 'test::model', effort: 'low' };
      }
      if (method === 'release_worker') {
        releasing.resolve();
        if (holdRelease) await releaseGate.promise;
        leases.delete(args.worker);
      }
      return {};
    },
    () => {},
    { effort: 'ultra', access: 'ask', maxAgents: 1 },
  );
  const spawn = (task, signal = new AbortController().signal) =>
    delegate('spawn_agent', { name: task, task, tools: [] }, signal);
  return {
    team,
    delegate,
    spawn,
    sent,
    releasing,
    sendGate,
    releaseGate,
    async close() {
      sendGate.resolve();
      releaseGate.resolve();
      await team.dispose();
    },
  };
}

test('a delegation waiting for capacity aborts before the running child finishes', async () => {
  const f = await fixture({ holdSend: true });
  try {
    await f.spawn('first');
    const controller = new AbortController();
    let settled = false;
    const queued = f.spawn('queued', controller.signal).then(
      () => assert.fail('aborted delegation started'),
      () => {
        settled = true;
      },
    );
    controller.abort();
    await flush();
    assert.equal(settled, true, 'aborted queue entry must not wait for another worker');
    await queued;
    assert.deepEqual(f.sent, ['first']);
  } finally {
    await f.close();
  }
});

test('a native worker lease remains occupied until release has completed', async () => {
  const f = await fixture({ holdRelease: true });
  try {
    await f.spawn('first');
    await f.releasing.promise;
    let error;
    const next = f.spawn('second').catch((e) => {
      error = e;
    });
    await flush();
    assert.equal(error, undefined, 'queued spawn must wait for native cleanup');
    assert.deepEqual(f.sent, ['first']);
    f.releaseGate.resolve();
    await next;
    assert.equal(error, undefined);
    assert.deepEqual(f.sent, ['first', 'second']);
  } finally {
    await f.close();
  }
});

test('follow-up submitted while the native lease is releasing is not lost', async () => {
  const f = await fixture({ holdRelease: true });
  try {
    const { id } = await f.spawn('first');
    await f.releasing.promise;
    let error;
    const next = f
      .delegate('send_agent', { id, message: 'follow-up' }, new AbortController().signal)
      .catch((e) => {
        error = e;
      });
    await flush();
    assert.equal(error, undefined);
    f.releaseGate.resolve();
    await next;
    await flush();
    assert.equal(error, undefined);
    assert.deepEqual(f.sent, ['first', 'follow-up']);
  } finally {
    await f.close();
  }
});

test('disposing a team during child initialization closes the late kernel without starting it', async () => {
  let delegate;
  let childDisposed = 0;
  let nativeStarts = 0;
  const creating = deferred();
  const initialized = deferred();
  const team = await createTeam(
    async (_rpc, _notify, cfg) => {
      if (!cfg.isSubagent) delegate = cfg.delegate;
      else {
        creating.resolve();
        await initialized.promise;
      }
      return {
        async send() {},
        async dispose() {
          if (cfg.isSubagent) childDisposed++;
        },
        cancelFromNative() {},
      };
    },
    async (method) => {
      if (method === 'start_worker') nativeStarts++;
      return { model: 'test', ref: 'test::model', effort: 'low' };
    },
    () => {},
    { effort: 'ultra', access: 'ask' },
  );
  const spawn = delegate(
    'spawn_agent',
    { name: 'child', task: 'task', tools: [] },
    new AbortController().signal,
  ).then(
    () => false,
    () => true,
  );
  await creating.promise;
  const disposing = team.dispose();
  initialized.resolve();
  assert.equal(await spawn, true);
  await disposing;
  assert.equal(nativeStarts, 0);
  assert.equal(childDisposed, 1);
});

test('follow-up resets a previous turn error instead of staying failed forever', async () => {
  let delegate;
  let turns = 0;
  const team = await createTeam(
    async (_rpc, notify, cfg) => {
      if (!cfg.isSubagent) delegate = cfg.delegate;
      return {
        async send() {
          if (turns++ === 0) notify('turn_end', { reason: { kind: 'error' } });
        },
        async dispose() {},
        cancelFromNative() {},
      };
    },
    async () => ({ model: 'test', ref: 'test::model', effort: 'low' }),
    () => {},
    { effort: 'ultra', access: 'ask' },
  );
  const signal = new AbortController().signal;
  try {
    const { id } = await delegate(
      'spawn_agent',
      { name: 'child', task: 'first', tools: [] },
      signal,
    );
    assert.equal((await delegate('wait_agent', { id }, signal)).status, 'failed');
    await delegate('send_agent', { id, message: 'retry' }, signal);
    assert.equal((await delegate('wait_agent', { id }, signal)).status, 'done');
  } finally {
    await team.dispose();
  }
});

test('native release failure becomes a failed worker result without an unhandled rejection', async () => {
  let delegate;
  const team = await createTeam(
    async (_rpc, _notify, cfg) => {
      if (!cfg.isSubagent) delegate = cfg.delegate;
      return { async send() {}, async dispose() {}, cancelFromNative() {} };
    },
    async (method) => {
      if (method === 'release_worker') throw Error('native release failed');
      return { model: 'test', ref: 'test::model', effort: 'low' };
    },
    () => {},
    { effort: 'ultra', access: 'ask' },
  );
  const signal = new AbortController().signal;
  try {
    const { id } = await delegate(
      'spawn_agent',
      { name: 'child', task: 'task', tools: [] },
      signal,
    );
    assert.equal((await delegate('wait_agent', { id }, signal)).status, 'failed');
  } finally {
    await team.dispose();
  }
});
