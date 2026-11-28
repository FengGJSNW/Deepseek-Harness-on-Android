"""Opt-in, connection-scoped media URLs for AstrBot's HTTP-only video/file consumers."""

import asyncio
import base64
import binascii
import json
import re
import secrets
import tempfile
import time
from http import HTTPStatus
from urllib.parse import urlsplit

from websockets.datastructures import Headers
from websockets.http11 import Response

MEDIA_PREFIX = "/_dsha_media/"
MAX_ITEM_BYTES = 16 * 1024 * 1024
MAX_CACHE_BYTES = 64 * 1024 * 1024
MAX_ITEMS = 64
TTL_SECONDS = 3600
MAX_FRAME_BYTES = 32 * 1024 * 1024


class MediaError(ValueError):
    """A media payload cannot be published safely; never include its contents in errors."""


def validate_origin(origin):
    if (
        not isinstance(origin, str)
        or len(origin) > 2048
        or any(c.isspace() or ord(c) < 32 for c in origin)
    ):
        raise ValueError("Invalid media origin")
    address = urlsplit(origin)
    if (
        address.scheme not in {"http", "https"}
        or not address.hostname
        or address.username
        or address.password
        or address.path not in {"", "/"}
        or address.query
        or address.fragment
        or (address.port is not None and not 1 <= address.port <= 65535)
    ):
        raise ValueError("Media origin must be an HTTP(S) origin without credentials or a path")
    return origin.rstrip("/")


