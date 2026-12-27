#!/usr/bin/env python3

import base64
import http.client
import json
import secrets
import tempfile
import threading
import time
import unittest
from datetime import datetime, timedelta, timezone
from pathlib import Path
from urllib.parse import urlencode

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
from test_support import VALID_TICKET, FakeCasVerifier


PNG_DATA_URL = "data:image/png;base64," + base64.b64encode(
    b"\x89PNG\r\n\x1a\n" + b"\x00" * 8
).decode("ascii")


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
            cas_verifier=FakeCasVerifier(),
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

    def chat_login(self, device: str, nickname: str = "") -> tuple[str, dict]:
        # Existing moderation tests need approved chat accounts; provision via
        # the store, then exercise the real student/device enter endpoint.
        student_id = "s" + token_digest("monitor-student:" + device)[:11]
        application, application_status, _ = self.store.apply_chat(student_id, device)
        if application_status == "pending":
            self.store.monitor_review_application(
                application["id"], "approve", "", "测试管理员"
            )
        status, payload, _, _ = self.request(
            "POST",
            "/api/v1/chat/access/enter",
            {"studentId": student_id, "deviceId": device, "casTicket": VALID_TICKET},
        )
        self.assertEqual(status, 200)
        token, user = payload["token"], payload["user"]
        if nickname:
            status, patched, _, _ = self.request(
                "PATCH",
                "/api/v1/chat/me",
                {"nickname": nickname},
                {"Authorization": "Bearer " + token},
            )
            self.assertEqual(status, 200)
            user = patched["user"]
        return token, user

    def send(self, token: str, client_id: str, text: str) -> dict:
        status, payload, _, _ = self.request(
            "POST",
            "/api/v1/chat/messages",
            {"clientId": client_id, "text": text},
            {"Authorization": "Bearer " + token},
        )
        self.assertEqual(status, 200)
        return payload["message"]

    def admin_cookie(self) -> str:
        status, payload, headers, _ = self.admin_login()
        self.assertEqual(status, 200)
        self.assertTrue(payload["ok"])
        return self.cookie_from(headers)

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
            self.assertLess(len(text.encode("utf-8")), 200_000)
            # Management workspaces are present alongside the existing dashboard.
            for marker in (
                'id="onlineList"',
                'id="messageList"',
                'id="historyTitle"',
                'id="historyFilterForm"',
                'id="historySearch"',
                'id="historyUserFilter"',
                'id="historyClearBtn"',
                'id="historySelectAll"',
                'id="deleteSelectedBtn"',
                'id="clearConfirmInput"',
                'id="clearAllBtn"',
                'id="historyBody"',
                'id="historyMoreBtn"',
                'id="userFilterForm"',
                'id="userSearch"',
                'id="userClearBtn"',
                'id="manageUserList"',
                "CLEAR_ALL",
                "43200",
                "永久",
                "解除禁言",
                "清空全部",
                "删除所选",
            ):
                self.assertIn(marker, text)
            # Dynamic messages, nicknames and search results must never be
            # concatenated into HTML markup.
            for unsafe in (
                "innerHTML",
                "outerHTML",
                "insertAdjacentHTML",
                "document.write",
                "eval(",
                "new Function",
            ):
                self.assertNotIn(unsafe, text)
            self.assertIn("window.confirm(", text)
            self.assertIn("textContent", text)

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
        self.assertEqual(status, 410)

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

    def test_management_endpoints_require_monitor_cookie(self):
        token, user = self.chat_login("monitor-auth-device-001")
        message = self.send(token, "message-auth-001", "需要监控权限才能操作")
        bearer_headers = {"Authorization": "Bearer " + token}
        attempts = [
            ("GET", "/monitor/api/users", None),
            ("GET", "/monitor/api/users?query=a&limit=10", None),
            ("GET", "/monitor/api/messages", None),
            ("GET", "/monitor/api/messages?" + urlencode({"query": "权限"}), None),
            ("POST", f"/monitor/api/users/{user['id']}/mute", {"minutes": 10}),
            ("POST", f"/monitor/api/users/{user['id']}/unmute", None),
            ("POST", "/monitor/api/messages/delete", {"ids": [message["id"]]}),
            ("POST", "/monitor/api/messages/clear", {"confirm": "CLEAR_ALL"}),
        ]
        for headers in (
            {},
            bearer_headers,
            {"Cookie": "japt_monitor_session=forged-cookie"},
            {"Cookie": "JAPT_MONITOR_SESSION="},
        ):
            for method, path, payload in attempts:
                with self.subTest(headers=headers, method=method, path=path):
                    status, body, response_headers, _ = self.request(
                        method, path, payload, headers
                    )
                    self.assertEqual(status, 401)
                    self.assertEqual(body["ok"], False)
                    self.assertEqual(response_headers["cache-control"], "no-store")
                    self.assertEqual(
                        response_headers["x-content-type-options"], "nosniff"
                    )

        # None of the rejected calls changed state.
        with self.store.connection() as conn:
            row = conn.execute(
                "SELECT text, recalled_at, recalled_by, revision FROM messages WHERE id = ?",
                (message["id"],),
            ).fetchone()
            self.assertEqual(row["text"], "需要监控权限才能操作")
            self.assertIsNone(row["recalled_at"])
            self.assertIsNone(row["recalled_by"])
            self.assertEqual(row["revision"], 1)
            self.assertEqual(
                conn.execute(
                    "SELECT muted_until FROM users WHERE id = ?", (user["id"],)
                ).fetchone()["muted_until"],
                0,
            )
            meta = dict(conn.execute("SELECT key, value FROM meta").fetchall())
            self.assertEqual(meta, {"message_revision": 1, "reset_epoch": 0, "pinned_message_id": 0})

    def test_monitor_users_listing_orders_nickname_search_and_mute_status(self):
        token_a, user_a = self.chat_login("monitor-users-device-001", nickname="AlphaOne")
        _token_b, user_b = self.chat_login("monitor-users-device-002", nickname="Beta_User")
        _token_c, user_c = self.chat_login("monitor-users-device-003", nickname="Gamma\\C")
        _token_d, user_d = self.chat_login("monitor-users-device-004", nickname="alpha%One")
        cookie = self.admin_cookie()
        auth_a = {"Authorization": "Bearer " + token_a}

        status, profile, _, _ = self.request(
            "PATCH", "/api/v1/chat/me", {"avatar": PNG_DATA_URL}, auth_a
        )
        self.assertEqual(status, 200)
        self.assertEqual(profile["user"]["avatarVersion"], 1)
        self.assertEqual(profile["user"]["mutedUntil"], 0)
        self.assertEqual(profile["user"]["avatar"], PNG_DATA_URL)

        status, muted, _, _ = self.request(
            "POST",
            f"/monitor/api/users/{user_b['id']}/mute",
            {"minutes": 7},
            {"Cookie": cookie},
        )
        self.assertEqual(status, 200)
        muted_until_b = muted["user"]["mutedUntil"]
        self.assertGreater(muted_until_b, now_ms())

        base = now_ms() - 60_000
        expected_order = [
            (user_d["id"], base + 40),
            (user_b["id"], base + 30),
            (user_c["id"], base + 20),
            (user_a["id"], base + 10),
        ]
        with self.store.connection() as conn:
            for user_id, last_seen in expected_order:
                conn.execute(
                    "UPDATE users SET last_seen = ? WHERE id = ?", (last_seen, user_id)
                )

        status, listing, response_headers, raw = self.request(
            "GET", "/monitor/api/users?limit=100", headers={"Cookie": cookie}
        )
        self.assertEqual(status, 200)
        self.assertEqual(response_headers["cache-control"], "no-store")
        self.assertEqual(response_headers["x-content-type-options"], "nosniff")
        self.assertEqual(set(listing.keys()), {"ok", "users"})
        self.assertEqual(listing["ok"], True)
        self.assertEqual(
            [user["id"] for user in listing["users"]],
            [item[0] for item in expected_order],
        )
        for user in listing["users"]:
            self.assertEqual(
                set(user.keys()),
                {"id", "nickname", "avatarVersion", "mutedUntil", "lastSeen"},
            )
        by_id = {user["id"]: user for user in listing["users"]}
        self.assertEqual(by_id[user_a["id"]]["avatarVersion"], 1)
        self.assertEqual(by_id[user_a["id"]]["mutedUntil"], 0)
        self.assertEqual(by_id[user_b["id"]]["mutedUntil"], muted_until_b)
        self.assertEqual(by_id[user_b["id"]]["avatarVersion"], 0)
        self.assertEqual(
            [item["lastSeen"] for item in listing["users"]],
            [item[1] for item in expected_order],
        )
        # The list endpoint must not include the (potentially huge) avatar data.
        self.assertNotIn("data:image/", raw)
        self.assertNotIn('"avatar"', raw)

        # Defaults: limit 100, listing every user by last_seen descending.
        status, default_listing, _, _ = self.request(
            "GET", "/monitor/api/users", headers={"Cookie": cookie}
        )
        self.assertEqual(status, 200)
        self.assertEqual(len(default_listing["users"]), 4)

        def listed_ids(params: dict) -> list:
            status, payload, headers, _ = self.request(
                "GET",
                "/monitor/api/users?" + urlencode(params),
                headers={"Cookie": cookie},
            )
            self.assertEqual(status, 200)
            self.assertEqual(headers["cache-control"], "no-store")
            self.assertTrue(payload["ok"])
            return [user["id"] for user in payload["users"]]

        self.assertEqual(listed_ids({"limit": 1}), [user_d["id"]])
        self.assertEqual(listed_ids({"limit": 2}), [user_d["id"], user_b["id"]])
        # LIKE on nickname/id is case-insensitive and escapes %, _ and \.
        self.assertEqual(
            listed_ids({"query": "alpha", "limit": 100}),
            [user_d["id"], user_a["id"]],
        )
        self.assertEqual(listed_ids({"query": "ALPHA%", "limit": 100}), [user_d["id"]])
        self.assertEqual(listed_ids({"query": "%", "limit": 100}), [user_d["id"]])
        # "_" is literal: every id starts with "u_", so it matches all users.
        # "a_" only matches Beta_User's nickname; an unescaped "_" would also
        # match AlphaOne and alpha%One.
        self.assertEqual(
            listed_ids({"query": "_", "limit": 100}),
            [user_d["id"], user_b["id"], user_c["id"], user_a["id"]],
        )
        self.assertEqual(listed_ids({"query": "a_", "limit": 100}), [user_b["id"]])
        self.assertEqual(listed_ids({"query": "\\", "limit": 100}), [user_c["id"]])
        self.assertEqual(listed_ids({"query": "beta_", "limit": 100}), [user_b["id"]])
        self.assertEqual(listed_ids({"query": "BETA_", "limit": 100}), [user_b["id"]])
        self.assertEqual(listed_ids({"query": "BetaX", "limit": 100}), [])
        self.assertEqual(
            listed_ids({"query": "  alpha  ", "limit": 100}),
            [user_d["id"], user_a["id"]],
        )
        self.assertEqual(listed_ids({"query": "does-not-exist"}), [])

        for params in (
            {"limit": 0},
            {"limit": 101},
            {"limit": -1},
            {"limit": "abc"},
            {"limit": "1.5"},
            {"query": "x" * 101, "limit": 100},
        ):
            with self.subTest(params=params):
                status, payload, headers, _ = self.request(
                    "GET",
                    "/monitor/api/users?" + urlencode(params),
                    headers={"Cookie": cookie},
                )
                self.assertEqual(status, 400)
                self.assertEqual(payload["ok"], False)
                self.assertEqual(headers["cache-control"], "no-store")

    def test_mute_validation_blocks_messages_and_unmute_restores_posting(self):
        device = "monitor-mute-device"
        token, user = self.chat_login(device, "青柠")
        self.assertEqual(user["mutedUntil"], 0)
        cookie = self.admin_cookie()
        auth = {"Authorization": "Bearer " + token}
        mute_path = f"/monitor/api/users/{user['id']}/mute"
        unmute_path = f"/monitor/api/users/{user['id']}/unmute"
        admin = {"Cookie": cookie}

        invalid_payloads = [
            {},
            {"minutes": 0},
            {"minutes": -1},
            {"minutes": 43201},
            {"minutes": True},
            {"minutes": False},
            {"minutes": 1.5},
            {"minutes": "10"},
            {"minutes": None},
            {"minutes": [10]},
            {"minutes": 9223372036854775807},
            {"minutes": 10**100},
            [],
        ]
        for bad in invalid_payloads:
            with self.subTest(bad=bad):
                status, error, headers, _ = self.request(
                    "POST", mute_path, bad, admin
                )
                self.assertEqual(status, 400)
                self.assertEqual(error["ok"], False)
                self.assertIsInstance(error["error"], str)
                self.assertTrue(error["error"])
                self.assertEqual(headers["cache-control"], "no-store")
                self.assertEqual(headers["x-content-type-options"], "nosniff")
        status, error, headers, _ = self.request(
            "POST",
            mute_path,
            {"minutes": 1},
            admin,
            content_type="text/plain",
        )
        self.assertEqual(status, 415)
        self.assertIs(error["ok"], False)
        self.assertEqual(headers["x-content-type-options"], "nosniff")
        with self.store.connection() as conn:
            self.assertEqual(
                conn.execute(
                    "SELECT muted_until FROM users WHERE id = ?", (user["id"],)
                ).fetchone()["muted_until"],
                0,
            )

        for method, path, body in (
            ("POST", "/monitor/api/users/u_missing/mute", {"minutes": 10}),
            ("POST", "/monitor/api/users/u_missing/unmute", None),
            ("POST", "/monitor/api/users/not-a-user/mute", {"minutes": 10}),
            ("POST", "/monitor/api/users/../mute", {"minutes": 10}),
        ):
            with self.subTest(path=path):
                status, error, _, _ = self.request(method, path, body, admin)
                self.assertEqual(status, 404)
                self.assertEqual(error["ok"], False)

        # The full 30-day range is accepted.
        before = now_ms()
        status, maximum, headers, _ = self.request(
            "POST", mute_path, {"minutes": 43200}, admin
        )
        after = now_ms()
        self.assertEqual(status, 200)
        self.assertEqual(headers["cache-control"], "no-store")
        self.assertEqual(headers["x-content-type-options"], "nosniff")
        self.assertEqual(maximum["ok"], True)
        self.assertEqual(maximum["user"]["id"], user["id"])
        max_until = maximum["user"]["mutedUntil"]
        self.assertIs(type(max_until), int)
        self.assertGreaterEqual(max_until, before + 43200 * 60_000)
        self.assertLessEqual(max_until, after + 43200 * 60_000)

        # Re-muting replaces the deadline (10 minutes here).
        before = now_ms()
        status, muted, _, _ = self.request(
            "POST", mute_path, {"minutes": 10}, admin
        )
        after = now_ms()
        self.assertEqual(status, 200)
        self.assertEqual(muted["ok"], True)
        muted_until = muted["user"]["mutedUntil"]
        self.assertGreaterEqual(muted_until, before + 600_000)
        self.assertLessEqual(muted_until, after + 600_000)
        self.assertLess(muted_until, max_until)
        self.assertEqual(muted["user"]["avatar"], "")
        self.assertEqual(muted["user"]["avatarVersion"], 0)
        self.assertEqual(muted["user"]["nickname"], "青柠")

        # A muted user gets HTTP 403 with the exact machine-readable deadline.
        status, denied, headers, _ = self.request(
            "POST",
            "/api/v1/chat/messages",
            {"text": "禁言中不应写入", "clientId": "message-muted-001"},
            auth,
        )
        self.assertEqual(status, 403)
        self.assertEqual(headers["cache-control"], "no-store")
        self.assertEqual(headers["x-content-type-options"], "nosniff")
        shanghai = timezone(timedelta(hours=8))
        expected_deadline = datetime.fromtimestamp(
            muted_until / 1000, tz=shanghai
        ).strftime("%Y-%m-%d %H:%M")
        self.assertEqual(
            denied,
            {
                "ok": False,
                "error": "你已被禁言，解除时间：" + expected_deadline,
                "mutedUntil": muted_until,
            },
        )
        with self.store.connection() as conn:
            self.assertEqual(
                conn.execute("SELECT COUNT(*) AS n FROM messages").fetchone()["n"], 0
            )

        status, listing, _, _ = self.request(
            "GET", "/api/v1/chat/messages", headers=auth
        )
        self.assertEqual(status, 200)
        self.assertEqual(listing["messages"], [])
        self.assertEqual(listing["me"]["mutedUntil"], muted_until)
        self.assertEqual(listing["me"]["avatarVersion"], 0)
        self.assertEqual(listing["me"]["avatar"], "")

        # Logging in again keeps the persisted mute (and adds the new fields).
        token, relogin_user = self.chat_login(device)
        self.assertEqual(relogin_user["id"], user["id"])
        self.assertEqual(relogin_user["nickname"], "青柠")
        self.assertEqual(relogin_user["avatarVersion"], 0)
        self.assertEqual(relogin_user["avatar"], "")
        self.assertEqual(relogin_user["mutedUntil"], muted_until)
        auth = {"Authorization": "Bearer " + token}

        status, unmuted, headers, _ = self.request(
            "POST", unmute_path, None, admin
        )
        self.assertEqual(status, 200)
        self.assertEqual(headers["cache-control"], "no-store")
        self.assertEqual(set(unmuted.keys()), {"ok", "user"})
        self.assertEqual(unmuted["ok"], True)
        self.assertEqual(unmuted["user"]["id"], user["id"])
        self.assertEqual(unmuted["user"]["mutedUntil"], 0)
        # Unmuting again is idempotent; unknown users still get 404.
        status, again, _, _ = self.request("POST", unmute_path, {}, admin)
        self.assertEqual(status, 200)
        self.assertEqual(again["user"]["mutedUntil"], 0)
        status, _, _, _ = self.request(
            "POST", "/monitor/api/users/u_missing/unmute", None, admin
        )
        self.assertEqual(status, 404)

        sent = self.send(token, "message-muted-002", "解禁后可以正常发言")
        self.assertEqual(sent["text"], "解禁后可以正常发言")
        self.assertEqual(sent["revision"], 1)
        with self.store.connection() as conn:
            self.assertEqual(
                conn.execute("SELECT COUNT(*) AS n FROM messages").fetchone()["n"], 1
            )

    def test_admin_history_search_batch_delete_tombstones_and_noop_counts(self):
        token_a, user_a = self.chat_login("monitor-search-device-001", nickname="Alpha%One")
        token_b, user_b = self.chat_login("monitor-search-device-002", nickname="Beta_User")
        auth_a = {"Authorization": "Bearer " + token_a}
        auth_b = {"Authorization": "Bearer " + token_b}
        cookie = self.admin_cookie()
        admin = {"Cookie": cookie}
        m1 = self.send(token_a, "message-search-001", "Hello 100% World")
        m2 = self.send(token_a, "message-search-002", "plain_under_score")
        m3 = self.send(token_b, "message-search-003", r"Path C:\temp\chat")
        m4 = self.send(token_a, "message-search-004", "another one")
        m5 = self.send(token_b, "message-search-005", "HELLO from beta")
        m6 = self.send(token_b, "message-search-006", "admin-delete secret")
        m7 = self.send(token_a, "message-search-007", "admin-delete more")
        m8 = self.send(token_b, "message-search-008", "Under the bridge")
        self.assertEqual([m["id"] for m in (m1, m2, m3, m4, m5, m6, m7, m8)], list(range(1, 9)))
        self.assertEqual([m["revision"] for m in (m1, m2, m3, m4, m5, m6, m7, m8)], list(range(1, 9)))
        message_fields = {
            "id",
            "senderId",
            "senderName",
            "text",
            "sentAt",
            "revision",
            "recalled",
            "recalledAt",
            "recalledBy",
            "replyTo",
            "editedAt",
            "reactions",
            "msgType",
            "mediaId",
            "mediaMime",
            "mediaWidth",
            "mediaHeight",
        }

        def search(params: dict) -> dict:
            status, payload, headers, _ = self.request(
                "GET",
                "/monitor/api/messages?" + urlencode(params),
                headers=admin,
            )
            self.assertEqual(status, 200, payload)
            self.assertEqual(headers["cache-control"], "no-store")
            self.assertEqual(headers["x-content-type-options"], "nosniff")
            self.assertEqual(set(payload.keys()), {"ok", "messages", "hasMore"})
            self.assertEqual(payload["ok"], True)
            self.assertIsInstance(payload["hasMore"], bool)
            return payload

        def search_ids(params: dict) -> list:
            return [message["id"] for message in search(params)["messages"]]

        # Simple LIKE: English case-insensitive, whitespace query means all.
        self.assertEqual(search_ids({"query": "hello"}), [m5["id"], m1["id"]])
        self.assertEqual(search_ids({"query": "HELLO"}), [m5["id"], m1["id"]])
        self.assertEqual(
            search_ids({"query": "Beta_User", "limit": 100}),
            [m8["id"], m6["id"], m5["id"], m3["id"]],
        )
        self.assertEqual(search_ids({"query": "BetaX"}), [])
        # % and _ are escaped: "%" only matches Alpha%One's nickname and the
        # literal percent in m1; "_" only matches Beta_User's nickname and m2.
        self.assertEqual(search_ids({"query": "%"}), [7, 4, 2, 1])
        self.assertEqual(search_ids({"query": "_"}), [8, 6, 5, 3, 2])
        self.assertEqual(search_ids({"query": "\\"}), [m3["id"]])
        self.assertEqual(search_ids({"query": "   "}), [8, 7, 6, 5, 4, 3, 2, 1])
        self.assertEqual(search_ids({"userId": user_a["id"]}), [7, 4, 2, 1])
        self.assertEqual(search_ids({"userId": user_b["id"]}), [8, 6, 5, 3])
        self.assertEqual(search_ids({"userId": "u_nobody"}), [])
        self.assertEqual(
            search_ids({"query": "hello", "userId": user_b["id"]}),
            [m5["id"]],
        )
        self.assertEqual(
            search_ids({"query": "Alpha%One", "userId": user_b["id"]}), []
        )
        self.assertEqual(
            search_ids({"query": "Alpha%One", "userId": user_a["id"]}),
            [7, 4, 2, 1],
        )

        # Search results carry the complete ChatMessage fields.
        first = search({"query": "hello"})["messages"][1]
        self.assertEqual(set(first.keys()), message_fields)
        self.assertEqual(first["id"], m1["id"])
        self.assertEqual(first["senderName"], "Alpha%One")
        self.assertEqual(first["revision"], 1)
        self.assertIs(first["recalled"], False)
        self.assertIsNone(first["recalledAt"])
        self.assertIsNone(first["recalledBy"])

        # Default limit is 50; pagination by beforeId returns older rows.
        first_page = search({})
        self.assertEqual(
            [m["id"] for m in first_page["messages"]], [8, 7, 6, 5, 4, 3, 2, 1]
        )
        self.assertIs(first_page["hasMore"], False)
        page = search({"limit": 2})
        self.assertEqual([m["id"] for m in page["messages"]], [8, 7])
        self.assertIs(page["hasMore"], True)
        page = search({"limit": 2, "beforeId": 7})
        self.assertEqual([m["id"] for m in page["messages"]], [6, 5])
        self.assertIs(page["hasMore"], True)
        page = search({"limit": 2, "beforeId": 5})
        self.assertEqual([m["id"] for m in page["messages"]], [4, 3])
        self.assertIs(page["hasMore"], True)
        page = search({"limit": 2, "beforeId": 3})
        self.assertEqual([m["id"] for m in page["messages"]], [2, 1])
        self.assertIs(page["hasMore"], False)
        page = search({"limit": 2, "beforeId": 1})
        self.assertEqual(page["messages"], [])
        self.assertIs(page["hasMore"], False)
        for bad in (
            {"limit": 0},
            {"limit": 101},
            {"limit": -1},
            {"limit": "abc"},
            {"limit": "1.5"},
            {"beforeId": -1},
            {"beforeId": "abc"},
            {"beforeId": 9223372036854775808},
            {"query": "x" * 101},
            {"userId": "bad"},
            {"userId": "u_ok,bad"},
            {"userId": "u_ok "},
        ):
            with self.subTest(bad=bad):
                status, payload, headers, _ = self.request(
                    "GET",
                    "/monitor/api/messages?" + urlencode(bad),
                    headers=admin,
                )
                self.assertEqual(status, 400, bad)
                self.assertEqual(payload["ok"], False)
                self.assertEqual(headers["cache-control"], "no-store")

        # Self recall tombstone is idempotent and consumes revision 9.
        status, recalled, headers, _ = self.request(
            "POST",
            f"/api/v1/chat/messages/{m3['id']}/recall",
            None,
            auth_b,
        )
        self.assertEqual(status, 200)
        self.assertEqual(headers["cache-control"], "no-store")
        self.assertEqual(recalled["ok"], True)
        self_tomb = recalled["message"]
        self.assertEqual(self_tomb["id"], m3["id"])
        self.assertEqual(self_tomb["text"], "")
        self.assertIs(self_tomb["recalled"], True)
        self.assertIsInstance(self_tomb["recalledAt"], int)
        self.assertEqual(self_tomb["recalledBy"], "self")
        self.assertEqual(self_tomb["revision"], 9)
        self.assertEqual(self_tomb["senderName"], "Beta_User")
        status, repeated, _, _ = self.request(
            "POST",
            f"/api/v1/chat/messages/{m3['id']}/recall",
            {},
            auth_b,
        )
        self.assertEqual(status, 200)
        self.assertEqual(repeated["message"], self_tomb)
        with self.store.connection() as conn:
            self.assertEqual(
                conn.execute(
                    "SELECT revision FROM messages WHERE id = ?", (m3["id"],)
                ).fetchone()["revision"],
                9,
            )

        # Admin batch delete: only newly soft-deleted visible rows are counted.
        status, deleted, headers, _ = self.request(
            "POST",
            "/monitor/api/messages/delete",
            {"ids": [m7["id"], m8["id"], m2["id"], m3["id"], 999_999, m7["id"]]},
            admin,
        )
        self.assertEqual(status, 200)
        self.assertEqual(headers["cache-control"], "no-store")
        self.assertEqual(headers["x-content-type-options"], "nosniff")
        self.assertEqual(deleted, {"ok": True, "deleted": 3})

        # Revisions 10..12 propagate the three new tombstones to chat clients.
        status, sync, _, _ = self.request(
            "GET", "/api/v1/chat/messages?after=9&limit=100", headers=auth_a
        )
        self.assertEqual(status, 200)
        self.assertEqual(
            [m["id"] for m in sync["messages"]], [m7["id"], m8["id"], m2["id"]]
        )
        self.assertEqual(
            [m["revision"] for m in sync["messages"]], [10, 11, 12]
        )
        for tombstone, original in zip(sync["messages"], (m7, m8, m2)):
            with self.subTest(tombstone=tombstone["id"]):
                self.assertEqual(set(tombstone.keys()), message_fields)
                self.assertEqual(tombstone["senderName"], original["senderName"])
                self.assertEqual(tombstone["text"], "")
                self.assertIs(tombstone["recalled"], True)
                self.assertIsInstance(tombstone["recalledAt"], int)
                self.assertEqual(tombstone["recalledBy"], "admin")
        status, empty_sync, _, _ = self.request(
            "GET", "/api/v1/chat/messages?after=12&limit=100", headers=auth_a
        )
        self.assertEqual(status, 200)
        self.assertEqual(empty_sync["messages"], [])

        with self.store.connection() as conn:
            rows = {
                row["id"]: row
                for row in conn.execute(
                    "SELECT id, text, recalled_at, recalled_by, revision FROM messages"
                ).fetchall()
            }
            for original, revision in zip((m7, m8, m2), (10, 11, 12)):
                row = rows[original["id"]]
                self.assertEqual(row["text"], "")
                self.assertIsInstance(row["recalled_at"], int)
                self.assertEqual(row["recalled_by"], "admin")
                self.assertEqual(row["revision"], revision)
            # Already-recalled rows are untouched.
            self.assertEqual(rows[m3["id"]]["recalled_by"], "self")
            self.assertEqual(rows[m3["id"]]["revision"], 9)
            self.assertIsInstance(rows[m3["id"]]["recalled_at"], int)
            # The message text is cleared in storage, not only hidden in JSON.
            for original in (m2, m3, m7, m8):
                self.assertEqual(rows[original["id"]]["text"], "")

        # Recalled/deleted messages never appear in search or pagination.
        self.assertEqual(search_ids({"query": "admin-delete"}), [m6["id"]])
        self.assertEqual(search({"query": "Under"})["messages"], [])
        self.assertEqual(search({"query": "plain_under_score"})["messages"], [])
        self.assertEqual(search_ids({}), [m6["id"], m5["id"], m4["id"], m1["id"]])
        self.assertEqual(search_ids({"userId": user_a["id"]}), [m4["id"], m1["id"]])
        self.assertEqual(search_ids({"userId": user_b["id"]}), [m6["id"], m5["id"]])
        self.assertEqual(
            search_ids({"query": "Hello", "userId": user_b["id"]}), [m5["id"]]
        )
        for visible in search({})["messages"]:
            self.assertIs(visible["recalled"], False)
            self.assertIsNone(visible["recalledAt"])
            self.assertIsNone(visible["recalledBy"])

        # Invalid delete payloads are rejected atomically.
        for bad in (
            {},
            {"ids": []},
            {"ids": "1"},
            {"ids": None},
            {"ids": 1},
            {"ids": [0]},
            {"ids": [-1]},
            {"ids": [True]},
            {"ids": [False]},
            {"ids": ["1"]},
            {"ids": [1.0]},
            {"ids": [9223372036854775808]},
            {"ids": [1, "2"]},
            {"ids": [1, 0]},
            {"ids": list(range(1, 202))},
        ):
            with self.subTest(bad=bad):
                status, payload, headers, _ = self.request(
                    "POST", "/monitor/api/messages/delete", bad, admin
                )
                self.assertEqual(status, 400)
                self.assertIs(payload["ok"], False)
                self.assertEqual(headers["cache-control"], "no-store")
                self.assertEqual(
                    headers["x-content-type-options"], "nosniff"
                )
        status, error, _, _ = self.request(
            "POST",
            "/monitor/api/messages/delete",
            {"ids": [m1["id"]]},
            admin,
            content_type="text/plain",
        )
        self.assertEqual(status, 415)
        self.assertIs(error["ok"], False)
        with self.store.connection() as conn:
            self.assertEqual(
                conn.execute("SELECT COUNT(*) AS n FROM messages").fetchone()["n"], 8
            )
            visible_ids = [
                row["id"]
                for row in conn.execute(
                    "SELECT id FROM messages WHERE recalled_at IS NULL ORDER BY id"
                ).fetchall()
            ]
            self.assertEqual(visible_ids, [m1["id"], m4["id"], m5["id"], m6["id"]])
            meta = dict(conn.execute("SELECT key, value FROM meta").fetchall())
            self.assertEqual(meta, {"message_revision": 12, "reset_epoch": 0, "pinned_message_id": 0})

        # Valid no-ops: unknown, already deleted and at most 200 ids.
        for ids in (
            [999_999],
            [m2["id"]],
            [m3["id"]],
            [m2["id"], m7["id"], m8["id"]],
            list(range(1_000_000, 1_000_200)),
        ):
            with self.subTest(ids=ids[:3]):
                status, body, _, _ = self.request(
                    "POST", "/monitor/api/messages/delete", {"ids": ids}, admin
                )
                self.assertEqual(status, 200)
                self.assertEqual(body, {"ok": True, "deleted": 0})
        with self.store.connection() as conn:
            meta = dict(conn.execute("SELECT key, value FROM meta").fetchall())
            self.assertEqual(meta, {"message_revision": 12, "reset_epoch": 0, "pinned_message_id": 0})
            self.assertEqual(
                conn.execute(
                    "SELECT COUNT(*) AS n FROM messages WHERE recalled_at IS NULL"
                ).fetchone()["n"],
                4,
            )

    def test_snapshot_counts_visible_messages_and_exposes_moderation_fields(self):
        token_a, user_a = self.chat_login("monitor-snapshot-device-001", nickname="甲")
        token_b, user_b = self.chat_login("monitor-snapshot-device-002", nickname="乙")
        auth_a = {"Authorization": "Bearer " + token_a}
        auth_b = {"Authorization": "Bearer " + token_b}
        status, profile, _, _ = self.request(
            "PATCH", "/api/v1/chat/me", {"avatar": PNG_DATA_URL}, auth_a
        )
        self.assertEqual(status, 200)
        self.assertEqual(profile["user"]["avatarVersion"], 1)
        cookie = self.admin_cookie()
        admin = {"Cookie": cookie}
        m1 = self.send(token_a, "message-snapshot-001", "保留的最新消息一")
        m2 = self.send(token_b, "message-snapshot-002", "将被撤回")
        m3 = self.send(token_a, "message-snapshot-003", "将被管理员删除")
        m4 = self.send(token_b, "message-snapshot-004", "保留的最新消息二")

        status, muted, _, _ = self.request(
            "POST",
            f"/monitor/api/users/{user_b['id']}/mute",
            {"minutes": 30},
            admin,
        )
        self.assertEqual(status, 200)
        muted_until = muted["user"]["mutedUntil"]
        # Muted users can still recall their own messages.
        status, recalled, _, _ = self.request(
            "POST",
            f"/api/v1/chat/messages/{m2['id']}/recall",
            {},
            auth_b,
        )
        self.assertEqual(status, 200)
        self.assertEqual(recalled["message"]["revision"], 5)
        self.assertEqual(recalled["message"]["recalledBy"], "self")
        status, deleted, _, _ = self.request(
            "POST",
            "/monitor/api/messages/delete",
            {"ids": [m3["id"]]},
            admin,
        )
        self.assertEqual(status, 200)
        self.assertEqual(deleted["deleted"], 1)

        status, snapshot, headers, raw = self.request(
            "GET", "/monitor/api/snapshot", headers=admin
        )
        self.assertEqual(status, 200)
        self.assertEqual(headers["cache-control"], "no-store")
        self.assertEqual(snapshot["ok"], True)
        self.assertEqual(snapshot["version"], 2)
        self.assertNotIn("data:image/", raw)
        self.assertNotIn(self.password, raw)
        self.assertNotIn('"password"', raw.lower())

        stats = snapshot["stats"]
        # Only the two visible messages count, not the two tombstones.
        self.assertEqual(stats["totalMessages"], 2)
        self.assertEqual(stats["messagesLastMinute"], 2)
        self.assertEqual(stats["messagesLastFiveMinutes"], 2)
        self.assertEqual(stats["messagesLastHour"], 2)
        self.assertEqual(stats["latestMessageAt"], m4["sentAt"])
        self.assertGreater(stats["databaseBytes"], 0)
        self.assertEqual(
            sum(point["count"] for point in snapshot["activity"]["items"]), 2
        )
        self.assertEqual(
            [message["id"] for message in snapshot["recentMessages"]],
            [m4["id"], m1["id"]],
        )
        for message in snapshot["recentMessages"]:
            self.assertIs(message["recalled"], False)
            self.assertIsNone(message["recalledAt"])
        # recentMessages is a compatible field and excludes tombstones.
        self.assertEqual(m1["revision"], 1)
        self.assertEqual(m4["revision"], 4)

        users = snapshot["onlineUsers"]
        self.assertEqual({user["id"] for user in users}, {user_a["id"], user_b["id"]})
        for user in users:
            self.assertEqual(
                set(user.keys()),
                {"id", "nickname", "avatarVersion", "mutedUntil", "lastSeen"},
            )
        by_id = {user["id"]: user for user in users}
        self.assertEqual(by_id[user_a["id"]]["avatarVersion"], 1)
        self.assertEqual(by_id[user_a["id"]]["mutedUntil"], 0)
        self.assertEqual(by_id[user_a["id"]]["nickname"], "甲")
        self.assertEqual(by_id[user_b["id"]]["avatarVersion"], 0)
        self.assertEqual(by_id[user_b["id"]]["mutedUntil"], muted_until)
        self.assertEqual(by_id[user_b["id"]]["nickname"], "乙")

        # Clearing removes the remaining visible history and leaves stats empty.
        status, cleared, _, _ = self.request(
            "POST", "/monitor/api/messages/clear", {"confirm": "CLEAR_ALL"}, admin
        )
        self.assertEqual(status, 200)
        self.assertEqual(cleared, {"ok": True, "resetEpoch": 1, "deleted": 4})
        status, snapshot, _, _ = self.request(
            "GET", "/monitor/api/snapshot", headers=admin
        )
        self.assertEqual(status, 200)
        stats = snapshot["stats"]
        self.assertEqual(stats["totalMessages"], 0)
        self.assertEqual(stats["messagesLastMinute"], 0)
        self.assertEqual(stats["messagesLastFiveMinutes"], 0)
        self.assertEqual(stats["messagesLastHour"], 0)
        self.assertIsNone(stats["latestMessageAt"])
        self.assertEqual(
            sum(point["count"] for point in snapshot["activity"]["items"]), 0
        )
        self.assertEqual(snapshot["recentMessages"], [])
        self.assertEqual(snapshot["stats"]["totalUsers"], 2)
        self.assertEqual(
            {user["id"] for user in snapshot["onlineUsers"]},
            {user_a["id"], user_b["id"]},
        )

    def test_clear_all_confirmation_epoch_history_and_restart_persistence(self):
        token_a, user_a = self.chat_login("monitor-clear-device-001", nickname="清空甲")
        token_b, _user_b = self.chat_login("monitor-clear-device-002", nickname="清空乙")
        auth_a = {"Authorization": "Bearer " + token_a}
        auth_b = {"Authorization": "Bearer " + token_b}
        cookie = self.admin_cookie()
        admin = {"Cookie": cookie}
        m1 = self.send(token_a, "message-clear-001", "旧历史一")
        m2 = self.send(token_b, "message-clear-002", "旧历史二")
        m3 = self.send(token_a, "message-clear-003", "旧历史三")
        m4 = self.send(token_b, "message-clear-004", "旧历史四")
        # Self recall -> revision 5; two admin soft deletes -> revisions 6, 7.
        status, recalled, _, _ = self.request(
            "POST", f"/api/v1/chat/messages/{m1['id']}/recall", None, auth_a
        )
        self.assertEqual(status, 200)
        self.assertEqual(recalled["message"]["revision"], 5)
        status, deleted, _, _ = self.request(
            "POST",
            "/monitor/api/messages/delete",
            {"ids": [m2["id"], m3["id"]]},
            admin,
        )
        self.assertEqual(status, 200)
        self.assertEqual(deleted, {"ok": True, "deleted": 2})

        def database_state():
            with self.store.connection() as conn:
                meta = dict(conn.execute("SELECT key, value FROM meta").fetchall())
                count = conn.execute(
                    "SELECT COUNT(*) AS n FROM messages"
                ).fetchone()["n"]
            return meta, count

        self.assertEqual(
            database_state(),
            ({"message_revision": 7, "reset_epoch": 0, "pinned_message_id": 0}, 4),
        )

        for bad in (
            {},
            {"confirm": ""},
            {"confirm": "clear_all"},
            {"confirm": "Clear_All"},
            {"confirm": "CLEAR_ALL "},
            {"confirm": " CLEAR_ALL"},
            {"confirm": "CLEAR_ALL\n"},
            {"confirm": True},
            {"confirm": 1},
            {"confirm": ["CLEAR_ALL"]},
            {"confirm": {"value": "CLEAR_ALL"}},
            {"confirmation": "CLEAR_ALL"},
        ):
            with self.subTest(bad=bad):
                status, error, headers, _ = self.request(
                    "POST", "/monitor/api/messages/clear", bad, admin
                )
                self.assertEqual(status, 400)
                self.assertEqual(error["ok"], False)
                self.assertEqual(headers["cache-control"], "no-store")
                self.assertEqual(
                    headers["x-content-type-options"], "nosniff"
                )
        status, error, _, _ = self.request(
            "POST",
            "/monitor/api/messages/clear",
            {"confirm": "CLEAR_ALL"},
            admin,
            content_type="application/x-www-form-urlencoded",
        )
        self.assertEqual(status, 415)
        self.assertIs(error["ok"], False)
        # Invalid requests changed nothing.
        self.assertEqual(
            database_state(),
            ({"message_revision": 7, "reset_epoch": 0, "pinned_message_id": 0}, 4),
        )

        status, cleared, headers, _ = self.request(
            "POST", "/monitor/api/messages/clear", {"confirm": "CLEAR_ALL"}, admin
        )
        self.assertEqual(status, 200)
        self.assertEqual(headers["cache-control"], "no-store")
        self.assertEqual(
            headers["x-content-type-options"], "nosniff"
        )
        self.assertEqual(cleared, {"ok": True, "resetEpoch": 1, "deleted": 4})
        self.assertEqual(
            database_state(),
            ({"message_revision": 7, "reset_epoch": 1, "pinned_message_id": 0}, 0),
        )

        # Old history (including old tombstones) cannot be fetched again.
        for suffix in ("?after=0&limit=100", "", "?after=4&limit=100", "?after=7&limit=100"):
            with self.subTest(suffix=suffix):
                status, listing, _, _ = self.request(
                    "GET", "/api/v1/chat/messages" + suffix, headers=auth_a
                )
                self.assertEqual(status, 200)
                self.assertEqual(listing["messages"], [])
                self.assertEqual(listing["resetEpoch"], 1)
                self.assertEqual(listing["me"]["id"], user_a["id"])
                self.assertEqual(
                    set(listing["me"].keys()),
                    {
                        "id",
                        "nickname",
                        "avatar",
                        "avatarVersion",
                        "mutedUntil",
                    },
                )
                self.assertIn("online", listing)
                self.assertIn("serverTime", listing)

        # Revisions stay above every value used before the clear.
        new = self.send(token_a, "message-clear-005", "清空后的新消息")
        self.assertEqual(new["revision"], 8)
        self.assertNotEqual(new["revision"], new["id"])
        self.assertGreater(new["revision"], m4["revision"])
        status, listing, _, _ = self.request(
            "GET", "/api/v1/chat/messages?after=0&limit=100", headers=auth_a
        )
        self.assertEqual(status, 200)
        self.assertEqual([m["id"] for m in listing["messages"]], [new["id"]])
        self.assertEqual(listing["messages"][0]["revision"], 8)
        self.assertEqual(listing["resetEpoch"], 1)
        status, listing, _, _ = self.request(
            "GET", "/api/v1/chat/messages?after=7&limit=100", headers=auth_a
        )
        self.assertEqual([m["revision"] for m in listing["messages"]], [8])
        status, listing, _, _ = self.request(
            "GET", "/api/v1/chat/messages?after=8&limit=100", headers=auth_a
        )
        self.assertEqual(listing["messages"], [])

        # A fresh ChatStore over the same file sees the persisted epoch/high-water.
        reopened = ChatStore(self.db_path)
        with reopened.connection() as conn:
            self.assertEqual(
                dict(conn.execute("SELECT key, value FROM meta").fetchall()),
                {"message_revision": 8, "reset_epoch": 1, "pinned_message_id": 0},
            )

        second = self.send(token_b, "message-clear-006", "第二次清空前最后一条")
        self.assertEqual(second["revision"], 9)
        status, cleared, _, _ = self.request(
            "POST", "/monitor/api/messages/clear", {"confirm": "CLEAR_ALL"}, admin
        )
        self.assertEqual(status, 200)
        self.assertEqual(cleared, {"ok": True, "resetEpoch": 2, "deleted": 2})
        self.assertEqual(
            database_state(),
            ({"message_revision": 9, "reset_epoch": 2, "pinned_message_id": 0}, 0),
        )
        third = self.send(token_a, "message-clear-007", "第二次清空后的新消息")
        self.assertEqual(third["revision"], 10)
        status, listing, _, _ = self.request(
            "GET", "/api/v1/chat/messages?after=9&limit=100", headers=auth_b
        )
        self.assertEqual(status, 200)
        self.assertEqual(listing["resetEpoch"], 2)
        self.assertEqual([m["revision"] for m in listing["messages"]], [10])
        self.assertEqual(listing["messages"][0]["text"], "第二次清空后的新消息")


if __name__ == "__main__":
    unittest.main()
