#!/usr/bin/env python3
"""Small, dependency-free HTTPS chat backend for JAPT Pocket.

The server exposes one campus chat room. Every chat API except /api/v1/health
requires a bearer token obtained by logging in with the shared chat password.
Passwords are stored as PBKDF2 hashes in config.json; bearer tokens are stored
as SHA-256 hashes in SQLite.
"""

from __future__ import annotations

import argparse
import getpass
import hashlib
import hmac
import json
import os
import re
import secrets
import signal
import sqlite3
import ssl
import sys
import threading
import time
import unicodedata
from collections import defaultdict, deque
from contextlib import contextmanager
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from http.cookies import CookieError, SimpleCookie
from pathlib import Path
from urllib.parse import parse_qs, urlsplit


MAX_BODY_BYTES = 16_384
SESSION_TTL_MS = 30 * 24 * 60 * 60 * 1000
ONLINE_WINDOW_MS = 120_000
MONITOR_SESSION_COOKIE = "japt_monitor_session"
MONITOR_SESSION_TTL_MS = 8 * 60 * 60 * 1000
MONITOR_ONLINE_LIST_LIMIT = 100
MONITOR_RECENT_LIMIT = 50
MONITOR_ACTIVITY_MINUTES = 30
MAX_MESSAGE_CHARS = 500
MAX_NICKNAME_CHARS = 16
DEVICE_ID_RE = re.compile(r"^[A-Za-z0-9_-]{16,64}$")
CLIENT_ID_RE = re.compile(r"^[A-Za-z0-9_-]{8,64}$")


def now_ms() -> int:
    return int(time.time() * 1000)


def hash_password(password: str, salt_hex: str, iterations: int) -> str:
    return hashlib.pbkdf2_hmac(
        "sha256", password.encode("utf-8"), bytes.fromhex(salt_hex), iterations
    ).hex()


def verify_password(password: str, config: dict) -> bool:
    candidate = hash_password(password, config["password_salt"], int(config["pbkdf2_iterations"]))
    return hmac.compare_digest(candidate, config["password_hash"])


def token_digest(token: str) -> str:
    return hashlib.sha256(token.encode("utf-8")).hexdigest()


def validate_nickname(value: object) -> str | None:
    if not isinstance(value, str):
        return None
    text = value.strip()
    if not text or len(text) > MAX_NICKNAME_CHARS:
        return None
    if any(unicodedata.category(ch)[0] == "C" for ch in text):
        return None
    return text


def validate_message(value: object) -> str | None:
    if not isinstance(value, str):
        return None
    text = value.replace("\r\n", "\n").replace("\r", "\n").strip()
    if not text or len(text) > MAX_MESSAGE_CHARS:
        return None
    if any(unicodedata.category(ch)[0] == "C" and ch not in ("\n", "\t") for ch in text):
        return None
    return text


