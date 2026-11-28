import asyncio
import secrets
import unittest

from websockets.asyncio.client import connect
from websockets.asyncio.server import serve
from websockets.exceptions import ConnectionClosedError, InvalidStatus

from relay import make_relay, validate_upstream


class RelayTest(unittest.IsolatedAsyncioTestCase):
    async def test_auth_headers_frames_and_reconnect(self):
        phone_token = secrets.token_urlsafe(32)
        auth_seen = []

        async def upstream(socket):
            auth_seen.append(
                (socket.request.headers["Authorization"], socket.request.headers["X-Self-ID"])
            )
            async for frame in socket:
                await socket.send(frame)

        async with serve(upstream, "127.0.0.1", 0) as bot:
            endpoint = "ws://127.0.0.1:%d/ws" % bot.sockets[0].getsockname()[1]
            handler, auth = make_relay(endpoint, phone_token, "upstream-key")
            async with serve(handler, "127.0.0.1", 0, process_request=auth) as server:
                url = "ws://127.0.0.1:%d/ws" % server.sockets[0].getsockname()[1]
                with self.assertRaises(InvalidStatus) as denied:
                    async with connect(url, proxy=None):
                        pass
                self.assertEqual(denied.exception.response.status_code, 401)
                headers = {"Authorization": "Bearer " + phone_token, "X-Self-ID": "9999"}
                for _ in range(2):
                    async with connect(url, additional_headers=headers, proxy=None) as phone:
                        for frame in ('{"action":"get_status","echo":"1"}', b"payload"):
                            await phone.send(frame)
                            self.assertEqual(await asyncio.wait_for(phone.recv(), 3), frame)
                        with self.assertRaises(InvalidStatus) as busy:
                            async with connect(url, additional_headers=headers, proxy=None):
                                pass
                        self.assertEqual(busy.exception.response.status_code, 409)
                    await asyncio.sleep(0.1)
                self.assertEqual(auth_seen, [("Bearer upstream-key", "9999")] * 2)

    async def test_rejected_headers_never_open_upstream(self):
        upstream_calls = []

        async def upstream(socket):
            upstream_calls.append(True)

        token = secrets.token_urlsafe(32)
        auth_header = ("Authorization", "Bearer " + token)
        identity = ("X-Self-ID", "10900900")
        async with serve(upstream, "127.0.0.1", 0) as bot:
            endpoint = "ws://127.0.0.1:%d/ws" % bot.sockets[0].getsockname()[1]
            handler, auth = make_relay(endpoint, token, "private-upstream-key")
            async with serve(handler, "127.0.0.1", 0, process_request=auth) as server:
                base = "ws://127.0.0.1:%d" % server.sockets[0].getsockname()[1]
                cases = [
                    ("/other", [auth_header, identity], 404),
                    ("/ws?token=" + token, [auth_header, identity], 404),
                    ("/ws", [auth_header, auth_header, identity], 401),
                    ("/ws", [("Authorization", "Bearer wrong"), identity], 401),
                    ("/ws", [auth_header], 400),
                    ("/ws", [auth_header, identity, identity], 400),
                    ("/ws", [auth_header, ("X-Self-ID", "9" * 21)], 400),
                    ("/ws", [auth_header, ("X-Self-ID", "name")], 400),
                ]
                for path, headers, expected in cases:
                    with self.subTest(path=path.split("?")[0], status=expected):
                        with self.assertRaises(InvalidStatus) as denied:
                            async with connect(base + path, additional_headers=headers, proxy=None):
                                self.fail("Invalid request accepted")
                        self.assertEqual(expected, denied.exception.response.status_code)
                self.assertEqual([], upstream_calls)

    async def test_upstream_failure_closes_and_releases_connection_without_leaking_tokens(self):
        # Reserve then close a local port so connection refusal is deterministic.
        reserved = await asyncio.start_server(lambda r, w: w.close(), "127.0.0.1", 0)
        port = reserved.sockets[0].getsockname()[1]
        reserved.close()
        await reserved.wait_closed()
        token = secrets.token_urlsafe(32)
        handler, auth = make_relay("ws://127.0.0.1:%d/ws" % port, token, "private-upstream-key")
        headers = {"Authorization": "Bearer " + token, "X-Self-ID": "10900900"}
        async with serve(handler, "127.0.0.1", 0, process_request=auth) as server:
            url = "ws://127.0.0.1:%d/ws" % server.sockets[0].getsockname()[1]
            for _ in range(2):
                async with connect(url, additional_headers=headers, proxy=None) as phone:
                    with self.assertRaises(ConnectionClosedError) as closed:
                        await asyncio.wait_for(phone.recv(), 3)
                    self.assertEqual(1011, closed.exception.rcvd.code)
                    self.assertEqual("Upstream disconnected", closed.exception.rcvd.reason)
                await asyncio.sleep(0.05)

    async def test_phone_disconnect_releases_slot_during_stalled_upstream_handshake(self):
        entered = asyncio.Event()
        release = asyncio.Event()

        async def stalled_handshake(reader, writer):
            try:
                await reader.readuntil(b"\r\n\r\n")
                entered.set()
                await release.wait()
            except asyncio.IncompleteReadError:
                pass
            finally:
                writer.close()
                await writer.wait_closed()

        token = secrets.token_urlsafe(32)
        headers = {"Authorization": "Bearer " + token, "X-Self-ID": "9001"}
        async with await asyncio.start_server(stalled_handshake, "127.0.0.1", 0) as bot:
            endpoint = "ws://127.0.0.1:%d/ws" % bot.sockets[0].getsockname()[1]
            handler, auth = make_relay(endpoint, token, "")
            async with serve(handler, "127.0.0.1", 0, process_request=auth) as server:
                url = "ws://127.0.0.1:%d/ws" % server.sockets[0].getsockname()[1]
                try:
                    phone = await connect(url, additional_headers=headers, proxy=None)
                    await asyncio.wait_for(entered.wait(), 2)
                    await phone.close()
                    # The old upstream is still blocked, but a disconnected phone owns no slot.
                    await asyncio.sleep(0.15)
                    async with connect(url, additional_headers=headers, proxy=None):
                        pass
                finally:
                    release.set()

    def test_upstream_and_phone_token_validation(self):
        for url in (
            "https://example.com",
            "ws://",
            "ws://user:secret@example.com/ws",
            "wss://example.com/ws?token=secret",
            "wss://example.com/ws#fragment",
        ):
            with self.subTest(url=url), self.assertRaises(ValueError):
                validate_upstream(url)
        for token in ("", "short", "非 ASCII" * 6):
            with self.assertRaises(ValueError):
                make_relay("ws://127.0.0.1:6199/ws", token, "")
        self.assertEqual("wss://example.com/ws", validate_upstream("wss://example.com/ws"))


if __name__ == "__main__":
    unittest.main()
