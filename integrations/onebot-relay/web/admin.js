'use strict';
const $ = (id) => document.getElementById(id);
let session = null;
let busy = false;
let dirty = false;
function notice(text, error = false) {
  $('notice').textContent = text;
  $('notice').classList.toggle('error', error);
}
function setBusy(value) {
  busy = value;
  for (const control of $('settings').elements) control.disabled = value;
  $('save').disabled = value || !session;
  $('reload').disabled = value;
}
function status(data) {
  for (const [prefix, connected] of [
    ['phone', data.phone_connected],
    ['bot', data.upstream_connected],
  ]) {
    $(prefix + '-status').textContent = connected ? '已连接' : '等待连接';
    $(prefix + '-dot').classList.toggle('online', connected);
  }
  $('listener').textContent = `${data.listener.bind}:${data.listener.port}`;
  $('tls').textContent = data.listener.tls
    ? 'TLS'
    : data.listener.tls_proxy
      ? 'TLS 代理'
      : '本机连接';
}
function fill(data) {
  session = data;
  $('upstream').value = data.upstream;
  $('phone-token').value = '';
  $('bot-token').value = '';
  $('clear-bot').checked = false;
  $('phone-set').textContent = data.phone_token_set ? '已配置' : '未配置';
  $('bot-set').textContent = data.bot_token_set ? '已配置' : '未配置';
  const localPort = location.port || '80';
  $('ssh').textContent = `ssh -N -L ${localPort}:127.0.0.1:${data.listener.admin_port} 用户@服务器`;
  $('local-url').textContent = location.origin;
  dirty = false;
  status(data);
}
function unknownStatus() {
  for (const prefix of ['phone', 'bot']) {
    $(prefix + '-status').textContent = '状态未知';
    $(prefix + '-dot').classList.remove('online');
  }
}
function connectionError(message) {
  const error = new Error(message);
  error.connectionFailure = true;
  return error;
}
async function requestSettings(options = {}) {
  const controller = new AbortController();
  const timer = setTimeout(() => controller.abort(), 20000);
  try {
    const response = await fetch('/api/settings', {
      ...options,
      cache: 'no-store',
      signal: controller.signal,
    });
    let data;
    try {
      data = await response.json();
    } catch (error) {
      if (controller.signal.aborted) throw error;
      throw connectionError('服务器响应无效，请检查 SSH 隧道。');
    }
    if (!response.ok) throw new Error(data.error || '请求失败');
    if (
      !data ||
      typeof data.upstream !== 'string' ||
      !data.listener ||
      typeof data.csrf !== 'string' ||
      !Number.isInteger(data.revision)
    ) {
      throw connectionError('服务器响应无效，请检查 SSH 隧道。');
    }
    return data;
  } catch (error) {
    if (controller.signal.aborted) {
      throw connectionError('请求超时，请重新载入核对当前配置。未保存的输入已保留。');
    }
    if (error instanceof TypeError) {
      throw connectionError('连接中断，请检查 SSH 隧道。未保存的输入已保留。');
    }
    throw error;
  } finally {
    clearTimeout(timer);
  }
}
function fetchSettings() {
  return requestSettings();
}
async function load() {
  if (busy) return;
  setBusy(true);
  try {
    fill(await fetchSettings());
    notice('已载入服务器配置');
  } catch (error) {
    if (error.connectionFailure) unknownStatus();
    notice(error.message, true);
  } finally {
    setBusy(false);
  }
}
$('reload').addEventListener('click', () => {
  if (!dirty || confirm('重新载入将放弃未保存的修改，继续吗？')) load();
});
$('settings').addEventListener('input', () => {
  dirty = true;
});
$('generate').addEventListener('click', () => {
  const bytes = crypto.getRandomValues(new Uint8Array(32));
  $('phone-token').value = btoa(String.fromCharCode(...bytes))
    .replaceAll('+', '-')
    .replaceAll('/', '_')
    .replaceAll('=', '');
  dirty = true;
  notice('新令牌已填入。请复制到手机，保存后生效。');
});
$('copy-token').addEventListener('click', async () => {
  const value = $('phone-token').value;
  if (!value) return notice('先填写或生成新令牌；现有令牌不会回显。', true);
  try {
    await navigator.clipboard.writeText(value);
    notice('新令牌已复制');
  } catch {
    notice('浏览器未允许复制，请选择输入框内容手动复制。', true);
  }
});
$('settings').addEventListener('submit', async (event) => {
  event.preventDefault();
  if (busy || !session) return;
  setBusy(true);
  try {
    const data = {
      revision: session.revision,
      upstream: $('upstream').value.trim(),
      phone_token: $('phone-token').value,
      bot_token: $('bot-token').value,
      clear_bot_token: $('clear-bot').checked,
    };
    const result = await requestSettings({
      method: 'POST',
      headers: { 'Content-Type': 'application/json', 'X-DSHA-CSRF': session.csrf },
      body: JSON.stringify(data),
    });
    fill(result);
    notice('已保存并应用。手机可使用当前令牌重新连接。');
  } catch (error) {
    if (error.connectionFailure) unknownStatus();
    notice(error.message, true);
  } finally {
    setBusy(false);
  }
});
async function refreshStatus() {
  if (!document.hidden && !busy && session) {
    const observed = session;
    try {
      const data = await fetchSettings();
      // A save/load that completed during this request owns the newer session.
      if (!busy && session === observed) {
        status(data);
        if (!dirty) fill(data);
      }
    } catch {
      if (!busy && session === observed) {
        unknownStatus();
        notice('状态连接中断，未保存的输入已保留。', true);
      }
    }
  }
  setTimeout(refreshStatus, 5000);
}
window.addEventListener('beforeunload', (event) => {
  if (dirty) {
    event.preventDefault();
    event.returnValue = '';
  }
});
load();
setTimeout(refreshStatus, 5000);