class ChatStore:
    def __init__(self, db_path: str | Path):
        self.db_path = str(db_path)
        self.init_schema()

    @contextmanager
    def connection(self):
        conn = sqlite3.connect(self.db_path, timeout=5.0)
        conn.row_factory = sqlite3.Row
        try:
            conn.execute("PRAGMA busy_timeout=5000")
            conn.execute("PRAGMA foreign_keys=ON")
            yield conn
            conn.commit()
        except Exception:
            conn.rollback()
            raise
        finally:
            conn.close()

    def init_schema(self) -> None:
        with self.connection() as conn:
            conn.execute("PRAGMA journal_mode=WAL")
            conn.execute(
                """
                CREATE TABLE IF NOT EXISTS users (
                    id TEXT PRIMARY KEY,
                    nickname TEXT NOT NULL,
                    created_at INTEGER NOT NULL,
                    last_seen INTEGER NOT NULL
                )
                """
            )
            conn.execute(
                """
                CREATE TABLE IF NOT EXISTS sessions (
                    token_hash TEXT PRIMARY KEY,
                    user_id TEXT NOT NULL REFERENCES users(id) ON DELETE CASCADE,
                    created_at INTEGER NOT NULL,
                    expires_at INTEGER NOT NULL,
                    last_seen INTEGER NOT NULL
                )
                """
            )
            conn.execute(
                """
                CREATE TABLE IF NOT EXISTS messages (
                    id INTEGER PRIMARY KEY AUTOINCREMENT,
                    sender_id TEXT NOT NULL REFERENCES users(id) ON DELETE CASCADE,
                    client_id TEXT NOT NULL,
                    text TEXT NOT NULL,
                    sent_at INTEGER NOT NULL,
                    UNIQUE(sender_id, client_id)
                )
                """
            )
            conn.execute("CREATE INDEX IF NOT EXISTS idx_sessions_user ON sessions(user_id)")
            conn.execute("CREATE INDEX IF NOT EXISTS idx_messages_sent ON messages(sent_at)")

    @staticmethod
    def _user_id(device_id: str) -> str:
        return "u_" + hashlib.sha256(("japt-chat:" + device_id).encode("utf-8")).hexdigest()[:24]

    def _message_row(self, row: sqlite3.Row) -> dict:
        return {
            "id": int(row["id"]),
            "senderId": row["sender_id"],
            "senderName": row["sender_name"],
            "text": row["text"],
            "sentAt": int(row["sent_at"]),
        }

    def login(
        self,
        device_id: str,
        requested_nickname: str | None,
        ttl_ms: int = SESSION_TTL_MS,
    ) -> tuple[str, int, dict]:
        now = now_ms()
        user_id = self._user_id(device_id)
        token = secrets.token_urlsafe(32)
        expires_at = now + ttl_ms
        with self.connection() as conn:
            conn.execute("DELETE FROM sessions WHERE expires_at <= ?", (now,))
            row = conn.execute("SELECT id, nickname FROM users WHERE id = ?", (user_id,)).fetchone()
            if row is None:
                nickname = requested_nickname or ("吉职同学" + str(secrets.randbelow(9000) + 1000))
                conn.execute(
                    "INSERT INTO users(id, nickname, created_at, last_seen) VALUES(?,?,?,?)",
                    (user_id, nickname, now, now),
                )
            else:
                nickname = requested_nickname or row["nickname"]
                conn.execute(
                    "UPDATE users SET nickname = ?, last_seen = ? WHERE id = ?",
                    (nickname, now, user_id),
                )
            conn.execute(
                "INSERT INTO sessions(token_hash, user_id, created_at, expires_at, last_seen) VALUES(?,?,?,?,?)",
                (token_digest(token), user_id, now, expires_at, now),
            )
        return token, expires_at, {"id": user_id, "nickname": nickname}

    def authenticate(self, token: str) -> dict | None:
        if not token or len(token) > 200:
            return None
        now = now_ms()
        digest = token_digest(token)
        with self.connection() as conn:
            row = conn.execute(
                """
                SELECT s.user_id, s.expires_at, u.nickname
                FROM sessions s JOIN users u ON u.id = s.user_id
                WHERE s.token_hash = ?
                """,
                (digest,),
            ).fetchone()
            if row is None:
                return None
            if int(row["expires_at"]) <= now:
                conn.execute("DELETE FROM sessions WHERE token_hash = ?", (digest,))
                return None
            conn.execute("UPDATE sessions SET last_seen = ? WHERE token_hash = ?", (now, digest))
            conn.execute("UPDATE users SET last_seen = ? WHERE id = ?", (now, row["user_id"]))
            return {"id": row["user_id"], "nickname": row["nickname"]}

    def logout(self, token: str) -> None:
        with self.connection() as conn:
            conn.execute("DELETE FROM sessions WHERE token_hash = ?", (token_digest(token),))

    def list_messages(self, after_id: int | None, limit: int) -> list[dict]:
        with self.connection() as conn:
            if after_id is None:
                rows = conn.execute(
                    """
                    SELECT m.id, m.sender_id, u.nickname AS sender_name, m.text, m.sent_at
                    FROM messages m JOIN users u ON u.id = m.sender_id
                    ORDER BY m.id DESC LIMIT ?
                    """,
                    (limit,),
                ).fetchall()
                rows.reverse()
            else:
                rows = conn.execute(
                    """
                    SELECT m.id, m.sender_id, u.nickname AS sender_name, m.text, m.sent_at
                    FROM messages m JOIN users u ON u.id = m.sender_id
                    WHERE m.id > ? ORDER BY m.id ASC LIMIT ?
                    """,
                    (after_id, limit),
                ).fetchall()
        return [self._message_row(row) for row in rows]

    def send_message(self, sender_id: str, client_id: str, text: str) -> dict:
        now = now_ms()
        with self.connection() as conn:
            existing = conn.execute(
                """
                SELECT m.id, m.sender_id, u.nickname AS sender_name, m.text, m.sent_at
                FROM messages m JOIN users u ON u.id = m.sender_id
                WHERE m.sender_id = ? AND m.client_id = ?
                """,
                (sender_id, client_id),
            ).fetchone()
            if existing is not None:
                return self._message_row(existing)
            cursor = conn.execute(
                "INSERT INTO messages(sender_id, client_id, text, sent_at) VALUES(?,?,?,?)",
                (sender_id, client_id, text, now),
            )
            row = conn.execute(
                """
                SELECT m.id, m.sender_id, u.nickname AS sender_name, m.text, m.sent_at
                FROM messages m JOIN users u ON u.id = m.sender_id WHERE m.id = ?
                """,
                (cursor.lastrowid,),
            ).fetchone()
        return self._message_row(row)

    def update_nickname(self, user_id: str, nickname: str) -> dict:
        now = now_ms()
        with self.connection() as conn:
            conn.execute(
                "UPDATE users SET nickname = ?, last_seen = ? WHERE id = ?",
                (nickname, now, user_id),
            )
        return {"id": user_id, "nickname": nickname}

    def online_count(self) -> int:
        cutoff = now_ms() - ONLINE_WINDOW_MS
        with self.connection() as conn:
            row = conn.execute(
                "SELECT COUNT(DISTINCT user_id) AS count FROM sessions WHERE last_seen >= ? AND expires_at > ?",
                (cutoff, now_ms()),
            ).fetchone()
        return int(row["count"])

    def message_count(self) -> int:
        with self.connection() as conn:
            return int(conn.execute("SELECT COUNT(*) AS count FROM messages").fetchone()["count"])

    def monitor_snapshot(self) -> dict:
        """Read-only counters and live state for the protected web dashboard.

        The query set is deliberately small and indexed by ``sent_at`` so a
        browser polling every few seconds stays cheap even with a long history.
        Only opaque user ids, nicknames and messages are exposed here; tokens,
        device ids and password material never enter the monitoring payload.
        """
        now = now_ms()
        online_cutoff = now - ONLINE_WINDOW_MS
        minute_ms = 60_000
        current_bucket = now // minute_ms * minute_ms
        first_bucket = current_bucket - (MONITOR_ACTIVITY_MINUTES - 1) * minute_ms

        with self.connection() as conn:
            user_count = int(conn.execute("SELECT COUNT(*) AS count FROM users").fetchone()["count"])
            message_count = int(conn.execute("SELECT COUNT(*) AS count FROM messages").fetchone()["count"])
            active_sessions = int(
                conn.execute(
                    "SELECT COUNT(*) AS count FROM sessions WHERE expires_at > ?", (now,)
                ).fetchone()["count"]
            )
            online_count = int(
                conn.execute(
                    "SELECT COUNT(DISTINCT user_id) AS count FROM sessions WHERE last_seen >= ? AND expires_at > ?",
                    (online_cutoff, now),
                ).fetchone()["count"]
            )
            online_rows = conn.execute(
                """
                SELECT u.id, u.nickname, MAX(s.last_seen) AS last_seen
                FROM sessions s JOIN users u ON u.id = s.user_id
                WHERE s.last_seen >= ? AND s.expires_at > ?
                GROUP BY u.id, u.nickname
                ORDER BY last_seen DESC, u.id ASC LIMIT ?
                """,
                (online_cutoff, now, MONITOR_ONLINE_LIST_LIMIT),
            ).fetchall()
            window_row = conn.execute(
                """
                SELECT
                    COALESCE(SUM(CASE WHEN sent_at >= ? THEN 1 ELSE 0 END), 0) AS last_minute,
                    COALESCE(SUM(CASE WHEN sent_at >= ? THEN 1 ELSE 0 END), 0) AS last_five_minutes,
                    COALESCE(SUM(CASE WHEN sent_at >= ? THEN 1 ELSE 0 END), 0) AS last_hour,
                    (SELECT MAX(sent_at) FROM messages) AS latest_message_at
                FROM messages WHERE sent_at >= ?
                """,
                (now - minute_ms, now - 5 * minute_ms, now - 60 * minute_ms, now - 60 * minute_ms),
            ).fetchone()
            bucket_rows = conn.execute(
                """
                SELECT (sent_at / ?) * ? AS bucket, COUNT(*) AS count
                FROM messages WHERE sent_at >= ?
                GROUP BY bucket ORDER BY bucket ASC
                """,
                (minute_ms, minute_ms, first_bucket),
            ).fetchall()
            recent_rows = conn.execute(
                """
                SELECT m.id, m.sender_id, u.nickname AS sender_name, m.text, m.sent_at
                FROM messages m JOIN users u ON u.id = m.sender_id
                ORDER BY m.sent_at DESC, m.id DESC LIMIT ?
                """,
                (MONITOR_RECENT_LIMIT,),
            ).fetchall()

        counts_by_bucket = {int(row["bucket"]): int(row["count"]) for row in bucket_rows}
        activity = [
            {
                "at": first_bucket + index * minute_ms,
                "count": counts_by_bucket.get(first_bucket + index * minute_ms, 0),
            }
            for index in range(MONITOR_ACTIVITY_MINUTES)
        ]
        database_bytes = 0
        for suffix in ("", "-wal"):
            try:
                database_bytes += os.path.getsize(self.db_path + suffix)
            except OSError:
                pass
        return {
            "stats": {
                "onlineUsers": online_count,
                "activeSessions": active_sessions,
                "totalUsers": user_count,
                "totalMessages": message_count,
                "messagesLastMinute": int(window_row["last_minute"]),
                "messagesLastFiveMinutes": int(window_row["last_five_minutes"]),
                "messagesLastHour": int(window_row["last_hour"]),
                "latestMessageAt": (
                    int(window_row["latest_message_at"])
                    if window_row["latest_message_at"] is not None
                    else None
                ),
                "databaseBytes": database_bytes,
            },
            "activity": {
                "windowMinutes": MONITOR_ACTIVITY_MINUTES,
                "bucketSeconds": 60,
                "items": activity,
            },
            "onlineUsers": [
                {
                    "id": row["id"],
                    "nickname": row["nickname"],
                    "lastSeen": int(row["last_seen"]),
                }
                for row in online_rows
            ],
            "recentMessages": [self._message_row(row) for row in recent_rows],
        }


