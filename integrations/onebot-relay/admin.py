"""Loopback-only management UI for an SSH tunnel; never serve this on the relay port."""

import asyncio
from concurrent.futures import TimeoutError as FutureTimeoutError
import hmac
import json
import os
from pathlib import Path
import secrets
import threading
import time
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from urllib.parse import urlsplit

from relay import validate_upstream


def validate_settings(value):
    if not isinstance(value, dict):
        raise ValueError("配置必须是 JSON 对象")
    upstream = validate_upstream(value.get("upstream", ""))
    phone = value.get("phone_token", "")
    bot = value.get("bot_token", "")
    for token, required in ((phone, True), (bot, False)):
        if not isinstance(token, str) or len(token) > 2048:
            raise ValueError("令牌格式无效")
        if (required and len(token) < 24) or any(ord(c) < 33 or ord(c) > 126 for c in token):
            raise ValueError("手机令牌至少 24 位，令牌仅支持无空格的 ASCII 字符")
    return {"upstream": upstream, "phone_token": phone, "bot_token": bot}


class ConflictError(ValueError):
    pass


class SettingsStore:
    def __init__(self, path):
        self.path = Path(path)

    def load(self, defaults):
        if self.path.is_symlink():
            raise ValueError("配置文件不能是符号链接")
        if self.path.exists():
            if self.path.stat().st_size > 16384:
                raise ValueError("配置文件过大")
            return validate_settings(json.loads(self.path.read_text(encoding="utf-8")))
        return validate_settings(defaults)

    def save(self, settings):
        self.path.parent.mkdir(parents=True, exist_ok=True)
        if self.path.is_symlink():
            raise ValueError("配置文件不能是符号链接")
        temporary = self.path.with_name(self.path.name + "." + secrets.token_hex(8) + ".tmp")
        try:
            fd = os.open(temporary, os.O_WRONLY | os.O_CREAT | os.O_EXCL, 0o600)
            with os.fdopen(fd, "w", encoding="utf-8") as stream:
                json.dump(settings, stream, ensure_ascii=False, indent=2)
                stream.write("\n")
                stream.flush()
                os.fsync(stream.fileno())
            os.replace(temporary, self.path)
        finally:
            temporary.unlink(missing_ok=True)


class RelaySettings:
    def __init__(self, store, defaults):
        self.store = store
        self._current = store.load(defaults)
        self.revision = 0
        self.csrf = secrets.token_urlsafe(32)
        self.clients = set()  # Event loop owns connections; HTTP threads only see counts.
        self.upstream_connected = False
        self._lock = threading.RLock()
        self._apply_lock = asyncio.Lock()
        self.listener = {}

    def snapshot(self):
        with self._lock:
            return dict(self._current)

    def public(self):
        with self._lock:
            return {
                "upstream": self._current["upstream"],
                "phone_token_set": bool(self._current["phone_token"]),
                "bot_token_set": bool(self._current["bot_token"]),
                "revision": self.revision,
                "csrf": self.csrf,
                "phone_connected": bool(self.clients),
                "upstream_connected": self.upstream_connected,
                "listener": dict(self.listener),
            }

    def connected(self, client, present):
        with self._lock:
            if present:
                self.clients.add(client)
            else:
                self.clients.discard(client)
                self.upstream_connected = False

    def upstream_status(self, value):
        with self._lock:
            self.upstream_connected = value

    async def apply(self, patch):
        allowed = {"revision", "upstream", "phone_token", "bot_token", "clear_bot_token"}
        if not isinstance(patch, dict) or set(patch) - allowed:
            raise ValueError("未知的配置字段")
        async with self._apply_lock:
            if type(patch.get("revision")) is not int or patch["revision"] != self.revision:
                raise ConflictError("配置已被另一窗口更新，请重新载入")
            if type(patch.get("clear_bot_token", False)) is not bool:
                raise ValueError("清除令牌选项无效")
            current = self.snapshot()
            changed = dict(current)
            for key in ("upstream", "phone_token", "bot_token"):
                if key in patch:
                    if not isinstance(patch[key], str):
                        raise ValueError("配置值必须是文字")
                    if key == "upstream" or patch[key]:
                        changed[key] = patch[key]
            if patch.get("clear_bot_token"):
                if patch.get("bot_token"):
                    raise ValueError("不能同时填写和清除 AstrBot 令牌")
                changed["bot_token"] = ""
            changed = validate_settings(changed)
            if changed == current:
                return self.public()
            # Keep this short atomic commit on the event loop: cancelling a disk-writing thread
            # cannot otherwise guarantee that the old configuration remains authoritative.
            self.store.save(changed)
            with self._lock:
                self._current = changed
                self.revision += 1
                clients = list(self.clients)
            await asyncio.gather(
                *(client.close(1012, "Settings updated; reconnect") for client in clients),
                return_exceptions=True,
            )
            return self.public()


class AdminServer(ThreadingHTTPServer):
    daemon_threads = True
    block_on_close = False

    def __init__(self, port, settings, loop):
        self.settings = settings
        self.loop = loop
        super().__init__(("127.0.0.1", port), AdminHandler)