class MediaBridge:
    def __init__(self, origin, *, clock=time.monotonic):
        self.origin = validate_origin(origin)
        self.clock = clock
        self.entries = {}
        self.total_bytes = 0
        self.directory = None
        self.downloads = set()

    def open(self):
        self.close()
        self.directory = tempfile.TemporaryDirectory(prefix="dsha-onebot-media-")

    def close(self):
        # All bridge methods run on the relay event loop. No await here: release tasks
        # can safely discard these connections later, and repeated close stays harmless.
        # Response bodies are already copied into HTTP send buffers; removing files alone
        # would leave those downloads alive. Only this route's HTTP connections are tracked.
        downloads = tuple(self.downloads)
        self.downloads.clear()
        for connection in downloads:
            connection.transport.abort()
        for token in list(self.entries):
            self._remove(token)
        if self.directory is not None:
            self.directory.cleanup()
            self.directory = None

    def _remove(self, token):
        entry = self.entries.pop(token, None)
        if entry is not None:
            stream, size, _, _ = entry
            stream.close()
            self.total_bytes -= size

    def prune(self):
        for token, (_, _, deadline, _) in list(self.entries.items()):
            if deadline <= self.clock():
                self._remove(token)

    async def expire(self):
        while True:
            await asyncio.sleep(30)
            self.prune()

    async def _store(self, data, kind):
        encoded = data["file"][len("base64://") :]
        if not encoded or len(encoded) % 4 or len(encoded) > 4 * ((MAX_ITEM_BYTES + 2) // 3):
            raise MediaError("Invalid or oversized media payload")
        padding = len(encoded) - len(encoded.rstrip("="))
        size = len(encoded) // 4 * 3 - padding
        if padding > 2 or not 0 < size <= MAX_ITEM_BYTES:
            raise MediaError("Invalid or oversized media payload")
        self.prune()
        if (
            self.directory is None
            or len(self.entries) >= MAX_ITEMS
            or self.total_bytes + size > MAX_CACHE_BYTES
        ):
            raise MediaError("Media cache limit reached")
        token = secrets.token_urlsafe(24) + (".mp4" if kind == "video" else ".bin")
        # Anonymous on POSIX / delete-on-close on Windows: a killed process leaves no media data.
        stream = tempfile.TemporaryFile(dir=self.directory.name)
        content_type = "application/octet-stream"
        try:
            # Fixed aligned chunks bound the extra decoded allocation and permit cancellation.
            for offset in range(0, len(encoded), 256 * 1024):
                chunk = encoded[offset : offset + 256 * 1024]
                if offset + len(chunk) < len(encoded) and "=" in chunk:
                    raise MediaError("Invalid media encoding")
                decoded = base64.b64decode(chunk, validate=True)
                if offset == 0 and kind == "video":
                    if decoded[4:8] == b"ftyp":
                        content_type = "video/mp4"
                    elif decoded[:4] == b"\x1aE\xdf\xa3":
                        content_type = "video/webm"
                stream.write(decoded)
                await asyncio.sleep(0)
            if stream.tell() != size:
                raise MediaError("Invalid media encoding")
            stream.flush()
            self.entries[token] = (stream, size, self.clock() + TTL_SECONDS, content_type)
            self.total_bytes += size
            return token
        except (binascii.Error, UnicodeEncodeError, ValueError) as exc:
            stream.close()
            raise MediaError("Invalid media encoding") from exc
        except BaseException:
            stream.close()
            raise

    @staticmethod
    def _segments(payload):
        """Only traverse OneBot event / API response message fields, never arbitrary text."""
        if not isinstance(payload, dict):
            return []
        if payload.get("post_type") == "message":
            roots = [payload.get("message")]
        elif payload.get("status") == "ok" and isinstance(payload.get("data"), dict):
            data = payload["data"]
            roots = [data.get("message"), data.get("messages")]
        else:
            return []
        found = []
        visited = 0

        def walk(value, depth=0):
            nonlocal visited
            if not isinstance(value, (list, dict)):
                return
            visited += 1
            if depth > 12 or visited > 4096:
                raise MediaError("Media message nesting limit reached")
            if isinstance(value, list):
                for child in value:
                    walk(child, depth + 1)
            elif isinstance(value.get("data"), dict) and value.get("type") in {"video", "file"}:
                data = value["data"]
                if isinstance(data.get("file"), str) and data["file"].startswith("base64://"):
                    found.append((data, value["type"]))
            else:
                for key in ("message", "messages", "content"):
                    walk(value.get(key), depth + 1)
                if value.get("type") == "node" and isinstance(value.get("data"), dict):
                    walk(value["data"].get("content"), depth + 1)

        for root in roots:
            walk(root)
        return found

    async def rewrite(self, frame):
        if not isinstance(frame, str):
            return frame
        if len(frame) > MAX_FRAME_BYTES:
            raise MediaError("Media frame limit reached")
        try:
            payload = json.loads(frame)
        except RecursionError:
            raise MediaError("Media message nesting limit reached") from None
        except ValueError:
            # Preserve the relay's existing transparent behavior for non-JSON frames.
            return frame
        added = []
        try:
            segments = self._segments(payload)
            if not segments:
                return frame
            for data, kind in segments:
                token = await self._store(data, kind)
                added.append(token)
                url = self.origin + MEDIA_PREFIX + token
                data["file"] = url
                data["url"] = url
            return json.dumps(payload, ensure_ascii=False, separators=(",", ":"))
        except (MediaError, OSError):
            for token in added:
                self._remove(token)
            if isinstance(payload, dict) and payload.get("status") == "ok" and "echo" in payload:
                return json.dumps(
                    {
                        "status": "failed",
                        "retcode": 1400,
                        "data": None,
                        "message": "Media bridge unavailable or resource limit exceeded",
                        "echo": payload["echo"],
                    },
                    ensure_ascii=False,
                    separators=(",", ":"),
                )
            raise MediaError("Media bridge unavailable or resource limit exceeded") from None
        except BaseException:
            for token in added:
                self._remove(token)
            raise

    def response(self, connection, request):
        """Bearer-path GET; no phone/upstream bearer token is shared with download consumers."""
        token = request.path.removeprefix(MEDIA_PREFIX)
        if not re.fullmatch(r"[A-Za-z0-9_-]{32}\.(?:mp4|bin)", token):
            return connection.respond(HTTPStatus.NOT_FOUND, "Media not found")
        self.prune()
        entry = self.entries.get(token)
        if entry is None:
            return connection.respond(HTTPStatus.NOT_FOUND, "Media not found")
        if len(self.downloads) >= 2:
            return connection.respond(HTTPStatus.SERVICE_UNAVAILABLE, "Media download busy")
        stream, size, _, content_type = entry
        try:
            stream.seek(0)
            body = stream.read(size)
        except OSError:
            return connection.respond(HTTPStatus.NOT_FOUND, "Media not found")
        self.downloads.add(connection)

        async def release():
            try:
                await asyncio.wait_for(connection.wait_closed(), 30)
            except asyncio.TimeoutError:
                connection.transport.close()
            finally:
                self.downloads.discard(connection)

        asyncio.create_task(release())
        return Response(
            200,
            "OK",
            Headers(
                {
                    "Content-Type": content_type,
                    "Content-Length": str(size),
                    "Cache-Control": "no-store",
                    "X-Content-Type-Options": "nosniff",
                    "Referrer-Policy": "no-referrer",
                    "Content-Disposition": 'attachment; filename="media"',
                    "Connection": "close",
                }
            ),
            body,
        )
