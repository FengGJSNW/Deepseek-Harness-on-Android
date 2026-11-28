import asyncio
import http.client
import json
from pathlib import Path
import secrets
import tempfile
import unittest
from unittest.mock import patch

from websockets.asyncio.client import connect
from websockets.asyncio.server import serve
from websockets.exceptions import ConnectionClosed, InvalidStatus

from admin import RelaySettings, SettingsStore, start_admin
from relay import make_relay


class AdminTest(unittest.IsolatedAsyncioTestCase):
    async def asyncSetUp(self):
        source = Path(__file__).resolve().parent
        project = source.parents[1] if source.parent.name == "integrations" else source
        directory = project / ".tmp" / "relay-tests"
        directory.mkdir(parents=True, exist_ok=True)
        self.temporary = tempfile.TemporaryDirectory(dir=directory)
        self.file = Path(self.temporary.name) / "settings.json"
        self.defaults = {
            "upstream": "ws://127.0.0.1:6201/ws",
            "phone_token": secrets.token_urlsafe(32),
            "bot_token": secrets.token_urlsafe(32),
        }
        self.runtime = RelaySettings(SettingsStore(self.file), self.defaults)
        self.server = start_admin(0, self.runtime)
        self.port = self.server.server_address[1]
        self.runtime.listener = {
            "bind": "127.0.0.1",
            "port": 6281,
            "admin_port": self.port,
            "tls": False,
            "tls_proxy": True,
        }

    async def asyncTearDown(self):
        await asyncio.to_thread(self.server.shutdown)
        self.server.server_close()
        self.temporary.cleanup()

    async def request(self, method="GET", path="/api/settings", data=None, headers=None):
        def send():
            client = http.client.HTTPConnection("127.0.0.1", self.port, timeout=4)
            body = (
                data if isinstance(data, bytes) else json.dumps(data) if data is not None else None
            )
            values = {"Content-Type": "application/json", "X-DSHA-CSRF": self.runtime.csrf}
            values.update(headers or {})
            try:
                client.request(method, path, body, values)
                response = client.getresponse()
                return response.status, dict(response.getheaders()), response.read()
            finally:
                client.close()

        return await asyncio.to_thread(send)

    async def test_page_assets_and_status_never_return_tokens(self):
        self.assertEqual("127.0.0.1", self.server.server_address[0])
        for path in ("/", "/admin.js", "/admin.css", "/api/settings"):
            code, headers, body = await self.request(path=path)
            self.assertEqual(200, code)
            self.assertIn("frame-ancestors 'none'", headers["Content-Security-Policy"])
            self.assertEqual("no-store", headers["Cache-Control"])
            for secret in (self.defaults["phone_token"], self.defaults["bot_token"]):
                self.assertNotIn(secret.encode(), body)
        data = json.loads((await self.request())[2])
        self.assertTrue(data["phone_token_set"])
        self.assertTrue(data["bot_token_set"])
        self.assertNotIn("phone_token", data)
        self.assertFalse(data["phone_connected"])
        self.assertEqual(404, (await self.request(path="/../state/settings.json"))[0])

    async def test_save_reload_keeps_blank_tokens_and_explicitly_clears_bot(self):
        code, _, body = await self.request(
            "POST",
            data={
                "revision": 0,
                "upstream": "ws://127.0.0.1:6202/ws",
                "phone_token": "",
                "bot_token": "",
            },
        )
        self.assertEqual(200, code)
        self.assertEqual(1, json.loads(body)["revision"])
        restored = SettingsStore(self.file).load(self.defaults)
        self.assertEqual(self.defaults["phone_token"], restored["phone_token"])
        self.assertEqual(self.defaults["bot_token"], restored["bot_token"])
        self.assertEqual("ws://127.0.0.1:6202/ws", restored["upstream"])
        code, _, body = await self.request("POST", data={"revision": 1, "clear_bot_token": True})
        self.assertEqual(200, code)
        self.assertFalse(json.loads(body)["bot_token_set"])
        self.assertEqual("", self.runtime.snapshot()["bot_token"])
        self.assertEqual([], list(self.file.parent.glob("*.tmp")))

    async def test_rejects_stale_invalid_and_failed_persistence_without_live_mutation(self):
        for value in (
            {"revision": 0, "upstream": "https://example.com"},
            {"revision": 0, "upstream": "ws://127.0.0.1:0/ws"},
            {"revision": 0, "upstream": "ws://127.0.0.1/ws?token=bad"},
            {"revision": 0, "phone_token": "short"},
            {"revision": 0, "bot_token": "bad\nheader"},
            {"revision": 0, "clear_bot_token": "false"},
            {"revision": 0, "clear_bot_token": True, "bot_token": "new"},
            {"revision": 0, "bind": "0.0.0.0"},
            [],
        ):
            self.assertEqual(400, (await self.request("POST", data=value))[0])
            self.assertEqual(self.defaults, self.runtime.snapshot())
            self.assertFalse(self.file.exists())
        self.assertEqual(409, (await self.request("POST", data={"revision": True}))[0])
        with patch("admin.os.replace", side_effect=PermissionError("private failure")):
            code, _, body = await self.request(
                "POST", data={"revision": 0, "clear_bot_token": True}
            )
            self.assertEqual(500, code)
            self.assertNotIn(b"private failure", body)
        self.assertEqual(self.defaults, self.runtime.snapshot())
        self.assertEqual([], list(self.file.parent.iterdir()))
        await self.request("POST", data={"revision": 0, "clear_bot_token": True})
        self.assertEqual(
            409,
            (await self.request("POST", data={"revision": 0, "upstream": "ws://localhost:9"}))[0],
        )

    async def test_origin_host_csrf_and_size_boundaries(self):
        for headers in (
            {"Host": "evil.example"},
            {"Host": "localhost@evil.example"},
            {"Origin": "https://evil.example"},
            {"Sec-Fetch-Site": "cross-site"},
        ):
            self.assertEqual(403, (await self.request(headers=headers))[0])
        self.assertEqual(
            200, (await self.request(headers={"Origin": f"http://127.0.0.1:{self.port}"}))[0]
        )
        self.assertEqual(
            403,
            (await self.request("POST", data={"revision": 0}, headers={"X-DSHA-CSRF": "wrong"}))[0],
        )
        self.assertEqual(
            415, (await self.request("POST", data={}, headers={"Content-Type": "text/plain"}))[0]
        )
        self.assertEqual(413, (await self.request("POST", data={"long": "x" * 16384}))[0])
        self.assertEqual(405, (await self.request("OPTIONS"))[0])

    async def test_rejection_survives_request_body_arriving_after_headers(self):
        def fragmented(body, csrf):
            import time

            client = http.client.HTTPConnection("127.0.0.1", self.port, timeout=4)
            try:
                client.putrequest("POST", "/api/settings")
                client.putheader("Content-Type", "application/json")
                client.putheader("X-DSHA-CSRF", csrf)
                client.putheader("Content-Length", str(len(body)))
                client.endheaders()
                time.sleep(0.02)
                client.send(body)
                response = client.getresponse()
                return response.status, response.read()
            finally:
                client.close()

        for body, csrf, expected in (
            (b'{"long":"' + b"x" * 16384 + b'"}', self.runtime.csrf, 413),
            (b'{"revision":0}', "wrong", 403),
        ):
            status, body = await asyncio.to_thread(fragmented, body, csrf)
            self.assertEqual(expected, status)
            self.assertIn("error", json.loads(body))
        self.assertEqual(self.defaults, self.runtime.snapshot())
        self.assertFalse(self.file.exists())

    async def test_rejected_drip_feed_has_a_total_deadline_without_applying_settings(self):
        def trickle():
            import threading
            import time

            client = http.client.HTTPConnection("127.0.0.1", self.port, timeout=3)
            stopped = threading.Event()
            sent = []

            def send_body():
                try:
                    for _ in range(40):
                        if stopped.wait(0.08):
                            return
                        client.send(b"x")
                        sent.append(1)
                except OSError:
                    pass

            writer = None
            try:
                client.putrequest("POST", "/api/settings")
                client.putheader("Content-Type", "application/json")
                client.putheader("X-DSHA-CSRF", self.runtime.csrf)
                client.putheader("Content-Length", "16385")
                started = time.monotonic()
                client.endheaders()
                writer = threading.Thread(target=send_body, daemon=True)
                writer.start()
                response = client.getresponse()
                payload = response.read()
                return response.status, payload, time.monotonic() - started, len(sent)
            finally:
                stopped.set()
                if writer is not None:
                    writer.join(1)
                client.close()

        status, body, elapsed, sent = await asyncio.to_thread(trickle)
        self.assertEqual(413, status)
        self.assertIn("error", json.loads(body))
        self.assertGreaterEqual(sent, 3)
        self.assertLess(
            elapsed, 2.5, "Trickled bytes must not extend the one-second drain deadline"
        )
        self.assertEqual(self.defaults, self.runtime.snapshot())
        self.assertFalse(self.file.exists())

    async def test_two_windows_saving_the_same_revision_have_one_atomic_winner(self):
        candidates = ["ws://127.0.0.1:6205/ws", "ws://127.0.0.1:6206/ws"]
        results = await asyncio.gather(
            *(
                self.request("POST", data={"revision": 0, "upstream": upstream})
                for upstream in candidates
            )
        )
        self.assertEqual([200, 409], sorted(result[0] for result in results))
        winner = next(json.loads(result[2]) for result in results if result[0] == 200)
        self.assertIn(winner["upstream"], candidates)
        self.assertEqual(1, winner["revision"])
        self.assertEqual(winner["upstream"], self.runtime.snapshot()["upstream"])
        self.assertEqual(self.runtime.snapshot(), SettingsStore(self.file).load(self.defaults))
        self.assertEqual(self.defaults["phone_token"], self.runtime.snapshot()["phone_token"])
        self.assertEqual([], list(self.file.parent.glob("*.tmp")))

    async def test_malformed_lengths_and_deep_json_return_errors_without_changing_settings(self):
        for length, expected in (("9" * 5000, 413), ("\xb2", 400)):
            with self.subTest(length=length[:12]):
                status, _, _ = await self.request(
                    "POST", data={}, headers={"Content-Length": length}
                )
                self.assertEqual(expected, status)
        nested = b"[" * 7900 + b"0" + b"]" * 7900
        self.assertEqual(400, (await self.request("POST", data=nested))[0])
        self.assertEqual(200, (await self.request())[0])
        self.assertEqual(self.defaults, self.runtime.snapshot())
        self.assertFalse(self.file.exists())

    async def test_live_rotation_disconnects_old_client_and_uses_new_upstream_credentials(self):
        observed = []

        async def upstream(socket):
            observed.append(socket.request.headers["Authorization"])
            async for value in socket:
                await socket.send(value)

        async with serve(upstream, "127.0.0.1", 0) as bot:
            endpoint = f"ws://127.0.0.1:{bot.sockets[0].getsockname()[1]}/ws"
            await self.runtime.apply({"revision": 0, "upstream": endpoint})
            handler, auth = make_relay(**self.runtime.snapshot(), runtime=self.runtime)
            async with serve(handler, "127.0.0.1", 0, process_request=auth) as server:
                url = f"ws://127.0.0.1:{server.sockets[0].getsockname()[1]}/ws"
                headers = {
                    "Authorization": "Bearer " + self.defaults["phone_token"],
                    "X-Self-ID": "9001",
                }
                async with connect(url, additional_headers=headers, proxy=None) as phone:
                    await phone.send("hello")
                    self.assertEqual("hello", await asyncio.wait_for(phone.recv(), 3))
                    self.assertTrue(self.runtime.public()["upstream_connected"])
                    token = secrets.token_urlsafe(32)
                    code, _, _ = await self.request(
                        "POST",
                        data={
                            "revision": 1,
                            "phone_token": token,
                            "bot_token": "new-upstream-token",
                        },
                    )
                    self.assertEqual(200, code)
                    with self.assertRaises(ConnectionClosed):
                        await asyncio.wait_for(phone.recv(), 3)
                with self.assertRaises(InvalidStatus) as denied:
                    async with connect(url, additional_headers=headers, proxy=None):
                        pass
                self.assertEqual(401, denied.exception.response.status_code)
                for _ in range(100):
                    if not self.runtime.public()["phone_connected"]:
                        break
                    await asyncio.sleep(0.01)
                headers["Authorization"] = "Bearer " + token
                async with connect(url, additional_headers=headers, proxy=None) as phone:
                    await phone.send("new")
                    self.assertEqual("new", await asyncio.wait_for(phone.recv(), 3))
                self.assertEqual(
                    ["Bearer " + self.defaults["bot_token"], "Bearer new-upstream-token"], observed
                )


if __name__ == "__main__":
    unittest.main()
