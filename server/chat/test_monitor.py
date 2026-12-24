#!/usr/bin/env python3

import http.client
import json
import secrets
import tempfile
import threading
import unittest
from pathlib import Path

from chat_server import (
    ChatHTTPServer,
    ChatStore,
    LoginThrottle,
    MonitorAuth,
    configure_monitor_password,
    hash_password,
    load_json,
    now_ms,
    token_digest,
)


class MonitorServerTests(unittest.TestCase):
    def setUp(self) -> None:
        self.temp_dir = tempfile.TemporaryDirectory()
        self.password = "test-password-123"
        self.monitor_password = "monitor-password-456"
        chat_salt = secrets.token_bytes(16).hex()
        monitor_salt = secrets.token_bytes(16).hex()
        self.config = {
            "password_salt": chat_salt,
            "password_hash": hash_password(self.password, chat_salt, 1_000),
            "pbkdf2_iterations": 1_000,
            "monitor_password_salt": monitor_salt,
            "monitor_password_hash": hash_password(self.monitor_password, monitor_salt, 1_000),
            "monitor_pbkdf2_iterations": 1_000,
        }
        self.db_path = Path(self.temp_dir.name) / "chat.db"
        self.store = ChatStore(self.db_path)
        self.httpd = ChatHTTPServer(
            ("127.0.0.1", 0),
            self.store,
            self.config,
            LoginThrottle(max_failures=3),
            monitor_throttle=LoginThrottle(max_failures=3, window_seconds=300),
        )
        self.port = self.httpd.server_address[1]
        self.thread = threading.Thread(target=self.httpd.serve_forever, daemon=True)
        self.thread.start()

    def tearDown(self) -> None:
        self.httpd.shutdown()
        self.httpd.server_close()
        self.thread.join(timeout=2)
        self.temp_dir.cleanup()

    def request(self, method: str, path: str, payload=None, headers=None, content_type="application/json"):
        request_headers = dict(headers or {})
        body = None
        if payload is not None:
            body = json.dumps(payload).encode("utf-8")
            request_headers["Content-Type"] = content_type
        conn = http.client.HTTPConnection("127.0.0.1", self.port, timeout=3)
        conn.request(method, path, body=body, headers=request_headers)
        response = conn.getresponse()
        raw = response.read()
        response_headers = {key.lower(): value for key, value in response.getheaders()}
        text = raw.decode("utf-8", "replace")
        conn.close()
        try:
            parsed = json.loads(text)
        except json.JSONDecodeError:
            parsed = None
        return response.status, parsed, response_headers, text

    def admin_login(self, password=None):
        return self.request(
            "POST",
            "/monitor/api/login",
            {"password": self.monitor_password if password is None else password},
        )

    def cookie_from(self, headers: dict) -> str:
        return headers["set-cookie"].split(";", 1)[0]

    def chat_login(self, device: str, nickname: str) -> tuple[str, dict]:
        status, payload, _, _ = self.request(
            "POST",
            "/api/v1/auth/login",
            {"deviceId": device, "password": self.password, "nickname": nickname},
        )
        self.assertEqual(status, 200)
        return payload["token"], payload["user"]

    def send(self, token: str, client_id: str, text: str) -> dict:
        status, payload, _, _ = self.request(
            "POST",
            "/api/v1/chat/messages",
            {"clientId": client_id, "text": text},
            {"Authorization": "Bearer " + token},
        )
        self.assertEqual(status, 200)
        return payload["message"]

    def test_page_is_self_contained_and_hardened(self):
        for path in ("/monitor", "/monitor/"):
            status, payload, headers, text = self.request("GET", path)
            self.assertEqual(status, 200)
            self.assertIsNone(payload)
            self.assertEqual(headers["content-type"], "text/html; charset=utf-8")
            self.assertEqual(headers["cache-control"], "no-store")
            self.assertEqual(headers["x-frame-options"], "DENY")
            self.assertEqual(headers["x-content-type-options"], "nosniff")
            self.assertEqual(headers["referrer-policy"], "no-referrer")
            self.assertIn("default-src 'none'", headers["content-security-policy"])
            self.assertIn("frame-ancestors 'none'", headers["content-security-policy"])
            self.assertIn("聊天监控台", text)
            self.assertIn('id="activityChart"', text)
            self.assertNotIn("<script src=", text.lower())
            self.assertNotIn('rel="stylesheet"', text.lower())
            self.assertLess(len(text.encode("utf-8")), 80_000)

    def test_snapshot_requires_a_separate_admin_session(self):
        chat_token, _ = self.chat_login("device-0000000000000001", "青柠")
        for headers in (
            {},
            {"Cookie": "japt_monitor_session=forged"},
            {"Authorization": "Bearer " + chat_token},
        ):
            status, payload, headers_out, _ = self.request("GET", "/monitor/api/snapshot", headers=headers)
            self.assertEqual(status, 401)
            self.assertFalse(payload["ok"])
            self.assertNotIn("recentMessages", payload)
            self.assertEqual(headers_out["cache-control"], "no-store")

    def test_admin_login_sets_hardened_cookie_and_returns_snapshot(self):
        status, payload, headers, raw = self.admin_login()
        self.assertEqual(status, 200)
        self.assertEqual(set(payload), {"ok", "expiresAt"})
        self.assertTrue(payload["ok"])
        self.assertGreater(payload["expiresAt"], now_ms())
        set_cookie = headers["set-cookie"]
        self.assertIn("japt_monitor_session=", set_cookie)
        self.assertIn("HttpOnly", set_cookie)
        self.assertIn("SameSite=Strict", set_cookie)
        self.assertIn("Path=/monitor", set_cookie)
        self.assertIn("Max-Age=28800", set_cookie)
        self.assertNotIn("Secure", set_cookie)  # local plain HTTP test server
        self.assertNotIn(self.monitor_password, raw)

        cookie = self.cookie_from(headers)
        status, snapshot, snapshot_headers, snapshot_raw = self.request(
            "GET", "/monitor/api/snapshot", headers={"Cookie": cookie}
        )
        self.assertEqual(status, 200)
        self.assertEqual(snapshot_headers["cache-control"], "no-store")
        self.assertTrue(snapshot["ok"])
        self.assertEqual(snapshot["service"], "japt-chat")
        self.assertGreaterEqual(snapshot["uptimeSeconds"], 0)
        self.assertEqual(snapshot["stats"]["onlineUsers"], 0)
        self.assertEqual(snapshot["stats"]["activeSessions"], 0)
        self.assertEqual(snapshot["stats"]["totalUsers"], 0)
        self.assertEqual(snapshot["stats"]["totalMessages"], 0)
        self.assertEqual(snapshot["onlineUsers"], [])
        self.assertEqual(snapshot["recentMessages"], [])
        self.assertEqual(snapshot["activity"]["windowMinutes"], 30)
        self.assertEqual(snapshot["activity"]["bucketSeconds"], 60)
        self.assertEqual(len(snapshot["activity"]["items"]), 30)
        self.assertEqual([item["count"] for item in snapshot["activity"]["items"]], [0] * 30)
        self.assertNotIn(self.monitor_password, snapshot_raw)
        self.assertNotIn("password", snapshot_raw.lower())
        self.assertNotIn("token", snapshot_raw.lower())

    def test_snapshot_aggregates_counts_activity_and_recent_messages(self):
        first_token, first_user = self.chat_login("device-0000000000000001", "青柠")
        second_token, second_user = self.chat_login("device-0000000000000002", "松果")
        first = self.send(first_token, "message-monitor-001", "第一条消息")
        second = self.send(second_token, "message-monitor-002", "第二条消息")
        third = self.send(first_token, "message-monitor-003", "最新消息\n第二行")

        # Spread the earlier messages across the two previous minute buckets.
        # The newest message keeps its real timestamp from the chat API.
        bucket = now_ms() // 60_000 * 60_000
        with self.store.connection() as conn:
            # 第一条比第二条更晚，验证“最新”按事件时间而不是自增 id 排序。
            conn.execute("UPDATE messages SET sent_at = ? WHERE id = ?", (bucket - 60_000, first["id"]))
            conn.execute("UPDATE messages SET sent_at = ? WHERE id = ?", (bucket - 120_000 + 30_000, second["id"]))

        status, _, headers, _ = self.admin_login()
        self.assertEqual(status, 200)
        status, snapshot, _, raw = self.request(
            "GET", "/monitor/api/snapshot", headers={"Cookie": self.cookie_from(headers)}
        )
        self.assertEqual(status, 200)
        stats = snapshot["stats"]
        self.assertEqual(stats["onlineUsers"], 2)
        self.assertEqual(stats["activeSessions"], 2)
        self.assertEqual(stats["totalUsers"], 2)
        self.assertEqual(stats["totalMessages"], 3)
        self.assertEqual(stats["messagesLastMinute"], 1)
        self.assertEqual(stats["messagesLastFiveMinutes"], 3)
        self.assertEqual(stats["messagesLastHour"], 3)
        self.assertEqual(stats["latestMessageAt"], third["sentAt"])
        self.assertGreater(stats["databaseBytes"], 0)

        self.assertEqual([m["id"] for m in snapshot["recentMessages"]], [third["id"], first["id"], second["id"]])
        self.assertEqual(snapshot["recentMessages"][0]["text"], "最新消息\n第二行")
        self.assertEqual(snapshot["recentMessages"][0]["senderName"], "青柠")
        self.assertEqual(snapshot["recentMessages"][1]["senderName"], "青柠")
        self.assertEqual(snapshot["recentMessages"][2]["senderName"], "松果")
        self.assertEqual(
            {user["id"] for user in snapshot["onlineUsers"]},
            {first_user["id"], second_user["id"]},
        )
        self.assertTrue(all(user["nickname"] in ("青柠", "松果") for user in snapshot["onlineUsers"]))
        self.assertTrue(all(isinstance(user["lastSeen"], int) for user in snapshot["onlineUsers"]))

        items = snapshot["activity"]["items"]
        self.assertEqual(len(items), 30)
        self.assertEqual(sum(item["count"] for item in items), 3)
        self.assertTrue(all(b["at"] - a["at"] == 60_000 for a, b in zip(items, items[1:])))
        self.assertEqual(items[-3]["count"], 1)
        self.assertEqual(items[-2]["count"], 1)
        self.assertEqual(items[-1]["count"], 1)
        self.assertTrue(all(item["count"] == 0 for item in items[:-3]))
        self.assertNotIn(first_token, raw)
        self.assertNotIn(second_token, raw)
        self.assertNotIn("device-0000000000000001", raw)

    def test_logout_revokes_session_and_clears_cookie(self):
        status, _, headers, _ = self.admin_login()
        self.assertEqual(status, 200)
        cookie = self.cookie_from(headers)
        token = cookie.split("=", 1)[1]
        self.assertNotIn(token, self.httpd.monitor_auth._sessions)
        self.assertIn(token_digest(token), self.httpd.monitor_auth._sessions)

        status, payload, headers, _ = self.request(
            "POST", "/monitor/api/logout", headers={"Cookie": cookie}
        )
        self.assertEqual(status, 200)
        self.assertTrue(payload["ok"])
        self.assertIn("Max-Age=0", headers["set-cookie"])
        status, _, _, _ = self.request(
            "GET", "/monitor/api/snapshot", headers={"Cookie": cookie}
        )
        self.assertEqual(status, 401)

        # Repeating logout is harmless and never exposes a server error.
        status, payload, _, _ = self.request("POST", "/monitor/api/logout", headers={"Cookie": cookie})
        self.assertEqual(status, 200)
        self.assertTrue(payload["ok"])

    def test_login_validation_and_admin_throttling(self):
        status, _, _, _ = self.request(
            "POST", "/monitor/api/login", {"password": "x" * 257}
        )
        self.assertEqual(status, 400)
        status, _, _, _ = self.request(
            "POST", "/monitor/api/login", {"password": ""}
        )
        self.assertEqual(status, 400)
        status, _, _, _ = self.request(
            "POST", "/monitor/api/login", {"password": 123456}, content_type="text/plain"
        )
        self.assertEqual(status, 415)
        for _ in range(3):
            status, payload, _, _ = self.admin_login(password="wrong-password")
            self.assertEqual(status, 401)
            self.assertEqual(payload["error"], "管理员密码不正确")
        status, payload, _, _ = self.admin_login()
        self.assertEqual(status, 429)
        self.assertFalse(payload["ok"])
        self.assertIn("尝试次数过多", payload["error"])
        # The application's chat login throttle is independent.
        status, _, _, _ = self.request(
            "POST",
            "/api/v1/auth/login",
            {"deviceId": "device-0000000000000001", "password": self.password},
        )
        self.assertEqual(status, 200)

    def test_unconfigured_monitor_cannot_be_opened(self):
        chat_only = {key: self.config[key] for key in ("password_salt", "password_hash", "pbkdf2_iterations")}
        self.httpd.monitor_auth = MonitorAuth(chat_only)
        status, payload, _, _ = self.admin_login(password=self.password)
        self.assertEqual(status, 503)
        self.assertFalse(payload["ok"])
        self.assertIn("尚未配置管理员密码", payload["error"])
        status, _, _, _ = self.request("GET", "/monitor/api/snapshot")
        self.assertEqual(status, 401)

    def test_monitor_auth_expiry_and_non_reuse(self):
        auth = MonitorAuth(self.config, ttl_ms=30_000)
        self.assertTrue(auth.configured)
        self.assertTrue(auth.verify(self.monitor_password))
        self.assertFalse(auth.verify(self.password))
        self.assertFalse(auth.verify(""))
        token, _ = auth.create_session()
        self.assertTrue(auth.authenticate(token))
        auth.revoke(token)
        self.assertFalse(auth.authenticate(token))

        expired = MonitorAuth(self.config, ttl_ms=-1)
        expired_token, _ = expired.create_session()
        self.assertFalse(expired.authenticate(expired_token))
        self.assertFalse(MonitorAuth({}).configured)

    def test_configure_monitor_password_keeps_chat_credentials(self):
        config_path = Path(self.temp_dir.name) / "config.json"
        config_path.write_text(json.dumps(self.config), encoding="utf-8")
        original_chat_hash = self.config["password_hash"]
        configure_monitor_password(config_path, "a-new-monitoring-password", 1_000)
        updated = load_json(config_path)
        self.assertEqual(updated["password_hash"], original_chat_hash)
        self.assertTrue(MonitorAuth(updated).verify("a-new-monitoring-password"))
        self.assertFalse(MonitorAuth(updated).verify(self.password))
        with self.assertRaisesRegex(ValueError, "不能与聊天共用密码"):
            configure_monitor_password(config_path, self.password, 1_000)
        with self.assertRaisesRegex(ValueError, "至少需要 12 个字符"):
            configure_monitor_password(config_path, "too-short", 1_000)


if __name__ == "__main__":
    unittest.main()