class LoginThrottle:
    def __init__(self, max_failures: int = 8, window_seconds: int = 300):
        self.max_failures = max_failures
        self.window_seconds = window_seconds
        self._failures: dict[str, deque[float]] = defaultdict(deque)
        self._lock = threading.Lock()

    def allow(self, peer: str) -> bool:
        now = time.monotonic()
        with self._lock:
            queue = self._failures.get(peer)
            if queue is None:
                return True
            while queue and now - queue[0] >= self.window_seconds:
                queue.popleft()
            return len(queue) < self.max_failures

    def record_failure(self, peer: str) -> None:
        with self._lock:
            self._failures[peer].append(time.monotonic())

    def record_success(self, peer: str) -> None:
        with self._lock:
            self._failures.pop(peer, None)


class MonitorAuth:
    """Separate administrator login for the read-only monitoring dashboard.

    The shared chat password is known to every chat user and must never grant
    access to message monitoring. Administrator sessions are short-lived,
    opaque random tokens kept only in memory (and only as SHA-256 digests).
    """

    def __init__(self, config: dict, ttl_ms: int = MONITOR_SESSION_TTL_MS):
        self.config = config
        self.ttl_ms = ttl_ms
        self._sessions: dict[str, int] = {}
        self._lock = threading.Lock()

    @property
    def configured(self) -> bool:
        required = ("monitor_password_salt", "monitor_password_hash", "monitor_pbkdf2_iterations")
        if any(not self.config.get(key) for key in required):
            return False
        try:
            int(self.config["monitor_pbkdf2_iterations"])
            bytes.fromhex(str(self.config["monitor_password_salt"]))
        except (TypeError, ValueError):
            return False
        return True

    def verify(self, password: str) -> bool:
        if not self.configured or not isinstance(password, str) or not password:
            return False
        try:
            candidate = hash_password(
                password,
                str(self.config["monitor_password_salt"]),
                int(self.config["monitor_pbkdf2_iterations"]),
            )
        except (TypeError, ValueError):
            return False
        return hmac.compare_digest(candidate, str(self.config["monitor_password_hash"]))

    def create_session(self) -> tuple[str, int]:
        now = now_ms()
        expires_at = now + self.ttl_ms
        token = secrets.token_urlsafe(32)
        digest = token_digest(token)
        with self._lock:
            self._sessions = {key: expiry for key, expiry in self._sessions.items() if expiry > now}
            self._sessions[digest] = expires_at
        return token, expires_at

    def authenticate(self, token: str | None) -> bool:
        if not token or len(token) > 200:
            return False
        digest = token_digest(token)
        now = now_ms()
        with self._lock:
            expires_at = self._sessions.get(digest)
            if expires_at is None:
                return False
            if expires_at <= now:
                self._sessions.pop(digest, None)
                return False
            return True

    def revoke(self, token: str | None) -> None:
        if not token or len(token) > 200:
            return
        with self._lock:
            self._sessions.pop(token_digest(token), None)


