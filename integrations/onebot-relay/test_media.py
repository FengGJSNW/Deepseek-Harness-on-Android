import asyncio
import base64
import json
import secrets
import socket
import threading
import unittest
from contextlib import asynccontextmanager
from http.client import HTTPConnection
from http.server import BaseHTTPRequestHandler, HTTPServer
from pathlib import Path
from unittest.mock import patch
from urllib.parse import urlsplit
from urllib.error import HTTPError
from urllib.request import urlopen

from websockets.asyncio.client import connect
from websockets.asyncio.server import serve
from websockets.exceptions import ConnectionClosedError

from media import MEDIA_PREFIX, MediaBridge, MediaError, validate_origin
from relay import make_relay


def segment(kind, content):
    return {"type": kind, "data": {"file": "base64://" + base64.b64encode(content).decode()}}


def event(*parts):
    return json.dumps({"post_type": "message", "message_type": "group", "message": list(parts)})


def download(url):
    try:
        with urlopen(url, timeout=3) as response:
            return response.status, response.read(), response.headers
    except HTTPError as error:
        return error.code, error.read(), error.headers


@asynccontextmanager
async def linked_relay(media_enabled=True):
    token = secrets.token_urlsafe(32)
    inbox = asyncio.Queue()
    connected = asyncio.get_running_loop().create_future()

    async def upstream(socket):
        connected.set_result(socket)
        async for frame in socket:
            await inbox.put(frame)

    bridge = MediaBridge("http://127.0.0.1") if media_enabled else None
    async with serve(upstream, "127.0.0.1", 0) as bot:
        endpoint = "ws://127.0.0.1:%d/ws" % bot.sockets[0].getsockname()[1]
        handler, auth = make_relay(endpoint, token, "", media=bridge)
        async with serve(
            handler, "127.0.0.1", 0, process_request=auth, max_size=32 * 1024 * 1024
        ) as server:
            origin = "http://127.0.0.1:%d" % server.sockets[0].getsockname()[1]
            if bridge is not None:
                bridge.origin = origin
            headers = {"Authorization": "Bearer " + token, "X-Self-ID": "10001"}
            async with connect(
                origin.replace("http:", "ws:") + "/ws",
                additional_headers=headers,
                proxy=None,
            ) as phone:
                upstream_socket = await asyncio.wait_for(connected, 3)
                yield phone, upstream_socket, inbox, bridge, origin


