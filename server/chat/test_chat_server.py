#!/usr/bin/env python3

import base64
import concurrent.futures
import http.client
import json
import secrets
import socket
import sqlite3
import ssl
import tempfile
import threading
import time
import unittest
from datetime import datetime, timedelta, timezone
from pathlib import Path

from chat_server import (
    ChatAccessError,
    ChatHTTPServer,
    ChatStore,
    LoginThrottle,
    ValidationError,
    hash_password,
    now_ms,
    token_digest,
)
from test_support import VALID_TICKET, FakeCasVerifier


PNG_BYTES = b"\x89PNG\r\n\x1a\n" + b"\x00" * 8
JPEG_BYTES = b"\xff\xd8\xff\xe0" + b"\x00" * 12
WEBP_BYTES = b"RIFF" + (12).to_bytes(4, "little") + b"WEBP" + b"\x00" * 8


def data_url(mime: str, raw: bytes) -> str:
    return f"data:image/{mime};base64," + base64.b64encode(raw).decode("ascii")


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
            ("127.0.0.1", 0), self.store, self.config, LoginThrottle(max_failures=3),
            cas_verifier=FakeCasVerifier(),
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

    def student_for(self, device: str) -> str:
        # Deterministic 4..32 alphanumeric student number for an existing test device.
        return "s" + token_digest(device)[:11]

    def login(self, device="device-0000000000000001", nickname=None, password=None):
        """Provision an approved student and enter; password= asks the legacy route."""
        if password is not None:
            return self.request(
                "POST",
                "/api/v1/auth/login",
                {"deviceId": device, "password": password, "nickname": nickname},
            )
        student_id = self.student_for(device)
        try:
            application, status, _ = self.store.apply_chat(student_id, device)
        except ValidationError as exc:
            return 400, {"ok": False, "error": str(exc)}, None
        if status == "pending":
            self.store.monitor_review_application(
                application["id"], "approve", "", "测试管理员"
            )
        status_code, entered, cache = self.request(
            "POST",
            "/api/v1/chat/access/enter",
            {"studentId": student_id, "deviceId": device, "casTicket": VALID_TICKET},
        )
        if nickname is not None and status_code == 200:
            patch_status, patched, patch_cache = self.request(
                "PATCH", "/api/v1/chat/me", {"nickname": nickname}, entered["token"]
            )
            if patch_status != 200:
                return patch_status, patched, patch_cache
            entered["user"] = patched["user"]
        return status_code, entered, cache

    def test_health(self):
        status, payload, cache = self.request("GET", "/api/v1/health")
        self.assertEqual(status, 200)
        self.assertTrue(payload["ok"])
        self.assertEqual(cache, "no-store")

    def test_login_chat_dedup_rename_and_logout(self):
        status, payload, _ = self.login(password="wrong-password")
        self.assertEqual(status, 410)
        self.assertEqual(payload["error"], "聊天已改为申请开通，请更新客户端")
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
        status, payload, _ = self.login(device="   ")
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

    def test_legacy_password_login_is_disabled(self):
        # Even the previously correct password is rejected with 410 and never
        # creates a session; failures no longer trigger password throttling.
        for _ in range(4):
            status, payload, _ = self.login(password="wrong-password")
            self.assertEqual(status, 410)
            self.assertEqual(payload["error"], "聊天已改为申请开通，请更新客户端")
            self.assertFalse(payload["ok"])
            self.assertNotIn("token", payload)
        status, payload, _ = self.login(password=self.password)
        self.assertEqual(status, 410)
        self.assertEqual(payload["error"], "聊天已改为申请开通，请更新客户端")
        self.assertNotIn("token", payload)
        with self.store.connection() as conn:
            self.assertEqual(conn.execute("SELECT COUNT(*) FROM sessions").fetchone()[0], 0)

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

    def test_profile_avatar_validation_versioning_and_clearing(self):
        status, login, _ = self.login(nickname="青柠")
        self.assertEqual(status, 200)
        token = login["token"]
        user = login["user"]
        self.assertEqual(user["nickname"], "青柠")
        self.assertEqual(user["avatar"], "")
        self.assertEqual(user["avatarVersion"], 0)
        self.assertEqual(user["mutedUntil"], 0)
        self.assertEqual(
            set(user), {"id", "nickname", "avatar", "avatarVersion", "mutedUntil"}
        )

        status, payload, _ = self.request("PATCH", "/api/v1/chat/me", {}, token)
        self.assertEqual(status, 400)

        png_url = data_url("png", PNG_BYTES)
        # A bad nickname must not let the valid avatar in the same request through.
        status, _, _ = self.request(
            "PATCH", "/api/v1/chat/me", {"nickname": "  ", "avatar": png_url}, token
        )
        self.assertEqual(status, 400)

        too_large = PNG_BYTES + b"\x00" * (32_768 - len(PNG_BYTES) + 1)
        invalid_avatars = [
            "data:image/gif;base64," + base64.b64encode(b"GIF89a").decode("ascii"),
            data_url("jpeg", PNG_BYTES),
            data_url("png", JPEG_BYTES),
            data_url("webp", PNG_BYTES),
            data_url("png", b"not a png"),
            data_url("png", b""),
            data_url("png", too_large),
            "data:image/jpg;base64," + base64.b64encode(JPEG_BYTES).decode("ascii"),
            "data:image/png;base64,!!!!",
            "data:image/png;base64,unpadded",
            png_url + " ",
            "https://example.invalid/avatar.png",
            123,
            None,
            ["data:image/png;base64,AAAA"],
        ]
        for avatar in invalid_avatars:
            with self.subTest(avatar=str(avatar)[:40]):
                status, payload, _ = self.request(
                    "PATCH", "/api/v1/chat/me", {"avatar": avatar}, token
                )
                self.assertEqual(status, 400)
                self.assertFalse(payload["ok"])

        status, listing, _ = self.request("GET", "/api/v1/chat/messages", token=token)
        self.assertEqual(status, 200)
        self.assertEqual(listing["me"]["nickname"], "青柠")
        self.assertEqual(listing["me"]["avatar"], "")
        self.assertEqual(listing["me"]["avatarVersion"], 0)

        for index, (mime, raw) in enumerate(
            (("jpeg", JPEG_BYTES), ("png", PNG_BYTES), ("webp", WEBP_BYTES)), 1
        ):
            url = data_url(mime, raw)
            status, payload, _ = self.request(
                "PATCH", "/api/v1/chat/me", {"avatar": url}, token
            )
            self.assertEqual(status, 200)
            self.assertEqual(payload["user"]["avatar"], url)
            self.assertEqual(payload["user"]["avatarVersion"], index)
            self.assertEqual(payload["user"]["nickname"], "青柠")

        # The exact 32 KiB boundary is accepted.
        max_url = data_url("png", PNG_BYTES + b"\x00" * (32_768 - len(PNG_BYTES)))
        status, payload, _ = self.request(
            "PATCH", "/api/v1/chat/me", {"avatar": max_url}, token
        )
        self.assertEqual(status, 200)
        self.assertEqual(payload["user"]["avatarVersion"], 4)

        # Nickname-only edits keep the avatar and version.
        status, payload, _ = self.request(
            "PATCH", "/api/v1/chat/me", {"nickname": "海盐"}, token
        )
        self.assertEqual(status, 200)
        self.assertEqual(payload["user"]["nickname"], "海盐")
        self.assertEqual(payload["user"]["avatar"], max_url)
        self.assertEqual(payload["user"]["avatarVersion"], 4)

        # Combined edit increments the version once.
        combined_url = data_url("jpeg", JPEG_BYTES)
        status, payload, _ = self.request(
            "PATCH", "/api/v1/chat/me",
            {"nickname": "松果", "avatar": combined_url}, token,
        )
        self.assertEqual(status, 200)
        self.assertEqual(payload["user"]["nickname"], "松果")
        self.assertEqual(payload["user"]["avatar"], combined_url)
        self.assertEqual(payload["user"]["avatarVersion"], 5)

        # Clearing also bumps the version, and a second clear bumps it again.
        for expected_version in (6, 7):
            status, payload, _ = self.request(
                "PATCH", "/api/v1/chat/me", {"avatar": ""}, token
            )
            self.assertEqual(status, 200)
            self.assertEqual(payload["user"]["avatar"], "")
            self.assertEqual(payload["user"]["avatarVersion"], expected_version)
            self.assertEqual(payload["user"]["nickname"], "松果")

        status, login_again, _ = self.login(nickname=None)
        self.assertEqual(status, 200)
        self.assertEqual(login_again["user"]["nickname"], "松果")
        self.assertEqual(login_again["user"]["avatar"], "")
        self.assertEqual(login_again["user"]["avatarVersion"], 7)
        self.assertEqual(login_again["user"]["mutedUntil"], 0)
        status, listing, _ = self.request("GET", "/api/v1/chat/messages", token=token)
        self.assertEqual(listing["me"], login_again["user"])

    def test_batch_user_lookup_deduplicates_validates_and_touches_last_seen(self):
        status, login_a, _ = self.login(nickname="青柠")
        self.assertEqual(status, 200)
        status, login_b, _ = self.login(device="device-0000000000000002", nickname="松果")
        self.assertEqual(status, 200)
        token_a, user_a = login_a["token"], login_a["user"]
        user_b = login_b["user"]

        avatar_url = data_url("webp", WEBP_BYTES)
        status, patched, _ = self.request(
            "PATCH", "/api/v1/chat/me", {"avatar": avatar_url}, login_b["token"]
        )
        self.assertEqual(status, 200)
        self.assertEqual(patched["user"]["avatarVersion"], 1)
        muted = self.store.monitor_mute_user(user_b["id"], 5)

        with self.store.connection() as conn:
            conn.execute(
                "UPDATE users SET last_seen = 1 WHERE id IN (?, ?)",
                (user_a["id"], user_b["id"]),
            )
        status, payload, _ = self.request(
            "GET",
            f"/api/v1/chat/users?ids={user_a['id']},{user_b['id']},{user_a['id']},u_nobody",
            token=token_a,
        )
        self.assertEqual(status, 200)
        self.assertTrue(payload["ok"])
        self.assertEqual(
            [entry["id"] for entry in payload["users"]], [user_a["id"], user_b["id"]]
        )
        self.assertEqual(payload["users"][0]["avatar"], "")
        self.assertEqual(payload["users"][1]["avatar"], avatar_url)
        self.assertEqual(payload["users"][1]["avatarVersion"], 1)
        self.assertEqual(payload["users"][1]["mutedUntil"], muted["mutedUntil"])
        with self.store.connection() as conn:
            last_seen_a = conn.execute(
                "SELECT last_seen FROM users WHERE id = ?", (user_a["id"],)
            ).fetchone()["last_seen"]
        self.assertGreater(last_seen_a, 1)

        # The upper bound is 100 ids and 100 nonexistent-but-valid ids is allowed.
        hundred = ",".join(f"u_{index}" for index in range(100))
        status, payload, _ = self.request(
            "GET", "/api/v1/chat/users?ids=" + hundred, token=token_a
        )
        self.assertEqual(status, 200)
        self.assertEqual(payload["users"], [])
        too_many = ",".join(f"u_{index}" for index in range(101))
        for path in (
            "/api/v1/chat/users",
            "/api/v1/chat/users?ids=",
            "/api/v1/chat/users?ids=bad",
            "/api/v1/chat/users?ids=u_ok,",
            "/api/v1/chat/users?ids=u_ok,bad",
            "/api/v1/chat/users?ids=u_ok,%E4%B8%AD%E6%96%87",
            "/api/v1/chat/users?ids=" + too_many,
        ):
            with self.subTest(path=path[:80]):
                status, payload, _ = self.request("GET", path, token=token_a)
                self.assertEqual(status, 400)
                self.assertFalse(payload["ok"])

        for token in (None, "not-a-real-token"):
            status, payload, _ = self.request(
                "GET", f"/api/v1/chat/users?ids={user_a['id']}", token=token
            )
            self.assertEqual(status, 401)
            self.assertFalse(payload["ok"])

    def test_muted_user_cannot_send_until_unmuted_or_expired(self):
        status, login, _ = self.login(nickname="青柠")
        self.assertEqual(status, 200)
        token, user = login["token"], login["user"]

        muted = self.store.monitor_mute_user(user["id"], 15)
        status, payload, _ = self.request(
            "POST", "/api/v1/chat/messages",
            {"text": "不应入库", "clientId": "message-muted-001"}, token,
        )
        self.assertEqual(status, 403)
        self.assertFalse(payload["ok"])
        self.assertEqual(payload["mutedUntil"], muted["mutedUntil"])
        self.assertNotIn("message", payload)
        expected_time = datetime.fromtimestamp(
            muted["mutedUntil"] / 1000.0, tz=timezone(timedelta(hours=8))
        ).strftime("%Y-%m-%d %H:%M")
        self.assertEqual(payload["error"], "你已被禁言，解除时间：" + expected_time)
        self.assertRegex(expected_time, r"^\d{4}-\d{2}-\d{2} \d{2}:\d{2}$")

        status, listing, _ = self.request("GET", "/api/v1/chat/messages", token=token)
        self.assertEqual(status, 200)
        self.assertEqual(listing["messages"], [])
        self.assertEqual(listing["me"]["mutedUntil"], muted["mutedUntil"])
        with self.store.connection() as conn:
            self.assertEqual(conn.execute("SELECT COUNT(*) FROM messages").fetchone()[0], 0)

        # Logging in again returns the persisted mute fields.
        status, relogin, _ = self.login(nickname=None)
        self.assertEqual(status, 200)
        self.assertEqual(relogin["user"]["mutedUntil"], muted["mutedUntil"])
        self.assertEqual(relogin["user"]["avatarVersion"], 0)
        self.assertEqual(relogin["user"]["avatar"], "")

        # An elapsed mute no longer blocks sending.
        with self.store.connection() as conn:
            conn.execute(
                "UPDATE users SET muted_until = ? WHERE id = ?",
                (int(time.time() * 1000) - 1, user["id"]),
            )
        status, sent, _ = self.request(
            "POST", "/api/v1/chat/messages",
            {"text": "过期后可以发送", "clientId": "message-muted-002"}, token,
        )
        self.assertEqual(status, 200)
        self.assertEqual(sent["message"]["text"], "过期后可以发送")
        self.assertEqual(sent["message"]["revision"], 1)

        self.store.monitor_mute_user(user["id"], 30)
        unmuted = self.store.monitor_unmute_user(user["id"])
        self.assertEqual(unmuted["mutedUntil"], 0)
        status, sent_again, _ = self.request(
            "POST", "/api/v1/chat/messages",
            {"text": "解禁后发送", "clientId": "message-muted-003"}, token,
        )
        self.assertEqual(status, 200)
        self.assertEqual(sent_again["message"]["revision"], 2)

    def test_recall_permissions_idempotency_tombstone_and_cursor(self):
        _, login_a, _ = self.login(nickname="青柠")
        _, login_b, _ = self.login(device="device-0000000000000002", nickname="松果")
        token_a, token_b = login_a["token"], login_b["token"]
        first = self.request(
            "POST", "/api/v1/chat/messages",
            {"text": "第一条", "clientId": "message-recall-001"}, token_a,
        )[1]["message"]
        self.request(
            "POST", "/api/v1/chat/messages",
            {"text": "第二条", "clientId": "message-recall-002"}, token_a,
        )
        third = self.request(
            "POST", "/api/v1/chat/messages",
            {"text": "别人的消息", "clientId": "message-recall-003"}, token_b,
        )[1]["message"]
        self.assertEqual(first["revision"], 1)
        self.assertEqual(third["revision"], 3)
        self.assertEqual(
            set(first),
            {
                "id", "senderId", "senderName", "text", "sentAt",
                "revision", "recalled", "recalledAt", "recalledBy",
                "replyTo", "editedAt", "reactions",
                "msgType", "mediaId", "mediaMime", "mediaWidth", "mediaHeight",
            },
        )
        self.assertFalse(first["recalled"])
        self.assertIsNone(first["recalledAt"])
        self.assertIsNone(first["recalledBy"])
        self.assertEqual(first["senderName"], "青柠")

        status, listing, _ = self.request("GET", "/api/v1/chat/messages", token=token_a)
        self.assertEqual(status, 200)
        self.assertEqual(listing["me"], login_a["user"])
        self.assertEqual(listing["resetEpoch"], 0)
        self.assertIsInstance(listing["serverTime"], int)
        self.assertEqual(listing["online"], 2)

        recall_path = f"/api/v1/chat/messages/{first['id']}/recall"
        status, payload, _ = self.request("POST", recall_path, token=token_b)
        self.assertEqual(status, 403)
        self.assertFalse(payload["ok"])
        status, payload, _ = self.request(
            "POST", f"/api/v1/chat/messages/{third['id']}/recall", {}, token_a
        )
        self.assertEqual(status, 403)
        status, payload, _ = self.request(
            "POST", "/api/v1/chat/messages/999999/recall", {}, token_a
        )
        self.assertEqual(status, 404)
        status, _, _ = self.request("POST", recall_path)
        self.assertEqual(status, 401)
        for bad_path in (
            "/api/v1/chat/messages/abc/recall",
            "/api/v1/chat/messages/0/recall",
            "/api/v1/chat/messages/-1/recall",
            "/api/v1/chat/messages/9223372036854775808/recall",
            f"/api/v1/chat/messages/{first['id']}/recall/extra",
            f"/api/v1/chat/messages/{first['id']}%2F..%2Frecall",
        ):
            with self.subTest(path=bad_path):
                status, payload, _ = self.request("POST", bad_path, {}, token_a)
                self.assertEqual(status, 404)

        with self.store.connection() as conn:
            untouched = conn.execute(
                "SELECT text, recalled_at, recalled_by, revision FROM messages WHERE id = ?",
                (first["id"],),
            ).fetchone()
        self.assertEqual(tuple(untouched), ("第一条", None, None, 1))

        before = now_ms()
        status, payload, cache = self.request("POST", recall_path, token=token_a)
        after = now_ms()
        self.assertEqual(status, 200)
        self.assertEqual(cache, "no-store")
        self.assertTrue(payload["ok"])
        tombstone = payload["message"]
        self.assertEqual(tombstone["id"], first["id"])
        self.assertEqual(tombstone["senderId"], first["senderId"])
        self.assertEqual(tombstone["senderName"], "青柠")
        self.assertEqual(tombstone["text"], "")
        self.assertTrue(tombstone["recalled"])
        self.assertIsInstance(tombstone["recalledAt"], int)
        self.assertGreaterEqual(tombstone["recalledAt"], before)
        self.assertLessEqual(tombstone["recalledAt"], after)
        self.assertEqual(tombstone["recalledBy"], "self")
        self.assertEqual(tombstone["revision"], 4)
        self.assertNotEqual(tombstone["revision"], tombstone["id"])

        with self.store.connection() as conn:
            stored = conn.execute(
                "SELECT text, recalled_at, recalled_by, revision FROM messages WHERE id = ?",
                (first["id"],),
            ).fetchone()
            meta_revision = conn.execute(
                "SELECT value FROM meta WHERE key = 'message_revision'"
            ).fetchone()["value"]
        self.assertEqual(tuple(stored), ("", tombstone["recalledAt"], "self", 4))
        self.assertEqual(meta_revision, 4)

        # Both an empty body and an empty JSON object are accepted, and repeat
        # recalls return the same tombstone without consuming another revision.
        for body in (None, {}):
            status, repeated, _ = self.request("POST", recall_path, body, token=token_a)
            self.assertEqual(status, 200)
            self.assertEqual(repeated["message"], tombstone)
        with self.store.connection() as conn:
            self.assertEqual(
                conn.execute(
                    "SELECT value FROM meta WHERE key = 'message_revision'"
                ).fetchone()["value"],
                4,
            )

        # Another user polling from the old high-water mark receives the tombstone
        # even though the message id is older than that mark.
        status, incremental, _ = self.request(
            "GET", "/api/v1/chat/messages?after=3&limit=100", token=token_b
        )
        self.assertEqual(status, 200)
        self.assertEqual(incremental["messages"], [tombstone])
        self.assertEqual(incremental["me"]["id"], login_b["user"]["id"])
        self.assertEqual(incremental["resetEpoch"], 0)
        status, initial, _ = self.request(
            "GET", "/api/v1/chat/messages?limit=100", token=token_b
        )
        self.assertEqual([m["id"] for m in initial["messages"]], [first["id"], 2, third["id"]])
        self.assertEqual(initial["messages"][0], tombstone)

        # The next send allocates revision 5 (not id 4) and is visible after cursor 4.
        status, newest, _ = self.request(
            "POST", "/api/v1/chat/messages",
            {"text": "撤回之后的新消息", "clientId": "message-recall-004"}, token_a,
        )
        self.assertEqual(status, 200)
        self.assertEqual(newest["message"]["revision"], 5)
        self.assertEqual(newest["message"]["id"], 4)
        status, incremental, _ = self.request(
            "GET", "/api/v1/chat/messages?after=4&limit=100", token=token_b
        )
        self.assertEqual([m["id"] for m in incremental["messages"]], [4])
        self.assertEqual(incremental["messages"][0]["text"], "撤回之后的新消息")
        status, incremental, _ = self.request(
            "GET", "/api/v1/chat/messages?after=3&limit=100", token=token_b
        )
        self.assertEqual(
            [m["revision"] for m in incremental["messages"]], [4, 5]
        )

    def test_concurrent_sends_have_unique_revisions_and_idempotent_client_ids(self):
        status, login, _ = self.login(nickname="青柠")
        self.assertEqual(status, 200)
        token = login["token"]
        total = 24

        def send(index: int):
            return self.request(
                "POST", "/api/v1/chat/messages",
                {"text": f"并发消息 {index}", "clientId": f"message-concurrent-{index:03d}"},
                token,
            )

        with concurrent.futures.ThreadPoolExecutor(max_workers=8) as pool:
            results = list(pool.map(send, range(total)))
        messages = []
        for status_code, payload, _ in results:
            self.assertEqual(status_code, 200)
            self.assertTrue(payload["ok"])
            messages.append(payload["message"])
        ids = [message["id"] for message in messages]
        revisions = [message["revision"] for message in messages]
        self.assertEqual(len(set(ids)), total)
        self.assertEqual(len(set(revisions)), total)
        self.assertEqual(sorted(revisions), list(range(1, total + 1)))

        status, listing, _ = self.request(
            "GET", "/api/v1/chat/messages?after=0&limit=100", token=token
        )
        self.assertEqual(status, 200)
        self.assertEqual(
            [message["revision"] for message in listing["messages"]],
            list(range(1, total + 1)),
        )
        self.assertEqual(
            sorted(message["id"] for message in listing["messages"]), sorted(ids)
        )

        def send_duplicate(_index: int):
            return self.request(
                "POST", "/api/v1/chat/messages",
                {"text": "同一事件只应保存一次", "clientId": "message-shared-event-001"},
                token,
            )

        with concurrent.futures.ThreadPoolExecutor(max_workers=8) as pool:
            duplicate_results = list(pool.map(send_duplicate, range(8)))
        duplicate_messages = []
        for status_code, payload, _ in duplicate_results:
            self.assertEqual(status_code, 200)
            duplicate_messages.append(payload["message"])
        self.assertEqual(len({message["id"] for message in duplicate_messages}), 1)
        self.assertEqual(len({message["revision"] for message in duplicate_messages}), 1)
        self.assertEqual(
            {message["text"] for message in duplicate_messages},
            {"同一事件只应保存一次"},
        )
        self.assertEqual(duplicate_messages[0]["revision"], total + 1)

        with self.store.connection() as conn:
            row_count = conn.execute("SELECT COUNT(*) FROM messages").fetchone()[0]
            shared_count = conn.execute(
                "SELECT COUNT(*) FROM messages WHERE client_id = ?",
                ("message-shared-event-001",),
            ).fetchone()[0]
            high_water = conn.execute(
                "SELECT value FROM meta WHERE key = 'message_revision'"
            ).fetchone()["value"]
        self.assertEqual(row_count, total + 1)
        self.assertEqual(shared_count, 1)
        self.assertEqual(high_water, total + 1)

        status, repeated, _ = send_duplicate(0)
        self.assertEqual(status, 200)
        self.assertEqual(repeated["message"], duplicate_messages[0])
        status, tail, _ = self.request(
            "GET", f"/api/v1/chat/messages?after={total}&limit=100", token=token
        )
        self.assertEqual([message["id"] for message in tail["messages"]], [duplicate_messages[0]["id"]])

    def test_legacy_database_migrates_without_data_loss_and_clear_keeps_high_water(self):
        legacy_path = Path(self.temp_dir.name) / "legacy.db"
        legacy = sqlite3.connect(legacy_path)
        try:
            legacy.executescript(
                """
                CREATE TABLE users (
                    id TEXT PRIMARY KEY,
                    nickname TEXT NOT NULL,
                    created_at INTEGER NOT NULL,
                    last_seen INTEGER NOT NULL
                );
                CREATE TABLE messages (
                    id INTEGER PRIMARY KEY AUTOINCREMENT,
                    sender_id TEXT NOT NULL REFERENCES users(id) ON DELETE CASCADE,
                    client_id TEXT NOT NULL,
                    text TEXT NOT NULL,
                    sent_at INTEGER NOT NULL,
                    UNIQUE(sender_id, client_id)
                );
                """
            )
            devices = {
                "auto": "legacy-device-auto-0001",
                "explicit": "legacy-device-explicit-0002",
                "near": "legacy-device-near-0003",
                "custom": "legacy-device-custom-0004",
                "suffix": "legacy-device-suffix-0005",
            }
            legacy_nicks = {
                "auto": "吉职同学4821",
                "explicit": "吉职同学9999",
                "near": "吉职同学123",
                "custom": "青柠",
                "suffix": "吉职同学0000自定义",
            }
            ids = {key: ChatStore._user_id(device) for key, device in devices.items()}
            legacy.executemany(
                "INSERT INTO users(id, nickname, created_at, last_seen) VALUES(?,?,?,?)",
                [
                    (ids[key], legacy_nicks[key], 1_700_000_000_000 + index, 1_700_000_100_000 + index)
                    for index, key in enumerate(devices)
                ],
            )
            legacy.executemany(
                "INSERT INTO messages(id, sender_id, client_id, text, sent_at) VALUES(?,?,?,?,?)",
                [
                    (7, ids["auto"], "legacy-message-0007", "旧消息七", 1_000),
                    (15, ids["custom"], "legacy-message-0015", "旧消息十五", 2_000),
                ],
            )
            legacy.commit()
        finally:
            legacy.close()

        store = ChatStore(legacy_path)
        with store.connection() as conn:
            user_columns = {
                row["name"] for row in conn.execute("PRAGMA table_info(users)").fetchall()
            }
            message_columns = {
                row["name"] for row in conn.execute("PRAGMA table_info(messages)").fetchall()
            }
            legacy_user = conn.execute(
                "SELECT * FROM users WHERE id = ?", (ids["auto"],)
            ).fetchone()
            legacy_message_rows = conn.execute(
                "SELECT id, text, revision, recalled_at, recalled_by FROM messages ORDER BY id"
            ).fetchall()
            meta = {
                row["key"]: row["value"]
                for row in conn.execute("SELECT key, value FROM meta").fetchall()
            }
        self.assertEqual(
            user_columns,
            {"id", "nickname", "created_at", "last_seen", "avatar", "avatar_version", "muted_until", "student_id"},
        )
        self.assertEqual(
            message_columns,
            {
                "id", "sender_id", "client_id", "text", "sent_at", "recalled_at",
                "recalled_by", "revision", "reply_to_id", "reply_preview_sender",
                "reply_preview_text", "edited_at",
                "msg_type", "media_id", "media_mime", "media_width", "media_height",
            },
        )
        self.assertEqual(legacy_user["nickname"], "吉职同学4821")
        self.assertEqual(legacy_user["created_at"], 1_700_000_000_000)
        self.assertEqual(legacy_user["last_seen"], 1_700_000_100_000)
        self.assertEqual(legacy_user["avatar"], "")
        self.assertEqual(legacy_user["avatar_version"], 0)
        self.assertEqual(legacy_user["muted_until"], 0)
        self.assertIsNone(legacy_user["student_id"])
        self.assertEqual(
            [tuple(row) for row in legacy_message_rows],
            [(7, "旧消息七", 7, None, None), (15, "旧消息十五", 15, None, None)],
        )
        self.assertEqual(meta, {"message_revision": 15, "reset_epoch": 0, "pinned_message_id": 0})

        old_messages = store.list_messages(None, 100)
        self.assertEqual([message["text"] for message in old_messages], ["旧消息七", "旧消息十五"])
        self.assertEqual([message["revision"] for message in old_messages], [7, 15])
        self.assertTrue(all(not message["recalled"] for message in old_messages))
        self.assertTrue(all(message["recalledAt"] is None and message["recalledBy"] is None for message in old_messages))

        # Re-opening must be idempotent and must not lower the persisted revision.
        ChatStore(legacy_path)
        with store.connection() as conn:
            meta_after_reopen = {
                row["key"]: row["value"]
                for row in conn.execute("SELECT key, value FROM meta").fetchall()
            }
        self.assertEqual(meta_after_reopen, {"message_revision": 15, "reset_epoch": 0, "pinned_message_id": 0})

        # Legacy device-only users receive no inherited authority: they have no
        # approved student application and cannot enter without applying.
        with self.assertRaises(ChatAccessError) as missing:
            store.login("20269999", devices["auto"])
        self.assertEqual(missing.exception.code, "none")
        for key, device in devices.items():
            with store.connection() as conn:
                old_sessions = conn.execute(
                    "SELECT COUNT(*) FROM sessions WHERE user_id = ?", (ids[key],)
                ).fetchone()[0]
            self.assertEqual(old_sessions, 0)

        # A newly approved student gets a deterministic user, a masked default
        # nickname, and can read the retained legacy history.
        student_id = "20260001"
        new_device = "new-approved-device-0001"
        application, status, _ = store.apply_chat(student_id, new_device)
        self.assertEqual(status, "pending")
        store.monitor_review_application(application["id"], "approve", "", "测试管理员")
        _, _, new_user = store.login(student_id, new_device, ttl_ms=60_000)
        self.assertEqual(new_user["id"], ChatStore._student_user_id(student_id))
        self.assertEqual(new_user["nickname"], "同学0001")
        self.assertEqual(new_user["avatar"], "")
        self.assertEqual(new_user["avatarVersion"], 0)
        self.assertEqual(new_user["mutedUntil"], 0)
        self.assertNotIn(student_id, json.dumps(new_user, ensure_ascii=False))
        retained = store.list_messages(None, 100)
        self.assertEqual([message["text"] for message in retained], ["旧消息七", "旧消息十五"])

        # Clearing migrated history removes every old row, increments the reset
        # epoch, and leaves the revision high-water mark at 15.
        reset_epoch, deleted = store.monitor_clear_messages()
        self.assertEqual((reset_epoch, deleted), (1, 2))
        with store.connection() as conn:
            self.assertEqual(conn.execute("SELECT COUNT(*) FROM messages").fetchone()[0], 0)
            meta_after_clear = {
                row["key"]: row["value"]
                for row in conn.execute("SELECT key, value FROM meta").fetchall()
            }
        self.assertEqual(meta_after_clear, {"message_revision": 15, "reset_epoch": 1, "pinned_message_id": 0})
        new_message = store.send_message(new_user["id"], "legacy-message-0016", "清空后的第一条")
        self.assertEqual(new_message["revision"], 16)
        self.assertGreater(new_message["id"], 15)
        visible, epoch = store.list_messages_with_epoch(0, 100)
        self.assertEqual(epoch, 1)
        self.assertEqual([message["id"] for message in visible], [new_message["id"]])
        ChatStore(legacy_path)
        with store.connection() as conn:
            meta_final = {
                row["key"]: row["value"]
                for row in conn.execute("SELECT key, value FROM meta").fetchall()
            }
        self.assertEqual(meta_final, {"message_revision": 16, "reset_epoch": 1, "pinned_message_id": 0})

    def test_telegram_reply_edit_reactions_and_pin(self):
        _, login_a, _ = self.login(nickname="青柠")
        _, login_b, _ = self.login(device="device-0000000000000002", nickname="松果")
        token_a, token_b = login_a["token"], login_b["token"]

        # 1. Send original message
        status, sent_a, _ = self.request(
            "POST", "/api/v1/chat/messages",
            {"text": "晚上一起去图书馆吗？", "clientId": "tg-msg-00000001"}, token_a,
        )
        self.assertEqual(status, 200)
        msg_a = sent_a["message"]
        self.assertIsNone(msg_a["replyTo"])
        self.assertIsNone(msg_a["editedAt"])
        self.assertEqual(msg_a["reactions"], [])

        # 2. Reply to message A
        status, sent_b, _ = self.request(
            "POST", "/api/v1/chat/messages",
            {"text": "好呀，七点见！", "clientId": "tg-msg-00000002", "replyToId": msg_a["id"]},
            token_b,
        )
        self.assertEqual(status, 200)
        msg_b = sent_b["message"]
        self.assertEqual(
            msg_b["replyTo"],
            {"id": msg_a["id"], "senderName": "青柠", "text": "晚上一起去图书馆吗？"},
        )

        # 3. Edit own message (other user gets 403)
        status, _, _ = self.request(
            "POST", f"/api/v1/chat/messages/{msg_a['id']}/edit",
            {"text": "越权修改"}, token_b,
        )
        self.assertEqual(status, 403)
        status, edited_res, _ = self.request(
            "POST", f"/api/v1/chat/messages/{msg_a['id']}/edit",
            {"text": "晚上七点去图书馆自习吗？"}, token_a,
        )
        self.assertEqual(status, 200)
        edited = edited_res["message"]
        self.assertEqual(edited["text"], "晚上七点去图书馆自习吗？")
        self.assertIsNotNone(edited["editedAt"])
        self.assertGreater(edited["revision"], msg_b["revision"])

        # 4. Toggle reactions from both users and verify per-viewer `me` flag
        status, r1, _ = self.request(
            "POST", f"/api/v1/chat/messages/{msg_a['id']}/reactions",
            {"emoji": "👍"}, token_a,
        )
        self.assertEqual(status, 200)
        self.assertEqual(r1["message"]["reactions"], [{"emoji": "👍", "count": 1, "me": True}])

        status, r2, _ = self.request(
            "POST", f"/api/v1/chat/messages/{msg_a['id']}/reactions",
            {"emoji": "👍"}, token_b,
        )
        self.assertEqual(status, 200)
        self.assertEqual(r2["message"]["reactions"], [{"emoji": "👍", "count": 2, "me": True}])

        # Invalid emoji rejected
        status, _, _ = self.request(
            "POST", f"/api/v1/chat/messages/{msg_a['id']}/reactions",
            {"emoji": "😈"}, token_a,
        )
        self.assertEqual(status, 400)

        # Toggle off for user A -> user A sees me=False, count=1; user B sees me=True, count=1
        status, r3, _ = self.request(
            "POST", f"/api/v1/chat/messages/{msg_a['id']}/reactions",
            {"emoji": "👍"}, token_a,
        )
        self.assertEqual(status, 200)
        self.assertEqual(r3["message"]["reactions"], [{"emoji": "👍", "count": 1, "me": False}])

        status, page_b, _ = self.request("GET", "/api/v1/chat/messages", token=token_b)
        self.assertEqual(status, 200)
        fetched_a_for_b = next(m for m in page_b["messages"] if m["id"] == msg_a["id"])
        self.assertEqual(fetched_a_for_b["reactions"], [{"emoji": "👍", "count": 1, "me": True}])

        # 5. Admin pin & recall clears pin + reactions
        pinned = self.store.monitor_pin_message(msg_a["id"])
        self.assertEqual(pinned["id"], msg_a["id"])
        status, page_pinned, _ = self.request("GET", "/api/v1/chat/messages", token=token_a)
        self.assertEqual(page_pinned["pinnedMessage"]["id"], msg_a["id"])

        status, recalled, _ = self.request(
            "POST", f"/api/v1/chat/messages/{msg_a['id']}/recall", {}, token_a
        )
        self.assertEqual(status, 200)
        self.assertTrue(recalled["message"]["recalled"])
        self.assertEqual(recalled["message"]["reactions"], [])
        status, page_after_recall, _ = self.request("GET", "/api/v1/chat/messages", token=token_a)
        self.assertIsNone(page_after_recall["pinnedMessage"])

    def test_media_upload_download_and_sticker_messages(self):
        _, login_a, _ = self.login(nickname="青柠")
        token_a = login_a["token"]
        fake_gif = b"GIF89a\x01\x00\x01\x00\x80\x00\x00\x00\x00\x00\xff\xff\xff!\xf9\x04\x01\x00\x00\x00\x00,\x00\x00\x00\x00\x01\x00\x01\x00\x00\x02\x02D\x01\x00;"
        # Direct binary upload via store + HTTP download check
        uploaded = self.store.save_media(login_a["user"]["id"], fake_gif, "image/gif", 120, 120, kind="sticker")
        self.assertTrue(uploaded["id"].startswith("m_"))
        loaded = self.store.load_media(uploaded["id"])
        self.assertIsNotNone(loaded)
        self.assertEqual(loaded[0], fake_gif)
        self.assertEqual(loaded[1], "image/gif")

        # Send sticker message referencing uploaded media
        status, sent, _ = self.request(
            "POST", "/api/v1/chat/messages",
            {"msgType": "sticker", "mediaId": uploaded["id"], "text": "", "clientId": "tg-sticker-0001"},
            token_a,
        )
        self.assertEqual(status, 200)
        msg = sent["message"]
        self.assertEqual(msg["msgType"], "sticker")
        self.assertEqual(msg["mediaId"], uploaded["id"])
        self.assertEqual(msg["mediaMime"], "image/gif")
        self.assertEqual(msg["mediaWidth"], 120)

        # Cannot edit a sticker message
        status, _, _ = self.request(
            "POST", f"/api/v1/chat/messages/{msg['id']}/edit",
            {"text": "尝试修改表情包"}, token_a,
        )
        self.assertEqual(status, 400)

        # Send emoji_sticker message
        status, sent_emoji, _ = self.request(
            "POST", "/api/v1/chat/messages",
            {"msgType": "emoji_sticker", "text": "🔥", "clientId": "tg-emoji-0001"},
            token_a,
        )
        self.assertEqual(status, 200)
        self.assertEqual(sent_emoji["message"]["msgType"], "emoji_sticker")
        self.assertEqual(sent_emoji["message"]["text"], "🔥")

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