class ChatHandler(BaseHTTPRequestHandler):
    protocol_version = "HTTP/1.1"
    server_version = "JaptChat/1.0"
    sys_version = ""

    def setup(self) -> None:
        super().setup()
        self.connection.settimeout(20)
        self._request_body_consumed = False

    def log_message(self, fmt: str, *args) -> None:
        # Never log request bodies, passwords, authorization headers or tokens.
        path = urlsplit(self.path).path
        sys.stderr.write(f"[japt-chat] {self.client_address[0]} {self.command} {path} -> {args[1] if len(args) > 1 else ''}\n")

    def _send_json(self, status: int, payload: dict, extra_headers: dict | None = None) -> None:
        self._drain_request_body()
        body = json.dumps(payload, ensure_ascii=False, separators=(",", ":")).encode("utf-8")
        self.send_response(status)
        self.send_header("Content-Type", "application/json; charset=utf-8")
        self.send_header("Content-Length", str(len(body)))
        self.send_header("Cache-Control", "no-store")
        self.send_header("X-Content-Type-Options", "nosniff")
        # One request per connection keeps rejected/oversized uploads from
        # desynchronizing a persistent HTTP/1.1 stream.
        self.send_header("Connection", "close")
        if extra_headers:
            for key, value in extra_headers.items():
                self.send_header(key, value)
        self.end_headers()
        self.close_connection = True
        self.wfile.write(body)

    def _drain_request_body(self) -> None:
        """Consume a small unread request body before closing the connection.

        Rejected/throttled POST requests used to be answered before reading
        their JSON body. Closing a socket with unread input can turn a clean
        JSON error response into a TCP reset on some platforms (notably
        Windows), and may leave clients showing a misleading network error.
        Never drain oversized or unknown-length bodies; those connections are
        closed without waiting.
        """
        if self._request_body_consumed:
            return
        self._request_body_consumed = True
        raw_length = self.headers.get("Content-Length")
        if raw_length is None:
            return
        try:
            length = int(raw_length)
        except ValueError:
            return
        if 0 < length <= MAX_BODY_BYTES:
            try:
                self.rfile.read(length)
            except OSError:
                pass

    def _fail(self, status: int, message: str, extra_headers: dict | None = None) -> None:
        self._send_json(status, {"ok": False, "error": message}, extra_headers)

    def _send_html(self, status: int, body: bytes) -> None:
        self.send_response(status)
        self.send_header("Content-Type", "text/html; charset=utf-8")
        self.send_header("Content-Length", str(len(body)))
        self.send_header("Cache-Control", "no-store")
        self.send_header("X-Content-Type-Options", "nosniff")
        self.send_header("X-Frame-Options", "DENY")
        self.send_header("Referrer-Policy", "no-referrer")
        self.send_header(
            "Content-Security-Policy",
            "default-src 'none'; script-src 'unsafe-inline'; style-src 'unsafe-inline'; "
            "connect-src 'self'; img-src data:; base-uri 'none'; frame-ancestors 'none'; form-action 'self'",
        )
        self.send_header("Connection", "close")
        self.end_headers()
        self.wfile.write(body)
        self.close_connection = True

    def _read_json(self) -> dict | None:
        content_type = self.headers.get("Content-Type", "").split(";")[0].strip().lower()
        if content_type != "application/json":
            self._fail(415, "请求格式不受支持")
            return None
        try:
            length = int(self.headers.get("Content-Length", "0"))
        except ValueError:
            self._fail(400, "请求格式不正确")
            return None
        if length <= 0:
            self._fail(400, "请求内容不能为空")
            return None
        if length > MAX_BODY_BYTES:
            self._fail(413, "请求内容过长")
            return None
        self._request_body_consumed = True
        raw = self.rfile.read(length)
        try:
            payload = json.loads(raw.decode("utf-8"))
        except (UnicodeDecodeError, json.JSONDecodeError):
            self._fail(400, "请求格式不正确")
            return None
        if not isinstance(payload, dict):
            self._fail(400, "请求格式不正确")
            return None
        return payload

    def _bearer(self) -> str | None:
        header = self.headers.get("Authorization", "")
        if not header.startswith("Bearer "):
            return None
        token = header[7:].strip()
        return token or None

    def _require_auth(self) -> tuple[str, dict] | None:
        token = self._bearer()
        user = self.server.store.authenticate(token) if token else None
        if user is None:
            self._fail(401, "聊天登录状态已失效，请在设置中重新开启")
            return None
        return token, user

    def _monitor_cookie(self) -> str | None:
        raw_header = self.headers.get("Cookie", "")
        if not raw_header or len(raw_header) > 4096:
            return None
        try:
            jar = SimpleCookie()
            jar.load(raw_header)
        except CookieError:
            return None
        morsel = jar.get(MONITOR_SESSION_COOKIE)
        return morsel.value if morsel is not None else None

    def _monitor_cookie_header(self, token: str, max_age: int) -> str:
        header = (
            f"{MONITOR_SESSION_COOKIE}={token}; Path=/monitor; HttpOnly; "
            f"SameSite=Strict; Max-Age={max_age}"
        )
        if self.server.tls_context is not None:
            header += "; Secure"
        return header

    def _require_monitor_auth(self) -> bool:
        if not self.server.monitor_auth.authenticate(self._monitor_cookie()):
            self._fail(401, "监控登录已过期，请重新验证管理员密码")
            return False
        return True

    def _handle_monitor_page(self) -> None:
        try:
            body = Path(__file__).with_name("monitor.html").read_bytes()
        except OSError:
            self._fail(503, "监控面板页面尚未部署")
            return
        self._send_html(200, body)

    def _handle_monitor_login(self) -> None:
        if not self.server.monitor_auth.configured:
            self._fail(503, "监控面板尚未配置管理员密码")
            return
        peer = self.client_address[0]
        if not self.server.monitor_throttle.allow(peer):
            self._fail(429, "尝试次数过多，请 5 分钟后再试", {"Retry-After": "300"})
            return
        payload = self._read_json()
        if payload is None:
            return
        password = payload.get("password")
        if not isinstance(password, str) or not password or len(password) > 256:
            self._fail(400, "请输入管理员密码")
            return
        if not self.server.monitor_auth.verify(password):
            self.server.monitor_throttle.record_failure(peer)
            self._fail(401, "管理员密码不正确")
            return
        self.server.monitor_throttle.record_success(peer)
        token, expires_at = self.server.monitor_auth.create_session()
        max_age = max(1, self.server.monitor_auth.ttl_ms // 1000)
        self._send_json(
            200,
            {"ok": True, "expiresAt": expires_at},
            {"Set-Cookie": self._monitor_cookie_header(token, max_age)},
        )

    def _handle_monitor_logout(self) -> None:
        self.server.monitor_auth.revoke(self._monitor_cookie())
        self._send_json(
            200,
            {"ok": True},
            {"Set-Cookie": self._monitor_cookie_header("", 0)},
        )

    def _handle_monitor_snapshot(self) -> None:
        if not self._require_monitor_auth():
            return
        snapshot = self.server.store.monitor_snapshot()
        snapshot.update(
            {
                "ok": True,
                "service": "japt-chat",
                "version": 1,
                "serverTime": now_ms(),
                "uptimeSeconds": max(0, int(time.monotonic() - self.server.started_at)),
            }
        )
        self._send_json(200, snapshot)

    def do_GET(self) -> None:
        try:
            parsed = urlsplit(self.path)
            if parsed.path == "/api/v1/health":
                self._send_json(200, {"ok": True, "service": "japt-chat", "version": 1})
                return
            if parsed.path in ("/monitor", "/monitor/"):
                self._handle_monitor_page()
                return
            if parsed.path == "/monitor/api/snapshot":
                self._handle_monitor_snapshot()
                return
            if parsed.path == "/api/v1/chat/messages":
                self._handle_list_messages(parse_qs(parsed.query))
                return
            self._fail(404, "接口不存在")
        except Exception as exc:  # keep secrets and stack traces out of responses
            sys.stderr.write(f"[japt-chat] GET error: {type(exc).__name__}\n")
            self._fail(500, "聊天服务器暂时不可用，请稍后重试")

    def do_POST(self) -> None:
        try:
            path = urlsplit(self.path).path
            if path == "/api/v1/auth/login":
                self._handle_login()
            elif path == "/monitor/api/login":
                self._handle_monitor_login()
            elif path == "/monitor/api/logout":
                self._handle_monitor_logout()
            elif path == "/api/v1/chat/messages":
                self._handle_send_message()
            elif path == "/api/v1/chat/logout":
                self._handle_logout()
            else:
                self._fail(404, "接口不存在")
        except Exception as exc:
            sys.stderr.write(f"[japt-chat] POST error: {type(exc).__name__}\n")
            self._fail(500, "聊天服务器暂时不可用，请稍后重试")

    def do_PATCH(self) -> None:
        try:
            if urlsplit(self.path).path == "/api/v1/chat/me":
                self._handle_update_nickname()
            else:
                self._fail(404, "接口不存在")
        except Exception as exc:
            sys.stderr.write(f"[japt-chat] PATCH error: {type(exc).__name__}\n")
            self._fail(500, "聊天服务器暂时不可用，请稍后重试")

    def _handle_login(self) -> None:
        peer = self.client_address[0]
        if not self.server.throttle.allow(peer):
            self._fail(429, "尝试次数过多，请稍后再试", {"Retry-After": "300"})
            return
        payload = self._read_json()
        if payload is None:
            return
        password = payload.get("password")
        device_id = payload.get("deviceId")
        requested_nickname = payload.get("nickname")
        if not isinstance(password, str) or not password or len(password) > 256:
            self._fail(400, "请输入聊天密码")
            return
        if not isinstance(device_id, str) or not DEVICE_ID_RE.fullmatch(device_id):
            self._fail(400, "设备标识无效")
            return
        nickname = None
        if requested_nickname is not None:
            nickname = validate_nickname(requested_nickname)
            if nickname is None:
                self._fail(400, "昵称需为 1 至 16 个字符")
                return
        if not verify_password(password, self.server.config):
            self.server.throttle.record_failure(peer)
            self._fail(401, "密码不正确，请重新输入")
            return
        self.server.throttle.record_success(peer)
        token, expires_at, user = self.server.store.login(device_id, nickname)
        self._send_json(200, {"ok": True, "token": token, "expiresAt": expires_at, "user": user})

    def _handle_list_messages(self, query: dict[str, list[str]]) -> None:
        if self._require_auth() is None:
            return
        try:
            after_values = query.get("after")
            after_id = int(after_values[0]) if after_values else None
            if after_id is not None and after_id < 0:
                raise ValueError
            limit_values = query.get("limit")
            limit = int(limit_values[0]) if limit_values else 60
            if limit < 1 or limit > 100:
                raise ValueError
        except (ValueError, TypeError):
            self._fail(400, "查询参数无效")
            return
        messages = self.server.store.list_messages(after_id, limit)
        self._send_json(
            200,
            {
                "ok": True,
                "messages": messages,
                "online": self.server.store.online_count(),
                "serverTime": now_ms(),
            },
        )

    def _handle_send_message(self) -> None:
        auth = self._require_auth()
        if auth is None:
            return
        _, user = auth
        payload = self._read_json()
        if payload is None:
            return
        text = validate_message(payload.get("text"))
        if text is None:
            self._fail(400, "消息需为 1 至 500 个字符")
            return
        client_id = payload.get("clientId")
        if not isinstance(client_id, str) or not CLIENT_ID_RE.fullmatch(client_id):
            self._fail(400, "消息标识无效")
            return
        message = self.server.store.send_message(user["id"], client_id, text)
        self._send_json(200, {"ok": True, "message": message})

    def _handle_update_nickname(self) -> None:
        auth = self._require_auth()
        if auth is None:
            return
        _, user = auth
        payload = self._read_json()
        if payload is None:
            return
        nickname = validate_nickname(payload.get("nickname"))
        if nickname is None:
            self._fail(400, "昵称需为 1 至 16 个字符")
            return
        updated = self.server.store.update_nickname(user["id"], nickname)
        self._send_json(200, {"ok": True, "user": updated})

    def _handle_logout(self) -> None:
        auth = self._require_auth()
        if auth is None:
            return
        token, _ = auth
        self.server.store.logout(token)
        self._send_json(200, {"ok": True})


class ChatHTTPServer(ThreadingHTTPServer):
    allow_reuse_address = True
    daemon_threads = True
    request_queue_size = 128
    handshake_timeout = 5.0
    request_timeout = 20.0

    def __init__(
        self,
        address: tuple[str, int],
        store: ChatStore,
        config: dict,
        throttle: LoginThrottle | None = None,
        tls_context: ssl.SSLContext | None = None,
        monitor_auth: MonitorAuth | None = None,
        monitor_throttle: LoginThrottle | None = None,
    ):
        self.store = store
        self.config = config
        self.throttle = throttle or LoginThrottle()
        self.tls_context = tls_context
        self.monitor_auth = monitor_auth or MonitorAuth(config)
        self.monitor_throttle = monitor_throttle or LoginThrottle(max_failures=5, window_seconds=300)
        self.started_at = time.monotonic()
        super().__init__(address, ChatHandler)

    def process_request_thread(self, request, client_address) -> None:
        # TLS handshakes must never run in the accept loop. A scanner that opens
        # a TCP connection and never completes its handshake used to block the
        # single accepting thread indefinitely, making every real client fail.
        # Keep the listening socket in plaintext mode and wrap each accepted
        # socket inside its own worker thread with a bounded handshake timeout.
        stream = None
        try:
            request.settimeout(self.handshake_timeout)
            if self.tls_context is None:
                stream = request
            else:
                stream = self.tls_context.wrap_socket(request, server_side=True)
            stream.settimeout(self.request_timeout)
            self.finish_request(stream, client_address)
        except OSError:
            # Incomplete/invalid TLS handshakes, resets and idle clients are
            # expected on the public internet. Close just that connection.
            pass
        except Exception as exc:
            sys.stderr.write(f"[japt-chat] connection error: {type(exc).__name__}\n")
        finally:
            self.shutdown_request(stream or request)


def load_json(path: str | Path) -> dict:
    with open(path, "r", encoding="utf-8") as stream:
        data = json.load(stream)
    if not isinstance(data, dict):
        raise ValueError("配置格式不正确")
    return data


def write_private_json(path: str | Path, payload: dict) -> None:
    target = Path(path)
    target.parent.mkdir(parents=True, exist_ok=True)
    temp = target.with_suffix(target.suffix + ".tmp")
    temp.write_text(json.dumps(payload, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
    os.chmod(temp, 0o600)
    os.replace(temp, target)


def configure_password(config_path: str | Path, password: str, iterations: int = 210_000) -> None:
    if len(password) < 12:
        raise ValueError("聊天密码至少需要 12 个字符")
    salt = secrets.token_bytes(16).hex()
    config = load_json(config_path)
    config["password_salt"] = salt
    config["password_hash"] = hash_password(password, salt, iterations)
    config["pbkdf2_iterations"] = iterations
    write_private_json(config_path, config)


def configure_monitor_password(
    config_path: str | Path, password: str, iterations: int = 210_000
) -> None:
    """Set a dashboard-only administrator password without changing chat auth."""
    if len(password) < 12:
        raise ValueError("监控管理员密码至少需要 12 个字符")
    config = load_json(config_path)
    chat_keys = ("password_salt", "password_hash", "pbkdf2_iterations")
    if all(config.get(key) for key in chat_keys) and verify_password(password, config):
        raise ValueError("监控管理员密码不能与聊天共用密码相同")
    salt = secrets.token_bytes(16).hex()
    config["monitor_password_salt"] = salt
    config["monitor_password_hash"] = hash_password(password, salt, iterations)
    config["monitor_pbkdf2_iterations"] = iterations
    write_private_json(config_path, config)


def run(config_path: str | Path) -> None:
    config = load_json(config_path)
    base_dir = Path(config_path).resolve().parent.parent
    db_path = Path(config.get("db_path", str(base_dir / "data" / "chat.db")))
    db_path.parent.mkdir(parents=True, exist_ok=True)
    store = ChatStore(db_path)
    host = str(config.get("listen_host", "0.0.0.0"))
    port = int(config.get("listen_port", 443))
    context = ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER)
    context.minimum_version = ssl.TLSVersion.TLSv1_2
    context.load_cert_chain(
        certfile=config.get("tls_cert", str(base_dir / "tls" / "server.crt")),
        keyfile=config.get("tls_key", str(base_dir / "tls" / "server.key")),
    )
    httpd = ChatHTTPServer((host, port), store, config, tls_context=context)

    def stop(_signum, _frame):
        threading.Thread(target=httpd.shutdown, daemon=True).start()

    signal.signal(signal.SIGTERM, stop)
    signal.signal(signal.SIGINT, stop)
    sys.stderr.write(f"[japt-chat] listening on https://{host}:{port}\n")
    sys.stderr.flush()
    try:
        httpd.serve_forever(poll_interval=0.5)
    finally:
        httpd.server_close()


def main() -> None:
    parser = argparse.ArgumentParser(description="JAPT Pocket campus chat server")
    parser.add_argument("--config", default=os.environ.get("JAPT_CHAT_CONFIG", "/opt/japt-chat/config/config.json"))
    password_action = parser.add_mutually_exclusive_group()
    password_action.add_argument(
        "--set-password", action="store_true", help="interactively set/rotate the shared chat password"
    )
    password_action.add_argument(
        "--set-monitor-password",
        action="store_true",
        help="interactively set/rotate the separate monitoring dashboard administrator password",
    )
    parser.add_argument("--iterations", type=int, default=210_000)
    args = parser.parse_args()
    if args.set_password:
        first = getpass.getpass("New chat password (min 12 chars): ")
        second = getpass.getpass("Confirm password: ")
        if first != second:
            raise SystemExit("Passwords do not match")
        configure_password(args.config, first, args.iterations)
        print("Password updated. Restart japt-chat.service; existing sessions remain valid until expiry.")
        return
    if args.set_monitor_password:
        first = getpass.getpass("New monitoring administrator password (min 12 chars): ")
        second = getpass.getpass("Confirm monitoring administrator password: ")
        if first != second:
            raise SystemExit("Passwords do not match")
        try:
            configure_monitor_password(args.config, first, args.iterations)
        except ValueError as exc:
            raise SystemExit(str(exc)) from exc
        print(
            "Monitoring password updated. Restart japt-chat.service; "
            "chat sessions and the shared chat password are unchanged."
        )
        return
    run(args.config)


if __name__ == "__main__":
    main()
