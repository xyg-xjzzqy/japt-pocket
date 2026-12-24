#!/usr/bin/env python3

import http.client
import json
import secrets
import socket
import ssl
import tempfile
import threading
import unittest
from pathlib import Path

from chat_server import (
    ChatHTTPServer,
    ChatStore,
    LoginThrottle,
    hash_password,
    token_digest,
)


class StalledHandshakeContext:
    """Stalls one handshake, then passes later sockets through for a health probe."""

    def __init__(self, started: threading.Event, release: threading.Event):
        self.started = started
        self.release = release
        self._lock = threading.Lock()

    def wrap_socket(self, request, server_side=False):
        with self._lock:
            first = not self.started.is_set()
            if first:
                self.started.set()
        if first:
            self.release.wait(timeout=3)
            raise ssl.SSLError("simulated stalled handshake")
        return request


class ChatServerTests(unittest.TestCase):
    def setUp(self) -> None:
        self.temp_dir = tempfile.TemporaryDirectory()
        salt = secrets.token_bytes(16).hex()
        self.password = "test-password-123"
        self.config = {
            "password_salt": salt,
            "password_hash": hash_password(self.password, salt, 1_000),
            "pbkdf2_iterations": 1_000,
        }
        self.db_path = Path(self.temp_dir.name) / "chat.db"
        self.store = ChatStore(self.db_path)
        self.httpd = ChatHTTPServer(
            ("127.0.0.1", 0), self.store, self.config, LoginThrottle(max_failures=3)
        )
        self.port = self.httpd.server_address[1]
        self.thread = threading.Thread(target=self.httpd.serve_forever, daemon=True)
        self.thread.start()

    def tearDown(self) -> None:
        self.httpd.shutdown()
        self.httpd.server_close()
        self.thread.join(timeout=2)
        self.temp_dir.cleanup()

    def request(self, method: str, path: str, payload=None, token=None, content_type="application/json"):
        headers = {}
        body = None
        if payload is not None:
            body = json.dumps(payload).encode("utf-8")
            headers["Content-Type"] = content_type
        if token:
            headers["Authorization"] = "Bearer " + token
        conn = http.client.HTTPConnection("127.0.0.1", self.port, timeout=3)
        conn.request(method, path, body=body, headers=headers)
        response = conn.getresponse()
        raw = response.read()
        conn.close()
        return response.status, json.loads(raw.decode("utf-8")), response.getheader("Cache-Control")

    def login(self, device="device-0000000000000001", nickname=None, password=None):
        payload = {"deviceId": device, "password": password or self.password}
        if nickname is not None:
            payload["nickname"] = nickname
        return self.request("POST", "/api/v1/auth/login", payload)

    def test_health(self):
        status, payload, cache = self.request("GET", "/api/v1/health")
        self.assertEqual(status, 200)
        self.assertTrue(payload["ok"])
        self.assertEqual(cache, "no-store")

    def test_login_chat_dedup_rename_and_logout(self):
        status, payload, _ = self.login(password="wrong-password")
        self.assertEqual(status, 401)
        self.assertFalse(payload["ok"])

        status, login, _ = self.login(nickname="青柠")
        self.assertEqual(status, 200)
        token = login["token"]
        user_id = login["user"]["id"]
        self.assertEqual(login["user"]["nickname"], "青柠")
        with self.store.connection() as conn:
            stored = conn.execute("SELECT token_hash FROM sessions").fetchone()["token_hash"]
        self.assertNotEqual(stored, token)
        self.assertEqual(stored, token_digest(token))

        status, listing, _ = self.request("GET", "/api/v1/chat/messages", token=token)
        self.assertEqual(status, 200)
        self.assertEqual(listing["messages"], [])
        self.assertEqual(listing["online"], 1)

        first = {"text": "  期末周加油！  ", "clientId": "message-00000001"}
        status, sent, _ = self.request("POST", "/api/v1/chat/messages", first, token)
        self.assertEqual(status, 200)
        message_id = sent["message"]["id"]
        self.assertEqual(sent["message"]["text"], "期末周加油！")
        status, duplicate, _ = self.request("POST", "/api/v1/chat/messages", first, token)
        self.assertEqual(status, 200)
        self.assertEqual(duplicate["message"]["id"], message_id)

        status, second_login, _ = self.login(device="device-0000000000000002", nickname="松果")
        self.assertEqual(status, 200)
        second_token = second_login["token"]
        self.assertNotEqual(second_login["user"]["id"], user_id)
        status, listing, _ = self.request(
            "GET", "/api/v1/chat/messages?after=0&limit=50", token=second_token
        )
        self.assertEqual(status, 200)
        self.assertEqual([m["id"] for m in listing["messages"]], [message_id])
        self.assertEqual(listing["messages"][0]["senderName"], "青柠")
        self.assertEqual(listing["online"], 2)

        status, renamed, _ = self.request(
            "PATCH", "/api/v1/chat/me", {"nickname": "海盐"}, token=token
        )
        self.assertEqual(status, 200)
        self.assertEqual(renamed["user"]["nickname"], "海盐")
        status, listing, _ = self.request("GET", "/api/v1/chat/messages", token=second_token)
        self.assertEqual(listing["messages"][0]["senderName"], "海盐")

        status, payload, _ = self.request("POST", "/api/v1/chat/logout", {}, token=token)
        self.assertEqual(status, 200)
        status, payload, _ = self.request("GET", "/api/v1/chat/messages", token=token)
        self.assertEqual(status, 401)
        status, payload, _ = self.request("GET", "/api/v1/chat/messages", token=second_token)
        self.assertEqual(status, 200)

    def test_validation(self):
        status, payload, _ = self.login(device="short")
        self.assertEqual(status, 400)
        status, payload, _ = self.login(nickname="一" * 17)
        self.assertEqual(status, 400)
        status, login, _ = self.login()
        token = login["token"]
        for text in ["", "   \n ", "字" * 501, "bad\x00text"]:
            status, payload, _ = self.request(
                "POST", "/api/v1/chat/messages",
                {"text": text, "clientId": "message-00000002"}, token,
            )
            self.assertEqual(status, 400)
        status, payload, _ = self.request(
            "POST", "/api/v1/chat/messages",
            {"text": "hello", "clientId": "bad id!"}, token,
        )
        self.assertEqual(status, 400)
        status, payload, _ = self.request(
            "GET", "/api/v1/chat/messages?after=-1", token=token
        )
        self.assertEqual(status, 400)
        status, payload, _ = self.request(
            "POST", "/api/v1/chat/messages", {"text": "hello"}, token,
            content_type="text/plain",
        )
        self.assertEqual(status, 415)

    def test_password_throttle(self):
        for _ in range(3):
            status, _, _ = self.login(password="wrong-password")
            self.assertEqual(status, 401)
        status, payload, _ = self.login()
        self.assertEqual(status, 429)
        self.assertFalse(payload["ok"])

    def test_initial_history_is_latest_in_ascending_order(self):
        status, login, _ = self.login()
        token = login["token"]
        ids = []
        for index in range(5):
            status, sent, _ = self.request(
                "POST", "/api/v1/chat/messages",
                {"text": f"消息{index}", "clientId": f"message-history-{index:03}"}, token,
            )
            self.assertEqual(status, 200)
            ids.append(sent["message"]["id"])
        status, listing, _ = self.request("GET", "/api/v1/chat/messages?limit=3", token=token)
        self.assertEqual([m["id"] for m in listing["messages"]], ids[-3:])
        status, newer, _ = self.request(
            "GET", f"/api/v1/chat/messages?after={ids[-2]}&limit=10", token=token
        )
        self.assertEqual([m["id"] for m in newer["messages"]], [ids[-1]])

    def test_stalled_tls_handshake_does_not_block_other_clients(self):
        # Regression: wrapping the listening socket made accept() wait for a
        # TLS handshake. One idle scanner connection then caused every normal
        # client to time out. Handshakes now run in per-client worker threads.
        started = threading.Event()
        release = threading.Event()
        tls = StalledHandshakeContext(started, release)
        httpd = ChatHTTPServer(
            ("127.0.0.1", 0),
            self.store,
            self.config,
            LoginThrottle(max_failures=3),
            tls_context=tls,
        )
        thread = threading.Thread(target=httpd.serve_forever, daemon=True)
        thread.start()
        port = httpd.server_address[1]
        stalled = None
        try:
            stalled = socket.create_connection(("127.0.0.1", port), timeout=2)
            self.assertTrue(started.wait(timeout=2), "first client should reach TLS wrap_socket")

            conn = http.client.HTTPConnection("127.0.0.1", port, timeout=2)
            conn.request("GET", "/api/v1/health")
            response = conn.getresponse()
            payload = json.loads(response.read().decode("utf-8"))
            conn.close()
            self.assertEqual(response.status, 200)
            self.assertTrue(payload["ok"])
        finally:
            release.set()
            if stalled is not None:
                stalled.close()
            httpd.shutdown()
            httpd.server_close()
            thread.join(timeout=2)


if __name__ == "__main__":
    unittest.main()
