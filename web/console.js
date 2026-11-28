import { Terminal } from '@xterm/xterm';
import { FitAddon } from '@xterm/addon-fit';
import { WebglAddon } from '@xterm/addon-webgl';
import { installConsoleRenderer } from './console-renderer.js';
import { installConsoleTouch } from './console-touch.js';
import { observeLayout, afterFonts } from './page-layout.js';

function openConsole() {
  const host = document.getElementById('terminal');
  const restore = document.getElementById('restore');
  restore.addEventListener('click', () => ConsoleNative.restoreSize());
  const keys = document.getElementById('keys');
  const terminal = new Terminal({
    fontFamily: 'DSHAMono, DSHACjk, monospace',
    fontSize: 13,
    cursorStyle: 'block',
    cursorInactiveStyle: 'block',
    scrollback: 3000,
    disableStdin: true,
    theme: {
      background: '#000000',
      foreground: '#f5f5f5',
      cursor: '#ffffff',
      cursorAccent: '#000000',
      selectionBackground: '#37475a',
    },
  });
  const fit = new FitAddon();
  terminal.loadAddon(fit);
  terminal.open(host);
  installConsoleRenderer(terminal, () => new WebglAddon());
  installConsoleTouch(host, terminal);
  terminal.onResize(({ rows, cols }) => ConsoleNative.resize(rows, cols));

  const ctrl = keys.querySelector('[data-key="Control"]');
  const alt = keys.querySelector('[data-key="Alt"]');
  const pressed = (key) => key.getAttribute('aria-pressed') === 'true';
  const clearModifiers = () => {
    ctrl.setAttribute('aria-pressed', 'false');
    alt.setAttribute('aria-pressed', 'false');
  };
  terminal.onData((data) => {
    if (pressed(ctrl) && data.length === 1) {
      const code = data.toUpperCase().charCodeAt(0);
      if (code >= 64 && code <= 95) data = String.fromCharCode(code - 64);
      else if (data === ' ') data = '\0';
      else if (data === '?') data = '\x7f';
    }
    if (pressed(alt)) data = '\x1b' + data;
    clearModifiers();
    ConsoleNative.input(data);
  });
  const cursorKeys = {
    Home: 'H',
    End: 'F',
    ArrowUp: 'A',
    ArrowDown: 'B',
    ArrowRight: 'C',
    ArrowLeft: 'D',
  };
  const special = { Escape: '\x1b', Tab: '\t', PageUp: '\x1b[5~', PageDown: '\x1b[6~' };
  keys.addEventListener('mousedown', (event) => event.preventDefault());
  keys.addEventListener('click', (event) => {
    const button = event.target.closest('button');
    if (!button || terminal.options.disableStdin) return;
    if (button === ctrl || button === alt) {
      button.setAttribute('aria-pressed', String(!pressed(button)));
      return;
    }
    const key = button.dataset.key;
    const cursor = cursorKeys[key];
    if ((cursor || key === 'PageUp' || key === 'PageDown') && (pressed(ctrl) || pressed(alt))) {
      const modifier = 1 + (pressed(ctrl) ? 4 : 0) + (pressed(alt) ? 2 : 0);
      const prefix = cursor ? '1' : key === 'PageUp' ? '5' : '6';
      clearModifiers();
      terminal.input('\x1b[' + prefix + ';' + modifier + (cursor || '~'));
    } else {
      terminal.input(
        cursor
          ? (terminal.modes.applicationCursorKeysMode ? '\x1bO' : '\x1b[') + cursor
          : (special[key] ?? key),
      );
    }
  });
  // Tapping below a short transcript should open the same input as tapping its prompt.
  host.addEventListener('click', () => {
    if (!terminal.options.disableStdin && !terminal.hasSelection()) terminal.focus();
  });

  window.consoleOutput = (encoded) =>
    terminal.write(Uint8Array.from(atob(encoded), (c) => c.charCodeAt(0)));
  window.consoleConfigure = ({ size, system, connected, fullscreen }) => {
    restore.hidden = !fullscreen;
    const family = system ? 'monospace' : 'DSHAMono, DSHACjk, monospace';
    if (terminal.options.fontSize !== size || terminal.options.fontFamily !== family) {
      terminal.options.fontSize = size;
      terminal.options.fontFamily = family;
      fit.fit();
    }
    terminal.options.disableStdin = !connected;
    keys.toggleAttribute('inert', !connected);
    if (!connected) clearModifiers();
  };
  window.consoleKey = (data) => terminal.input(data);
  window.consoleText = () =>
    Array.from(
      { length: terminal.buffer.active.length },
      (_, i) => terminal.buffer.active.getLine(i)?.translateToString(true) || '',
    ).join('\n');
  observeLayout(host, () => fit.fit());
  fit.fit();
  ConsoleNative.ready();
  afterFonts(() => fit.fit());
}

try {
  openConsole();
} catch (error) {
  ConsoleNative.failed(String(error.message || error));
}
