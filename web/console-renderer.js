// Keep the terminal and its buffer alive when GPU acceleration is unavailable or lost.
export function installConsoleRenderer(terminal, createAddon) {
  let addon;
  let loss;
  let disposed = false;
  const dispose = () => {
    if (disposed) return;
    disposed = true;
    loss?.dispose();
    addon?.dispose(); // xterm restores its DOM renderer on addon disposal.
  };
  try {
    addon = createAddon();
    loss = addon.onContextLoss(dispose);
    terminal.loadAddon(addon);
  } catch {
    dispose();
  }
  return { dispose };
}