class MediaBridgeTest(unittest.IsolatedAsyncioTestCase):
    async def test_video_eye_head_405_then_get_via_sample_gateway_rules(self):
        async with linked_relay() as (phone, _, inbox, bridge, origin):
            calls = []
            upstream = urlsplit(origin)

            class Gateway(BaseHTTPRequestHandler):
                def log_message(self, *args):
                    pass  # Capability paths must not appear in proxy access logs.

                def do_HEAD(self):
                    calls.append("HEAD")
                    self.send_response(405)
                    self.send_header("Content-Length", "0")
                    self.end_headers()

                def do_GET(self):
                    calls.append("GET")
                    connection = HTTPConnection(upstream.hostname, upstream.port, timeout=3)
                    try:
                        connection.request("GET", self.path)
                        response = connection.getresponse()
                        body = response.read()
                        self.send_response(response.status)
                        self.send_header("Content-Length", str(len(body)))
                        self.end_headers()
                        self.wfile.write(body)
                    finally:
                        connection.close()

            gateway = HTTPServer(("127.0.0.1", 0), Gateway)
            worker = threading.Thread(target=gateway.serve_forever, daemon=True)
            worker.start()
            bridge.origin = "http://127.0.0.1:%d" % gateway.server_port

            def video_eye_fetch(url):
                address = urlsplit(url)
                # Match video_eye's explicit HEAD failure fallback, then read the bounded GET.
                for method in ("HEAD", "GET"):
                    connection = HTTPConnection(address.hostname, address.port, timeout=3)
                    try:
                        connection.request(method, address.path)
                        response = connection.getresponse()
                        body = response.read()
                        if method == "HEAD":
                            self.assertEqual(405, response.status)
                        else:
                            self.assertEqual(200, response.status)
                            return body
                    finally:
                        connection.close()

            try:
                await phone.send(event(segment("video", b"video-content")))
                message = json.loads(await asyncio.wait_for(inbox.get(), 3))
                url = message["message"][0]["data"]["url"]
                self.assertEqual(b"video-content", await asyncio.to_thread(video_eye_fetch, url))
                self.assertEqual(["HEAD", "GET"], calls)
                sample = Path(__file__).with_name("nginx.example.conf").read_text()
                self.assertIn("if ($request_method = HEAD) { return 405; }", sample)
                self.assertIn("if ($request_method != GET) { return 405; }", sample)
            finally:
                await asyncio.to_thread(gateway.shutdown)
                gateway.server_close()
                await asyncio.to_thread(worker.join, 2)

    async def test_disabled_relay_preserves_video_and_exposes_no_download_route(self):
        async with linked_relay(False) as (phone, _, inbox, _, origin):
            message = event(segment("video", b"movie"))
            await phone.send(message)
            self.assertEqual(message, await asyncio.wait_for(inbox.get(), 3))
            status, _, _ = await asyncio.to_thread(download, origin + MEDIA_PREFIX + "missing")
            self.assertEqual(404, status)

    async def test_real_http_video_file_get_msg_and_disconnect_invalidation(self):
        async with linked_relay() as (phone, bot, inbox, bridge, origin):
            video = b"\x00\x00\x00\x18ftypisom" + b"synthetic-video" * 100
            await phone.send(event(segment("video", video), segment("file", b"document")))
            forwarded = json.loads(await asyncio.wait_for(inbox.get(), 3))
            video_data, file_data = [part["data"] for part in forwarded["message"]]
            for data, expected in ((video_data, video), (file_data, b"document")):
                self.assertEqual(data["file"], data["url"])
                self.assertTrue(data["url"].startswith(origin + MEDIA_PREFIX))
                status, body, headers = await asyncio.to_thread(download, data["url"])
                self.assertEqual((200, expected), (status, body))
                self.assertEqual("no-store", headers["Cache-Control"])
                self.assertEqual("nosniff", headers["X-Content-Type-Options"])
            self.assertEqual(
                "video/mp4",
                (await asyncio.to_thread(download, video_data["url"]))[2]["Content-Type"],
            )

            command = json.dumps(
                {"action": "get_msg", "params": {"message_id": 23}, "echo": {"seq": 4}}
            )
            await bot.send(command)
            self.assertEqual(command, await asyncio.wait_for(phone.recv(), 3))
            await phone.send(
                json.dumps(
                    {
                        "status": "ok",
                        "data": {"message": [segment("video", video)]},
                        "echo": {"seq": 4},
                    }
                )
            )
            response = json.loads(await asyncio.wait_for(inbox.get(), 3))
            self.assertEqual({"seq": 4}, response["echo"])
            url = response["data"]["message"][0]["data"]["url"]
            self.assertEqual((200, video), (await asyncio.to_thread(download, url))[:2])

            directory = Path(bridge.directory.name)
            await phone.close()
            for _ in range(100):
                if bridge.directory is None:
                    break
                await asyncio.sleep(0.01)
            self.assertIsNone(bridge.directory)
            self.assertFalse(directory.exists())
            self.assertEqual(0, bridge.total_bytes)
            self.assertEqual(404, (await asyncio.to_thread(download, url))[0])

    async def test_disconnect_aborts_in_progress_http_download_and_releases_slot(self):
        async with linked_relay() as (phone, _, inbox, bridge, origin):
            await phone.send(event(segment("video", b"v" * (4 * 1024 * 1024))))
            message = json.loads(await asyncio.wait_for(inbox.get(), 10))
            url = message["message"][0]["data"]["url"]
            address = urlsplit(url)
            client = socket.socket(socket.AF_INET, socket.SOCK_STREAM)
            client.setsockopt(socket.SOL_SOCKET, socket.SO_RCVBUF, 1024)
            client.setblocking(False)
            writer = None
            try:
                await asyncio.get_running_loop().sock_connect(
                    client, (address.hostname, address.port)
                )
                reader, writer = await asyncio.open_connection(sock=client, limit=1024)
                writer.write(
                    (
                        "GET " + address.path + " HTTP/1.1\r\n"
                        "Host: localhost\r\nConnection: close\r\n\r\n"
                    ).encode()
                )
                await writer.drain()
                headers = await asyncio.wait_for(reader.readuntil(b"\r\n\r\n"), 3)
                self.assertTrue(headers.startswith(b"HTTP/1.1 200"))
                self.assertEqual(1, len(bridge.downloads))
                downloading = tuple(bridge.downloads)
                await phone.close()
                for _ in range(100):
                    if bridge.directory is None:
                        break
                    await asyncio.sleep(0.01)
                self.assertIsNone(bridge.directory)
                self.assertEqual(0, bridge.total_bytes)
                self.assertEqual(set(), bridge.downloads)
                self.assertTrue(all(conn.transport.is_closing() for conn in downloading))
                bridge.close()  # Cleanup is idempotent while release tasks settle.
                self.assertEqual(404, (await asyncio.to_thread(download, url))[0])
                try:
                    await asyncio.wait_for(reader.read(), 3)
                except (ConnectionResetError, ConnectionAbortedError):
                    pass  # Aborting a partially sent HTTP response may reset the peer.
            finally:
                if writer is not None:
                    writer.close()
                    try:
                        await writer.wait_closed()
                    except (ConnectionResetError, ConnectionAbortedError):
                        pass
                else:
                    client.close()

    async def test_history_and_forward_media_only_no_text_or_external_url_rewrite(self):
        async with linked_relay() as (phone, _, inbox, bridge, origin):
            image = segment("image", b"image")
            plain = {"type": "text", "data": {"text": "base64://ZmlsZQ=="}}
            remote = {"type": "video", "data": {"file": "https://example.com/video.mp4"}}
            unchanged = event(image, plain, remote)
            await phone.send(unchanged)
            self.assertEqual(unchanged, await asyncio.wait_for(inbox.get(), 3))
            self.assertEqual(0, bridge.total_bytes)
            for field in ("message", "content"):
                payload = {
                    "status": "ok",
                    "data": {"messages": [{field: [segment("file", b"data")]}]},
                    "echo": field,
                }
                await phone.send(json.dumps(payload))
                result = json.loads(await asyncio.wait_for(inbox.get(), 3))
                url = result["data"]["messages"][0][field][0]["data"]["url"]
                self.assertEqual((200, b"data"), (await asyncio.to_thread(download, url))[:2])
            for suffix in ("../state/settings.json", "a" * 32 + ".mp4?secret=x", "%2e%2e/private"):
                self.assertEqual(
                    404, (await asyncio.to_thread(download, origin + MEDIA_PREFIX + suffix))[0]
                )

    async def test_ttl_cap_and_atomic_failure_response(self):
        async with linked_relay() as (phone, _, inbox, bridge, _):
            now = [100.0]
            bridge.clock = lambda: now[0]
            with patch("media.MAX_CACHE_BYTES", 12), patch("media.MAX_ITEM_BYTES", 8):
                await phone.send(event(segment("file", b"keep")))
                first = json.loads(await asyncio.wait_for(inbox.get(), 3))
                url = first["message"][0]["data"]["url"]
                oversized = {
                    "status": "ok",
                    "data": {"message": [segment("file", b"good"), segment("video", b"too-large")]},
                    "echo": [1, "private-echo"],
                }
                await phone.send(json.dumps(oversized))
                failed = json.loads(await asyncio.wait_for(inbox.get(), 3))
                self.assertEqual("failed", failed["status"])
                self.assertEqual([1, "private-echo"], failed["echo"])
                self.assertIsNone(failed["data"])
                self.assertEqual(4, bridge.total_bytes)
                self.assertEqual(1, len(bridge.entries))
                self.assertEqual((200, b"keep"), (await asyncio.to_thread(download, url))[:2])
                now[0] += 3601
                self.assertEqual(404, (await asyncio.to_thread(download, url))[0])
                self.assertEqual(0, bridge.total_bytes)

    async def test_event_overflow_closes_with_generic_error_without_forwarding(self):
        async with linked_relay() as (phone, _, inbox, bridge, _):
            with patch("media.MAX_ITEM_BYTES", 3):
                await phone.send(event(segment("video", b"private-media")))
                with self.assertRaises(ConnectionClosedError) as closed:
                    await asyncio.wait_for(phone.recv(), 3)
                self.assertEqual(1009, closed.exception.rcvd.code)
                self.assertNotIn("private", closed.exception.rcvd.reason)
                self.assertTrue(inbox.empty())
            self.assertEqual(0, bridge.total_bytes)

    async def test_real_sixteen_mib_boundary_and_bounded_downloads(self):
        async with linked_relay() as (phone, _, inbox, bridge, _):
            content = b"v" * (16 * 1024 * 1024)
            await phone.send(event(segment("video", content)))
            result = json.loads(await asyncio.wait_for(inbox.get(), 10))
            url = result["message"][0]["data"]["url"]
            self.assertEqual((200, content), (await asyncio.to_thread(download, url))[:2])
            await phone.send(
                json.dumps(
                    {
                        "status": "ok",
                        "data": {"message": [segment("video", content + b"x")]},
                        "echo": "limit",
                    }
                )
            )
            rejected = json.loads(await asyncio.wait_for(inbox.get(), 10))
            self.assertEqual("failed", rejected["status"])
            self.assertEqual("limit", rejected["echo"])
            self.assertEqual(len(content), bridge.total_bytes)
            self.assertEqual(1, len(bridge.entries))
            # Existing in-flight responses reserve both bounded response buffers.
            reservations = {object(), object()}
            bridge.downloads.update(reservations)
            try:
                self.assertEqual(503, (await asyncio.to_thread(download, url))[0])
            finally:
                bridge.downloads.difference_update(reservations)

    async def test_cancel_during_decode_cleans_partial_file(self):
        bridge = MediaBridge("https://example.com")
        bridge.open()
        try:
            message = event(segment("video", b"x" * (1024 * 1024)))
            task = asyncio.create_task(bridge.rewrite(message))
            await asyncio.sleep(0)
            task.cancel()
            with self.assertRaises(asyncio.CancelledError):
                await task
            self.assertEqual([], list(Path(bridge.directory.name).iterdir()))
            self.assertEqual(0, bridge.total_bytes)
        finally:
            bridge.close()

    async def test_bad_base64_and_aggregate_cache_limits(self):
        bridge = MediaBridge("https://example.com")
        bridge.open()
        try:
            with patch("media.MAX_CACHE_BYTES", 8):
                await bridge.rewrite(event(segment("file", b"12345")))
                with self.assertRaises(MediaError):
                    await bridge.rewrite(event(segment("file", b"6789")))
                self.assertEqual(5, bridge.total_bytes)
                for invalid in ("", "====", "a===", "!!!!", "ab==more", "测试=="):
                    with self.subTest(encoding=invalid), self.assertRaises(MediaError):
                        await bridge.rewrite(
                            event({"type": "video", "data": {"file": "base64://" + invalid}})
                        )
                self.assertEqual(1, len(bridge.entries))
                self.assertEqual(5, bridge.total_bytes)
        finally:
            bridge.close()

    def test_invalid_origins(self):
        for origin in (
            "",
            "file:///tmp",
            "http://",
            "https://host/path",
            "https://user:pass@host",
            "https://host?token=x",
            "http://host:0",
            "http://host:65536",
            "https://host/#x",
        ):
            with self.subTest(origin=origin), self.assertRaises(ValueError):
                validate_origin(origin)
        self.assertEqual("https://example.com", validate_origin("https://example.com/"))


if __name__ == "__main__":
    unittest.main()
