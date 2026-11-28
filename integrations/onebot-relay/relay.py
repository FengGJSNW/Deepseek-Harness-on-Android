"""Authenticated OneBot v11 relay. Set PHONE_TOKEN and optionally ASTRBOT_TOKEN.
Run behind a TLS reverse proxy, e.g. python relay.py --upstream ws://127.0.0.1:6199/ws.
"""

import argparse
import asyncio
import hmac
import os
import ssl
from http import HTTPStatus
from urllib.parse import urlsplit
from pathlib import Path
from weakref import WeakKeyDictionary

from websockets.asyncio.client import connect
from websockets.asyncio.server import serve
from websockets.exceptions import WebSocketException

from media import MEDIA_PREFIX, MediaBridge, MediaError


def validate_upstream(upstream):
    if (
        not isinstance(upstream, str)
        or len(upstream) > 2048
        or any(c.isspace() or ord(c) < 32 for c in upstream)
    ):
        raise ValueError("Invalid upstream URL")
    address = urlsplit(upstream)
    if address.port is not None and not 1 <= address.port <= 65535:
        raise ValueError("Invalid upstream port")
    if (
        address.scheme not in {"ws", "wss"}
        or not address.hostname
        or address.username
        or address.password
        or address.query
        or address.fragment
    ):
        raise ValueError("Upstream must be a ws:// or wss:// endpoint without embedded credentials")
    return upstream


def make_relay(upstream, phone_token, bot_token, runtime=None, media=None):
    validate_upstream(upstream)
    if not phone_token or not phone_token.isascii() or len(phone_token) < 24:
        raise ValueError("PHONE_TOKEN must contain at least 24 ASCII characters")
    active = asyncio.Lock()
    authenticated = WeakKeyDictionary()

    def settings():
        return (
            runtime.snapshot()
            if runtime
            else {"upstream": upstream, "phone_token": phone_token, "bot_token": bot_token}
        )

    def authorize(conn, request):
        if media is not None and request.path.startswith(MEDIA_PREFIX):
            return media.response(conn, request)
        if request.path != "/ws":
            return conn.respond(HTTPStatus.NOT_FOUND, "Unknown path")
        selected = settings()
        auth = request.headers.get_all("Authorization")
        if len(auth) != 1 or not hmac.compare_digest(
            auth[0].encode(), ("Bearer " + selected["phone_token"]).encode()
        ):
            return conn.respond(HTTPStatus.UNAUTHORIZED, "Unauthorized")
        ids = request.headers.get_all("X-Self-ID")
        if len(ids) != 1 or not ids[0].isascii() or not ids[0].isdigit() or len(ids[0]) > 20:
            return conn.respond(HTTPStatus.BAD_REQUEST, "Invalid OneBot identity")
        if active.locked():
            return conn.respond(HTTPStatus.CONFLICT, "A client is already connected")
        authenticated[conn] = selected
        return None

    async def pipe(source, destination, bridge=None):
        async for frame in source:
            await destination.send(await bridge.rewrite(frame) if bridge is not None else frame)

    async def forward(phone):
        selected = authenticated.pop(phone, None)
        if selected is None or selected != settings():
            await phone.close(1008, "Settings changed; reconnect")
            return
        if active.locked():
            await phone.close(1013, "A client is already connected")
            return
        async with active:
            if media is not None:
                media.open()
            expiry_task = asyncio.create_task(media.expire()) if media is not None else None
            if runtime:
                runtime.connected(phone, True)
            headers = {
                "X-Self-ID": phone.request.headers["X-Self-ID"],
                "X-Client-Role": "Universal",
            }
            if selected["bot_token"]:
                headers["Authorization"] = "Bearer " + selected["bot_token"]

            async def exchange():
                async with connect(
                    selected["upstream"],
                    additional_headers=headers,
                    proxy=None,
                    max_size=32 * 1024 * 1024,
                    open_timeout=8,
                ) as bot:
                    if runtime:
                        runtime.upstream_status(True)
                    tasks = [
                        asyncio.create_task(pipe(phone, bot, media)),
                        asyncio.create_task(pipe(bot, phone)),
                    ]
                    try:
                        done, _ = await asyncio.wait(tasks, return_when=asyncio.FIRST_COMPLETED)
                        for task in done:
                            task.result()
                    finally:
                        for task in tasks:
                            task.cancel()
                        await asyncio.gather(*tasks, return_exceptions=True)

            exchange_task = asyncio.create_task(exchange())
            closed_task = asyncio.create_task(phone.wait_closed())
            try:
                done, _ = await asyncio.wait(
                    [exchange_task, closed_task], return_when=asyncio.FIRST_COMPLETED
                )
                if exchange_task in done:
                    exchange_task.result()
            except MediaError:
                await phone.close(1009, "Media bridge unavailable or resource limit exceeded")
            except (OSError, TimeoutError, asyncio.TimeoutError, WebSocketException):
                # Never include handshake headers, tokens, or message bodies in a close frame.
                await phone.close(1011, "Upstream disconnected")
            finally:
                # A gone phone must not retain the single-client slot until the upstream timeout.
                # Cancelling exchange also closes an in-flight WebSocket handshake and both pipes.
                exchange_task.cancel()
                closed_task.cancel()
                await asyncio.gather(exchange_task, closed_task, return_exceptions=True)
                if expiry_task is not None:
                    expiry_task.cancel()
                    await asyncio.gather(expiry_task, return_exceptions=True)
                if media is not None:
                    media.close()
                if runtime:
                    runtime.connected(phone, False)

    return forward, authorize