class AdminHandler(BaseHTTPRequestHandler):
    server_version = "DSHA-Local-Settings"

    def setup(self):
        super().setup()
        self.connection.settimeout(10)

    def log_message(self, *args):
        pass  # No addresses, request bodies, tokens, or chat content in access logs.

    def allowed(self):
        hosts = self.headers.get_all("Host", [])
        if len(hosts) != 1:
            return False
        try:
            host = urlsplit("http://" + hosts[0])
            if host.hostname not in {"127.0.0.1", "localhost", "::1"}:
                return False
            if host.username or host.password or host.path or host.query or host.fragment:
                return False
            if host.port is not None and not 1 <= host.port <= 65535:
                return False
        except ValueError:
            return False
        origins = self.headers.get_all("Origin", [])
        return (not origins or origins == ["http://" + hosts[0]]) and self.headers.get(
            "Sec-Fetch-Site", "same-origin"
        ) in {"same-origin", "none"}

    def discard_rejected_body(self):
        # HTTP/1.0 closes after the response. Closing with an unread body can send RST
        # and hide a useful 403/413 from a browser whose body arrived after its headers.
        # Drain only a small, unambiguously framed body; never parse/apply rejected JSON.
        if self.command != "POST" or getattr(self, "body_consumed", False):
            return
        lengths = self.headers.get_all("Content-Length", [])
        if self.headers.get("Transfer-Encoding") or len(lengths) != 1:
            return
        value = lengths[0]
        if not value.isascii() or not value.isdigit():
            return
        digits = value.lstrip("0") or "0"
        if len(digits) > 5 or not 0 <= int(digits) <= 65536:
            return
        timeout = self.connection.gettimeout()
        deadline = time.monotonic() + 1
        remaining = int(digits)
        try:
            while remaining:
                budget = deadline - time.monotonic()
                if budget <= 0:
                    break
                self.connection.settimeout(budget)
                # read1 does at most one underlying read, so a drip-feed cannot renew
                # the whole timeout inside BufferedReader.read(N).
                chunk = self.rfile.read1(min(8192, remaining))
                if not chunk:
                    break
                remaining -= len(chunk)
        except OSError:
            pass
        finally:
            self.body_consumed = True
            self.connection.settimeout(timeout)

    def respond(self, status, payload, content_type="application/json; charset=utf-8"):
        if status >= 400:
            self.discard_rejected_body()
        if isinstance(payload, dict):
            payload = json.dumps(payload, ensure_ascii=False).encode("utf-8")
        self.send_response(status)
        self.send_header("Content-Type", content_type)
        self.send_header("Content-Length", str(len(payload)))
        self.send_header("Cache-Control", "no-store")
        self.send_header("X-Content-Type-Options", "nosniff")
        self.send_header("Referrer-Policy", "no-referrer")
        self.send_header(
            "Content-Security-Policy",
            "default-src 'self'; frame-ancestors 'none'; base-uri 'none'; form-action 'self'; object-src 'none'",
        )
        self.end_headers()
        try:
            self.wfile.write(payload)
        except (BrokenPipeError, ConnectionResetError):
            pass

    def do_GET(self):
        if not self.allowed():
            return self.respond(403, {"error": "仅支持本机同源访问"})
        path = urlsplit(self.path).path
        if path == "/api/settings":
            return self.respond(200, self.server.settings.public())
        assets = {
            "/": ("index.html", "text/html"),
            "/admin.js": ("admin.js", "text/javascript"),
            "/admin.css": ("admin.css", "text/css"),
        }
        if path not in assets:
            return self.respond(404, {"error": "页面不存在"})
        filename, mime = assets[path]
        self.respond(
            200, (Path(__file__).parent / "web" / filename).read_bytes(), mime + "; charset=utf-8"
        )

    def do_POST(self):
        csrf = self.headers.get_all("X-DSHA-CSRF", [])
        if (
            not self.allowed()
            or len(csrf) != 1
            or not hmac.compare_digest(csrf[0].encode(), self.server.settings.csrf.encode())
        ):
            return self.respond(403, {"error": "页面已失效或来源不正确，请刷新"})
        if self.path != "/api/settings":
            return self.respond(404, {"error": "接口不存在"})
        lengths = self.headers.get_all("Content-Length", [])
        if (
            self.headers.get("Transfer-Encoding")
            or len(lengths) != 1
            or not lengths[0].isascii()
            or not lengths[0].isdigit()
        ):
            return self.respond(400, {"error": "请求长度无效"})
        digits = lengths[0].lstrip("0") or "0"
        if len(digits) > 5:
            return self.respond(413, {"error": "配置过大"})
        length = int(digits)
        if not 0 < length <= 16384:
            return self.respond(413, {"error": "配置过大"})
        if self.headers.get("Content-Type", "").split(";", 1)[0] != "application/json":
            return self.respond(415, {"error": "仅支持 JSON"})
        try:
            self.body_consumed = True
            raw = self.rfile.read(length)
            if len(raw) != length:
                raise ValueError("请求不完整")
            data = json.loads(raw)
        except (ValueError, OSError, RecursionError):
            return self.respond(400, {"error": "配置格式无效"})
        future = asyncio.run_coroutine_threadsafe(
            self.server.settings.apply(data), self.server.loop
        )
        try:
            self.respond(200, future.result(timeout=15))
        except ConflictError as error:
            self.respond(409, {"error": str(error)})
        except ValueError:
            self.respond(400, {"error": "配置无效，请检查地址与令牌格式"})
        except FutureTimeoutError:
            future.cancel()
            self.respond(504, {"error": "应用超时，请刷新核对当前配置"})
        except Exception:
            self.respond(500, {"error": "无法保存配置，请检查配置目录权限"})

    def do_OPTIONS(self):
        self.respond(405, {"error": "不允许跨域调用"})


def start_admin(port, settings):
    server = AdminServer(port, settings, asyncio.get_running_loop())
    thread = threading.Thread(target=server.serve_forever, daemon=True, name="dsha-local-settings")
    thread.start()
    return server
