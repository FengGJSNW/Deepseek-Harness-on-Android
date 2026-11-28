/* Only this packaged page can reach the small, per-runtime native bridge. */
let worker;
const bytes = async (name) => {
  const response = await fetch('/runtime/' + name);
  if (!response.ok) throw new Error('Runtime asset unavailable: ' + name);
  if (name !== 'state.bin') return response.arrayBuffer();
  const lengthHeader = response.headers.get('Content-Length');
  const length = lengthHeader && /^\d+$/.test(lengthHeader) ? Number(lengthHeader) : NaN;
  if (!Number.isSafeInteger(length) || length < 1 || !response.body) return response.arrayBuffer();
  const buffer = new Uint8Array(length);
  const reader = response.body.getReader();
  let offset = 0;
  try {
    for (;;) {
      const { value, done } = await reader.read();
      if (done) break;
      if (value.byteLength > length - offset)
        throw new Error('Runtime state exceeds Content-Length');
      buffer.set(value, offset);
      offset += value.byteLength;
    }
    if (offset !== length) throw new Error('Runtime state is shorter than Content-Length');
    return buffer.buffer;
  } finally {
    reader.releaseLock();
  }
};
window.vmSend = async (m) => {
  try {
    if (m.type === 'boot') {
      const [source, wasm, bios, vgabios, kernel, helper, alpine] = await Promise.all([
        fetch('/assets/linux-worker.js').then((r) => r.text()),
        bytes('v86.wasm'),
        bytes('seabios.bin'),
        bytes('vgabios.bin'),
        bytes('kernel.bin'),
        m.restore ? undefined : bytes('dsha-guest'),
        m.restore ? undefined : bytes('alpine.tar.gz'),
      ]);
      worker = new Worker(URL.createObjectURL(new Blob([source], { type: 'text/javascript' })));
      worker.onmessage = ({ data }) => {
        if (data.type === 'fileBinary') {
          try {
            DshaFile.postMessage(data.frame);
          } catch (error) {
            AndroidVM.event(
              JSON.stringify({
                type: 'fault',
                id: data.id,
                error: 'BINARY_BRIDGE_UNAVAILABLE: ' + String(error),
              }),
            );
          }
          return;
        }
        if (data.type !== 'stateBinary') return AndroidVM.event(JSON.stringify(data));
        try {
          const header = new DataView(data.frame);
          header.setUint32(0, data.id, true);
          header.setUint32(4, data.offset, true);
          DshaSnapshot.postMessage(data.frame);
        } catch (error) {
          worker.postMessage({
            type: 'rpc',
            id: data.id,
            error: 'BINARY_BRIDGE_UNAVAILABLE: ' + String(error),
          });
        }
      };
      worker.onerror = (event) =>
        AndroidVM.event(JSON.stringify({ type: 'fault', error: event.message }));
      const state = m.restore ? await bytes('state.bin') : undefined;
      const binarySnapshots = typeof DshaSnapshot !== 'undefined';
      worker.postMessage(
        { ...m, wasm, bios, vgabios, kernel, helper, alpine, state, binarySnapshots },
        [
          wasm,
          bios,
          vgabios,
          kernel,
          ...(helper ? [helper] : []),
          ...(alpine ? [alpine] : []),
          ...(state ? [state] : []),
        ],
      );
    } else worker.postMessage(m);
  } catch (error) {
    AndroidVM.event(JSON.stringify({ type: 'fault', id: m.id, error: String(error) }));
  }
};
AndroidVM.event(JSON.stringify({ type: 'pageReady' }));