async def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--bind", default="127.0.0.1")
    parser.add_argument("--port", type=int, default=6280)
    parser.add_argument(
        "--behind-tls-proxy",
        action="store_true",
        help="Explicitly allow a non-loopback listener behind a trusted TLS proxy",
    )
    parser.add_argument("--upstream", default="ws://127.0.0.1:6199/ws")
    parser.add_argument("--cert", help="PEM certificate chain for direct wss:// connections")
    parser.add_argument("--key", help="PEM private key matching --cert")
    parser.add_argument(
        "--admin-port", type=int, default=6290, help="Loopback settings UI port; 0 disables it"
    )
    parser.add_argument(
        "--settings",
        default=str(Path(__file__).parent / "state" / "settings.json"),
        help="Private persisted settings file",
    )
    parser.add_argument(
        "--media-origin",
        help="Opt-in HTTP(S) relay origin reachable by AstrBot for temporary video/file URLs",
    )
    args = parser.parse_args()
    try:
        media = MediaBridge(args.media_origin) if args.media_origin else None
    except ValueError as exc:
        parser.error(str(exc))
    if not 0 <= args.admin_port <= 65535:
        parser.error("Admin port must be between 0 and 65535")
    if bool(args.cert) != bool(args.key):
        parser.error("--cert and --key must be supplied together")
    if (
        args.bind not in {"127.0.0.1", "::1", "localhost"}
        and not args.cert
        and not args.behind_tls_proxy
    ):
        parser.error("A public listener requires --cert/--key or --behind-tls-proxy")
    if not 1 <= args.port <= 65535:
        parser.error("Port must be between 1 and 65535")
    tls = None
    if args.cert:
        tls = ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER)
        tls.minimum_version = ssl.TLSVersion.TLSv1_2
        tls.load_cert_chain(args.cert, args.key)
    from admin import RelaySettings, SettingsStore, start_admin

    runtime = RelaySettings(
        SettingsStore(args.settings),
        {
            "upstream": args.upstream,
            "phone_token": os.environ.get("PHONE_TOKEN", ""),
            "bot_token": os.getenv("ASTRBOT_TOKEN", ""),
        },
    )
    runtime.listener = {
        "bind": args.bind,
        "port": args.port,
        "tls": bool(tls),
        "tls_proxy": args.behind_tls_proxy,
        "admin_port": args.admin_port,
    }
    current = runtime.snapshot()
    handler, auth = make_relay(
        current["upstream"],
        current["phone_token"],
        current["bot_token"],
        runtime=runtime,
        media=media,
    )
    admin = start_admin(args.admin_port, runtime) if args.admin_port else None
    try:
        async with serve(
            handler, args.bind, args.port, process_request=auth, ssl=tls, max_size=32 * 1024 * 1024
        ) as server:
            await server.serve_forever()
    finally:
        if admin:
            await asyncio.to_thread(admin.shutdown)
            admin.server_close()


if __name__ == "__main__":
    asyncio.run(main())
