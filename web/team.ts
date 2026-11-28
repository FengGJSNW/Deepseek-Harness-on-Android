import { workMode } from './workflow.ts';
/** Independent kernels share only the native permission boundary and explicit messages. */
export async function createTeam(create: any, rpc: any, notify: any, config: any) {
  const workers = new Map<string, any>();
  const max = Math.max(1, Math.min(8, config.maxAgents || 4));
  let closing = false;
  const stopped = new AbortController();
  const wait = async (pending: Promise<any>, signal?: AbortSignal) => {
    signal?.throwIfAborted();
    stopped.signal.throwIfAborted();
    let onAbort: () => void = () => {};
    const aborted = new Promise<never>((_, reject) => {
      onAbort = () => reject(Error('等待已停止'));
      signal?.addEventListener('abort', onAbort, { once: true });
      stopped.signal.addEventListener('abort', onAbort, { once: true });
    });
    try {
      return await Promise.race([pending, aborted]);
    } finally {
      signal?.removeEventListener('abort', onAbort);
      stopped.signal.removeEventListener('abort', onAbort);
    }
  };
  const owner = (worker: any, type: string, value: any) =>
    notify('agent_event', { id: worker.id, name: worker.name, parent: worker.parent, type, value });
  const disposeWorker = (worker: any): Promise<void> =>
    (worker.disposal ??= (async () => {
      await worker.initializing?.catch(() => {});
      await worker.done;
      await worker.kernel?.dispose();
    })());
  const start = async (worker: any) => {
    worker.status = 'running';
    worker.busy = true;
    worker.releasing = false;
    worker.failed = false;
    let status = 'done';
    worker.ready = rpc('start_worker', { ...worker.job, worker: worker.id, ref: worker.route });
    try {
      await worker.ready;
      if (closing || worker.stopped) throw Error('任务已停止');
      if (!worker.published) {
        worker.published = true;
        owner(worker, 'created', worker.description);
      }
      owner(worker, 'status', 'running');
      while (worker.queue.length && !closing && !worker.stopped) {
        const images = worker.images || [];
        worker.images = [];
        await worker.kernel.send(worker.queue.shift(), images);
      }
      status = worker.failed ? 'failed' : 'done';
    } catch (e: any) {
      status = 'failed';
      if (worker.published) owner(worker, 'error', e.message);
    } finally {
      // Keep the slot occupied until the native permission/model lease is released.
      worker.releasing = true;
      try {
        if (!closing) await rpc('release_worker', { worker: worker.id });
      } catch (error: any) {
        status = 'failed';
        if (worker.published && !closing && !worker.stopped) owner(worker, 'error', error.message);
      } finally {
        worker.busy = false;
        worker.status = closing || worker.stopped ? 'cancelled' : status;
        worker.finish();
        if (worker.published) owner(worker, 'status', worker.status);
      }
    }
  };
  const delegate =
    (parent = '') =>
    async (method: string, args: any, signal: AbortSignal) => {
      signal?.throwIfAborted();
      if (closing) throw Error('任务已停止');
      if (
        workMode(config) !== 'execute' ||
        parent ||
        config.isSubagent ||
        config.effort !== 'ultra' ||
        ['none', 'read'].includes(config.access)
      )
        throw Error('只有 Ultra 模式的主智能体可管理子智能体');
      if (method === 'spawn_agent') {
        const pending = () => [...workers.values()].filter((w) => w.busy);
        while (pending().length >= max) {
          await wait(Promise.race(pending().map((w) => w.finished)), signal);
          signal?.throwIfAborted();
          if (closing) throw Error('任务已停止');
        }
        const id = crypto.randomUUID();
        let finish: () => void = () => {};
        const finished = new Promise<void>((resolve) => {
          finish = resolve;
        });
        const worker: any = {
          id,
          parent,
          name: String(args.name).slice(0, 40),
          job: args,
          queue: [String(args.task) + (args.inputs ? '\n' + args.inputs : '')],
          result: '',
          status: 'running',
          busy: true,
          finished,
          finish,
        };
        workers.set(id, worker);
        const childRpc = (method: string, args: any = {}, signal: any) =>
          ['begin', 'end', 'stop'].includes(method)
            ? Promise.resolve({})
            : rpc(method, { ...args, _agentId: id }, signal);
        try {
          const route = await rpc('schedule_worker', { ...args, worker: id }, signal);
          if (!route?.model) throw Error('没有获准的子 Agent，请由主 Agent 处理');
          signal?.throwIfAborted();
          if (closing || worker.stopped) throw Error('任务已停止');
          const { model, effort } = route;
          worker.route = route.ref;
          worker.images = route.images || [];
          worker.description = { task: args.task, model, effort, connection: route.connection };
          worker.initializing = create(
            childRpc,
            (type: string, value: any) => {
              if (type === 'assistant') worker.result += (worker.result ? '\n\n' : '') + value;
              if (type === 'turn_end' && value.reason?.kind === 'error') worker.failed = true;
              if (worker.published) owner(worker, type, value);
            },
            {
              ...config,
              model,
              effort,
              apiModels: { ...config.apiModels, [model]: route.metadata },
              isSubagent: true,
              seed: undefined,
              recoveredHistory: undefined,
              files: [],
              delegate: undefined,
            },
          );
          worker.kernel = await worker.initializing;
          signal?.throwIfAborted();
          if (closing || worker.stopped) throw Error('任务已停止');
        } catch (error: any) {
          worker.status = 'failed';
          worker.busy = false;
          worker.finish();
          workers.delete(id);
          try {
            await disposeWorker(worker);
          } finally {
            throw error;
          }
        }
        worker.done = start(worker);
        await worker.ready;
        return { id, message: '子智能体已启动' };
      }
      const worker = workers.get(args.id);
      if (!worker || worker.parent !== parent) return { error: '子智能体不存在或不属于当前智能体' };
      if (method === 'send_agent') {
        // A follow-up arriving during release must acquire a fresh native lease.
        if (worker.releasing) await wait(worker.done, signal);
        if (closing || worker.stopped) return { error: '子智能体已停止' };
        worker.queue.push(args.message);
        if (!worker.busy) {
          if ([...workers.values()].filter((w) => w.busy).length >= max) {
            worker.queue.pop();
            return { error: '已达到并发上限' };
          }
          worker.finished = new Promise<void>((resolve) => {
            worker.finish = resolve;
          });
          worker.done = start(worker);
          await worker.ready;
        }
        return { message: '说明已加入子智能体消息队列' };
      }
      if (method === 'stop_agent') {
        const stop = async (w: any) => {
          w.stopped = true;
          w.status = 'cancelled';
          w.queue = [];
          await Promise.all([...workers.values()].filter((c) => c.parent === w.id).map(stop));
          await w.kernel?.stop();
          owner(w, 'status', 'cancelled');
        };
        await stop(worker);
        return { message: '子智能体已停止' };
      }
      await wait(worker.done, signal);
      return { id: worker.id, status: worker.status, result: worker.result };
    };
  const rootRpc = (method: string, args: any = {}, signal: any) =>
    method === 'end' ? Promise.resolve({}) : rpc(method, args, signal);
  const root = await create(rootRpc, notify, { ...config, delegate: delegate() });
  return {
    ...root,
    async send(text: string, images: any[]) {
      try {
        await root.send(text, images);
        // Never report the task complete while delegated work is still changing its files.
        while ([...workers.values()].some((w) => w.busy)) {
          await Promise.all([...workers.values()].map((w) => w.finished));
        }
      } finally {
        await rpc('end');
      }
    },
    async stopAgent(id: string) {
      const w = workers.get(id);
      if (w) return delegate(w.parent)('stop_agent', { id }, new AbortController().signal);
    },
    cancelFromNative() {
      closing = true;
      stopped.abort();
      root.cancelFromNative();
      for (const w of workers.values()) {
        w.stopped = true;
        w.status = 'cancelled';
        w.kernel?.cancelFromNative();
      }
    },
    async dispose() {
      closing = true;
      stopped.abort();
      for (const w of workers.values()) w.kernel?.cancelFromNative();
      await Promise.allSettled([...workers.values()].map(disposeWorker));
      await root.dispose();
    },
  };
}
