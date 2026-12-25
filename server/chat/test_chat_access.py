#!/usr/bin/env python3
"""End-to-end tests for student-application chat access and the unified blacklist."""

import base64
import hashlib
import http.client
import json
import secrets
import sqlite3
import tempfile
import threading
import time
import unittest
from pathlib import Path
from urllib.parse import quote

from chat_server import (
    MONITOR_SESSION_COOKIE,
    ChatHTTPServer,
    ChatStore,
    LoginThrottle,
    hash_password,
    now_ms,
    token_digest,
)
from test_support import VALID_TICKET, FakeCasVerifier


PNG_DATA_URL = "data:image/png;base64," + base64.b64encode(
    b"\x89PNG\r\n\x1a\n" + b"\x00" * 8
).decode("ascii")

APPLICATION_FIELDS = {
    "id",
    "student_id",
    "device_id",
    "status",
    "created_at",
    "updated_at",
    "reviewed_at",
    "reviewed_by",
    "reject_reason",
    "blacklisted",
}


def expected_user_id(student_id: str) -> str:
    return "u_" + hashlib.sha256(
        ("japt-chat-student:" + student_id).encode("utf-8")
    ).hexdigest()[:24]


class ChatAccessTests(unittest.TestCase):
    def setUp(self) -> None:
        self.temp_dir = tempfile.TemporaryDirectory()
        self.addCleanup(self.temp_dir.cleanup)
        self.legacy_password = "legacy-shared-password-123"
        self.monitor_password = "monitor-password-456"
        chat_salt = secrets.token_bytes(16).hex()
        monitor_salt = secrets.token_bytes(16).hex()
        # Deliberately keep the legacy shared-password fields configured. They
        # must have no effect on chat login or server startup.
        self.config = {
            "password_salt": chat_salt,
            "password_hash": hash_password(self.legacy_password, chat_salt, 1_000),
            "pbkdf2_iterations": 1_000,
            "monitor_password_salt": monitor_salt,
            "monitor_password_hash": hash_password(self.monitor_password, monitor_salt, 1_000),
            "monitor_pbkdf2_iterations": 1_000,
        }
        self.db_path = Path(self.temp_dir.name) / "chat-access.db"
        self.store = ChatStore(self.db_path)
        self.httpd = ChatHTTPServer(
            ("127.0.0.1", 0),
            self.store,
            self.config,
            LoginThrottle(max_failures=3),
            cas_verifier=FakeCasVerifier(),
            monitor_throttle=LoginThrottle(max_failures=5, window_seconds=300),
        )
        self.port = self.httpd.server_address[1]
        self.thread = threading.Thread(target=self.httpd.serve_forever, daemon=True)
        self.thread.start()
        self.addCleanup(self._stop_server)

    def _stop_server(self) -> None:
        self.httpd.shutdown()
        self.httpd.server_close()
        self.thread.join(timeout=2)

    def request(
        self,
        method: str,
        path: str,
        payload=None,
        *,
        token=None,
        cookie=None,
        headers=None,
        content_type="application/json",
    ):
        request_headers = dict(headers or {})
        body = None
        if payload is not None:
            body = (
                payload
                if isinstance(payload, bytes)
                else json.dumps(payload, ensure_ascii=False).encode("utf-8")
            )
            request_headers["Content-Type"] = content_type
        if token:
            request_headers["Authorization"] = "Bearer " + token
        if cookie:
            request_headers["Cookie"] = cookie
        conn = http.client.HTTPConnection("127.0.0.1", self.port, timeout=4)
        conn.request(method, path, body=body, headers=request_headers)
        response = conn.getresponse()
        raw = response.read()
        response_headers = {
            key.lower(): value for key, value in response.getheaders()
        }
        text = raw.decode("utf-8", "replace")
        conn.close()
        try:
            parsed = json.loads(text)
        except json.JSONDecodeError:
            parsed = None
        return response.status, parsed, response_headers, text

    # ── helpers ───────────────────────────────────────────────────────────

    def apply(self, student_id, device_id, **kwargs):
        cas_ticket = kwargs.pop("cas_ticket", VALID_TICKET)
        return self.request(
            "POST",
            "/api/v1/chat/access/apply",
            {"studentId": student_id, "deviceId": device_id, "casTicket": cas_ticket},
            **kwargs,
        )

    def status_of(self, student_id, device_id, **kwargs):
        cas_ticket = kwargs.pop("cas_ticket", VALID_TICKET)
        return self.request(
            "POST",
            "/api/v1/chat/access/status",
            {"studentId": student_id, "deviceId": device_id, "casTicket": cas_ticket},
            **kwargs,
        )

    def enter(self, student_id, device_id, **kwargs):
        cas_ticket = kwargs.pop("cas_ticket", VALID_TICKET)
        return self.request(
            "POST",
            "/api/v1/chat/access/enter",
            {"studentId": student_id, "deviceId": device_id, "casTicket": cas_ticket},
            **kwargs,
        )

    def admin_login(self):
        status, payload, headers, _ = self.request(
            "POST", "/monitor/api/login", {"password": self.monitor_password}
        )
        self.assertEqual(status, 200, payload)
        self.assertTrue(payload["ok"])
        cookie = headers["set-cookie"].split(";", 1)[0]
        self.assertTrue(cookie.startswith(MONITOR_SESSION_COOKIE + "="))
        return cookie

    def review(self, application_id, action, cookie, reason=None):
        body = {"id": application_id, "action": action}
        if reason is not None:
            body["reason"] = reason
        return self.request(
            "POST", "/monitor/api/chat-applications/review", body, cookie=cookie
        )

    def add_blacklist(self, student_id, reason, cookie, *, snake_case=False):
        key = "student_id" if snake_case else "studentId"
        return self.request(
            "POST", "/monitor/api/blacklist", {key: student_id, "reason": reason}, cookie=cookie
        )

    def remove_blacklist(self, student_id, cookie, *, snake_case=False):
        key = "student_id" if snake_case else "studentId"
        return self.request(
            "POST", "/monitor/api/blacklist/remove", {key: student_id}, cookie=cookie
        )

    def pending(self, student_id: str, device_id: str) -> dict:
        status, payload, _, text = self.apply(student_id, device_id)
        self.assertEqual(status, 200, payload)
        self.assertEqual(payload["status"], "pending")
        self.assert_no_token(payload, text)
        return payload["application"]

    def approved(self, student_id: str, device_id: str, cookie: str) -> dict:
        application = self.pending(student_id, device_id)
        status, payload, _, _ = self.review(application["id"], "approve", cookie)
        self.assertEqual(status, 200, payload)
        self.assertEqual(payload["application"]["status"], "approved")
        return payload["application"]

    def entered(self, student_id: str, device_id: str, cookie: str):
        self.approved(student_id, device_id, cookie)
        status, payload, _, _ = self.enter(student_id, device_id)
        self.assertEqual(status, 200, payload)
        return payload

    def assert_no_token(self, payload: dict, raw_text: str) -> None:
        self.assertNotIn("token", payload)
        if isinstance(payload.get("application"), dict):
            self.assertNotIn("token", payload["application"])
        self.assertNotIn("token", raw_text.lower())
        self.assertNotIn("bearer", raw_text.lower())

    def audit_rows(self, student_id: str, action: str | None = None):
        with self.store.connection() as conn:
            if action is None:
                rows = conn.execute(
                    "SELECT * FROM audit_logs WHERE student_id = ? ORDER BY id", (student_id,)
                ).fetchall()
            else:
                rows = conn.execute(
                    "SELECT * FROM audit_logs WHERE student_id = ? AND action = ? ORDER BY id",
                    (student_id, action),
                ).fetchall()
        return [dict(row) for row in rows]

    def db_one(self, sql: str, params=()):
        with self.store.connection() as conn:
            row = conn.execute(sql, params).fetchone()
        return None if row is None else dict(row)

    def assert_old_chat_token_rejected(self, token: str, error: str | None = None) -> None:
        status, payload, headers, _ = self.request(
            "GET", "/api/v1/chat/messages", token=token
        )
        self.assertEqual(status, 401, payload)
        self.assertFalse(payload["ok"])
        if error is None:
            self.assertEqual(payload["error"], "聊天登录状态已失效，请在设置中重新开启")
        else:
            self.assertEqual(payload["error"], error)
        self.assertEqual(headers["cache-control"], "no-store")

    # ── application lifecycle ─────────────────────────────────────────────

    def test_apply_validation_creates_pending_without_token(self):
        device = "device-alpha-0001"
        status, payload, _, _ = self.status_of("20260001", device)
        self.assertEqual(status, 200)
        self.assertEqual(payload["ok"], True)
        self.assertEqual(payload["status"], "none")
        self.assertIs(payload["canChat"], False)
        self.assertIsNone(payload["application"])

        status, payload, _, _ = self.enter("20260001", device)
        self.assertEqual(status, 403)
        self.assertEqual((payload["ok"], payload["status"], payload["error"]), (False, "none", "请先申请开通聊天功能"))

        bad_students = [
            None, "", "   ", "abc", "a" * 33, "2026-0001", "2026 0001", "学号2026",
            "2026\n0001", 20260001, True, ["20260001"],
        ]
        for bad in bad_students:
            for call in (self.apply, self.status_of, self.enter):
                status, payload, _, text = call(bad, device)
                self.assertEqual(status, 400, (bad, payload))
                self.assertFalse(payload["ok"])
                self.assertNotIn("token", text.lower())

        bad_devices = [
            None, "", "   ", "dev ice", "设备设备", "device\nid", "x" * 129, 123, [],
        ]
        for bad in bad_devices:
            for call in (self.apply, self.status_of, self.enter):
                status, payload, _, _ = call("20260001", bad)
                self.assertEqual(status, 400, (bad, payload))
                self.assertFalse(payload["ok"])

        with self.store.connection() as conn:
            self.assertEqual(conn.execute("SELECT COUNT(*) FROM chat_applications").fetchone()[0], 0)
            self.assertEqual(conn.execute("SELECT COUNT(*) FROM users").fetchone()[0], 0)
            self.assertEqual(conn.execute("SELECT COUNT(*) FROM sessions").fetchone()[0], 0)

        # No bearer token or administrator cookie is needed to apply. Trimmed
        # values are used, and the response only describes a pending request.
        before = now_ms()
        status, payload, headers, text = self.apply("  20260001  ", "  " + device + "  ")
        self.assertEqual(status, 200, payload)
        self.assertEqual(headers["cache-control"], "no-store")
        self.assert_no_token(payload, text)
        self.assertEqual((payload["ok"], payload["status"]), (True, "pending"))
        self.assertTrue(payload["message"])
        application = payload["application"]
        self.assertEqual(set(application), APPLICATION_FIELDS)
        self.assertEqual(application["student_id"], "20260001")
        self.assertEqual(application["status"], "pending")
        self.assertFalse(application["blacklisted"])
        self.assertIsNone(application["reviewed_at"])
        self.assertIsNone(application["reviewed_by"])
        self.assertIsNone(application["reject_reason"])
        self.assertGreaterEqual(application["created_at"], before)
        self.assertEqual(application["created_at"], application["updated_at"])
        self.assertNotEqual(application["device_id"], device)
        self.assertNotIn(device, text)
        raw = self.db_one("SELECT * FROM chat_applications WHERE id = ?", (application["id"],))
        self.assertEqual(raw["student_id"], "20260001")
        self.assertEqual(raw["device_id"], device)
        self.assertEqual(raw["status"], "pending")
        with self.store.connection() as conn:
            self.assertEqual(conn.execute("SELECT COUNT(*) FROM sessions").fetchone()[0], 0)
            self.assertEqual(conn.execute("SELECT COUNT(*) FROM users").fetchone()[0], 0)

        applied_audit = self.audit_rows("20260001", "apply")
        self.assertEqual(len(applied_audit), 1)
        self.assertEqual(applied_audit[0]["operator"], "申请人")
        self.assertIsNone(applied_audit[0]["reason"])
        detail = json.loads(applied_audit[0]["detail"])
        self.assertEqual(detail["previousStatus"], "none")
        self.assertNotIn(device, json.dumps(detail, ensure_ascii=False))

        status, payload, _, _ = self.status_of("20260001", device)
        self.assertEqual(status, 200)
        self.assertEqual((payload["ok"], payload["status"], payload["canChat"]), (True, "pending", False))
        self.assertEqual(payload["message"], "聊天功能申请正在审核中，请耐心等待")
        self.assertEqual(payload["application"]["id"], application["id"])
        # A different device only learns the pending status; it is never allowed in.
        status, other, _, _ = self.status_of("20260001", "device-alpha-other")
        self.assertEqual((status, other["status"], other["canChat"]), (200, "pending", False))

        for candidate in (device, "device-alpha-other"):
            status, payload, _, text = self.enter("20260001", candidate)
            self.assertEqual(status, 403)
            self.assertEqual(
                (payload["ok"], payload["status"], payload["error"]),
                (False, "pending", "聊天功能申请正在审核中，请耐心等待"),
            )
            self.assertNotIn("token", text.lower())
        self.assertEqual(len(self.audit_rows("20260001", "apply")), 1)
        self.assertEqual(len(self.audit_rows("20260001", "review")), 0)

    def test_pending_application_is_idempotent(self):
        student, device = "20260002", "device-bravo-0002"
        first = self.pending(student, device)
        time.sleep(0.01)
        status, payload, _, text = self.apply(student, device)
        self.assertEqual(status, 200, payload)
        self.assert_no_token(payload, text)
        self.assertEqual((payload["ok"], payload["status"]), (True, "pending"))
        self.assertEqual(payload["message"], "聊天功能申请正在审核中，请耐心等待")
        self.assertEqual(payload["application"], first)
        with self.store.connection() as conn:
            rows = conn.execute("SELECT * FROM chat_applications WHERE student_id = ?", (student,)).fetchall()
            self.assertEqual(len(rows), 1)
            self.assertEqual(rows[0]["device_id"], device)
            self.assertEqual(rows[0]["created_at"], first["created_at"])
            self.assertEqual(rows[0]["updated_at"], first["updated_at"])
            self.assertEqual(conn.execute("SELECT COUNT(*) FROM sessions").fetchone()[0], 0)
        self.assertEqual(len(self.audit_rows(student, "apply")), 1)

    def test_approval_enter_identity_profile_and_device_binding(self):
        cookie = self.admin_login()
        student, device = "20260001", "device-charlie-0003"
        application = self.pending(student, device)
        status, result, _, _ = self.review(application["id"], "approve", cookie)
        self.assertEqual(status, 200, result)
        self.assertTrue(result["ok"])
        approved = result["application"]
        self.assertEqual(approved["id"], application["id"])
        self.assertEqual(approved["status"], "approved")
        self.assertEqual(approved["reviewed_by"], "管理员")
        self.assertEqual(approved["reviewed_at"], approved["updated_at"])
        self.assertGreaterEqual(approved["reviewed_at"], application["created_at"])
        self.assertIsNone(approved["reject_reason"])
        self.assertFalse(approved["blacklisted"])
        self.assertNotEqual(approved["device_id"], device)
        self.assertNotIn(device, json.dumps(result, ensure_ascii=False))

        status, latest, _, text = self.status_of(student, device)
        self.assertEqual(status, 200)
        self.assert_no_token(latest, text)
        self.assertEqual((latest["ok"], latest["status"], latest["canChat"]), (True, "approved", True))
        self.assertEqual(latest["message"], "聊天功能已开通")
        self.assertEqual(latest["application"]["status"], "approved")
        self.assertEqual(latest["application"]["reviewed_by"], "管理员")

        status, entered, _, text = self.enter(student, device)
        self.assertEqual(status, 200, entered)
        self.assertEqual((entered["ok"], entered["status"]), (True, "approved"))
        token = entered["token"]
        self.assertIsInstance(token, str)
        self.assertGreaterEqual(len(token), 32)
        self.assertNotIn(student, token)
        self.assertGreater(entered["expiresAt"], now_ms())
        user = entered["user"]
        self.assertEqual(user["id"], expected_user_id(student))
        self.assertRegex(user["id"], r"^u_[0-9a-f]{24}$")
        self.assertNotIn(student, user["id"])
        self.assertEqual(user["nickname"], "同学0001")
        self.assertNotEqual(user["nickname"], student)
        self.assertEqual(user["avatar"], "")
        self.assertEqual(user["mutedUntil"], 0)

        session = self.db_one("SELECT * FROM sessions WHERE user_id = ?", (user["id"],))
        self.assertEqual(session["token_hash"], token_digest(token))
        self.assertNotEqual(session["token_hash"], token)
        self.assertEqual(session["device_id"], device)
        profile = self.db_one("SELECT * FROM users WHERE id = ?", (user["id"],))
        self.assertEqual(profile["student_id"], student)
        self.assertEqual(profile["nickname"], "同学0001")

        # Idempotent apply/approve never return a token or alter review metadata.
        status, repeat_apply, _, text = self.apply(student, device)
        self.assertEqual(status, 200, repeat_apply)
        self.assertEqual((repeat_apply["ok"], repeat_apply["status"]), (True, "approved"))
        self.assertEqual(repeat_apply["message"], "聊天功能已开通")
        self.assertEqual(repeat_apply["application"], approved)
        self.assert_no_token(repeat_apply, text)
        status, repeat_review, _, _ = self.review(application["id"], "approve", cookie)
        self.assertEqual(status, 200, repeat_review)
        self.assertEqual(repeat_review["application"], approved)
        self.assertEqual(len(self.audit_rows(student, "review")), 1)

        # A different device cannot use the approved student id.
        other_device = "device-charlie-other"
        status, mismatch, _, text = self.enter(student, other_device)
        self.assertEqual(status, 403)
        self.assertEqual(
            (mismatch["ok"], mismatch["status"], mismatch["error"]),
            (False, "device_mismatch", "该学号已在其他设备申请开通聊天功能"),
        )
        self.assertNotIn("token", text.lower())
        status, mismatch, _, _ = self.apply(student, other_device)
        self.assertEqual(status, 403)
        self.assertEqual(
            (mismatch["ok"], mismatch["status"], mismatch["error"]),
            (False, "device_mismatch", "该学号已在其他设备申请开通聊天功能"),
        )
        self.assertNotIn("application", mismatch)
        status, other_status, _, _ = self.status_of(student, other_device)
        self.assertEqual(status, 200)
        self.assertEqual((other_status["ok"], other_status["status"], other_status["canChat"]), (True, "approved", False))
        self.assertEqual(other_status["message"], "该学号已在其他设备申请开通聊天功能")
        self.assertEqual(other_status["application"]["id"], application["id"])
        with self.store.connection() as conn:
            sessions = conn.execute("SELECT device_id FROM sessions WHERE user_id = ?", (user["id"],)).fetchall()
        self.assertEqual([row["device_id"] for row in sessions], [device])

        # Existing profile endpoints still work; the default nickname is what
        # other chat users see, never the full student id.
        status, patched, _, _ = self.request(
            "PATCH", "/api/v1/chat/me", {"nickname": "青柠", "avatar": PNG_DATA_URL}, token=token
        )
        self.assertEqual(status, 200, patched)
        self.assertEqual(patched["user"]["nickname"], "青柠")
        self.assertEqual(patched["user"]["avatar"], PNG_DATA_URL)
        status, sent, _, _ = self.request(
            "POST", "/api/v1/chat/messages", {"text": "审核通过啦", "clientId": "access-message-0001"}, token=token
        )
        self.assertEqual(status, 200, sent)
        self.assertEqual(sent["message"]["senderId"], user["id"])
        self.assertEqual(sent["message"]["senderName"], "青柠")

        other = self.entered("20269999", "device-delta-0004", cookie)
        self.assertEqual(other["user"]["nickname"], "同学9999")
        status, listing, _, _ = self.request("GET", "/api/v1/chat/messages", token=other["token"])
        self.assertEqual(status, 200, listing)
        self.assertEqual([message["text"] for message in listing["messages"]], ["审核通过啦"])
        self.assertEqual(listing["messages"][0]["senderName"], "青柠")
        self.assertNotIn(student, json.dumps(listing, ensure_ascii=False))

        # Logging in again preserves the same deterministic user and profile.
        status, again, _, _ = self.enter(student, device)
        self.assertEqual(status, 200, again)
        self.assertNotEqual(again["token"], token)
        self.assertEqual(again["user"]["id"], user["id"])
        self.assertEqual(again["user"]["nickname"], "青柠")
        self.assertEqual(again["user"]["avatar"], PNG_DATA_URL)
        with self.store.connection() as conn:
            self.assertEqual(conn.execute("SELECT COUNT(*) FROM users WHERE student_id = ?", (student,)).fetchone()[0], 1)

    def test_short_student_id_gets_private_default_nickname(self):
        cookie = self.admin_login()
        student, device = "ab12", "device-echo-0005"
        entered = self.entered(student, device, cookie)
        self.assertEqual(entered["user"]["id"], expected_user_id(student))
        # Four characters would be the whole student id; never echo it back as a nickname.
        self.assertEqual(entered["user"]["nickname"], "同学")
        self.assertNotIn(student, entered["user"]["nickname"])
        token = entered["token"]
        status, patched, _, _ = self.request(
            "PATCH", "/api/v1/chat/me", {"nickname": "松果", "avatar": PNG_DATA_URL}, token=token
        )
        self.assertEqual(status, 200, patched)
        status, sent, _, _ = self.request(
            "POST", "/api/v1/chat/messages", {"text": "短学号", "clientId": "access-message-0002"}, token=token
        )
        self.assertEqual(status, 200, sent)
        status, logged_out, _, _ = self.request("POST", "/api/v1/chat/logout", {}, token=token)
        self.assertEqual(status, 200, logged_out)
        self.assert_old_chat_token_rejected(token)
        status, again, _, _ = self.enter(student, device)
        self.assertEqual(status, 200, again)
        self.assertEqual(again["user"]["id"], expected_user_id(student))
        self.assertEqual(again["user"]["nickname"], "松果")
        self.assertEqual(again["user"]["avatar"], PNG_DATA_URL)
        status, listing, _, _ = self.request("GET", "/api/v1/chat/messages", token=again["token"])
        self.assertEqual([message["senderName"] for message in listing["messages"]], ["松果"])
        self.assertNotIn(student, json.dumps(listing["messages"], ensure_ascii=False))

    def test_reject_requires_reason_and_reapply_resets_application(self):
        cookie = self.admin_login()
        student, first_device = "20260003", "device-foxtrot-0006"
        application = self.pending(student, first_device)
        app_id = application["id"]

        for bad_reason in (None, "", "   ", "因" * 201, "bad\x00reason", 123):
            status, payload, _, _ = self.review(app_id, "reject", cookie, bad_reason)
            self.assertEqual(status, 400, (bad_reason, payload))
            self.assertFalse(payload["ok"])
        for bad_id in (0, -1, "1", None, True):
            status, payload, _, _ = self.review(bad_id, "approve", cookie)
            self.assertEqual(status, 400, (bad_id, payload))
        for bad_action in (None, "", "delete", "APPROVE"):
            status, payload, _, _ = self.review(app_id, bad_action, cookie)
            self.assertEqual(status, 400, (bad_action, payload))
        status, payload, _, _ = self.review(10**9, "approve", cookie)
        self.assertEqual(status, 404)
        self.assertFalse(payload["ok"])
        self.assertEqual(self.db_one("SELECT status FROM chat_applications WHERE id = ?", (app_id,))["status"], "pending")
        self.assertEqual(self.audit_rows(student, "review"), [])

        status, rejected_result, _, _ = self.review(app_id, "reject", cookie, "  资料不完整  ")
        self.assertEqual(status, 200, rejected_result)
        rejected = rejected_result["application"]
        self.assertEqual(rejected["status"], "rejected")
        self.assertEqual(rejected["reject_reason"], "资料不完整")
        self.assertEqual(rejected["reviewed_by"], "管理员")
        self.assertEqual(rejected["reviewed_at"], rejected["updated_at"])
        self.assertFalse(rejected["blacklisted"])
        self.assertEqual(len(self.audit_rows(student, "review")), 1)
        self.assertEqual(self.audit_rows(student, "review")[0]["reason"], "资料不完整")

        status, current, _, _ = self.status_of(student, first_device)
        self.assertEqual(status, 200)
        self.assertEqual((current["ok"], current["status"], current["canChat"]), (True, "rejected", False))
        self.assertEqual(current["message"], "聊天功能申请未通过，可重新提交申请")
        self.assertEqual(current["application"]["reject_reason"], "资料不完整")
        status, payload, _, _ = self.enter(student, first_device)
        self.assertEqual(status, 403)
        self.assertEqual(
            (payload["ok"], payload["status"], payload["error"]),
            (False, "rejected", "聊天功能申请未通过，可重新提交申请"),
        )

        # The same record is reset, including its timestamps and review fields.
        time.sleep(0.01)
        second_device = "device-foxtrot-new-0007"
        status, payload, _, text = self.apply("  " + student + "  ", second_device)
        self.assertEqual(status, 200, payload)
        self.assert_no_token(payload, text)
        self.assertEqual(payload["status"], "pending")
        reset = payload["application"]
        self.assertEqual(reset["id"], app_id)
        self.assertEqual(reset["status"], "pending")
        self.assertGreater(reset["created_at"], application["created_at"])
        self.assertEqual(reset["created_at"], reset["updated_at"])
        self.assertIsNone(reset["reviewed_at"])
        self.assertIsNone(reset["reviewed_by"])
        self.assertIsNone(reset["reject_reason"])
        self.assertNotEqual(reset["device_id"], second_device)
        raw = self.db_one("SELECT * FROM chat_applications WHERE id = ?", (app_id,))
        self.assertEqual(raw["device_id"], second_device)
        self.assertEqual(raw["status"], "pending")
        self.assertIsNone(raw["reject_reason"])
        self.assertEqual(len(self.audit_rows(student, "apply")), 2)
        status, payload, _, _ = self.enter(student, first_device)
        self.assertEqual((status, payload["status"]), (403, "pending"))

        # A fresh approval binds only the new device.
        status, result, _, _ = self.review(app_id, "approve", cookie)
        self.assertEqual(status, 200, result)
        self.assertEqual(result["application"]["status"], "approved")
        self.assertIsNone(result["application"]["reject_reason"])
        status, entered, _, _ = self.enter(student, second_device)
        self.assertEqual(status, 200, entered)
        status, payload, _, _ = self.enter(student, first_device)
        self.assertEqual((status, payload["status"], payload["error"]), (403, "device_mismatch", "该学号已在其他设备申请开通聊天功能"))
        self.assertEqual([row["action"] for row in self.audit_rows(student)].count("review"), 2)

    # ── unified blacklist ────────────────────────────────────────────────

    def test_blacklist_add_revokes_all_sessions_and_preserves_profile_history(self):
        cookie = self.admin_login()
        student, device, other_device = "2026B001", "device-golf-0008", "device-golf-other"
        first = self.entered(student, device, cookie)
        token1, user_id = first["token"], first["user"]["id"]
        status, second, _, _ = self.enter(student, device)
        self.assertEqual(status, 200, second)
        token2 = second["token"]
        self.assertNotEqual(token1, token2)
        status, patched, _, _ = self.request(
            "PATCH", "/api/v1/chat/me", {"nickname": "松果", "avatar": PNG_DATA_URL}, token=token1
        )
        self.assertEqual(status, 200, patched)
        status, sent, _, _ = self.request(
            "POST", "/api/v1/chat/messages", {"text": "被拉黑前的消息", "clientId": "blacklist-message-0001"}, token=token1
        )
        self.assertEqual(status, 200, sent)
        message_id = sent["message"]["id"]
        profile_before = self.db_one("SELECT * FROM users WHERE id = ?", (user_id,))
        message_before = self.db_one("SELECT * FROM messages WHERE id = ?", (message_id,))

        # Another approved student can still see that history after the ban.
        reader = self.entered("2026B002", "device-hotel-0009", cookie)
        self.assertEqual(
            self.db_one("SELECT COUNT(*) AS n FROM sessions WHERE user_id = ?", (user_id,))["n"], 2
        )

        before_add = now_ms()
        status, result, _, _ = self.add_blacklist("  " + student + "  ", "  多次违规  ", cookie)
        self.assertEqual(status, 200, result)
        self.assertEqual((result["ok"], result["alreadyBlacklisted"]), (True, False))
        entry = result["entry"]
        self.assertEqual(entry["student_id"], student)
        self.assertEqual(entry["reason"], "多次违规")
        self.assertEqual(entry["added_by"], "管理员")
        self.assertGreaterEqual(entry["added_at"], before_add)
        self.assertEqual(entry["updated_at"], entry["added_at"])
        self.assertIsNone(entry["removed_by"])
        self.assertIsNone(entry["removed_at"])

        with self.store.connection() as conn:
            self.assertEqual(conn.execute("SELECT COUNT(*) FROM sessions WHERE user_id = ?", (user_id,)).fetchone()[0], 0)
            self.assertEqual(conn.execute("SELECT COUNT(*) FROM sessions").fetchone()[0], 1)
        application = self.db_one("SELECT * FROM chat_applications WHERE student_id = ?", (student,))
        self.assertEqual(application["status"], "rejected")
        self.assertEqual(application["reject_reason"], "已被列入聊天黑名单")
        self.assertEqual(application["reviewed_by"], "管理员")
        self.assertIsNotNone(application["reviewed_at"])
        self.assertEqual(application["device_id"], device)
        # Profile, avatar and messages are retained untouched.
        self.assertEqual(self.db_one("SELECT * FROM users WHERE id = ?", (user_id,)), profile_before)
        self.assertEqual(self.db_one("SELECT * FROM messages WHERE id = ?", (message_id,)), message_before)
        raw_ban = self.db_one("SELECT * FROM chat_blacklist WHERE student_id = ?", (student,))
        self.assertEqual(raw_ban["reason"], "多次违规")
        self.assertEqual(raw_ban["added_by"], "管理员")
        self.assertEqual(raw_ban["added_at"], entry["added_at"])

        add_audits = self.audit_rows(student, "blacklist_add")
        self.assertEqual(len(add_audits), 1)
        self.assertEqual(add_audits[0]["operator"], "管理员")
        self.assertEqual(add_audits[0]["reason"], "多次违规")
        self.assertEqual(add_audits[0]["created_at"], entry["added_at"])
        add_detail = json.loads(add_audits[0]["detail"])
        self.assertEqual(add_detail["sessionsRevoked"], 2)
        self.assertEqual(add_detail["previousApplicationStatus"], "approved")
        self.assertTrue(add_detail["sessionRef"].startswith("admin-"))
        self.assertNotIn(device, add_audits[0]["detail"])

        # Every ordinary chat endpoint rejects both old tokens immediately.
        for token in (token1, token2):
            # Adding the ban already deleted all sessions, so old tokens get the
            # generic invalid-session 401 rather than a reason-bearing response.
            self.assert_old_chat_token_rejected(token)
        status, payload, _, _ = self.request(
            "POST", "/api/v1/chat/messages", {"text": "不应发送", "clientId": "blacklist-message-0002"}, token=token1
        )
        self.assertEqual(status, 401)
        self.assertIs(payload["ok"], False)
        self.assertEqual(payload["error"], "聊天登录状态已失效，请在设置中重新开启")
        status, payload, _, _ = self.request(
            "PATCH", "/api/v1/chat/me", {"nickname": "不应改名"}, token=token1
        )
        self.assertEqual(status, 401)
        self.assertIs(payload["ok"], False)
        with self.store.connection() as conn:
            self.assertEqual(conn.execute("SELECT COUNT(*) FROM messages WHERE sender_id = ?", (user_id,)).fetchone()[0], 1)
        self.assertEqual(self.db_one("SELECT nickname FROM users WHERE id = ?", (user_id,))["nickname"], "松果")

        # Status reports the ban before anything else, on any device, while
        # apply/enter refuse with the exact required message. No new sessions.
        for candidate in (device, other_device):
            status, payload, _, text = self.status_of(student, candidate)
            self.assertEqual(status, 200)
            self.assertEqual((payload["ok"], payload["status"], payload["canChat"]), (True, "blacklisted", False))
            self.assertEqual(payload["message"], "已被列入聊天黑名单")
            self.assertTrue(payload["application"]["blacklisted"])
            self.assertNotIn("token", text.lower())
            status, payload, _, text = self.apply(student, candidate)
            self.assertEqual(status, 403)
            self.assertEqual((payload["ok"], payload["status"], payload["error"]), (False, "blacklisted", "拒绝开启聊天功能"))
            self.assertNotIn("token", text.lower())
            status, payload, _, text = self.enter(student, candidate)
            self.assertEqual(status, 403)
            self.assertEqual((payload["ok"], payload["status"], payload["error"]), (False, "blacklisted", "拒绝开启聊天功能"))
            self.assertNotIn("token", text.lower())
        self.assertEqual(len(self.audit_rows(student, "apply")), 1)

        # A blacklisted student's application can never be approved.
        status, payload, _, _ = self.review(application["id"], "approve", cookie)
        self.assertEqual(status, 403)
        self.assertEqual((payload["ok"], payload["status"], payload["error"]), (False, "blacklisted", "拒绝开启聊天功能"))
        self.assertEqual(self.db_one("SELECT status FROM chat_applications WHERE id = ?", (application["id"],))["status"], "rejected")
        with self.store.connection() as conn:
            self.assertEqual(conn.execute("SELECT COUNT(*) FROM sessions WHERE user_id = ?", (user_id,)).fetchone()[0], 0)

        # Repeated add is idempotent and keeps the original operator/time/reason.
        time.sleep(0.01)
        status, repeat, _, _ = self.add_blacklist(student, "另一个原因", cookie)
        self.assertEqual(status, 200, repeat)
        self.assertEqual((repeat["ok"], repeat["alreadyBlacklisted"]), (True, True))
        self.assertEqual(repeat["entry"], entry)
        self.assertEqual(len(self.audit_rows(student, "blacklist_add")), 1)
        self.assertEqual(self.db_one("SELECT COUNT(*) AS n FROM chat_blacklist WHERE student_id = ?", (student,))["n"], 1)

        # A blacklisted student with no prior application is refused on any device.
        fresh, fresh_device = "2026C003", "device-india-0010"
        status, result, _, _ = self.add_blacklist(fresh, "未申请即被列入", cookie)
        self.assertEqual((status, result["alreadyBlacklisted"]), (200, False))
        self.assertEqual(result["entry"]["added_by"], "管理员")
        status, payload, _, _ = self.status_of(fresh, fresh_device)
        self.assertEqual((status, payload["status"], payload["canChat"]), (200, "blacklisted", False))
        self.assertIsNone(payload["application"])
        for call in (self.apply, self.enter):
            status, payload, _, text = call(fresh, fresh_device)
            self.assertEqual((status, payload["ok"], payload["status"], payload["error"]), (403, False, "blacklisted", "拒绝开启聊天功能"))
            self.assertNotIn("token", text.lower())
        with self.store.connection() as conn:
            self.assertIsNone(conn.execute("SELECT 1 FROM chat_applications WHERE student_id = ?", (fresh,)).fetchone())

        # The approved reader's session is unaffected, and history remains visible.
        status, listing, _, _ = self.request("GET", "/api/v1/chat/messages", token=reader["token"])
        self.assertEqual(status, 200, listing)
        self.assertEqual(listing["messages"][0]["text"], "被拉黑前的消息")
        self.assertEqual(listing["messages"][0]["senderName"], "松果")

        status, listed, _, _ = self.request(
            "GET", "/monitor/api/chat-applications?status=rejected&q=" + quote(student), cookie=cookie
        )
        self.assertEqual(status, 200, listed)
        self.assertEqual(len(listed["applications"]), 1)
        self.assertTrue(listed["applications"][0]["blacklisted"])
        self.assertEqual(listed["applications"][0]["reject_reason"], "已被列入聊天黑名单")

    def test_blacklist_remove_requires_reapply_and_audits_lifecycle(self):
        cookie = self.admin_login()
        student, device = "2026D001", "device-juliet-0011"
        first = self.entered(student, device, cookie)
        old_token, user_id = first["token"], first["user"]["id"]
        status, sent, _, _ = self.request(
            "POST", "/api/v1/chat/messages", {"text": "第一次拉黑前", "clientId": "blacklist-message-0010"}, token=old_token
        )
        self.assertEqual(status, 200, sent)
        status, patched, _, _ = self.request(
            "PATCH", "/api/v1/chat/me", {"nickname": "海盐", "avatar": PNG_DATA_URL}, token=old_token
        )
        self.assertEqual(status, 200, patched)

        status, added, _, _ = self.add_blacklist(student, "第一次拉黑原因", cookie)
        self.assertEqual(status, 200, added)
        first_entry = added["entry"]
        first_add_audit = self.audit_rows(student, "blacklist_add")[0]
        time.sleep(0.02)
        before_remove = now_ms()
        status, removed, _, _ = self.remove_blacklist("  " + student + "  ", cookie)
        self.assertEqual(status, 200, removed)
        self.assertTrue(removed["ok"])
        self.assertEqual(removed["message"], "已解除聊天黑名单；该学号需重新申请开通，不会自动恢复权限。")
        removed_entry = removed["entry"]
        self.assertEqual(removed_entry["student_id"], student)
        self.assertEqual(removed_entry["reason"], "第一次拉黑原因")
        self.assertEqual(removed_entry["added_by"], "管理员")
        self.assertEqual(removed_entry["added_at"], first_entry["added_at"])
        self.assertEqual(removed_entry["removed_by"], "管理员")
        self.assertGreaterEqual(removed_entry["removed_at"], before_remove)
        self.assertEqual(removed_entry["updated_at"], removed_entry["removed_at"])

        self.assertIsNone(self.db_one("SELECT 1 AS found FROM chat_blacklist WHERE student_id = ?", (student,)))
        with self.store.connection() as conn:
            self.assertEqual(conn.execute("SELECT COUNT(*) FROM sessions WHERE user_id = ?", (user_id,)).fetchone()[0], 0)
        app_after = self.db_one("SELECT * FROM chat_applications WHERE student_id = ?", (student,))
        self.assertEqual(app_after["status"], "rejected")
        self.assertEqual(app_after["reject_reason"], "已被列入聊天黑名单")
        self.assertEqual(self.db_one("SELECT nickname FROM users WHERE id = ?", (user_id,))["nickname"], "海盐")

        remove_audits = self.audit_rows(student, "blacklist_remove")
        self.assertEqual(len(remove_audits), 1)
        remove_audit = remove_audits[0]
        self.assertEqual(remove_audit["operator"], "管理员")
        self.assertEqual(remove_audit["reason"], "第一次拉黑原因")
        self.assertGreaterEqual(remove_audit["created_at"], before_remove)
        remove_detail = json.loads(remove_audit["detail"])
        self.assertEqual(remove_detail["previousAddedBy"], "管理员")
        self.assertEqual(remove_detail["previousAddedAt"], first_add_audit["created_at"])
        self.assertIs(remove_detail["autoApproved"], False)
        self.assertIs(remove_detail["demotedApproval"], False)
        self.assertEqual(remove_detail["previousApplicationStatus"], "rejected")

        # Removing a ban does not restore the approval, the profile session, or access.
        self.assert_old_chat_token_rejected(old_token)
        status, current, _, _ = self.status_of(student, device)
        self.assertEqual((status, current["ok"], current["status"], current["canChat"]), (200, True, "rejected", False))
        self.assertEqual(current["message"], "聊天功能申请未通过，可重新提交申请")
        self.assertFalse(current["application"]["blacklisted"])
        status, payload, _, _ = self.enter(student, device)
        self.assertEqual((status, payload["status"], payload["error"]), (403, "rejected", "聊天功能申请未通过，可重新提交申请"))

        status, payload, _, _ = self.remove_blacklist(student, cookie)
        self.assertEqual(status, 404)
        self.assertFalse(payload["ok"])
        status, payload, _, _ = self.remove_blacklist("2026ZZZZ", cookie)
        self.assertEqual(status, 404)
        for bad in (None, "", "   ", "a" * 129, "bad/id", 123):
            status, payload, _, _ = self.remove_blacklist(bad, cookie)
            self.assertEqual(status, 400, (bad, payload))
        status, listed, _, _ = self.request("GET", "/monitor/api/blacklist", cookie=cookie)
        self.assertEqual((status, listed["blacklist"]), (200, []))

        # A lifted ban requires a brand new application and approval.
        new_device = "device-juliet-new-0012"
        status, applied, _, _ = self.apply(student, new_device)
        self.assertEqual((status, applied["status"]), (200, "pending"))
        self.assertIsNone(applied["application"]["reject_reason"])
        status, approved_result, _, _ = self.review(applied["application"]["id"], "approve", cookie)
        self.assertEqual(status, 200, approved_result)
        status, second, _, _ = self.enter(student, new_device)
        self.assertEqual(status, 200, second)
        new_token = second["token"]
        self.assertEqual(second["user"]["id"], user_id)
        self.assertEqual(second["user"]["nickname"], "海盐")
        self.assertEqual(second["user"]["avatar"], PNG_DATA_URL)
        self.assert_old_chat_token_rejected(old_token)
        status, listing, _, _ = self.request("GET", "/api/v1/chat/messages", token=new_token)
        self.assertEqual([message["text"] for message in listing["messages"]], ["第一次拉黑前"])

        # Re-banning creates fresh operator/time/reason records while preserving history.
        time.sleep(0.02)
        before_second_ban = now_ms()
        status, readd, _, _ = self.add_blacklist(student, "第二次拉黑原因", cookie)
        self.assertEqual(status, 200, readd)
        self.assertEqual((readd["ok"], readd["alreadyBlacklisted"]), (True, False))
        second_add = readd["entry"]
        self.assertEqual(second_add["reason"], "第二次拉黑原因")
        self.assertEqual(second_add["added_by"], "管理员")
        self.assertGreaterEqual(second_add["added_at"], before_second_ban)
        self.assertGreater(second_add["added_at"], first_entry["added_at"])
        # The re-ban deleted the fresh session; the old token is now simply invalid.
        self.assert_old_chat_token_rejected(new_token)

        status, history, _, _ = self.request(
            "GET", "/monitor/api/blacklist/history?q=" + quote(student.lower()), cookie=cookie
        )
        self.assertEqual(status, 200, history)
        self.assertTrue(history["ok"])
        records = history["history"]
        self.assertEqual([row["action"] for row in records], ["blacklist_add", "blacklist_remove", "blacklist_add"])
        self.assertEqual([row["reason"] for row in records], ["第二次拉黑原因", "第一次拉黑原因", "第一次拉黑原因"])
        self.assertTrue(all(row["operator"] == "管理员" for row in records))
        self.assertTrue(all(row["student_id"] == student for row in records))
        self.assertGreaterEqual(records[0]["created_at"], before_second_ban)
        self.assertIsInstance(records[0]["id"], int)
        for row in records:
            detail = row["detail"]
            if row["action"] in ("blacklist_add", "blacklist_remove"):
                self.assertTrue(detail["sessionRef"].startswith("admin-"))

        status, filtered, _, _ = self.request(
            "GET", "/monitor/api/blacklist/history?q=" + quote("第二次拉黑") + "&limit=10", cookie=cookie
        )
        self.assertEqual(status, 200)
        self.assertEqual([row["reason"] for row in filtered["history"]], ["第二次拉黑原因"])
        for bad_limit in ("0", "501", "abc", "-1"):
            status, payload, _, _ = self.request(
                "GET", "/monitor/api/blacklist/history?limit=" + bad_limit, cookie=cookie
            )
            self.assertEqual(status, 400, (bad_limit, payload))

        # apply/review are audited too, alongside add/remove.
        all_actions = {row["action"] for row in self.audit_rows(student)}
        self.assertTrue({"apply", "review", "blacklist_add", "blacklist_remove"} <= all_actions)
        actions_in_order = [row["action"] for row in self.audit_rows(student)]
        self.assertEqual(actions_in_order.count("blacklist_add"), 2)
        self.assertEqual(actions_in_order.count("blacklist_remove"), 1)
        self.assertEqual(actions_in_order.count("review"), 2)
        self.assertGreaterEqual(actions_in_order.count("apply"), 2)

    # ── administrator API contracts ──────────────────────────────────────

    def test_admin_endpoints_require_monitor_session(self):
        student, device = "2026ADM1", "device-kilo-0013"
        application = self.pending(student, device)
        admin = self.admin_login()
        approved = self.entered("2026ADM2", "device-lima-0014", admin)
        chat_token = approved["token"]

        checks = [
            ("GET", "/monitor/api/chat-applications", None),
            ("GET", "/monitor/api/chat-applications?status=pending&q=2026", None),
            ("POST", "/monitor/api/chat-applications/review", {"id": application["id"], "action": "approve"}),
            ("GET", "/monitor/api/blacklist", None),
            ("GET", "/monitor/api/blacklist?q=2026", None),
            ("GET", "/monitor/api/blacklist/history", None),
            ("POST", "/monitor/api/blacklist", {"studentId": "2026ADM1", "reason": "不应生效"}),
            ("POST", "/monitor/api/blacklist/remove", {"studentId": "2026ADM1"}),
        ]
        for method, path, body in checks:
            for auth_kwargs in (
                {},
                {"token": chat_token},
                {"cookie": MONITOR_SESSION_COOKIE + "=forged-admin-cookie"},
                {"token": chat_token, "cookie": "other=value"},
            ):
                status, payload, headers, text = self.request(method, path, body, **auth_kwargs)
                self.assertEqual(status, 401, (method, path, auth_kwargs, payload))
                self.assertFalse(payload["ok"])
                self.assertTrue(payload["error"])
                self.assertNotIn("applications", payload)
                self.assertNotIn("blacklist", payload)
                self.assertNotIn("history", payload)
                self.assertEqual(headers["cache-control"], "no-store")
                self.assertNotIn(chat_token, text)

        # The shared legacy password does not unlock the dashboard either.
        status, payload, _, _ = self.request("POST", "/monitor/api/login", {"password": self.legacy_password})
        self.assertEqual(status, 401)
        self.assertFalse(payload["ok"])

        # None of the unauthorized calls created state or audit records.
        self.assertEqual(self.db_one("SELECT status FROM chat_applications WHERE id = ?", (application["id"],))["status"], "pending")
        self.assertIsNone(self.db_one("SELECT 1 AS found FROM chat_blacklist WHERE student_id = ?", (student,)))
        self.assertEqual(self.audit_rows(student, "review"), [])
        self.assertEqual(self.audit_rows(student, "blacklist_add"), [])
        with self.store.connection() as conn:
            self.assertEqual(conn.execute("SELECT COUNT(*) FROM sessions WHERE user_id = ?", (expected_user_id(student),)).fetchone()[0], 0)
        # A real admin session still works after the rejected attempts.
        status, payload, _, _ = self.request("GET", "/monitor/api/chat-applications", cookie=admin)
        self.assertEqual(status, 200)
        self.assertTrue(payload["ok"])

    def test_admin_application_listing_filters_searches_and_masks_devices(self):
        cookie = self.admin_login()
        devices = {
            "2026A001": "device-sensitive-alpha-0001",
            "2026A002": "device-sensitive-beta-0002",
            "2026A003": "device-sensitive-gamma-0003",
            "X2026A004": "device-sensitive-delta-0004",
        }
        pending = self.pending("2026A001", devices["2026A001"])
        approved_app = self.approved("2026A002", devices["2026A002"], cookie)
        rejected_app = self.pending("2026A003", devices["2026A003"])
        status, reject_result, _, _ = self.review(rejected_app["id"], "reject", cookie, "信息有误")
        self.assertEqual(status, 200)
        extra_pending = self.pending("X2026A004", devices["X2026A004"])

        def listing(query: str = ""):
            return self.request("GET", "/monitor/api/chat-applications" + query, cookie=cookie)

        status, payload, _, text = listing()
        self.assertEqual(status, 200, payload)
        self.assertEqual(set(payload), {"ok", "applications"})
        self.assertTrue(payload["ok"])
        applications = payload["applications"]
        self.assertEqual({app["student_id"] for app in applications}, set(devices))
        for app in applications:
            self.assertEqual(set(app), APPLICATION_FIELDS)
            self.assertNotIn(devices[app["student_id"]], app["device_id"])
            self.assertFalse(app["blacklisted"])
        # Matching raw device ids never appear in the admin response.
        for raw_device in devices.values():
            self.assertNotIn(raw_device, text)
        by_student = {app["student_id"]: app for app in applications}
        self.assertEqual(by_student["2026A001"]["status"], "pending")
        self.assertIsNone(by_student["2026A001"]["reviewed_by"])
        self.assertEqual(by_student["2026A002"], approved_app)
        self.assertEqual(by_student["2026A002"]["reviewed_by"], "管理员")
        self.assertIsInstance(by_student["2026A002"]["reviewed_at"], int)
        self.assertEqual(by_student["2026A003"]["status"], "rejected")
        self.assertEqual(by_student["2026A003"]["reject_reason"], "信息有误")
        self.assertEqual(by_student["2026A003"]["reviewed_by"], "管理员")
        self.assertEqual(by_student["X2026A004"]["status"], "pending")

        for status_filter, expected in (
            ("pending", {"2026A001", "X2026A004"}),
            ("approved", {"2026A002"}),
            ("rejected", {"2026A003"}),
        ):
            status, payload, _, _ = listing("?status=" + status_filter)
            self.assertEqual(status, 200, payload)
            self.assertEqual({app["student_id"] for app in payload["applications"]}, expected)
            self.assertTrue(all(app["status"] == status_filter for app in payload["applications"]))

        for keyword, expected in (
            ("2026A00", {"2026A001", "2026A002", "2026A003", "X2026A004"}),
            ("a001", {"2026A001"}),
            ("2026a004", {"X2026A004"}),
            ("  a002  ", {"2026A002"}),
            ("no-such-student", set()),
            ("%", set()),
            ("_", set()),
        ):
            status, payload, _, _ = listing("?q=" + quote(keyword))
            self.assertEqual(status, 200, (keyword, payload))
            self.assertEqual({app["student_id"] for app in payload["applications"]}, expected, keyword)

        status, payload, _, _ = listing("?status=pending&q=" + quote("X2026"))
        self.assertEqual(status, 200)
        self.assertEqual([app["student_id"] for app in payload["applications"]], ["X2026A004"])
        status, payload, _, _ = listing("?status=approved&q=" + quote("2026A001"))
        self.assertEqual(status, 200)
        self.assertEqual(payload["applications"], [])
        # An omitted/blank status behaves like the default "all" filter.
        status, payload, _, _ = listing("?status=")
        self.assertEqual(status, 200)
        self.assertEqual({app["student_id"] for app in payload["applications"]}, set(devices))
        for bad in ("?status=unknown", "?status=all&q=" + "a" * 500):
            status, payload, _, _ = listing(bad)
            self.assertEqual(status, 400, (bad, payload))
            self.assertFalse(payload["ok"])

        # Once blacklisted, the existing application is visibly rejected+flagged.
        status, result, _, _ = self.add_blacklist("2026A003", "列表联动测试", cookie)
        self.assertEqual(status, 200, result)
        status, payload, _, _ = listing("?status=rejected&q=2026A003")
        self.assertEqual(status, 200)
        self.assertEqual(len(payload["applications"]), 1)
        self.assertTrue(payload["applications"][0]["blacklisted"])
        self.assertEqual(payload["applications"][0]["status"], "rejected")
        self.assertEqual(payload["applications"][0]["reject_reason"], "已被列入聊天黑名单")
        status, payload, _, _ = listing("?status=approved")
        self.assertEqual([app["student_id"] for app in payload["applications"]], ["2026A002"])

    def test_admin_review_validation_conflicts_idempotency_and_session_operator(self):
        cookie = self.admin_login()
        cookie_second_session = self.admin_login()
        student_approve, device_approve = "2026R001", "device-mike-0015"
        student_reject, device_reject = "2026R002", "device-november-0016"
        student_reapply, device_reapply = "2026R003", "device-oscar-0017"
        student_blacklisted, device_blacklisted = "2026R004", "device-papa-0018"
        app_approve = self.pending(student_approve, device_approve)
        app_reject = self.pending(student_reject, device_reject)
        app_reapply = self.pending(student_reapply, device_reapply)
        app_blacklisted = self.pending(student_blacklisted, device_blacklisted)

        status, result, _, _ = self.review(app_approve["id"], "approve", cookie)
        self.assertEqual(status, 200, result)
        approved = result["application"]
        self.assertEqual(approved["status"], "approved")
        self.assertEqual(approved["reviewed_by"], "管理员")
        self.assertEqual(approved["reviewed_at"], approved["updated_at"])
        self.assertIsNone(approved["reject_reason"])
        review_audits = self.audit_rows(student_approve, "review")
        self.assertEqual(len(review_audits), 1)
        self.assertEqual(review_audits[0]["operator"], "管理员")
        self.assertIsNone(review_audits[0]["reason"])
        first_detail = json.loads(review_audits[0]["detail"])
        self.assertEqual((first_detail["decision"], first_detail["previousStatus"]), ("approve", "pending"))
        self.assertTrue(first_detail["sessionRef"].startswith("admin-"))
        self.assertNotIn(device_approve, review_audits[0]["detail"])

        # Repeating the same decision is idempotent and does not add an audit row.
        status, repeat, _, _ = self.review(app_approve["id"], "approve", cookie_second_session)
        self.assertEqual(status, 200, repeat)
        self.assertEqual(repeat["application"], approved)
        self.assertEqual(len(self.audit_rows(student_approve, "review")), 1)
        self.assertEqual(self.db_one("SELECT COUNT(*) AS n FROM users WHERE student_id = ?", (student_approve,))["n"], 1)

        # An approved application cannot be rejected directly; blacklist is the revocation path.
        status, conflict, _, _ = self.review(app_approve["id"], "reject", cookie, "试图直接拒绝")
        self.assertEqual(status, 409, conflict)
        self.assertEqual(conflict["ok"], False)
        self.assertIn("聊天黑名单", conflict["error"])
        self.assertEqual(self.db_one("SELECT status FROM chat_applications WHERE id = ?", (app_approve["id"],))["status"], "approved")
        self.assertEqual(len(self.audit_rows(student_approve, "review")), 1)
        status, entered, _, _ = self.enter(student_approve, device_approve)
        self.assertEqual(status, 200, entered)
        self.assert_old_chat_token_rejected("not-a-real-token")
        status, listing, _, _ = self.request("GET", "/api/v1/chat/messages", token=entered["token"])
        self.assertEqual(status, 200, listing)

        # Reject reasons are required, bounded, trimmed and recorded in audit logs.
        for bad_reason in (None, "", "   ", "因" * 201, "bad\nline", 5):
            status, payload, _, _ = self.review(app_reject["id"], "reject", cookie, bad_reason)
            self.assertEqual(status, 400, (bad_reason, payload))
        max_reason = "因" * 200
        status, rejected_result, _, _ = self.review(app_reject["id"], "reject", cookie, "  " + max_reason + "  ")
        self.assertEqual(status, 200, rejected_result)
        rejected = rejected_result["application"]
        self.assertEqual(rejected["status"], "rejected")
        self.assertEqual(rejected["reject_reason"], max_reason)
        self.assertEqual(rejected["reviewed_by"], "管理员")
        self.assertFalse(rejected["blacklisted"])
        status, repeat_reject, _, _ = self.review(app_reject["id"], "reject", cookie_second_session, max_reason)
        self.assertEqual(status, 200, repeat_reject)
        self.assertEqual(repeat_reject["application"], rejected)
        status, conflict, _, _ = self.review(app_reject["id"], "reject", cookie, "不同的原因")
        self.assertEqual(status, 409, conflict)
        self.assertEqual(self.db_one("SELECT reject_reason FROM chat_applications WHERE id = ?", (app_reject["id"],))["reject_reason"], max_reason)
        status, conflict, _, _ = self.review(app_reject["id"], "approve", cookie)
        self.assertEqual(status, 409, conflict)
        self.assertFalse(conflict["ok"])
        self.assertEqual(self.db_one("SELECT status FROM chat_applications WHERE id = ?", (app_reject["id"],))["status"], "rejected")
        reject_audits = self.audit_rows(student_reject, "review")
        self.assertEqual(len(reject_audits), 1)
        self.assertEqual(reject_audits[0]["operator"], "管理员")
        self.assertEqual(reject_audits[0]["reason"], max_reason)
        reject_detail = json.loads(reject_audits[0]["detail"])
        self.assertEqual(reject_detail["decision"], "reject")
        self.assertTrue(reject_detail["sessionRef"].startswith("admin-"))
        self.assertNotIn(max_reason, reject_audits[0]["detail"])

        # The recorded operator is the real dashboard identity, with a
        # non-secret reference to the particular admin session.
        status, reapply, _, _ = self.review(app_reapply["id"], "reject", cookie, "初次退回")
        self.assertEqual(status, 200, reapply)
        status, reapplied, _, _ = self.apply(student_reapply, device_reapply)
        self.assertEqual((status, reapplied["status"]), (200, "pending"))
        status, approved_again, _, _ = self.review(app_reapply["id"], "approve", cookie_second_session)
        self.assertEqual(status, 200, approved_again)
        self.assertEqual(approved_again["application"]["status"], "approved")
        reapplied_audits = self.audit_rows(student_reapply, "review")
        self.assertEqual([json.loads(row["detail"])["decision"] for row in reapplied_audits], ["reject", "approve"])
        refs = [json.loads(row["detail"])["sessionRef"] for row in reapplied_audits]
        self.assertNotEqual(refs[0], refs[1])
        self.assertTrue(all(ref.startswith("admin-") for ref in refs))
        self.assertTrue(all(row["operator"] == "管理员" for row in reapplied_audits))

        # Approval always re-checks the blacklist before considering status.
        status, banned, _, _ = self.add_blacklist(student_blacklisted, "审批前已入黑名单", cookie)
        self.assertEqual(status, 200, banned)
        status, payload, _, _ = self.review(app_blacklisted["id"], "approve", cookie)
        self.assertEqual(status, 403)
        self.assertEqual((payload["ok"], payload["status"], payload["error"]), (False, "blacklisted", "拒绝开启聊天功能"))
        status, payload, _, _ = self.review(app_approve["id"], "approve", cookie)
        self.assertEqual(status, 200)
        with self.store.connection() as conn:
            self.assertEqual(conn.execute("SELECT COUNT(*) FROM sessions WHERE user_id = ?", (expected_user_id(student_blacklisted),)).fetchone()[0], 0)
            self.assertEqual(conn.execute("SELECT COUNT(*) FROM messages").fetchone()[0], 0)

    def test_blacklist_validation_search_operator_and_snake_case_compatibility(self):
        cookie = self.admin_login()
        for bad_student in (None, "", "abc", "a" * 33, "2026-001", "学号2026", 20260001):
            status, payload, _, _ = self.add_blacklist(bad_student, "原因", cookie)
            self.assertEqual(status, 400, (bad_student, payload))
            self.assertFalse(payload["ok"])
        for bad_reason in (None, "", "   ", "因" * 201, "bad\x00reason", 123):
            status, payload, _, _ = self.add_blacklist("2026V001", bad_reason, cookie)
            self.assertEqual(status, 400, (bad_reason, payload))
        self.assertIsNone(self.db_one("SELECT 1 AS found FROM chat_blacklist WHERE student_id = ?", ("2026V001",)))

        max_reason = "违" * 200
        status, result, _, _ = self.add_blacklist(" 2026V001 ", "  " + max_reason + "  ", cookie)
        self.assertEqual(status, 200, result)
        entry = result["entry"]
        self.assertEqual(entry["student_id"], "2026V001")
        self.assertEqual(entry["reason"], max_reason)
        self.assertEqual(entry["added_by"], "管理员")
        self.assertEqual(set(entry), {"student_id", "reason", "added_by", "added_at", "removed_by", "removed_at", "updated_at"})
        status, snake, _, _ = self.add_blacklist("2026v002", "蛇形字段兼容", cookie, snake_case=True)
        self.assertEqual(status, 200, snake)
        self.assertFalse(snake["alreadyBlacklisted"])
        self.assertEqual(snake["entry"]["student_id"], "2026v002")

        status, listed, _, _ = self.request("GET", "/monitor/api/blacklist", cookie=cookie)
        self.assertEqual(status, 200, listed)
        self.assertEqual({row["student_id"] for row in listed["blacklist"]}, {"2026V001", "2026v002"})
        for row in listed["blacklist"]:
            self.assertEqual(row["added_by"], "管理员")
            self.assertIsInstance(row["added_at"], int)
            self.assertIsInstance(row["updated_at"], int)
            self.assertIsNone(row["removed_by"])
            self.assertIsNone(row["removed_at"])
            self.assertTrue(row["reason"])
        for keyword, expected in (("v001", {"2026V001"}), ("2026V", {"2026V001", "2026v002"}), ("no-match", set()), ("%", set()), ("_", set()), ("  2026v002  ", {"2026v002"})):
            status, payload, _, _ = self.request("GET", "/monitor/api/blacklist?q=" + quote(keyword), cookie=cookie)
            self.assertEqual(status, 200, (keyword, payload))
            self.assertEqual({row["student_id"] for row in payload["blacklist"]}, expected, keyword)
        status, payload, _, _ = self.request("GET", "/monitor/api/blacklist?q=" + "a" * 500, cookie=cookie)
        self.assertEqual(status, 400)

        status, removed, _, _ = self.remove_blacklist(" 2026V001 ", cookie, snake_case=True)
        self.assertEqual(status, 200, removed)
        self.assertTrue(removed["ok"])
        self.assertEqual(removed["entry"]["removed_by"], "管理员")
        status, listed, _, _ = self.request("GET", "/monitor/api/blacklist", cookie=cookie)
        self.assertEqual([row["student_id"] for row in listed["blacklist"]], ["2026v002"])
        status, history, _, _ = self.request(
            "GET", "/monitor/api/blacklist/history?q=" + quote("管理员"), cookie=cookie
        )
        self.assertEqual(status, 200)
        self.assertEqual({row["action"] for row in history["history"]}, {"blacklist_add", "blacklist_remove"})
        self.assertTrue(all(row["operator"] == "管理员" for row in history["history"]))
        # Detail carries a non-secret admin session reference, never the cookie.
        for row in history["history"]:
            self.assertTrue(row["detail"]["sessionRef"].startswith("admin-"))
            self.assertNotIn(MONITOR_SESSION_COOKIE, row["detail"]["sessionRef"])

    # ── every-request authorization and legacy migration ─────────────────

    def test_chat_token_is_revalidated_and_deleted_on_every_request(self):
        cookie = self.admin_login()
        student, device = "2026G001", "device-quebec-0019"
        entered = self.entered(student, device, cookie)
        token, user_id = entered["token"], entered["user"]["id"]

        status, listing, _, _ = self.request("GET", "/api/v1/chat/messages", token=token)
        self.assertEqual(status, 200, listing)
        status, sent, _, _ = self.request(
            "POST", "/api/v1/chat/messages", {"text": "权限正常时", "clientId": "reauth-message-0001"}, token=token
        )
        self.assertEqual(status, 200, sent)
        self.assertEqual(self.db_one("SELECT COUNT(*) AS n FROM sessions WHERE token_hash = ?", (token_digest(token),))["n"], 1)

        # Revoke approval behind the HTTP API's back: the very next request
        # fails and its session is deleted, not merely ignored this once.
        with self.store.connection() as conn:
            conn.execute("UPDATE chat_applications SET status = 'pending' WHERE student_id = ?", (student,))
        self.assert_old_chat_token_rejected(token)
        self.assertEqual(self.db_one("SELECT COUNT(*) AS n FROM sessions WHERE token_hash = ?", (token_digest(token),))["n"], 0)
        with self.store.connection() as conn:
            conn.execute("UPDATE chat_applications SET status = 'approved' WHERE student_id = ?", (student,))
        # State restoration does not resurrect the deleted session.
        self.assert_old_chat_token_rejected(token)
        status, payload, _, _ = self.request(
            "POST", "/api/v1/chat/messages", {"text": "不应写入", "clientId": "reauth-message-0002"}, token=token
        )
        self.assertEqual(status, 401)
        self.assertEqual(self.db_one("SELECT COUNT(*) AS n FROM messages")["n"], 1)

        # A fresh login works again, then device mismatch invalidates it on POST.
        status, second, _, _ = self.enter(student, device)
        self.assertEqual(status, 200, second)
        token2 = second["token"]
        self.assertNotEqual(token2, token)
        with self.store.connection() as conn:
            conn.execute("UPDATE chat_applications SET device_id = ? WHERE student_id = ?", ("different-device-raw", student))
        status, payload, _, _ = self.request(
            "POST", "/api/v1/chat/messages", {"text": "设备不符不能发", "clientId": "reauth-message-0003"}, token=token2
        )
        self.assertEqual(status, 401)
        self.assertFalse(payload["ok"])
        self.assertEqual(payload["error"], "聊天登录状态已失效，请在设置中重新开启")
        self.assertEqual(self.db_one("SELECT COUNT(*) AS n FROM sessions WHERE token_hash = ?", (token_digest(token2),))["n"], 0)
        self.assertEqual(self.db_one("SELECT COUNT(*) AS n FROM messages")["n"], 1)
        with self.store.connection() as conn:
            conn.execute("UPDATE chat_applications SET device_id = ? WHERE student_id = ?", (device, student))
        self.assert_old_chat_token_rejected(token2)

        # Blacklist checked on each request even if the session survived somehow.
        status, third, _, _ = self.enter(student, device)
        self.assertEqual(status, 200, third)
        token3 = third["token"]
        with self.store.connection() as conn:
            conn.execute(
                "INSERT INTO chat_blacklist(student_id, reason, added_by, added_at, updated_at) VALUES(?,?,?,?,?)",
                (student, "直接写入黑名单", "测试运维", now_ms(), now_ms()),
            )
        self.assert_old_chat_token_rejected(token3, "拒绝开启聊天功能")
        self.assertEqual(self.db_one("SELECT COUNT(*) AS n FROM sessions WHERE token_hash = ?", (token_digest(token3),))["n"], 0)
        status, payload, _, _ = self.request(
            "PATCH", "/api/v1/chat/me", {"nickname": "黑名单不可改"}, token=token3
        )
        # The first rejected request already deleted the blacklisted session.
        self.assertEqual((status, payload["ok"]), (401, False))
        self.assertEqual(payload["error"], "聊天登录状态已失效，请在设置中重新开启")
        self.assertEqual(self.db_one("SELECT nickname FROM users WHERE id = ?", (user_id,))["nickname"], "同学G001")
        with self.store.connection() as conn:
            conn.execute("DELETE FROM chat_blacklist WHERE student_id = ?", (student,))
        self.assert_old_chat_token_rejected(token3)

        # Deleting the application entirely also removes authority.
        status, fourth, _, _ = self.enter(student, device)
        self.assertEqual(status, 200, fourth)
        token4 = fourth["token"]
        with self.store.connection() as conn:
            conn.execute("DELETE FROM chat_applications WHERE student_id = ?", (student,))
        self.assert_old_chat_token_rejected(token4)
        self.assertEqual(self.db_one("SELECT COUNT(*) AS n FROM sessions WHERE token_hash = ?", (token_digest(token4),))["n"], 0)

        # An unbound legacy-style user session is rejected on lookup as well.
        legacy_user, legacy_token = "u_legacy_unbound_test", "legacy-unbound-token"
        with self.store.connection() as conn:
            conn.execute(
                "INSERT INTO users(id, nickname, created_at, last_seen, student_id) VALUES(?,?,?,?,NULL)",
                (legacy_user, "旧账号", now_ms(), now_ms()),
            )
            conn.execute(
                "INSERT INTO sessions(token_hash, user_id, device_id, created_at, expires_at, last_seen) VALUES(?,?,?,?,?,?)",
                (token_digest(legacy_token), legacy_user, device, now_ms(), now_ms() + 60_000, now_ms()),
            )
        self.assert_old_chat_token_rejected(legacy_token)
        self.assertEqual(self.db_one("SELECT COUNT(*) AS n FROM sessions WHERE token_hash = ?", (token_digest(legacy_token),))["n"], 0)

    def test_legacy_sessions_are_cleared_and_shared_password_login_is_gone(self):
        cookie = self.admin_login()
        # Even the previously correct shared password is rejected with 410
        # and can never mint a session; malformed/absent bodies behave alike.
        cases = [
            {"deviceId": "legacy-device-0001", "password": self.legacy_password, "nickname": "旧登录"},
            {"deviceId": "legacy-device-0001", "password": "wrong-password"},
            {"deviceId": "legacy-device-0001"},
            {},
        ]
        for body in cases:
            status, payload, headers, text = self.request("POST", "/api/v1/auth/login", body)
            self.assertEqual(status, 410, payload)
            self.assertEqual(payload, {"ok": False, "error": "聊天已改为申请开通，请更新客户端"})
            self.assertNotIn("token", text.lower())
            self.assertEqual(headers["cache-control"], "no-store")
        with self.store.connection() as conn:
            self.assertEqual(conn.execute("SELECT COUNT(*) FROM sessions").fetchone()[0], 0)
            self.assertEqual(conn.execute("SELECT COUNT(*) FROM users").fetchone()[0], 0)
            self.assertEqual(conn.execute("SELECT COUNT(*) FROM chat_applications").fetchone()[0], 0)

        # Build a genuine pre-approval database: users/sessions/messages only,
        # with a still-unexpired old session that must not survive migration.
        legacy_path = Path(self.temp_dir.name) / "legacy-access.db"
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
                CREATE TABLE sessions (
                    token_hash TEXT PRIMARY KEY,
                    user_id TEXT NOT NULL REFERENCES users(id) ON DELETE CASCADE,
                    created_at INTEGER NOT NULL,
                    expires_at INTEGER NOT NULL,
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
            old_device = "legacy-device-only-0001"
            old_user_id = ChatStore._user_id(old_device)
            old_token = "legacy-session-token-that-used-to-work"
            now = now_ms()
            legacy.execute(
                "INSERT INTO users(id, nickname, created_at, last_seen) VALUES(?,?,?,?)",
                (old_user_id, "旧用户", now - 10_000, now - 5_000),
            )
            legacy.execute(
                "INSERT INTO sessions(token_hash, user_id, created_at, expires_at, last_seen) VALUES(?,?,?,?,?)",
                (token_digest(old_token), old_user_id, now - 1_000, now + 60_000, now - 1_000),
            )
            legacy.execute(
                "INSERT INTO messages(sender_id, client_id, text, sent_at) VALUES(?,?,?,?)",
                (old_user_id, "legacy-access-message-0001", "迁移前的历史消息", now - 2_000),
            )
            legacy.commit()
        finally:
            legacy.close()

        # No CHAT_PASSWORD keys at all: server construction and chat APIs start.
        migrated = ChatStore(legacy_path)
        with migrated.connection() as conn:
            user_columns = {row["name"] for row in conn.execute("PRAGMA table_info(users)")}
            session_columns = {row["name"] for row in conn.execute("PRAGMA table_info(sessions)")}
            self.assertIn("student_id", user_columns)
            self.assertIn("device_id", session_columns)
            self.assertEqual(conn.execute("SELECT COUNT(*) FROM sessions").fetchone()[0], 0)
            old_user = conn.execute("SELECT * FROM users WHERE id = ?", (old_user_id,)).fetchone()
            self.assertEqual(old_user["nickname"], "旧用户")
            self.assertIsNone(old_user["student_id"])
            self.assertEqual(conn.execute("SELECT text FROM messages").fetchone()["text"], "迁移前的历史消息")

        httpd = ChatHTTPServer(
            ("127.0.0.1", 0), migrated, {}, LoginThrottle(max_failures=3),
            cas_verifier=FakeCasVerifier(),
        )
        thread = threading.Thread(target=httpd.serve_forever, daemon=True)
        thread.start()
        port = httpd.server_address[1]

        def migrated_request(method, path, payload=None, token=None):
            headers = {}
            body = None
            if payload is not None:
                body = json.dumps(payload).encode("utf-8")
                headers["Content-Type"] = "application/json"
            if token:
                headers["Authorization"] = "Bearer " + token
            conn = http.client.HTTPConnection("127.0.0.1", port, timeout=4)
            conn.request(method, path, body=body, headers=headers)
            response = conn.getresponse()
            raw = response.read()
            conn.close()
            return response.status, json.loads(raw.decode("utf-8"))

        try:
            status, health = migrated_request("GET", "/api/v1/health")
            self.assertEqual((status, health["ok"]), (200, True))
            status, payload = migrated_request("GET", "/api/v1/chat/messages", token=old_token)
            self.assertEqual(status, 401)
            self.assertEqual(payload["error"], "聊天登录状态已失效，请在设置中重新开启")
            # Correct legacy shared password is still refused even without any
            # password fields in this migrated server's config.
            status, payload = migrated_request(
                "POST", "/api/v1/auth/login", {"deviceId": old_device, "password": self.legacy_password, "nickname": "旧用户"}
            )
            self.assertEqual((status, payload["error"]), (410, "聊天已改为申请开通，请更新客户端"))

            # Defensive lookup check: even if a legacy user's session row still
            # existed (with a non-null device id), no student binding means 401.
            forged_token = "legacy-user-without-student-binding"
            now = now_ms()
            with migrated.connection() as conn:
                conn.execute(
                    "INSERT INTO sessions(token_hash, user_id, device_id, created_at, expires_at, last_seen) VALUES(?,?,?,?,?,?)",
                    (token_digest(forged_token), old_user_id, old_device, now, now + 60_000, now),
                )
            status, payload = migrated_request("GET", "/api/v1/chat/messages", token=forged_token)
            self.assertEqual((status, payload["error"]), (401, "聊天登录状态已失效，请在设置中重新开启"))
            with migrated.connection() as conn:
                self.assertEqual(conn.execute("SELECT COUNT(*) FROM sessions").fetchone()[0], 0)

            # A newly approved student gets a deterministic new user and can
            # read the retained legacy history without inheriting its identity.
            student, device = "2026L001", "new-device-after-migration-0001"
            status, applied = migrated_request("POST", "/api/v1/chat/access/apply", {"studentId": student, "deviceId": device, "casTicket": VALID_TICKET})
            self.assertEqual((status, applied["status"]), (200, "pending"))
            self.assertNotIn("token", applied)
            migrated.monitor_review_application(applied["application"]["id"], "approve", "", "迁移管理员")
            status, entered = migrated_request("POST", "/api/v1/chat/access/enter", {"studentId": student, "deviceId": device, "casTicket": VALID_TICKET})
            self.assertEqual(status, 200, entered)
            self.assertEqual(entered["user"]["id"], expected_user_id(student))
            self.assertEqual(entered["user"]["nickname"], "同学L001")
            status, listing = migrated_request("GET", "/api/v1/chat/messages", token=entered["token"])
            self.assertEqual(status, 200, listing)
            self.assertEqual([message["text"] for message in listing["messages"]], ["迁移前的历史消息"])
            self.assertEqual(listing["messages"][0]["senderId"], old_user_id)
            self.assertEqual(listing["messages"][0]["senderName"], "旧用户")
            self.assertNotIn(old_device, json.dumps(listing, ensure_ascii=False))
        finally:
            httpd.shutdown()
            httpd.server_close()
            thread.join(timeout=2)

    def test_first_approval_reuses_legacy_account_from_same_device(self):
        device = "legacy-continuity-device-0001"
        student_id = "20251234"
        legacy_id = ChatStore._user_id(device)
        with self.store.connection() as conn:
            conn.execute(
                """
                INSERT INTO users(
                    id, nickname, created_at, last_seen,
                    avatar, avatar_version, muted_until, student_id
                ) VALUES(?,?,?,?,?,?,?,NULL)
                """,
                (legacy_id, "旧昵称", 1000, 2000, PNG_DATA_URL, 3, 0),
            )
            conn.execute(
                """
                INSERT INTO messages(sender_id, client_id, text, sent_at, revision)
                VALUES(?,?,?,?,?)
                """,
                (legacy_id, "legacy-client-1", "旧账号的历史消息", 1500, 37),
            )

        application, status, _ = self.store.apply_chat(student_id, device)
        self.assertEqual(status, "pending")
        self.store.monitor_review_application(
            application["id"], "approve", "", "迁移管理员"
        )
        token, _, user = self.store.login(student_id, device, ttl_ms=60_000)

        self.assertEqual(user["id"], legacy_id)
        self.assertEqual(user["nickname"], "旧昵称")
        self.assertEqual(user["avatar"], PNG_DATA_URL)
        self.assertEqual(user["avatarVersion"], 3)
        with self.store.connection() as conn:
            old_row = conn.execute(
                "SELECT student_id FROM users WHERE id = ?", (legacy_id,)
            ).fetchone()
            canonical = conn.execute(
                "SELECT 1 FROM users WHERE id = ?",
                (ChatStore._student_user_id(student_id),),
            ).fetchone()
        self.assertEqual(old_row["student_id"], student_id)
        self.assertIsNone(canonical)
        messages = self.store.list_messages(None, 100)
        self.assertEqual(
            [(message["senderId"], message["text"]) for message in messages],
            [(legacy_id, "旧账号的历史消息")],
        )

    def test_previous_student_approval_merges_legacy_history_and_profile(self):
        device = "legacy-continuity-device-0002"
        student_id = "20260042"
        legacy_id = ChatStore._user_id(device)
        canonical_id = ChatStore._student_user_id(student_id)
        with self.store.connection() as conn:
            conn.execute(
                """
                INSERT INTO users(
                    id, nickname, created_at, last_seen,
                    avatar, avatar_version, muted_until, student_id
                ) VALUES(?,?,?,?,?,?,?,NULL)
                """,
                (legacy_id, "旧版昵称", 1000, 2000, PNG_DATA_URL, 4, 0),
            )
            conn.execute(
                """
                INSERT INTO users(
                    id, nickname, created_at, last_seen,
                    avatar, avatar_version, muted_until, student_id
                ) VALUES(?,?,?,?,?,?,?,?)
                """,
                (canonical_id, "同学0042", 3000, 4000, "", 0, 50_000, student_id),
            )
            conn.executemany(
                """
                INSERT INTO messages(sender_id, client_id, text, sent_at, revision)
                VALUES(?,?,?,?,?)
                """,
                [
                    (legacy_id, "same-client-id", "旧版消息", 1500, 11),
                    (canonical_id, "same-client-id", "新版消息", 3500, 12),
                ],
            )

        application, status, _ = self.store.apply_chat(student_id, device)
        self.assertEqual(status, "pending")
        self.store.monitor_review_application(
            application["id"], "approve", "", "迁移管理员"
        )
        token, _, user = self.store.login(student_id, device, ttl_ms=60_000)

        self.assertEqual(user["id"], canonical_id)
        self.assertEqual(user["nickname"], "旧版昵称")
        self.assertEqual(user["avatar"], PNG_DATA_URL)
        self.assertEqual(user["avatarVersion"], 4)
        self.assertEqual(user["mutedUntil"], 50_000)
        with self.store.connection() as conn:
            self.assertIsNone(
                conn.execute("SELECT 1 FROM users WHERE id = ?", (legacy_id,)).fetchone()
            )
            rows = conn.execute(
                "SELECT sender_id, client_id, text, revision FROM messages ORDER BY id"
            ).fetchall()
        self.assertEqual(
            [tuple(row) for row in rows],
            [
                (canonical_id, "same-client-id#legacy-1", "旧版消息", 11),
                (canonical_id, "same-client-id", "新版消息", 12),
            ],
        )
        messages = self.store.list_messages(None, 100)
        self.assertEqual(
            [(message["text"], message["revision"]) for message in messages],
            [("旧版消息", 11), ("新版消息", 12)],
        )

    def test_access_requires_fresh_cas_proof_and_rejects_impersonation(self):
        student, device = "2026CAS001", "cas-proof-device-0001"
        status, payload, _, _ = self.request(
            "POST",
            "/api/v1/chat/access/apply",
            {"studentId": student, "deviceId": device},
        )
        self.assertEqual(status, 401, payload)
        self.assertEqual(payload["error"], "请重新登录统一身份认证后再试")

        status, payload, _, _ = self.apply(
            student, device, cas_ticket="ST-expired-ticket"
        )
        self.assertEqual(status, 401, payload)
        self.assertEqual(payload["error"], "统一身份认证已过期，请重新登录后再试")

        status, payload, _, _ = self.apply(
            student, device, cas_ticket="ST-valid-for:2026OTHER"
        )
        self.assertEqual(status, 403, payload)
        self.assertEqual(payload["error"], "学号与统一身份认证不一致，请重新登录统一身份认证")

        status, payload, _, _ = self.status_of(
            student, device, cas_ticket="ST-valid-for:2026OTHER"
        )
        self.assertEqual(status, 403, payload)
        with self.store.connection() as conn:
            self.assertEqual(
                conn.execute("SELECT COUNT(*) FROM chat_applications").fetchone()[0], 0
            )
            self.assertEqual(conn.execute("SELECT COUNT(*) FROM users").fetchone()[0], 0)

    def test_cas_principal_must_match_claimed_student_for_apply_status_and_enter(self):
        student, attacker = "2026VICTIM01", "2026ATTACKER"
        device = "cas-bound-device-0001"
        cookie = self.admin_login()

        self.assertEqual(
            self.apply(student, device, cas_ticket=f"ST-valid-for:{attacker}")[0], 403
        )
        status, payload, _, _ = self.apply(
            student, device, cas_ticket=f"ST-valid-for:{student}"
        )
        self.assertEqual(status, 200, payload)
        app_id = payload["application"]["id"]
        self.assertEqual(self.review(app_id, "approve", cookie)[0], 200)
        self.assertEqual(
            self.status_of(student, device, cas_ticket=f"ST-valid-for:{attacker}")[0],
            403,
        )
        status, payload, _, text = self.enter(
            student, device, cas_ticket=f"ST-valid-for:{attacker}"
        )
        self.assertEqual(status, 403, payload)
        self.assertEqual(payload["error"], "学号与统一身份认证不一致，请重新登录统一身份认证")
        self.assertNotIn("token", payload)
        self.assertNotIn("bearer", text.lower())
        status, payload, _, _ = self.enter(
            student, device, cas_ticket=f"ST-valid-for:{student}"
        )
        self.assertEqual(status, 200, payload)
        self.assertEqual(payload["user"]["id"], expected_user_id(student))

    def test_delete_account_is_proved_and_removes_only_own_data(self):
        cookie = self.admin_login()
        student, other = "2026DELETE01", "2026KEEP0001"
        first = self.entered(student, "delete-device-0001", cookie)
        self.assertEqual(
            self.request(
                "POST",
                "/api/v1/chat/messages",
                {"clientId": "delete-own-message", "text": "待删除的消息"},
                token=first["token"],
            )[0],
            200,
        )
        second = self.entered(other, "keep-device-0001", cookie)
        self.assertEqual(
            self.request(
                "POST",
                "/api/v1/chat/messages",
                {"clientId": "keep-other-message", "text": "应保留的消息"},
                token=second["token"],
            )[0],
            200,
        )

        for forged_ticket, expected in (("ST-expired-ticket", 401), (f"ST-valid-for:{other}", 403)):
            status, payload, _, _ = self.request(
                "POST",
                "/api/v1/chat/account/delete",
                {"studentId": student, "casTicket": forged_ticket},
                token=first["token"],
            )
            self.assertEqual(status, expected, payload)
        status, payload, _, _ = self.request(
            "GET", "/api/v1/chat/messages", token=first["token"]
        )
        self.assertEqual(status, 200, payload)

        status, payload, _, _ = self.request(
            "POST",
            "/api/v1/chat/account/delete",
            {"studentId": student, "casTicket": f"ST-valid-for:{student}"},
        )
        self.assertEqual(status, 200, payload)
        self.assertTrue(payload["ok"])
        self.assertTrue(payload["deleted"])
        self.assertEqual(payload["message"], "聊天账号已删除")
        self.assertEqual(
            self.request("GET", "/api/v1/chat/messages", token=first["token"])[0], 401
        )
        self.assertEqual(
            self.request("GET", "/api/v1/chat/messages", token=second["token"])[0], 200
        )
        status, payload, _, _ = self.status_of(student, "delete-device-0001")
        self.assertEqual(status, 200, payload)
        self.assertEqual(payload["status"], "none")
        self.assertFalse(payload["canChat"])
        with self.store.connection() as conn:
            self.assertEqual(
                conn.execute(
                    "SELECT COUNT(*) FROM users WHERE student_id = ?", (student,)
                ).fetchone()[0],
                0,
            )
            self.assertEqual(
                conn.execute(
                    "SELECT COUNT(*) FROM chat_applications WHERE student_id = ?", (student,)
                ).fetchone()[0],
                0,
            )
            self.assertEqual(
                conn.execute(
                    "SELECT COUNT(*) FROM messages WHERE sender_id = ?",
                    (expected_user_id(student),),
                ).fetchone()[0],
                0,
            )
            self.assertEqual(
                conn.execute(
                    "SELECT COUNT(*) FROM messages WHERE sender_id = ?",
                    (expected_user_id(other),),
                ).fetchone()[0],
                1,
            )
            audit = conn.execute(
                "SELECT action, operator FROM audit_logs WHERE action = 'account_delete'"
            ).fetchone()
            self.assertEqual((audit["action"], audit["operator"]), ("account_delete", "账号本人"))

        # A normal deleted account returns to the ordinary approval workflow.
        status, payload, _, _ = self.apply(student, "delete-device-0001")
        self.assertEqual(status, 200, payload)
        self.assertEqual(payload["status"], "pending")

    def test_deleted_account_cannot_erase_blacklist_or_bypass_reapplication(self):
        cookie = self.admin_login()
        student, device = "2026BANNED01", "ban-delete-device-0001"
        entered = self.entered(student, device, cookie)
        status, payload, _, _ = self.add_blacklist(student, "删除账号后仍应禁止申请", cookie)
        self.assertEqual(status, 200, payload)
        self.assertEqual(
            self.request("GET", "/api/v1/chat/messages", token=entered["token"])[0], 401
        )

        status, payload, _, _ = self.request(
            "POST",
            "/api/v1/chat/account/delete",
            {"studentId": student, "casTicket": f"ST-valid-for:{student}"},
        )
        self.assertEqual(status, 200, payload)
        self.assertTrue(payload["deleted"])
        status, payload, _, _ = self.apply(student, device, cas_ticket=f"ST-valid-for:{student}")
        self.assertEqual(status, 403, payload)
        self.assertEqual(payload["status"], "blacklisted")
        self.assertEqual(payload["error"], "拒绝开启聊天功能")
        with self.store.connection() as conn:
            self.assertEqual(
                conn.execute(
                    "SELECT COUNT(*) FROM chat_blacklist WHERE student_id = ?", (student,)
                ).fetchone()[0],
                1,
            )
            self.assertGreaterEqual(
                conn.execute(
                    "SELECT COUNT(*) FROM audit_logs WHERE student_id = ?",
                    (student,),
                ).fetchone()[0],
                2,
            )
            self.assertEqual(
                conn.execute(
                    "SELECT COUNT(*) FROM users WHERE student_id = ?", (student,)
                ).fetchone()[0],
                0,
            )


if __name__ == "__main__":
    unittest.main()
