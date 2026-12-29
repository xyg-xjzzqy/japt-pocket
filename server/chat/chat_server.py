#!/usr/bin/env python3
"""Small, dependency-free HTTPS chat backend for JAPT Pocket.

The server exposes one campus chat room. Chat access is requested with a
student id and device id, approved in the protected monitor dashboard and
checked again on every authenticated request. A unified student-id blacklist
overrides applications and revokes existing sessions immediately. Bearer
tokens are stored only as SHA-256 hashes in SQLite; the legacy shared chat
password no longer grants access.
"""

from __future__ import annotations

import argparse
import base64
import binascii
import getpass
import hashlib
import hmac
import http.client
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
import urllib.error
import urllib.request
import xml.etree.ElementTree as ET
from bisect import bisect_right
from collections import defaultdict, deque
from contextlib import contextmanager
from datetime import datetime, timedelta, timezone
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from http.cookies import CookieError, SimpleCookie
from pathlib import Path
from urllib.parse import parse_qs, urlencode, urlsplit

try:
    from exam_schedule import (
        ExamImportError,
        MAX_EXAM_XLSX_BYTES,
        filter_exams_for_student,
        find_best_matching_class_key,
        normalize_class_key,
        parse_exam_xlsx,
    )
    from validators import (
        AVATAR_DATA_URL_RE,
        CHINA_TZ,
        CLIENT_ID_RE,
        DEVICE_ID_RE,
        LEGACY_NICKNAME_RE,
        MAX_AVATAR_BYTES,
        MAX_DEVICE_ID_CHARS,
        MAX_MEDIA_GIF_BYTES,
        MAX_MEDIA_IMAGE_BYTES,
        MAX_MESSAGE_CHARS,
        MAX_NICKNAME_CHARS,
        MAX_REASON_CHARS,
        MAX_REPLY_PREVIEW_CHARS,
        STUDENT_ID_RE,
        USER_ID_RE,
        ApplicationNotFoundError,
        BlacklistNotFoundError,
        CasVerificationError,
        ChatAccessError,
        MessageForbiddenError,
        MessageNotFoundError,
        UserMutedError,
        UserNotFoundError,
        ValidationError,
        escape_like,
        format_media_preview,
        format_muted_until,
        hash_password,
        like_pattern,
        mask_device_id,
        now_ms,
        token_digest,
        validate_avatar,
        validate_device_id,
        validate_emoji_sticker,
        validate_media_bytes,
        validate_message,
        validate_nickname,
        validate_optional_caption,
        validate_reason,
        validate_student_id,
        verify_password,
    )
    from control_plane import (
        etag_matches,
        export_static_mirror,
        load_default_manifest,
        merge_stored_manifest,
        validate_and_merge_manifest,
    )
except ImportError:
    from .exam_schedule import (
        ExamImportError,
        MAX_EXAM_XLSX_BYTES,
        filter_exams_for_student,
        find_best_matching_class_key,
        normalize_class_key,
        parse_exam_xlsx,
    )
    from .validators import (
        AVATAR_DATA_URL_RE,
        CHINA_TZ,
        CLIENT_ID_RE,
        DEVICE_ID_RE,
        LEGACY_NICKNAME_RE,
        MAX_AVATAR_BYTES,
        MAX_DEVICE_ID_CHARS,
        MAX_MEDIA_GIF_BYTES,
        MAX_MEDIA_IMAGE_BYTES,
        MAX_MESSAGE_CHARS,
        MAX_NICKNAME_CHARS,
        MAX_REASON_CHARS,
        MAX_REPLY_PREVIEW_CHARS,
        STUDENT_ID_RE,
        USER_ID_RE,
        ApplicationNotFoundError,
        BlacklistNotFoundError,
        CasVerificationError,
        ChatAccessError,
        MessageForbiddenError,
        MessageNotFoundError,
        UserMutedError,
        UserNotFoundError,
        ValidationError,
        escape_like,
        format_media_preview,
        format_muted_until,
        hash_password,
        like_pattern,
        mask_device_id,
        now_ms,
        token_digest,
        validate_avatar,
        validate_device_id,
        validate_emoji_sticker,
        validate_media_bytes,
        validate_message,
        validate_nickname,
        validate_optional_caption,
        validate_reason,
        validate_student_id,
        verify_password,
    )
    from .control_plane import (
        etag_matches,
        export_static_mirror,
        load_default_manifest,
        merge_stored_manifest,
        validate_and_merge_manifest,
    )


MAX_BODY_BYTES = 65_536
MAX_EXAM_UPLOAD_BODY_BYTES = 12 * 1024 * 1024
MAX_CAS_RESPONSE_BYTES = 65_536
CAS_TICKET_RE = re.compile(r"^ST-[A-Za-z0-9._-]{8,512}$")
CAS_DEFAULT_VALIDATE_URL = "https://cas.japt.com.cn:6080/lyuapServer/p3/serviceValidate"
CAS_DEFAULT_SERVICE = "http://zhjz.japt.com.cn:14106/"
MEDIA_RETENTION_MS = 30 * 24 * 60 * 60 * 1000
MEDIA_CLEANUP_INTERVAL_MS = 6 * 60 * 60 * 1000
MEDIA_MIME_EXT = {
    "image/jpeg": ".jpg",
    "image/png": ".png",
    "image/webp": ".webp",
    "image/gif": ".gif",
}
ALLOWED_MESSAGE_TYPES = frozenset({"text", "image", "sticker", "emoji_sticker"})
MEDIA_ID_RE = re.compile(r"^m_[a-f0-9]{24}$")
MEDIA_DOWNLOAD_PATH_RE = re.compile(r"^/api/v1/chat/media/(m_[a-f0-9]{24})$")
SESSION_TTL_MS = 30 * 24 * 60 * 60 * 1000
ONLINE_WINDOW_MS = 120_000
LAST_SEEN_TOUCH_INTERVAL_MS = 15_000
_AUTH_CACHE_MAX = 512
_MSG_WINDOW_LIMIT = 200
_PATH_WRITE_LOCK = threading.Lock()
_PATH_WRITE_SEQ: dict[str, int] = {}
MONITOR_SESSION_COOKIE = "japt_monitor_session"
MONITOR_SESSION_TTL_MS = 8 * 60 * 60 * 1000
MONITOR_ONLINE_LIST_LIMIT = 100
MONITOR_RECENT_LIMIT = 50
MONITOR_ACTIVITY_MINUTES = 30
MONITOR_MESSAGE_LIMIT = 50
MAX_CHAT_USERS = 100
MAX_SEARCH_CHARS = 100
MAX_MUTE_MINUTES = 43_200
MAX_DELETE_IDS = 200
MAX_SQLITE_INT = 9_223_372_036_854_775_807
MESSAGE_RECALL_PATH_RE = re.compile(r"^/api/v1/chat/messages/([1-9][0-9]{0,17})/recall$")
MESSAGE_EDIT_PATH_RE = re.compile(r"^/api/v1/chat/messages/([1-9][0-9]{0,17})/edit$")
MESSAGE_REACTION_PATH_RE = re.compile(r"^/api/v1/chat/messages/([1-9][0-9]{0,17})/reactions$")
MONITOR_MUTE_PATH_RE = re.compile(r"^/monitor/api/users/(u_[A-Za-z0-9_-]{1,60})/mute$")
MONITOR_UNMUTE_PATH_RE = re.compile(r"^/monitor/api/users/(u_[A-Za-z0-9_-]{1,60})/unmute$")
ALLOWED_REACTION_EMOJIS = ("👍", "❤️", "😂", "😮", "😢", "🔥", "🎉", "👏")
ALLOWED_REACTION_SET = frozenset(ALLOWED_REACTION_EMOJIS)
ALLOWED_REACTION_ORDER = {emoji: idx for idx, emoji in enumerate(ALLOWED_REACTION_EMOJIS)}


class _RejectCasRedirect(urllib.request.HTTPRedirectHandler):
    """Never forward a ticket-bearing validation request to another URL."""

    def redirect_request(self, req, fp, code, msg, headers, newurl):
        return None


class CasIdentityVerifier:
    """Validate a one-time CAS service ticket directly with the school IdP.

    The browser/app never gets to assert an arbitrary student id: the server
    redeems the ticket for the fixed portal service and compares CAS's returned
    principal with the claimed id. The ticket is consumed by CAS on success.
    """

    def __init__(
        self,
        validate_url: str = CAS_DEFAULT_VALIDATE_URL,
        service: str = CAS_DEFAULT_SERVICE,
        timeout_seconds: float = 8.0,
    ):
        self.validate_url = validate_url
        self.service = service
        self.timeout_seconds = timeout_seconds
        self._opener = urllib.request.build_opener(_RejectCasRedirect())

    def verify(self, ticket: object, claimed_student_id: object) -> str:
        claimed = validate_student_id(claimed_student_id)
        if not isinstance(ticket, str) or CAS_TICKET_RE.fullmatch(ticket.strip()) is None:
            raise CasVerificationError("请重新登录统一身份认证后再试")
        query = urlencode({"service": self.service, "ticket": ticket.strip()})
        separator = "&" if "?" in self.validate_url else "?"
        request = urllib.request.Request(
            self.validate_url + separator + query,
            headers={"Accept": "application/xml", "User-Agent": "JAPT-Chat-CAS-Verifier/1.0"},
            method="GET",
        )
        try:
            with self._opener.open(request, timeout=self.timeout_seconds) as response:
                # urllib follows only IdP-controlled redirects; read with a hard
                # cap so a broken response cannot exhaust the worker.
                raw = response.read(MAX_CAS_RESPONSE_BYTES + 1)
        except (urllib.error.URLError, TimeoutError, OSError, http.client.HTTPException) as exc:
            sys.stderr.write(f"[japt-chat] CAS validation unavailable: {type(exc).__name__}\n")
            raise CasVerificationError("暂时无法验证统一身份认证，请稍后重试", 503) from exc
        if len(raw) > MAX_CAS_RESPONSE_BYTES:
            raise CasVerificationError("统一身份认证响应异常，请稍后重试", 503)
        try:
            text = raw.decode("utf-8", errors="strict")
        except UnicodeDecodeError as exc:
            raise CasVerificationError("统一身份认证响应异常，请稍后重试", 503) from exc
        if "<!DOCTYPE" in text.upper() or "<!ENTITY" in text.upper():
            raise CasVerificationError("统一身份认证响应异常，请稍后重试", 503)
        try:
            root = ET.fromstring(text)
        except ET.ParseError as exc:
            raise CasVerificationError("统一身份认证响应异常，请稍后重试", 503) from exc
        namespace = "{http://www.yale.edu/tp/cas}"
        if root.find(f".//{namespace}authenticationFailure") is not None:
            raise CasVerificationError("统一身份认证已过期，请重新登录后再试")
        user_node = root.find(f".//{namespace}authenticationSuccess/{namespace}user")
        if user_node is None or not user_node.text or not user_node.text.strip():
            raise CasVerificationError("统一身份认证响应异常，请稍后重试", 503)
        try:
            verified = validate_student_id(user_node.text.strip())
        except ValidationError as exc:
            raise CasVerificationError("统一身份认证响应异常，请稍后重试", 503) from exc
        if not hmac.compare_digest(verified.casefold(), claimed.casefold()):
            raise CasVerificationError("学号与统一身份认证不一致，请重新登录统一身份认证", 403)
        return verified


class ChatStore:
    _MESSAGE_SELECT = (
        "SELECT m.id, m.sender_id, u.nickname AS sender_name, m.text, m.sent_at, "
        "m.revision, m.recalled_at, m.recalled_by, "
        "m.reply_to_id, m.reply_preview_sender, m.reply_preview_text, m.edited_at, "
        "m.msg_type, m.media_id, m.media_mime, m.media_width, m.media_height "
        "FROM messages m JOIN users u ON u.id = m.sender_id "
    )

    def __init__(self, db_path: str | Path):
        self.db_path = str(db_path)
        self._canon_path = os.path.abspath(self.db_path)
        self._wal_path = self.db_path + "-wal"
        self._media_dir = Path(self._canon_path).parent / "media"
        self._last_media_cleanup_ms = 0
        self._cache_lock = threading.Lock()
        self._auth_cache: dict[str, tuple[tuple[int, int, int, int, int], dict, int, int]] = {}
        self._msg_cache: tuple[
            tuple[int, int, int, int, int],
            int,
            int,
            list[dict],
            list[int],
            bool,
            dict[int, list[tuple[str, frozenset[str]]]],
            dict | None,
        ] | None = None
        self.init_schema()

    def _path_seq(self) -> int:
        with _PATH_WRITE_LOCK:
            return _PATH_WRITE_SEQ.get(self._canon_path, 0)

    def _bump_path_seq(self) -> int:
        with _PATH_WRITE_LOCK:
            seq = _PATH_WRITE_SEQ.get(self._canon_path, 0) + 1
            _PATH_WRITE_SEQ[self._canon_path] = seq
        with self._cache_lock:
            self._auth_cache.clear()
            self._msg_cache = None
        return seq

    def _db_sig(self) -> tuple[int, int, int, int, int]:
        seq = self._path_seq()
        try:
            st_db = os.stat(self.db_path)
            db_m, db_s = st_db.st_mtime_ns, st_db.st_size
        except OSError:
            db_m, db_s = 0, 0
        try:
            st_wal = os.stat(self._wal_path)
            wal_m, wal_s = st_wal.st_mtime_ns, st_wal.st_size
        except OSError:
            wal_m, wal_s = 0, 0
        return (seq, db_m, db_s, wal_m, wal_s)

    @contextmanager
    def connection(self):
        conn = sqlite3.connect(self.db_path, timeout=15.0, isolation_level=None)
        conn.row_factory = sqlite3.Row
        try:
            conn.execute("PRAGMA busy_timeout=15000")
            conn.execute("PRAGMA foreign_keys=ON")
            conn.execute("PRAGMA synchronous=NORMAL")
            conn.execute("PRAGMA temp_store=MEMORY")
            yield conn
            conn.commit()
        except Exception:
            conn.rollback()
            raise
        finally:
            conn.close()

    @contextmanager
    def _write_transaction(self):
        """Serialize every write (especially revision allocation) up front."""
        try:
            with self.connection() as conn:
                conn.execute("BEGIN IMMEDIATE")
                yield conn
        finally:
            self._bump_path_seq()

    @staticmethod
    def _ensure_column(conn: sqlite3.Connection, table: str, column: str, definition: str) -> None:
        columns = {row["name"] for row in conn.execute(f"PRAGMA table_info({table})").fetchall()}
        if column not in columns:
            conn.execute(f"ALTER TABLE {table} ADD COLUMN {column} {definition}")

    def init_schema(self) -> None:
        with self.connection() as conn:
            conn.execute("PRAGMA journal_mode=WAL")
            conn.execute("BEGIN IMMEDIATE")
            conn.execute(
                """
                CREATE TABLE IF NOT EXISTS users (
                    id TEXT PRIMARY KEY,
                    nickname TEXT NOT NULL,
                    created_at INTEGER NOT NULL,
                    last_seen INTEGER NOT NULL,
                    avatar TEXT NOT NULL DEFAULT '',
                    avatar_version INTEGER NOT NULL DEFAULT 0,
                    muted_until INTEGER NOT NULL DEFAULT 0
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
                    recalled_at INTEGER,
                    recalled_by TEXT,
                    revision INTEGER NOT NULL DEFAULT 0,
                    UNIQUE(sender_id, client_id)
                )
                """
            )
            conn.execute(
                """
                CREATE TABLE IF NOT EXISTS meta (
                    key TEXT PRIMARY KEY,
                    value INTEGER NOT NULL
                )
                """
            )
            conn.execute(
                """
                CREATE TABLE IF NOT EXISTS chat_applications (
                    id INTEGER PRIMARY KEY AUTOINCREMENT,
                    student_id TEXT NOT NULL UNIQUE COLLATE NOCASE,
                    device_id TEXT NOT NULL,
                    status TEXT NOT NULL DEFAULT 'pending'
                        CHECK(status IN ('pending', 'approved', 'rejected')),
                    created_at INTEGER NOT NULL,
                    updated_at INTEGER NOT NULL,
                    reviewed_at INTEGER,
                    reviewed_by TEXT,
                    reject_reason TEXT
                )
                """
            )
            conn.execute(
                """
                CREATE TABLE IF NOT EXISTS chat_blacklist (
                    student_id TEXT PRIMARY KEY COLLATE NOCASE,
                    reason TEXT NOT NULL,
                    added_by TEXT NOT NULL,
                    added_at INTEGER NOT NULL,
                    removed_by TEXT,
                    removed_at INTEGER,
                    updated_at INTEGER NOT NULL
                )
                """
            )
            conn.execute(
                """
                CREATE TABLE IF NOT EXISTS audit_logs (
                    id INTEGER PRIMARY KEY AUTOINCREMENT,
                    action TEXT NOT NULL,
                    student_id TEXT NOT NULL COLLATE NOCASE,
                    operator TEXT NOT NULL,
                    reason TEXT,
                    created_at INTEGER NOT NULL,
                    detail TEXT
                )
                """
            )
            conn.execute(
                """
                CREATE TABLE IF NOT EXISTS exam_batches (
                    id INTEGER PRIMARY KEY AUTOINCREMENT,
                    term TEXT NOT NULL,
                    filename TEXT NOT NULL,
                    row_count INTEGER NOT NULL,
                    class_count INTEGER NOT NULL,
                    uploaded_by TEXT NOT NULL,
                    uploaded_at INTEGER NOT NULL
                )
                """
            )
            conn.execute(
                """
                CREATE TABLE IF NOT EXISTS exam_entries (
                    id INTEGER PRIMARY KEY AUTOINCREMENT,
                    batch_id INTEGER NOT NULL REFERENCES exam_batches(id) ON DELETE CASCADE,
                    source_key TEXT NOT NULL,
                    class_name TEXT NOT NULL,
                    class_key TEXT NOT NULL,
                    student_count TEXT NOT NULL DEFAULT '',
                    course_name TEXT NOT NULL,
                    teacher TEXT NOT NULL DEFAULT '',
                    exam_date TEXT NOT NULL,
                    week_no TEXT NOT NULL DEFAULT '',
                    weekday TEXT NOT NULL DEFAULT '',
                    time_range TEXT NOT NULL DEFAULT '',
                    start_time TEXT NOT NULL DEFAULT '',
                    room_primary TEXT NOT NULL DEFAULT '',
                    room_secondary TEXT NOT NULL DEFAULT '',
                    note TEXT NOT NULL DEFAULT ''
                )
                """
            )
            conn.execute(
                """
                CREATE TABLE IF NOT EXISTS app_announcements (
                    id INTEGER PRIMARY KEY AUTOINCREMENT,
                    title TEXT NOT NULL,
                    content TEXT NOT NULL,
                    level TEXT NOT NULL DEFAULT 'info',
                    pinned INTEGER NOT NULL DEFAULT 0,
                    active INTEGER NOT NULL DEFAULT 1,
                    action_label TEXT NOT NULL DEFAULT '',
                    action_url TEXT NOT NULL DEFAULT '',
                    created_by TEXT NOT NULL DEFAULT '',
                    created_at INTEGER NOT NULL,
                    updated_at INTEGER NOT NULL
                )
                """
            )
            conn.execute(
                """
                CREATE TABLE IF NOT EXISTS control_plane_state (
                    id INTEGER PRIMARY KEY CHECK(id = 1),
                    revision TEXT NOT NULL,
                    manifest_json TEXT NOT NULL,
                    updated_by TEXT NOT NULL DEFAULT '',
                    updated_at INTEGER NOT NULL
                )
                """
            )
            # Existing production databases predate avatars, mutes, recalls and
            # sync revisions. Add each column independently without rebuilding
            # tables, so old rows and references remain intact.
            self._ensure_column(conn, "users", "avatar", "TEXT NOT NULL DEFAULT ''")
            self._ensure_column(conn, "users", "avatar_version", "INTEGER NOT NULL DEFAULT 0")
            self._ensure_column(conn, "users", "muted_until", "INTEGER NOT NULL DEFAULT 0")
            self._ensure_column(conn, "users", "student_id", "TEXT COLLATE NOCASE")
            self._ensure_column(conn, "sessions", "device_id", "TEXT")
            self._ensure_column(conn, "messages", "recalled_at", "INTEGER")
            self._ensure_column(conn, "messages", "recalled_by", "TEXT")
            self._ensure_column(conn, "messages", "revision", "INTEGER NOT NULL DEFAULT 0")
            self._ensure_column(conn, "messages", "reply_to_id", "INTEGER")
            self._ensure_column(conn, "messages", "reply_preview_sender", "TEXT NOT NULL DEFAULT ''")
            self._ensure_column(conn, "messages", "reply_preview_text", "TEXT NOT NULL DEFAULT ''")
            self._ensure_column(conn, "messages", "edited_at", "INTEGER")
            self._ensure_column(conn, "messages", "msg_type", "TEXT NOT NULL DEFAULT 'text'")
            self._ensure_column(conn, "messages", "media_id", "TEXT")
            self._ensure_column(conn, "messages", "media_mime", "TEXT NOT NULL DEFAULT ''")
            self._ensure_column(conn, "messages", "media_width", "INTEGER NOT NULL DEFAULT 0")
            self._ensure_column(conn, "messages", "media_height", "INTEGER NOT NULL DEFAULT 0")
            conn.execute(
                """
                CREATE TABLE IF NOT EXISTS chat_media (
                    id TEXT PRIMARY KEY,
                    uploader_id TEXT NOT NULL REFERENCES users(id) ON DELETE CASCADE,
                    mime TEXT NOT NULL,
                    size_bytes INTEGER NOT NULL,
                    width INTEGER NOT NULL DEFAULT 0,
                    height INTEGER NOT NULL DEFAULT 0,
                    kind TEXT NOT NULL DEFAULT 'image',
                    created_at INTEGER NOT NULL
                )
                """
            )
            conn.execute(
                "CREATE INDEX IF NOT EXISTS idx_chat_media_created ON chat_media(created_at)"
            )
            conn.execute(
                """
                CREATE TABLE IF NOT EXISTS message_reactions (
                    message_id INTEGER NOT NULL REFERENCES messages(id) ON DELETE CASCADE,
                    user_id TEXT NOT NULL REFERENCES users(id) ON DELETE CASCADE,
                    emoji TEXT NOT NULL,
                    created_at INTEGER NOT NULL,
                    PRIMARY KEY (message_id, user_id, emoji)
                )
                """
            )
            conn.execute(
                "CREATE INDEX IF NOT EXISTS idx_reactions_message ON message_reactions(message_id)"
            )

            conn.execute("INSERT OR IGNORE INTO meta(key, value) VALUES('message_revision', 0)")
            conn.execute("INSERT OR IGNORE INTO meta(key, value) VALUES('reset_epoch', 0)")
            conn.execute("INSERT OR IGNORE INTO meta(key, value) VALUES('pinned_message_id', 0)")
            # Backfill only legacy rows (new messages always carry revision >= 1).
            conn.execute("UPDATE messages SET revision = id WHERE revision = 0")
            used_row = conn.execute(
                """
                SELECT COALESCE(MAX(revision), 0) AS max_revision,
                       COALESCE(MAX(id), 0) AS max_id
                FROM messages
                """
            ).fetchone()
            used = max(int(used_row["max_revision"]), int(used_row["max_id"]))
            # Never lower a revision high-water mark on restart (recalls/deletes
            # can push it above both max(id) and the rows that still exist).
            conn.execute(
                "UPDATE meta SET value = MAX(value, ?) WHERE key = 'message_revision'",
                (used,),
            )
            conn.execute("UPDATE meta SET value = MAX(value, 0) WHERE key = 'reset_epoch'")
            conn.execute("CREATE INDEX IF NOT EXISTS idx_sessions_user ON sessions(user_id)")
            conn.execute("CREATE INDEX IF NOT EXISTS idx_messages_sent ON messages(sent_at)")
            conn.execute(
                "CREATE UNIQUE INDEX IF NOT EXISTS idx_users_student "
                "ON users(student_id) WHERE student_id IS NOT NULL"
            )
            conn.execute(
                "CREATE INDEX IF NOT EXISTS idx_applications_status "
                "ON chat_applications(status, updated_at)"
            )
            conn.execute(
                "CREATE INDEX IF NOT EXISTS idx_audit_student "
                "ON audit_logs(student_id, created_at)"
            )
            conn.execute(
                "CREATE UNIQUE INDEX IF NOT EXISTS idx_messages_revision ON messages(revision)"
            )
            conn.execute(
                "CREATE INDEX IF NOT EXISTS idx_exam_entries_class_key "
                "ON exam_entries(class_key, exam_date, start_time)"
            )
            # Pre-approval sessions were keyed only by device hash. They have no
            # approved student binding, so they can never authenticate again.
            conn.execute("DELETE FROM sessions WHERE device_id IS NULL")

    @staticmethod
    def _user_id(device_id: str) -> str:
        """Legacy device-hash id, kept only to recognize old rows."""
        return "u_" + hashlib.sha256(("japt-chat:" + device_id).encode("utf-8")).hexdigest()[:24]

    @staticmethod
    def _student_user_id(student_id: str) -> str:
        return "u_" + hashlib.sha256(
            ("japt-chat-student:" + student_id).encode("utf-8")
        ).hexdigest()[:24]

    @staticmethod
    def _application_row(row: sqlite3.Row, blacklisted: bool = False) -> dict:
        return {
            "id": int(row["id"]),
            "student_id": row["student_id"],
            # The dashboard and clients only need a fingerprint for support;
            # the complete device id never leaves the server.
            "device_id": mask_device_id(str(row["device_id"])),
            "status": row["status"],
            "created_at": int(row["created_at"]),
            "updated_at": int(row["updated_at"]),
            "reviewed_at": int(row["reviewed_at"]) if row["reviewed_at"] is not None else None,
            "reviewed_by": row["reviewed_by"],
            "reject_reason": row["reject_reason"],
            "blacklisted": bool(blacklisted),
        }

    @staticmethod
    def _blacklist_row(row: sqlite3.Row) -> dict:
        return {
            "student_id": row["student_id"],
            "reason": row["reason"],
            "added_by": row["added_by"],
            "added_at": int(row["added_at"]),
            "removed_by": row["removed_by"],
            "removed_at": int(row["removed_at"]) if row["removed_at"] is not None else None,
            "updated_at": int(row["updated_at"]),
        }

    @staticmethod
    def _audit_row(row: sqlite3.Row) -> dict:
        detail = None
        if row["detail"]:
            try:
                detail = json.loads(row["detail"])
            except (TypeError, ValueError):
                detail = row["detail"]
        return {
            "id": int(row["id"]),
            "action": row["action"],
            "student_id": row["student_id"],
            "operator": row["operator"],
            "reason": row["reason"],
            "created_at": int(row["created_at"]),
            "detail": detail,
        }

    def _audit(
        self,
        conn: sqlite3.Connection,
        *,
        action: str,
        student_id: str,
        operator: str,
        reason: str | None,
        created_at: int,
        detail: dict | None = None,
        session_ref: str | None = None,
    ) -> None:
        payload = dict(detail or {})
        if session_ref:
            payload["sessionRef"] = session_ref
        conn.execute(
            """
            INSERT INTO audit_logs(action, student_id, operator, reason, created_at, detail)
            VALUES(?,?,?,?,?,?)
            """,
            (
                action,
                student_id,
                operator,
                reason,
                created_at,
                json.dumps(payload, ensure_ascii=False, separators=(",", ":")) if payload else None,
            ),
        )

    @staticmethod
    def _user_row(row: sqlite3.Row) -> dict:
        return {
            "id": row["id"],
            "nickname": row["nickname"],
            "avatar": row["avatar"],
            "avatarVersion": int(row["avatar_version"]),
            "mutedUntil": int(row["muted_until"]),
        }

    @staticmethod
    def _monitor_user_row(row: sqlite3.Row) -> dict:
        return {
            "id": row["id"],
            "nickname": row["nickname"],
            "avatarVersion": int(row["avatar_version"]),
            "mutedUntil": int(row["muted_until"]),
            "lastSeen": int(row["last_seen"]),
        }

    @staticmethod
    def _format_reactions(
        raw_reactions: list[tuple[str, frozenset[str]]] | None,
        viewer_id: str | None,
    ) -> list[dict]:
        if not raw_reactions:
            return []
        return [
            {
                "emoji": emoji,
                "count": len(users),
                "me": bool(viewer_id and viewer_id in users),
            }
            for emoji, users in raw_reactions
            if users
        ]

    @staticmethod
    def _load_reactions_raw(
        conn: sqlite3.Connection, message_ids: list[int]
    ) -> dict[int, list[tuple[str, frozenset[str]]]]:
        if not message_ids:
            return {}
        unique_ids = list(dict.fromkeys(message_ids))
        placeholders = ",".join("?" for _ in unique_ids)
        rows = conn.execute(
            f"""
            SELECT message_id, emoji, user_id
            FROM message_reactions
            WHERE message_id IN ({placeholders})
            ORDER BY created_at ASC
            """,
            tuple(unique_ids),
        ).fetchall()
        grouped: dict[int, dict[str, set[str]]] = defaultdict(lambda: defaultdict(set))
        for r in rows:
            grouped[int(r["message_id"])][r["emoji"]].add(r["user_id"])
        out: dict[int, list[tuple[str, frozenset[str]]]] = {}
        for mid, emoji_map in grouped.items():
            ordered = sorted(
                ((emoji, frozenset(users)) for emoji, users in emoji_map.items()),
                key=lambda item: (-len(item[1]), ALLOWED_REACTION_ORDER.get(item[0], 99)),
            )
            out[mid] = ordered
        return out

    def _fetch_pinned_summary(self, conn: sqlite3.Connection) -> dict | None:
        meta_row = conn.execute(
            "SELECT value FROM meta WHERE key = 'pinned_message_id'"
        ).fetchone()
        pin_id = int(meta_row["value"]) if meta_row is not None else 0
        if pin_id <= 0:
            return None
        row = conn.execute(
            """
            SELECT m.id, u.nickname AS sender_name, m.text, m.recalled_at, m.msg_type
            FROM messages m JOIN users u ON u.id = m.sender_id
            WHERE m.id = ?
            """,
            (pin_id,),
        ).fetchone()
        if row is None or row["recalled_at"] is not None:
            return None
        preview = format_media_preview(row["msg_type"] or "text", row["text"] or "")
        return {
            "id": int(row["id"]),
            "senderName": row["sender_name"],
            "text": preview,
        }

    @staticmethod
    def _message_row(row: sqlite3.Row, reactions: list[dict] | None = None) -> dict:
        recalled_at = int(row["recalled_at"]) if row["recalled_at"] is not None else None
        reply_to_id = int(row["reply_to_id"]) if row["reply_to_id"] is not None else None
        edited_at = int(row["edited_at"]) if row["edited_at"] is not None else None
        reply_to = (
            {
                "id": reply_to_id,
                "senderName": row["reply_preview_sender"] or "",
                "text": row["reply_preview_text"] or "",
            }
            if reply_to_id is not None and recalled_at is None
            else None
        )
        msg_type = "text" if recalled_at is not None else (row["msg_type"] or "text")
        return {
            "id": int(row["id"]),
            "senderId": row["sender_id"],
            "senderName": row["sender_name"],
            "text": row["text"],
            "sentAt": int(row["sent_at"]),
            "revision": int(row["revision"]),
            "recalled": recalled_at is not None,
            "recalledAt": recalled_at,
            "recalledBy": row["recalled_by"] if recalled_at is not None else None,
            "replyTo": reply_to,
            "editedAt": edited_at if recalled_at is None else None,
            "reactions": [] if recalled_at is not None else list(reactions or ()),
            "msgType": msg_type,
            "mediaId": None if recalled_at is not None else row["media_id"],
            "mediaMime": "" if recalled_at is not None else (row["media_mime"] or ""),
            "mediaWidth": 0 if recalled_at is not None else int(row["media_width"] or 0),
            "mediaHeight": 0 if recalled_at is not None else int(row["media_height"] or 0),
        }

    def _fetch_message(
        self,
        conn: sqlite3.Connection,
        message_id: int,
        viewer_id: str | None = None,
    ) -> dict | None:
        row = conn.execute(
            self._MESSAGE_SELECT + "WHERE m.id = ?",
            (message_id,),
        ).fetchone()
        if row is None:
            return None
        reactions_raw = self._load_reactions_raw(conn, [message_id]).get(message_id)
        return self._message_row(row, self._format_reactions(reactions_raw, viewer_id))

    def _next_revision(self, conn: sqlite3.Connection) -> int:
        row = conn.execute("SELECT value FROM meta WHERE key = 'message_revision'").fetchone()
        current = int(row["value"]) if row is not None else 0
        max_row = conn.execute(
            "SELECT COALESCE(MAX(revision), 0) AS max_revision FROM messages"
        ).fetchone()
        next_revision = max(current, int(max_row["max_revision"])) + 1
        conn.execute(
            """
            INSERT INTO meta(key, value) VALUES('message_revision', ?)
            ON CONFLICT(key) DO UPDATE SET value = excluded.value
            """,
            (next_revision,),
        )
        return next_revision

    def _fetch_application(
        self, conn: sqlite3.Connection, student_id: str
    ) -> sqlite3.Row | None:
        return conn.execute(
            "SELECT * FROM chat_applications WHERE student_id = ?",
            (student_id,),
        ).fetchone()

    def _ensure_approved_user(
        self,
        conn: sqlite3.Connection,
        student_id: str,
        now: int,
        device_id: str | None = None,
    ) -> dict:
        """Create or reuse the stable user row for an approved student.

        A device that already used the old password-based chat has a legacy
        account keyed by its device id. When the same device applies and is
        approved, bind that existing account to the student instead of making
        a blank duplicate. For applications approved by an earlier build of
        the student flow, merge the legacy history/profile into the canonical
        student account. Existing message history is never deleted.
        """
        fields = """
            id, nickname, avatar, avatar_version, muted_until, student_id, created_at
        """
        user_id = self._student_user_id(student_id)
        default_nickname = "同学" + (student_id[-4:] if len(student_id) > 4 else "")
        bound = conn.execute(
            f"SELECT {fields} FROM users WHERE student_id = ?",
            (student_id,),
        ).fetchone()
        legacy_id = self._user_id(device_id) if device_id else None
        if bound is not None:
            # If a previous build approved this student and created the
            # canonical row before legacy continuity was restored, fold the
            # old device account into that row now.
            if device_id and bound["id"] == user_id and legacy_id != user_id:
                legacy = conn.execute(
                    f"SELECT {fields} FROM users WHERE id = ?", (legacy_id,)
                ).fetchone()
                if legacy is not None and legacy["student_id"] is None:
                    self._merge_legacy_user(
                        conn, legacy, bound, user_id, default_nickname
                    )
                    bound = conn.execute(
                        f"SELECT {fields} FROM users WHERE id = ?", (user_id,)
                    ).fetchone()
            return self._user_row(bound)

        # First approval on the device that owned a legacy account: keep the
        # exact old row (and therefore every message's sender_id).
        if device_id and legacy_id != user_id:
            legacy = conn.execute(
                f"SELECT {fields} FROM users WHERE id = ?", (legacy_id,)
            ).fetchone()
            if legacy is not None and legacy["student_id"] is None:
                conn.execute(
                    "UPDATE users SET student_id = ? WHERE id = ?",
                    (student_id, legacy_id),
                )
                return self._user_row(legacy)

        row = conn.execute(
            f"SELECT {fields} FROM users WHERE id = ?", (user_id,)
        ).fetchone()
        if row is not None:
            if row["student_id"] is not None and str(row["student_id"]).casefold() != student_id.casefold():
                raise RuntimeError("user id is bound to a different student")
            if row["student_id"] is None:
                conn.execute(
                    "UPDATE users SET student_id = ? WHERE id = ?", (student_id, user_id)
                )
            return self._user_row(row)

        # A four-character student id would otherwise be disclosed in full
        # to other chat users; keep those default names generic.
        conn.execute(
            """
            INSERT INTO users(id, nickname, created_at, last_seen, student_id)
            VALUES(?,?,?,?,?)
            """,
            (user_id, default_nickname, now, now, student_id),
        )
        row = conn.execute(
            f"SELECT {fields} FROM users WHERE id = ?", (user_id,)
        ).fetchone()
        return self._user_row(row)

    @staticmethod
    def _merge_legacy_user(
        conn: sqlite3.Connection,
        legacy: sqlite3.Row,
        canonical: sqlite3.Row,
        canonical_id: str,
        default_nickname: str,
    ) -> None:
        legacy_id = legacy["id"]
        # Move every old message, preserving ids, timestamps and revisions.
        # Rename only an idempotency-key collision so the move cannot abort.
        conn.execute(
            """
            UPDATE messages
            SET client_id = client_id || '#legacy-' || id
            WHERE sender_id = ?
              AND EXISTS (
                  SELECT 1 FROM messages newer
                  WHERE newer.sender_id = ? AND newer.client_id = messages.client_id
              )
            """,
            (legacy_id, canonical_id),
        )
        conn.execute(
            "UPDATE messages SET sender_id = ? WHERE sender_id = ?",
            (canonical_id, legacy_id),
        )
        # Carry the old profile forward only when the newly-created canonical
        # account still has untouched defaults; do not overwrite newer edits.
        nickname = canonical["nickname"]
        avatar = canonical["avatar"]
        avatar_version = int(canonical["avatar_version"])
        if canonical["nickname"] == default_nickname and legacy["nickname"]:
            nickname = legacy["nickname"]
        if not canonical["avatar"] and legacy["avatar"]:
            avatar = legacy["avatar"]
            avatar_version = int(legacy["avatar_version"])
        conn.execute(
            """
            UPDATE users
            SET nickname = ?, avatar = ?, avatar_version = ?,
                muted_until = MAX(muted_until, ?), created_at = MIN(created_at, ?)
            WHERE id = ?
            """,
            (
                nickname,
                avatar,
                avatar_version,
                int(legacy["muted_until"]),
                int(legacy["created_at"]),
                canonical_id,
            ),
        )
        # Old device sessions are not inherited. Canonical sessions remain
        # valid and now resolve to the merged history on their next request.
        conn.execute("DELETE FROM sessions WHERE user_id = ?", (legacy_id,))
        conn.execute("DELETE FROM users WHERE id = ?", (legacy_id,))

    def _revoke_student_sessions(self, conn: sqlite3.Connection, student_id: str) -> int:
        app = self._fetch_application(conn, student_id)
        canonical = app["student_id"] if app is not None else student_id
        user_ids = {self._student_user_id(canonical)}
        for row in conn.execute(
            "SELECT id FROM users WHERE student_id = ?", (canonical,)
        ).fetchall():
            user_ids.add(row["id"])
        placeholders = ",".join("?" for _ in user_ids)
        cursor = conn.execute(
            f"DELETE FROM sessions WHERE user_id IN ({placeholders})",
            tuple(user_ids),
        )
        return max(0, int(cursor.rowcount))

    def _enter_in_transaction(
        self,
        conn: sqlite3.Connection,
        student_id: str,
        device_id: str,
        requested_nickname: str | None,
        ttl_ms: int,
        now: int,
    ) -> tuple[str, int, dict]:
        black = conn.execute(
            "SELECT 1 FROM chat_blacklist WHERE student_id = ?", (student_id,)
        ).fetchone()
        if black is not None:
            raise ChatAccessError("blacklisted", "拒绝开启聊天功能")
        app = self._fetch_application(conn, student_id)
        if app is None:
            raise ChatAccessError("none", "请先申请开通聊天功能")
        status = app["status"]
        if status == "pending":
            raise ChatAccessError("pending", "聊天功能申请正在审核中，请耐心等待")
        if status == "rejected":
            raise ChatAccessError("rejected", "聊天功能申请未通过，可重新提交申请")
        if status != "approved":
            raise ChatAccessError("none", "请先申请开通聊天功能")
        if not hmac.compare_digest(str(app["device_id"]), device_id):
            raise ChatAccessError("device_mismatch", "该学号已在其他设备申请开通聊天功能")
        user = self._ensure_approved_user(
            conn, app["student_id"], now, device_id=str(app["device_id"])
        )
        if requested_nickname is not None:
            conn.execute(
                "UPDATE users SET nickname = ?, last_seen = ? WHERE id = ?",
                (requested_nickname, now, user["id"]),
            )
            row = conn.execute(
                """
                SELECT id, nickname, avatar, avatar_version, muted_until
                FROM users WHERE id = ?
                """,
                (user["id"],),
            ).fetchone()
            user = self._user_row(row)
        else:
            conn.execute("UPDATE users SET last_seen = ? WHERE id = ?", (now, user["id"]))
        conn.execute("DELETE FROM sessions WHERE expires_at <= ?", (now,))
        token = secrets.token_urlsafe(32)
        expires_at = now + ttl_ms
        conn.execute(
            """
            INSERT INTO sessions(token_hash, user_id, device_id, created_at, expires_at, last_seen)
            VALUES(?,?,?,?,?,?)
            """,
            (token_digest(token), user["id"], device_id, now, expires_at, now),
        )
        return token, expires_at, user

    def login(
        self,
        student_id: str,
        device_id: str,
        requested_nickname: str | None = None,
        ttl_ms: int = SESSION_TTL_MS,
    ) -> tuple[str, int, dict]:
        """Issue a session only for an approved, non-blacklisted binding."""
        student_id = validate_student_id(student_id)
        device_id = validate_device_id(device_id)
        if requested_nickname is not None:
            requested_nickname = validate_nickname(requested_nickname)
            if requested_nickname is None:
                raise ValidationError("昵称需为 1 至 16 个字符")
        now = now_ms()
        with self._write_transaction() as conn:
            return self._enter_in_transaction(
                conn, student_id, device_id, requested_nickname, ttl_ms, now
            )

    def enter_chat(self, student_id: str, device_id: str) -> tuple[str, int, dict]:
        return self.login(student_id, device_id)

    def authenticate_detail(self, token: str) -> tuple[dict | None, str]:
        if not token or len(token) > 200:
            return None, "invalid"
        now = now_ms()
        digest = token_digest(token)
        sig = self._db_sig()
        with self._cache_lock:
            cached = self._auth_cache.get(digest)
        if cached is not None:
            c_sig, c_user, c_expires, c_seen = cached
            if (
                c_sig == sig
                and now < c_expires
                and now - c_seen < LAST_SEEN_TOUCH_INTERVAL_MS
            ):
                return dict(c_user), ""

        with self.connection() as conn:
            row = conn.execute(
                """
                SELECT u.id, u.nickname, u.avatar, u.avatar_version, u.muted_until,
                       u.student_id, u.last_seen AS user_last_seen,
                       s.expires_at, s.last_seen AS session_last_seen,
                       s.device_id AS session_device_id,
                       a.id AS application_id, a.status AS application_status,
                       a.device_id AS approved_device_id,
                       (SELECT 1 FROM chat_blacklist b WHERE b.student_id = u.student_id) AS blacklisted
                FROM sessions s JOIN users u ON u.id = s.user_id
                LEFT JOIN chat_applications a ON a.student_id = u.student_id
                WHERE s.token_hash = ?
                """,
                (digest,),
            ).fetchone()

        if row is None:
            return None, "invalid"
        expires_at = int(row["expires_at"])
        invalid_reason = ""
        if expires_at <= now or row["student_id"] is None:
            invalid_reason = "invalid"
        elif row["blacklisted"] is not None:
            invalid_reason = "blacklisted"
        else:
            valid_binding = (
                row["application_id"] is not None
                and row["application_status"] == "approved"
                and row["session_device_id"] is not None
                and row["approved_device_id"] is not None
                and hmac.compare_digest(
                    str(row["session_device_id"]), str(row["approved_device_id"])
                )
            )
            if not valid_binding:
                invalid_reason = "invalid"

        if invalid_reason:
            with self._write_transaction() as conn:
                conn.execute("DELETE FROM sessions WHERE token_hash = ?", (digest,))
            return None, invalid_reason

        min_last_seen = min(int(row["session_last_seen"]), int(row["user_last_seen"]))
        seen_written = min_last_seen
        if now - min_last_seen >= LAST_SEEN_TOUCH_INTERVAL_MS:
            with self._write_transaction() as conn:
                conn.execute("UPDATE sessions SET last_seen = ? WHERE token_hash = ?", (now, digest))
                conn.execute("UPDATE users SET last_seen = ? WHERE id = ?", (now, row["id"]))
            seen_written = now
            sig = self._db_sig()

        user = self._user_row(row)
        with self._cache_lock:
            if len(self._auth_cache) >= _AUTH_CACHE_MAX and digest not in self._auth_cache:
                self._auth_cache.clear()
            self._auth_cache[digest] = (sig, dict(user), expires_at, seen_written)
        return user, ""

    def authenticate(self, token: str) -> dict | None:
        user, _reason = self.authenticate_detail(token)
        return user

    def logout(self, token: str) -> None:
        with self._write_transaction() as conn:
            conn.execute("DELETE FROM sessions WHERE token_hash = ?", (token_digest(token),))

    def delete_account(self, student_id: object) -> dict:
        """Delete the chat identity, application, sessions and owned messages.

        This is an irreversible self-service action proved by a fresh CAS
        ticket in the HTTP layer. Moderation records and the unified
        blacklist deliberately survive: deleting an account must never erase
        a ban or let a blacklisted student re-apply.
        """
        student_id = validate_student_id(student_id)
        now = now_ms()
        with self._write_transaction() as conn:
            app = self._fetch_application(conn, student_id)
            users = conn.execute(
                "SELECT id FROM users WHERE student_id = ?", (student_id,)
            ).fetchall()
            user_ids = [str(row["id"]) for row in users]
            if not user_ids and app is not None:
                # Older pending/approved records may exist before a user row
                # was materialized; still remove the application atomically.
                user_ids = []
            messages_deleted = 0
            for user_id in user_ids:
                cursor = conn.execute(
                    "DELETE FROM messages WHERE sender_id = ?", (user_id,)
                )
                messages_deleted += max(0, int(cursor.rowcount))
            conn.execute("DELETE FROM sessions WHERE user_id IN "
                         "(SELECT id FROM users WHERE student_id = ?)", (student_id,))
            conn.execute("DELETE FROM users WHERE student_id = ?", (student_id,))
            conn.execute("DELETE FROM chat_applications WHERE student_id = ?", (student_id,))
            deleted = app is not None or bool(user_ids)
            if deleted:
                self._audit(
                    conn,
                    action="account_delete",
                    student_id=student_id,
                    operator="账号本人",
                    reason=None,
                    created_at=now,
                    detail={
                        "previousStatus": app["status"] if app is not None else None,
                        "usersDeleted": len(user_ids),
                        "messagesDeleted": messages_deleted,
                    },
                )
        return {"ok": True, "deleted": deleted, "message": "聊天账号已删除"}

    def apply_chat(self, student_id: object, device_id: object) -> tuple[dict, str, str]:
        """Create or reset a chat application without ever issuing a token."""
        student_id = validate_student_id(student_id)
        device_id = validate_device_id(device_id)
        now = now_ms()
        with self._write_transaction() as conn:
            if conn.execute(
                "SELECT 1 FROM chat_blacklist WHERE student_id = ?", (student_id,)
            ).fetchone() is not None:
                raise ChatAccessError("blacklisted", "拒绝开启聊天功能")
            app = self._fetch_application(conn, student_id)
            if app is None:
                cursor = conn.execute(
                    """
                    INSERT INTO chat_applications(student_id, device_id, status, created_at, updated_at)
                    VALUES(?,?,'pending',?,?)
                    """,
                    (student_id, device_id, now, now),
                )
                self._audit(
                    conn,
                    action="apply",
                    student_id=student_id,
                    operator="申请人",
                    reason=None,
                    created_at=now,
                    detail={
                        "previousStatus": "none",
                        "deviceFingerprint": mask_device_id(device_id),
                    },
                )
                row = conn.execute(
                    "SELECT * FROM chat_applications WHERE id = ?", (int(cursor.lastrowid),)
                ).fetchone()
                return self._application_row(row), "pending", "申请已提交，请等待管理员审核"
            status = app["status"]
            if status == "pending":
                return (
                    self._application_row(app),
                    "pending",
                    "聊天功能申请正在审核中，请耐心等待",
                )
            if status == "approved":
                if not hmac.compare_digest(str(app["device_id"]), device_id):
                    raise ChatAccessError(
                        "device_mismatch", "该学号已在其他设备申请开通聊天功能"
                    )
                return self._application_row(app), "approved", "聊天功能已开通"
            # A rejected application may be submitted again. The old review
            # metadata is cleared and the timestamps describe the new request.
            conn.execute(
                """
                UPDATE chat_applications
                SET device_id = ?, status = 'pending', created_at = ?, updated_at = ?,
                    reviewed_at = NULL, reviewed_by = NULL, reject_reason = NULL
                WHERE id = ?
                """,
                (device_id, now, now, int(app["id"])),
            )
            self._audit(
                conn,
                action="apply",
                student_id=app["student_id"],
                operator="申请人",
                reason=None,
                created_at=now,
                detail={
                    "previousStatus": "rejected",
                    "previousRejectReason": app["reject_reason"],
                    "deviceFingerprint": mask_device_id(device_id),
                },
            )
            row = conn.execute(
                "SELECT * FROM chat_applications WHERE id = ?", (int(app["id"]),)
            ).fetchone()
            return self._application_row(row), "pending", "申请已重新提交，请等待管理员审核"

    def access_status(self, student_id: object, device_id: object) -> dict:
        """Return sanitized status metadata; canChat is always server-derived."""
        student_id = validate_student_id(student_id)
        device_id = validate_device_id(device_id)
        with self.connection() as conn:
            conn.execute("BEGIN")
            app = self._fetch_application(conn, student_id)
            blacklisted = conn.execute(
                "SELECT 1 FROM chat_blacklist WHERE student_id = ?", (student_id,)
            ).fetchone() is not None
        metadata = self._application_row(app, blacklisted) if app is not None else None
        if blacklisted:
            return {
                "ok": True,
                "status": "blacklisted",
                "canChat": False,
                "message": "已被列入聊天黑名单",
                "application": metadata,
            }
        if app is None:
            return {
                "ok": True,
                "status": "none",
                "canChat": False,
                "message": "尚未申请开通聊天功能",
                "application": None,
            }
        status = app["status"]
        if status == "pending":
            message = "聊天功能申请正在审核中，请耐心等待"
        elif status == "rejected":
            message = "聊天功能申请未通过，可重新提交申请"
        elif status == "approved":
            if hmac.compare_digest(str(app["device_id"]), device_id):
                message = "聊天功能已开通"
            else:
                message = "该学号已在其他设备申请开通聊天功能"
        else:
            message = "请先申请开通聊天功能"
        can_chat = (
            status == "approved"
            and hmac.compare_digest(str(app["device_id"]), device_id)
        )
        return {
            "ok": True,
            "status": status,
            "canChat": can_chat,
            "message": message,
            "application": metadata,
        }

    def monitor_list_applications(self, status_filter: str, query: str) -> list[dict]:
        if status_filter not in ("all", "pending", "approved", "rejected"):
            raise ValidationError("申请状态筛选无效")
        if len(query) > MAX_SEARCH_CHARS:
            raise ValidationError("搜索关键词过长")
        clauses: list[str] = []
        params: list[object] = []
        if status_filter != "all":
            clauses.append("a.status = ?")
            params.append(status_filter)
        if query:
            clauses.append("LOWER(a.student_id) LIKE ? ESCAPE '\\'")
            params.append(like_pattern(query))
        sql = """
            SELECT a.*,
                   EXISTS(SELECT 1 FROM chat_blacklist b WHERE b.student_id = a.student_id)
                       AS is_blacklisted
            FROM chat_applications a
        """
        if clauses:
            sql += " WHERE " + " AND ".join(clauses)
        sql += (
            " ORDER BY CASE a.status WHEN 'pending' THEN 0 ELSE 1 END, "
            "a.updated_at DESC, a.id DESC LIMIT 500"
        )
        with self.connection() as conn:
            rows = conn.execute(sql, tuple(params)).fetchall()
        return [self._application_row(row, bool(row["is_blacklisted"])) for row in rows]

    def monitor_review_application(
        self,
        application_id: object,
        action: object,
        reason: object,
        operator: str,
        session_ref: str | None = None,
    ) -> dict:
        if type(application_id) is not int or not 1 <= application_id <= MAX_SQLITE_INT:
            raise ValidationError("申请 ID 无效")
        if action not in ("approve", "reject"):
            raise ValidationError("审核操作无效")
        reject_reason = validate_reason(reason) if action == "reject" else None
        now = now_ms()
        with self._write_transaction() as conn:
            app = conn.execute(
                "SELECT * FROM chat_applications WHERE id = ?", (application_id,)
            ).fetchone()
            if app is None:
                raise ApplicationNotFoundError("申请不存在")
            student_id = app["student_id"]
            status = app["status"]
            blacklisted = conn.execute(
                "SELECT 1 FROM chat_blacklist WHERE student_id = ?", (student_id,)
            ).fetchone() is not None
            if action == "approve":
                if blacklisted:
                    raise ChatAccessError("blacklisted", "拒绝开启聊天功能")
                if status == "approved":
                    # Repeating the same decision is idempotent and keeps the
                    # original reviewer/time metadata; repair a missing user
                    # binding defensively, without writing a duplicate audit.
                    self._ensure_approved_user(
                        conn, student_id, now, device_id=str(app["device_id"])
                    )
                    return self._application_row(app, False)
                if status == "rejected":
                    raise ChatAccessError(
                        "review_conflict",
                        "该申请已被拒绝，请让申请人重新提交后再审核",
                        409,
                    )
                conn.execute(
                    """
                    UPDATE chat_applications
                    SET status = 'approved', updated_at = ?, reviewed_at = ?,
                        reviewed_by = ?, reject_reason = NULL
                    WHERE id = ? AND status = 'pending'
                    """,
                    (now, now, operator, application_id),
                )
                self._ensure_approved_user(
                    conn, student_id, now, device_id=str(app["device_id"])
                )
                self._audit(
                    conn,
                    action="review",
                    student_id=student_id,
                    operator=operator,
                    reason=None,
                    created_at=now,
                    detail={
                        "decision": "approve",
                        "previousStatus": "pending",
                        "deviceFingerprint": mask_device_id(str(app["device_id"])),
                    },
                    session_ref=session_ref,
                )
            else:
                if status == "approved":
                    raise ChatAccessError(
                        "review_conflict",
                        "该申请已通过，如需撤销权限请将该学号加入聊天黑名单",
                        409,
                    )
                if status == "rejected":
                    if app["reject_reason"] == reject_reason:
                        return self._application_row(app, blacklisted)
                    raise ChatAccessError(
                        "review_conflict",
                        "该申请已有不同的拒绝原因，不能重复修改审核结果",
                        409,
                    )
                conn.execute(
                    """
                    UPDATE chat_applications
                    SET status = 'rejected', updated_at = ?, reviewed_at = ?,
                        reviewed_by = ?, reject_reason = ?
                    WHERE id = ? AND status = 'pending'
                    """,
                    (now, now, operator, reject_reason, application_id),
                )
                revoked = self._revoke_student_sessions(conn, student_id)
                self._audit(
                    conn,
                    action="review",
                    student_id=student_id,
                    operator=operator,
                    reason=reject_reason,
                    created_at=now,
                    detail={
                        "decision": "reject",
                        "previousStatus": "pending",
                        "deviceFingerprint": mask_device_id(str(app["device_id"])),
                        "sessionsRevoked": revoked,
                    },
                    session_ref=session_ref,
                )
            row = conn.execute(
                "SELECT * FROM chat_applications WHERE id = ?", (application_id,)
            ).fetchone()
            return self._application_row(row, blacklisted)

    def monitor_list_blacklist(self, query: str) -> list[dict]:
        if len(query) > MAX_SEARCH_CHARS:
            raise ValidationError("搜索关键词过长")
        sql = "SELECT * FROM chat_blacklist"
        params: list[object] = []
        if query:
            sql += " WHERE LOWER(student_id) LIKE ? ESCAPE '\\'"
            params.append(like_pattern(query))
        sql += " ORDER BY added_at DESC, student_id ASC"
        with self.connection() as conn:
            rows = conn.execute(sql, tuple(params)).fetchall()
        return [self._blacklist_row(row) for row in rows]

    def monitor_add_blacklist(
        self,
        student_id: object,
        reason: object,
        operator: str,
        session_ref: str | None = None,
    ) -> tuple[dict, bool]:
        """Add a student to the unified blacklist and revoke all chat sessions.

        Returns ``(entry, created)``. Repeating the request for an already
        blacklisted student is idempotent and preserves the original audit
        fields (operator, time and reason).
        """
        student_id = validate_student_id(student_id)
        reason_text = validate_reason(reason)
        now = now_ms()
        with self._write_transaction() as conn:
            existing = conn.execute(
                "SELECT * FROM chat_blacklist WHERE student_id = ?", (student_id,)
            ).fetchone()
            created = existing is None
            if created:
                conn.execute(
                    """
                    INSERT INTO chat_blacklist(
                        student_id, reason, added_by, added_at,
                        removed_by, removed_at, updated_at
                    ) VALUES(?,?,?,?,NULL,NULL,?)
                    """,
                    (student_id, reason_text, operator, now, now),
                )
                entry = conn.execute(
                    "SELECT * FROM chat_blacklist WHERE student_id = ?", (student_id,)
                ).fetchone()
            else:
                entry = existing
            canonical = entry["student_id"]
            app = self._fetch_application(conn, canonical)
            previous_status = app["status"] if app is not None else None
            revoked = self._revoke_student_sessions(conn, canonical)
            # Blacklisting always removes approval, turning the old application
            # into rejected so lifting the ban never silently restores access.
            if created or (app is not None and app["status"] != "rejected"):
                conn.execute(
                    """
                    UPDATE chat_applications
                    SET status = 'rejected', updated_at = ?, reviewed_at = ?,
                        reviewed_by = ?, reject_reason = '已被列入聊天黑名单'
                    WHERE id = ?
                    """,
                    (now, now, operator, int(app["id"])),
                ) if app is not None else None
            if created:
                self._audit(
                    conn,
                    action="blacklist_add",
                    student_id=canonical,
                    operator=operator,
                    reason=reason_text,
                    created_at=now,
                    detail={
                        "previousApplicationStatus": previous_status,
                        "sessionsRevoked": revoked,
                        "deviceFingerprint": (
                            mask_device_id(str(app["device_id"])) if app is not None else None
                        ),
                    },
                    session_ref=session_ref,
                )
            return self._blacklist_row(entry), created

    def monitor_remove_blacklist(
        self,
        student_id: object,
        operator: str,
        session_ref: str | None = None,
    ) -> dict:
        """Remove an active ban while keeping its history in audit_logs."""
        student_id = validate_student_id(student_id)
        now = now_ms()
        with self._write_transaction() as conn:
            entry = conn.execute(
                "SELECT * FROM chat_blacklist WHERE student_id = ?", (student_id,)
            ).fetchone()
            if entry is None:
                raise BlacklistNotFoundError("该学号不在黑名单中")
            canonical = entry["student_id"]
            app = self._fetch_application(conn, canonical)
            previous_status = app["status"] if app is not None else None
            conn.execute("DELETE FROM chat_blacklist WHERE student_id = ?", (canonical,))
            revoked = self._revoke_student_sessions(conn, canonical)
            demoted = False
            if app is not None and app["status"] == "approved":
                # Defensive: a blacklisted student should already be rejected,
                # but never let removal revive an old approval or session.
                conn.execute(
                    """
                    UPDATE chat_applications
                    SET status = 'rejected', updated_at = ?, reviewed_at = ?,
                        reviewed_by = ?, reject_reason = '聊天黑名单已解除，请重新申请'
                    WHERE id = ?
                    """,
                    (now, now, operator, int(app["id"])),
                )
                demoted = True
            self._audit(
                conn,
                action="blacklist_remove",
                student_id=canonical,
                operator=operator,
                reason=entry["reason"],
                created_at=now,
                detail={
                    "previousAddedBy": entry["added_by"],
                    "previousAddedAt": int(entry["added_at"]),
                    "previousUpdatedAt": int(entry["updated_at"]),
                    "previousApplicationStatus": previous_status,
                    "sessionsRevoked": revoked,
                    "demotedApproval": demoted,
                    "autoApproved": False,
                },
                session_ref=session_ref,
            )
        removed = self._blacklist_row(entry)
        removed["removed_by"] = operator
        removed["removed_at"] = now
        removed["updated_at"] = now
        return removed

    def monitor_blacklist_history(self, query: str, limit: int) -> list[dict]:
        if len(query) > MAX_SEARCH_CHARS:
            raise ValidationError("搜索关键词过长")
        if type(limit) is not int or not 1 <= limit <= 500:
            raise ValidationError("查询数量需为 1 至 500")
        sql = """
            SELECT id, action, student_id, operator, reason, created_at, detail
            FROM audit_logs
            WHERE action IN ('blacklist_add', 'blacklist_remove')
        """
        params: list[object] = []
        if query:
            pattern = like_pattern(query)
            sql += (
                " AND (LOWER(student_id) LIKE ? ESCAPE '\\' "
                "OR LOWER(operator) LIKE ? ESCAPE '\\' "
                "OR LOWER(COALESCE(reason, '')) LIKE ? ESCAPE '\\')"
            )
            params.extend([pattern, pattern, pattern])
        sql += " ORDER BY created_at DESC, id DESC LIMIT ?"
        params.append(limit)
        with self.connection() as conn:
            rows = conn.execute(sql, tuple(params)).fetchall()
        return [self._audit_row(row) for row in rows]

    def _attach_viewer_reactions(
        self,
        messages: list[dict],
        reactions_map: dict[int, list[tuple[str, frozenset[str]]]],
        viewer_id: str | None,
    ) -> list[dict]:
        out: list[dict] = []
        for msg in messages:
            copy_msg = dict(msg)
            if copy_msg.get("recalled"):
                copy_msg["reactions"] = []
            else:
                copy_msg["reactions"] = self._format_reactions(
                    reactions_map.get(int(copy_msg["id"])), viewer_id
                )
            out.append(copy_msg)
        return out

    def list_messages_page(
        self,
        after_revision: int | None,
        limit: int,
        viewer_id: str | None = None,
    ) -> tuple[list[dict], int, dict | None]:
        sig = self._db_sig()
        with self._cache_lock:
            cached = self._msg_cache
        if cached is not None and cached[0] == sig:
            (
                _,
                latest_rev,
                reset_epoch,
                window_msgs,
                window_revs,
                has_older,
                window_reactions,
                pinned_msg,
            ) = cached
            if after_revision is not None:
                if after_revision >= latest_rev:
                    return [], reset_epoch, dict(pinned_msg) if pinned_msg else None
                if not has_older or (window_revs and after_revision >= window_revs[0] - 1):
                    idx = bisect_right(window_revs, after_revision)
                    sliced = window_msgs[idx : idx + limit]
                    return (
                        self._attach_viewer_reactions(sliced, window_reactions, viewer_id),
                        reset_epoch,
                        dict(pinned_msg) if pinned_msg else None,
                    )
            elif not has_older:
                rows_by_id = sorted(window_msgs, key=lambda m: int(m["id"]))
                sliced = rows_by_id[-limit:] if limit > 0 else []
                return (
                    self._attach_viewer_reactions(sliced, window_reactions, viewer_id),
                    reset_epoch,
                    dict(pinned_msg) if pinned_msg else None,
                )

        with self.connection() as conn:
            conn.execute("BEGIN")
            epoch_row = conn.execute(
                "SELECT value FROM meta WHERE key = 'reset_epoch'"
            ).fetchone()
            reset_epoch = int(epoch_row["value"]) if epoch_row is not None else 0
            pinned_msg = self._fetch_pinned_summary(conn)
            win_rows = conn.execute(
                self._MESSAGE_SELECT + "ORDER BY m.revision DESC LIMIT ?",
                (_MSG_WINDOW_LIMIT + 1,),
            ).fetchall()
            has_older = len(win_rows) > _MSG_WINDOW_LIMIT
            if has_older:
                win_rows = win_rows[:_MSG_WINDOW_LIMIT]
            win_rows.reverse()
            window_msgs = [self._message_row(r) for r in win_rows]
            window_revs = [int(m["revision"]) for m in window_msgs]
            latest_rev = window_revs[-1] if window_revs else 0
            window_reactions = self._load_reactions_raw(
                conn, [int(m["id"]) for m in window_msgs if not m["recalled"]]
            )

            if after_revision is None:
                if not has_older:
                    rows_by_id = sorted(window_msgs, key=lambda m: int(m["id"]))
                    sliced = rows_by_id[-limit:] if limit > 0 else []
                    result = self._attach_viewer_reactions(sliced, window_reactions, viewer_id)
                else:
                    rows = conn.execute(
                        self._MESSAGE_SELECT + "ORDER BY m.id DESC LIMIT ?",
                        (limit,),
                    ).fetchall()
                    rows.reverse()
                    base = [self._message_row(row) for row in rows]
                    rmap = self._load_reactions_raw(
                        conn, [int(m["id"]) for m in base if not m["recalled"]]
                    )
                    result = self._attach_viewer_reactions(base, rmap, viewer_id)
            else:
                if after_revision >= latest_rev:
                    result = []
                elif not has_older or (window_revs and after_revision >= window_revs[0] - 1):
                    idx = bisect_right(window_revs, after_revision)
                    sliced = window_msgs[idx : idx + limit]
                    result = self._attach_viewer_reactions(sliced, window_reactions, viewer_id)
                else:
                    rows = conn.execute(
                        self._MESSAGE_SELECT + "WHERE m.revision > ? ORDER BY m.revision ASC LIMIT ?",
                        (after_revision, limit),
                    ).fetchall()
                    base = [self._message_row(row) for row in rows]
                    rmap = self._load_reactions_raw(
                        conn, [int(m["id"]) for m in base if not m["recalled"]]
                    )
                    result = self._attach_viewer_reactions(base, rmap, viewer_id)

        with self._cache_lock:
            self._msg_cache = (
                sig,
                latest_rev,
                reset_epoch,
                window_msgs,
                window_revs,
                has_older,
                window_reactions,
                pinned_msg,
            )
        return result, reset_epoch, dict(pinned_msg) if pinned_msg else None

    def list_messages_with_epoch(
        self, after_revision: int | None, limit: int
    ) -> tuple[list[dict], int]:
        messages, reset_epoch, _ = self.list_messages_page(after_revision, limit, viewer_id=None)
        return messages, reset_epoch

    def list_messages(self, after_revision: int | None, limit: int) -> list[dict]:
        messages, _ = self.list_messages_with_epoch(after_revision, limit)
        return messages

    def _media_file_path(self, media_id: str, mime: str) -> Path:
        ext = MEDIA_MIME_EXT.get(mime, ".bin")
        return self._media_dir / f"{media_id}{ext}"

    def _cleanup_expired_media_locked(self, conn: sqlite3.Connection, now: int) -> None:
        if now - self._last_media_cleanup_ms < MEDIA_CLEANUP_INTERVAL_MS:
            return
        self._last_media_cleanup_ms = now
        cutoff = now - MEDIA_RETENTION_MS
        expired = conn.execute(
            "SELECT id, mime FROM chat_media WHERE created_at < ?",
            (cutoff,),
        ).fetchall()
        if not expired:
            return
        conn.execute("DELETE FROM chat_media WHERE created_at < ?", (cutoff,))
        for row in expired:
            path = self._media_file_path(row["id"], row["mime"])
            try:
                path.unlink(missing_ok=True)
            except OSError:
                pass

    def save_media(
        self,
        uploader_id: str,
        raw: bytes,
        mime: str,
        width: int,
        height: int,
        kind: str = "image",
    ) -> dict:
        if mime not in MEDIA_MIME_EXT or not validate_media_bytes(raw, mime):
            raise ValidationError("图片格式不支持或超出大小限制（静态图 ≤600KB，GIF ≤1.5MB）")
        clean_kind = "sticker" if kind == "sticker" else "image"
        clean_w = max(0, min(int(width), 4096))
        clean_h = max(0, min(int(height), 4096))
        media_id = "m_" + secrets.token_hex(12)
        with self._write_transaction() as conn:
            now = now_ms()
            user_row = conn.execute(
                "SELECT muted_until FROM users WHERE id = ?", (uploader_id,)
            ).fetchone()
            if user_row is None:
                raise UserNotFoundError("user not found")
            muted_until = int(user_row["muted_until"])
            if muted_until > now:
                raise UserMutedError(muted_until)
            self._media_dir.mkdir(parents=True, exist_ok=True)
            target_path = self._media_file_path(media_id, mime)
            tmp_path = self._media_dir / f".{media_id}.tmp"
            tmp_path.write_bytes(raw)
            os.replace(tmp_path, target_path)
            conn.execute(
                """
                INSERT INTO chat_media(id, uploader_id, mime, size_bytes, width, height, kind, created_at)
                VALUES(?,?,?,?,?,?,?,?)
                """,
                (media_id, uploader_id, mime, len(raw), clean_w, clean_h, clean_kind, now),
            )
            self._cleanup_expired_media_locked(conn, now)
        return {
            "id": media_id,
            "mime": mime,
            "sizeBytes": len(raw),
            "width": clean_w,
            "height": clean_h,
            "kind": clean_kind,
        }

    def load_media(self, media_id: str) -> tuple[bytes, str] | None:
        if not MEDIA_ID_RE.fullmatch(media_id):
            return None
        with self.connection() as conn:
            row = conn.execute(
                "SELECT id, mime, created_at FROM chat_media WHERE id = ?",
                (media_id,),
            ).fetchone()
        if row is None:
            return None
        path = self._media_file_path(row["id"], row["mime"])
        if not path.is_file():
            return None
        try:
            return path.read_bytes(), row["mime"]
        except OSError:
            return None

    def send_message(
        self,
        sender_id: str,
        client_id: str,
        text: str,
        reply_to_id: int | None = None,
        msg_type: str = "text",
        media_id: str | None = None,
    ) -> dict:
        if msg_type not in ALLOWED_MESSAGE_TYPES:
            raise ValidationError("消息类型不支持")
        with self._write_transaction() as conn:
            now = now_ms()
            user_row = conn.execute(
                "SELECT muted_until FROM users WHERE id = ?", (sender_id,)
            ).fetchone()
            if user_row is None:
                raise UserNotFoundError("user not found")
            muted_until = int(user_row["muted_until"])
            if muted_until > now:
                raise UserMutedError(muted_until)
            existing = conn.execute(
                "SELECT id FROM messages WHERE sender_id = ? AND client_id = ?",
                (sender_id, client_id),
            ).fetchone()
            if existing is not None:
                existing_message = self._fetch_message(conn, int(existing["id"]), viewer_id=sender_id)
                if existing_message is not None:
                    return existing_message
            resolved_media_id: str | None = None
            media_mime = ""
            media_width = 0
            media_height = 0
            if msg_type in ("image", "sticker"):
                if not media_id or not MEDIA_ID_RE.fullmatch(media_id):
                    raise ValidationError("缺少有效的媒体文件标识")
                mrow = conn.execute(
                    "SELECT id, mime, width, height FROM chat_media WHERE id = ?",
                    (media_id,),
                ).fetchone()
                if mrow is None:
                    raise ValidationError("图片不存在或已过期，请重新发送")
                resolved_media_id = mrow["id"]
                media_mime = mrow["mime"] or ""
                media_width = int(mrow["width"] or 0)
                media_height = int(mrow["height"] or 0)
            resolved_reply_id: int | None = None
            reply_sender = ""
            reply_text = ""
            if reply_to_id is not None and reply_to_id > 0:
                target = conn.execute(
                    """
                    SELECT m.id, u.nickname AS sender_name, m.text, m.recalled_at, m.msg_type
                    FROM messages m JOIN users u ON u.id = m.sender_id
                    WHERE m.id = ?
                    """,
                    (reply_to_id,),
                ).fetchone()
                if target is not None and target["recalled_at"] is None:
                    resolved_reply_id = int(target["id"])
                    reply_sender = target["sender_name"] or ""
                    reply_text = format_media_preview(target["msg_type"] or "text", target["text"] or "")
            revision = self._next_revision(conn)
            cursor = conn.execute(
                """
                INSERT INTO messages(
                    sender_id, client_id, text, sent_at, revision,
                    reply_to_id, reply_preview_sender, reply_preview_text,
                    msg_type, media_id, media_mime, media_width, media_height
                )
                VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?)
                """,
                (
                    sender_id,
                    client_id,
                    text,
                    now,
                    revision,
                    resolved_reply_id,
                    reply_sender,
                    reply_text,
                    msg_type,
                    resolved_media_id,
                    media_mime,
                    media_width,
                    media_height,
                ),
            )
            return self._fetch_message(conn, int(cursor.lastrowid), viewer_id=sender_id)

    def edit_message(self, user_id: str, message_id: int, text: str) -> dict:
        with self._write_transaction() as conn:
            now = now_ms()
            user_row = conn.execute(
                "SELECT muted_until FROM users WHERE id = ?", (user_id,)
            ).fetchone()
            if user_row is None:
                raise UserNotFoundError("user not found")
            muted_until = int(user_row["muted_until"])
            if muted_until > now:
                raise UserMutedError(muted_until)
            row = conn.execute(
                "SELECT id, sender_id, recalled_at, text, msg_type FROM messages WHERE id = ?",
                (message_id,),
            ).fetchone()
            if row is None:
                raise MessageNotFoundError("message not found")
            if row["sender_id"] != user_id:
                raise MessageForbiddenError("not message sender")
            if row["recalled_at"] is not None:
                raise ValidationError("已撤回的消息无法编辑")
            if (row["msg_type"] or "text") != "text":
                raise ValidationError("图片和表情包消息不支持编辑")
            if row["text"] != text:
                revision = self._next_revision(conn)
                conn.execute(
                    """
                    UPDATE messages
                    SET text = ?, edited_at = ?, revision = ?
                    WHERE id = ? AND recalled_at IS NULL
                    """,
                    (text, now, revision, message_id),
                )
            message = self._fetch_message(conn, message_id, viewer_id=user_id)
            if message is None:
                raise MessageNotFoundError("message not found")
            return message

    def toggle_reaction(self, user_id: str, message_id: int, emoji: str) -> dict:
        if emoji not in ALLOWED_REACTION_SET:
            raise ValidationError("不支持的表情回应")
        with self._write_transaction() as conn:
            row = conn.execute(
                "SELECT id, recalled_at FROM messages WHERE id = ?",
                (message_id,),
            ).fetchone()
            if row is None:
                raise MessageNotFoundError("message not found")
            if row["recalled_at"] is not None:
                raise ValidationError("已撤回的消息无法添加表情回应")
            existing = conn.execute(
                """
                SELECT 1 FROM message_reactions
                WHERE message_id = ? AND user_id = ? AND emoji = ?
                """,
                (message_id, user_id, emoji),
            ).fetchone()
            if existing is not None:
                conn.execute(
                    """
                    DELETE FROM message_reactions
                    WHERE message_id = ? AND user_id = ? AND emoji = ?
                    """,
                    (message_id, user_id, emoji),
                )
            else:
                conn.execute(
                    """
                    INSERT INTO message_reactions(message_id, user_id, emoji, created_at)
                    VALUES(?,?,?,?)
                    """,
                    (message_id, user_id, emoji, now_ms()),
                )
            revision = self._next_revision(conn)
            conn.execute(
                "UPDATE messages SET revision = ? WHERE id = ?",
                (revision, message_id),
            )
            message = self._fetch_message(conn, message_id, viewer_id=user_id)
            if message is None:
                raise MessageNotFoundError("message not found")
            return message

    def monitor_pin_message(self, message_id: int | None) -> dict | None:
        with self._write_transaction() as conn:
            if message_id is None:
                conn.execute(
                    """
                    INSERT INTO meta(key, value) VALUES('pinned_message_id', 0)
                    ON CONFLICT(key) DO UPDATE SET value = 0
                    """
                )
                return None
            row = conn.execute(
                "SELECT id, recalled_at FROM messages WHERE id = ?",
                (message_id,),
            ).fetchone()
            if row is None or row["recalled_at"] is not None:
                raise MessageNotFoundError("message not found")
            conn.execute(
                """
                INSERT INTO meta(key, value) VALUES('pinned_message_id', ?)
                ON CONFLICT(key) DO UPDATE SET value = excluded.value
                """,
                (message_id,),
            )
            return self._fetch_pinned_summary(conn)

    def get_users(self, user_ids: list[str]) -> list[dict]:
        if not user_ids:
            return []
        placeholders = ",".join("?" for _ in user_ids)
        with self.connection() as conn:
            rows = conn.execute(
                f"""
                SELECT id, nickname, avatar, avatar_version, muted_until
                FROM users WHERE id IN ({placeholders})
                """,
                tuple(user_ids),
            ).fetchall()
        by_id = {row["id"]: self._user_row(row) for row in rows}
        return [by_id[user_id] for user_id in user_ids if user_id in by_id]

    def update_profile(
        self,
        user_id: str,
        *,
        nickname: str | None = None,
        avatar: str | None = None,
    ) -> dict:
        now = now_ms()
        assignments: list[str] = []
        params: list[object] = []
        if nickname is not None:
            assignments.append("nickname = ?")
            params.append(nickname)
        if avatar is not None:
            assignments.append("avatar = ?")
            assignments.append("avatar_version = avatar_version + 1")
            params.append(avatar)
        if not assignments:
            raise ValueError("nickname or avatar is required")
        assignments.append("last_seen = ?")
        params.append(now)
        params.append(user_id)
        with self._write_transaction() as conn:
            conn.execute(
                f"UPDATE users SET {', '.join(assignments)} WHERE id = ?",
                tuple(params),
            )
            row = conn.execute(
                """
                SELECT id, nickname, avatar, avatar_version, muted_until
                FROM users WHERE id = ?
                """,
                (user_id,),
            ).fetchone()
            if row is None:
                raise UserNotFoundError("user not found")
            return self._user_row(row)

    def update_nickname(self, user_id: str, nickname: str) -> dict:
        return self.update_profile(user_id, nickname=nickname)

    def recall_message(self, user_id: str, message_id: int) -> dict:
        with self._write_transaction() as conn:
            row = conn.execute(
                "SELECT id, sender_id, recalled_at FROM messages WHERE id = ?",
                (message_id,),
            ).fetchone()
            if row is None:
                raise MessageNotFoundError("message not found")
            if row["sender_id"] != user_id:
                raise MessageForbiddenError("not message sender")
            if row["recalled_at"] is None:
                revision = self._next_revision(conn)
                conn.execute(
                    """
                    UPDATE messages
                    SET recalled_at = ?, recalled_by = 'self', text = '',
                        msg_type = 'text', media_id = NULL, media_mime = '',
                        media_width = 0, media_height = 0, revision = ?
                    WHERE id = ? AND recalled_at IS NULL
                    """,
                    (now_ms(), revision, message_id),
                )
                conn.execute("DELETE FROM message_reactions WHERE message_id = ?", (message_id,))
                conn.execute(
                    "UPDATE meta SET value = 0 WHERE key = 'pinned_message_id' AND value = ?",
                    (message_id,),
                )
            message = self._fetch_message(conn, message_id, viewer_id=user_id)
            if message is None:
                raise MessageNotFoundError("message not found")
            return message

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
            return int(
                conn.execute(
                    "SELECT COUNT(*) AS count FROM messages WHERE recalled_at IS NULL"
                ).fetchone()["count"]
            )

    def monitor_list_users(self, query: str, limit: int) -> list[dict]:
        if not 1 <= limit <= MAX_CHAT_USERS:
            raise ValueError("invalid limit")
        sql = (
            "SELECT id, nickname, avatar_version, muted_until, last_seen "
            "FROM users"
        )
        params: list[object] = []
        if query:
            pattern = like_pattern(query)
            sql += (
                " WHERE (LOWER(nickname) LIKE ? ESCAPE '\\' "
                "OR LOWER(id) LIKE ? ESCAPE '\\')"
            )
            params.extend([pattern, pattern])
        sql += " ORDER BY last_seen DESC, id ASC LIMIT ?"
        params.append(limit)
        with self.connection() as conn:
            rows = conn.execute(sql, tuple(params)).fetchall()
        return [self._monitor_user_row(row) for row in rows]

    def monitor_mute_user(self, user_id: str, minutes: int) -> dict:
        if type(minutes) is not int or not 1 <= minutes <= MAX_MUTE_MINUTES:
            raise ValueError("invalid mute duration")
        with self._write_transaction() as conn:
            muted_until = now_ms() + minutes * 60_000
            conn.execute(
                "UPDATE users SET muted_until = ? WHERE id = ?",
                (muted_until, user_id),
            )
            row = conn.execute(
                """
                SELECT id, nickname, avatar, avatar_version, muted_until
                FROM users WHERE id = ?
                """,
                (user_id,),
            ).fetchone()
            if row is None:
                raise UserNotFoundError("user not found")
            return self._user_row(row)

    def monitor_unmute_user(self, user_id: str) -> dict:
        with self._write_transaction() as conn:
            conn.execute("UPDATE users SET muted_until = 0 WHERE id = ?", (user_id,))
            row = conn.execute(
                """
                SELECT id, nickname, avatar, avatar_version, muted_until
                FROM users WHERE id = ?
                """,
                (user_id,),
            ).fetchone()
            if row is None:
                raise UserNotFoundError("user not found")
            return self._user_row(row)

    def monitor_search_messages(
        self,
        query: str,
        user_id: str | None,
        before_id: int | None,
        limit: int,
    ) -> tuple[list[dict], bool]:
        if not 1 <= limit <= 100:
            raise ValueError("invalid limit")
        clauses = ["m.recalled_at IS NULL"]
        params: list[object] = []
        if query:
            pattern = like_pattern(query)
            clauses.append(
                "(LOWER(m.text) LIKE ? ESCAPE '\\' OR LOWER(u.nickname) LIKE ? ESCAPE '\\')"
            )
            params.extend([pattern, pattern])
        if user_id is not None:
            clauses.append("m.sender_id = ?")
            params.append(user_id)
        if before_id is not None:
            clauses.append("m.id < ?")
            params.append(before_id)
        params.append(limit + 1)
        sql = (
            self._MESSAGE_SELECT
            + "WHERE "
            + " AND ".join(clauses)
            + " ORDER BY m.id DESC LIMIT ?"
        )
        with self.connection() as conn:
            rows = conn.execute(sql, tuple(params)).fetchall()
        has_more = len(rows) > limit
        return [self._message_row(row) for row in rows[:limit]], has_more

    def monitor_delete_messages(self, ids: list[int]) -> int:
        deleted = 0
        with self._write_transaction() as conn:
            now = now_ms()
            for message_id in dict.fromkeys(ids):
                row = conn.execute(
                    "SELECT id FROM messages WHERE id = ? AND recalled_at IS NULL",
                    (message_id,),
                ).fetchone()
                if row is None:
                    continue
                revision = self._next_revision(conn)
                cursor = conn.execute(
                    """
                    UPDATE messages
                    SET recalled_at = ?, recalled_by = 'admin', text = '',
                        msg_type = 'text', media_id = NULL, media_mime = '',
                        media_width = 0, media_height = 0, revision = ?
                    WHERE id = ? AND recalled_at IS NULL
                    """,
                    (now, revision, message_id),
                )
                conn.execute("DELETE FROM message_reactions WHERE message_id = ?", (message_id,))
                conn.execute(
                    "UPDATE meta SET value = 0 WHERE key = 'pinned_message_id' AND value = ?",
                    (message_id,),
                )
                deleted += cursor.rowcount
        return deleted

    def monitor_clear_messages(self) -> tuple[int, int]:
        with self._write_transaction() as conn:
            deleted = int(
                conn.execute("SELECT COUNT(*) AS count FROM messages").fetchone()["count"]
            )
            conn.execute("DELETE FROM messages")
            conn.execute("DELETE FROM message_reactions")
            media_rows = conn.execute("SELECT id, mime FROM chat_media").fetchall()
            conn.execute("DELETE FROM chat_media")
            for mrow in media_rows:
                try:
                    self._media_file_path(mrow["id"], mrow["mime"]).unlink(missing_ok=True)
                except OSError:
                    pass
            conn.execute(
                "INSERT INTO meta(key, value) VALUES('pinned_message_id', 0) "
                "ON CONFLICT(key) DO UPDATE SET value = 0"
            )
            meta_row = conn.execute(
                "SELECT value FROM meta WHERE key = 'message_revision'"
            ).fetchone()
            remaining_row = conn.execute(
                "SELECT COALESCE(MAX(revision), 0) AS max_revision FROM messages"
            ).fetchone()
            high_water = max(
                int(meta_row["value"]) if meta_row is not None else 0,
                int(remaining_row["max_revision"]),
            )
            conn.execute(
                """
                INSERT INTO meta(key, value) VALUES('message_revision', ?)
                ON CONFLICT(key) DO UPDATE SET value = MAX(value, excluded.value)
                """,
                (high_water,),
            )
            conn.execute(
                """
                INSERT INTO meta(key, value) VALUES('reset_epoch', 1)
                ON CONFLICT(key) DO UPDATE SET value = value + 1
                """
            )
            epoch_row = conn.execute(
                "SELECT value FROM meta WHERE key = 'reset_epoch'"
            ).fetchone()
            return int(epoch_row["value"]), deleted

    def monitor_snapshot(self) -> dict:
        """Counters and live state for the protected web dashboard.

        The query set is deliberately small and indexed by ``sent_at`` so a
        browser polling every few seconds stays cheap even with a long history.
        Only opaque user ids, nicknames and messages are exposed here; tokens,
        device ids, avatars and password material never enter the payload.
        Soft-deleted messages are excluded from counts, activity and the feed.
        """
        now = now_ms()
        online_cutoff = now - ONLINE_WINDOW_MS
        minute_ms = 60_000
        current_bucket = now // minute_ms * minute_ms
        first_bucket = current_bucket - (MONITOR_ACTIVITY_MINUTES - 1) * minute_ms

        with self.connection() as conn:
            conn.execute("BEGIN")
            user_count = int(conn.execute("SELECT COUNT(*) AS count FROM users").fetchone()["count"])
            message_count = int(
                conn.execute(
                    "SELECT COUNT(*) AS count FROM messages WHERE recalled_at IS NULL"
                ).fetchone()["count"]
            )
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
                SELECT u.id, u.nickname, u.avatar_version, u.muted_until,
                       MAX(s.last_seen) AS last_seen
                FROM sessions s JOIN users u ON u.id = s.user_id
                WHERE s.last_seen >= ? AND s.expires_at > ?
                GROUP BY u.id, u.nickname, u.avatar_version, u.muted_until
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
                    (SELECT MAX(sent_at) FROM messages WHERE recalled_at IS NULL) AS latest_message_at
                FROM messages WHERE recalled_at IS NULL AND sent_at >= ?
                """,
                (now - minute_ms, now - 5 * minute_ms, now - 60 * minute_ms, now - 60 * minute_ms),
            ).fetchone()
            bucket_rows = conn.execute(
                """
                SELECT (sent_at / ?) * ? AS bucket, COUNT(*) AS count
                FROM messages WHERE recalled_at IS NULL AND sent_at >= ?
                GROUP BY bucket ORDER BY bucket ASC
                """,
                (minute_ms, minute_ms, first_bucket),
            ).fetchall()
            recent_rows = conn.execute(
                self._MESSAGE_SELECT
                + "WHERE m.recalled_at IS NULL "
                + "ORDER BY m.sent_at DESC, m.id DESC LIMIT ?",
                (MONITOR_RECENT_LIMIT,),
            ).fetchall()
            pinned_msg = self._fetch_pinned_summary(conn)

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
                    "avatarVersion": int(row["avatar_version"]),
                    "mutedUntil": int(row["muted_until"]),
                    "lastSeen": int(row["last_seen"]),
                }
                for row in online_rows
            ],
            "recentMessages": [self._message_row(row) for row in recent_rows],
            "pinnedMessage": pinned_msg,
        }

    # ── 考试安排管理与下发 ────────────────────────────────────────────────────

    @staticmethod
    def _exam_batch_row(row: sqlite3.Row | None) -> dict | None:
        if row is None:
            return None
        return {
            "id": int(row["id"]),
            "term": row["term"],
            "filename": row["filename"],
            "rowCount": int(row["row_count"]),
            "classCount": int(row["class_count"]),
            "uploadedBy": row["uploaded_by"],
            "uploadedAt": int(row["uploaded_at"]),
        }

    @staticmethod
    def _exam_entry_row(row: sqlite3.Row) -> dict:
        room1 = row["room_primary"] or ""
        room2 = row["room_secondary"] or ""
        location = f"{room1} / {room2}" if room1 and room2 else (room1 or room2)
        return {
            "sourceKey": row["source_key"],
            "className": row["class_name"],
            "classKey": row["class_key"],
            "studentCount": row["student_count"],
            "courseName": row["course_name"],
            "teacher": row["teacher"],
            "examDate": row["exam_date"],
            "weekNo": row["week_no"],
            "weekday": row["weekday"],
            "timeRange": row["time_range"],
            "startTime": row["start_time"],
            "roomPrimary": room1,
            "roomSecondary": room2,
            "location": location,
            "note": row["note"],
        }

    def upload_exam_schedule(
        self,
        raw_bytes: bytes,
        filename: str,
        operator: str,
        term_override: str = "",
        session_ref: str | None = None,
    ) -> dict:
        clean_filename = Path(filename or "exams.xlsx").name[:120]
        workbook = parse_exam_xlsx(raw_bytes, fallback_title=Path(clean_filename).stem)
        term = term_override.strip()[:120] or workbook.term[:120]
        now = now_ms()
        with self._write_transaction() as conn:
            conn.execute("DELETE FROM exam_entries")
            conn.execute("DELETE FROM exam_batches")
            cur = conn.execute(
                """
                INSERT INTO exam_batches(term, filename, row_count, class_count, uploaded_by, uploaded_at)
                VALUES(?, ?, ?, ?, ?, ?)
                """,
                (term, clean_filename, len(workbook.rows), workbook.class_count, operator, now),
            )
            batch_id = int(cur.lastrowid)
            conn.executemany(
                """
                INSERT INTO exam_entries(
                    batch_id, source_key, class_name, class_key, student_count,
                    course_name, teacher, exam_date, week_no, weekday,
                    time_range, start_time, room_primary, room_secondary, note
                )
                VALUES(?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """,
                [
                    (
                        batch_id,
                        item.source_key,
                        item.class_name,
                        item.class_key,
                        item.student_count,
                        item.course_name,
                        item.teacher,
                        item.exam_date,
                        item.week_no,
                        item.weekday,
                        item.time_range,
                        item.start_time,
                        item.room_primary,
                        item.room_secondary,
                        item.note,
                    )
                    for item in workbook.rows
                ],
            )
            self._audit(
                conn,
                action="exam_upload",
                student_id="system",
                operator=operator,
                reason=term,
                created_at=now,
                detail={
                    "filename": clean_filename,
                    "rowCount": len(workbook.rows),
                    "classCount": workbook.class_count,
                },
                session_ref=session_ref,
            )
            batch = conn.execute("SELECT * FROM exam_batches WHERE id = ?", (batch_id,)).fetchone()
        return {
            "batch": self._exam_batch_row(batch),
            "warnings": workbook.warnings,
        }

    def clear_exam_schedule(
        self,
        operator: str,
        session_ref: str | None = None,
    ) -> dict:
        now = now_ms()
        with self._write_transaction() as conn:
            deleted = int(conn.execute("SELECT COUNT(*) FROM exam_entries").fetchone()[0])
            conn.execute("DELETE FROM exam_entries")
            conn.execute("DELETE FROM exam_batches")
            self._audit(
                conn,
                action="exam_clear",
                student_id="system",
                operator=operator,
                reason="clear_exam_schedule",
                created_at=now,
                detail={"deletedRows": deleted},
                session_ref=session_ref,
            )
        return {"deletedRows": deleted}

    def get_exam_overview(self, query: str = "", limit: int = 100) -> dict:
        q = query.strip()[:MAX_SEARCH_CHARS]
        cap = max(1, min(int(limit), 200))
        with self.connection() as conn:
            batch = conn.execute(
                "SELECT * FROM exam_batches ORDER BY id DESC LIMIT 1"
            ).fetchone()
            if batch is None:
                return {"batch": None, "classes": [], "items": [], "totalMatched": 0}
            batch_id = int(batch["id"])
            class_rows = conn.execute(
                """
                SELECT MIN(class_name) AS class_name, class_key, COUNT(*) AS exam_count
                FROM exam_entries
                WHERE batch_id = ?
                GROUP BY class_key
                ORDER BY class_key ASC
                """,
                (batch_id,),
            ).fetchall()
            if q:
                pat = like_pattern(q)
                norm_q = normalize_class_key(q)
                norm_pat = like_pattern(norm_q) if norm_q else pat
                total_matched = int(
                    conn.execute(
                        """
                        SELECT COUNT(*) FROM exam_entries
                        WHERE batch_id = ?
                          AND (
                            class_name LIKE ? ESCAPE '\\'
                            OR class_key LIKE ? ESCAPE '\\'
                            OR course_name LIKE ? ESCAPE '\\'
                            OR room_primary LIKE ? ESCAPE '\\'
                            OR room_secondary LIKE ? ESCAPE '\\'
                            OR teacher LIKE ? ESCAPE '\\'
                          )
                        """,
                        (batch_id, pat, norm_pat, pat, pat, pat, pat),
                    ).fetchone()[0]
                )
                entry_rows = conn.execute(
                    """
                    SELECT * FROM exam_entries
                    WHERE batch_id = ?
                      AND (
                        class_name LIKE ? ESCAPE '\\'
                        OR class_key LIKE ? ESCAPE '\\'
                        OR course_name LIKE ? ESCAPE '\\'
                        OR room_primary LIKE ? ESCAPE '\\'
                        OR room_secondary LIKE ? ESCAPE '\\'
                        OR teacher LIKE ? ESCAPE '\\'
                      )
                    ORDER BY exam_date ASC, start_time ASC, id ASC
                    LIMIT ?
                    """,
                    (batch_id, pat, norm_pat, pat, pat, pat, pat, cap),
                ).fetchall()
            else:
                total_matched = int(batch["row_count"])
                entry_rows = conn.execute(
                    """
                    SELECT * FROM exam_entries
                    WHERE batch_id = ?
                    ORDER BY exam_date ASC, start_time ASC, id ASC
                    LIMIT ?
                    """,
                    (batch_id, cap),
                ).fetchall()
        return {
            "batch": self._exam_batch_row(batch),
            "classes": [
                {
                    "className": r["class_name"],
                    "classKey": r["class_key"],
                    "examCount": int(r["exam_count"]),
                }
                for r in class_rows
            ],
            "items": [self._exam_entry_row(r) for r in entry_rows],
            "totalMatched": total_matched,
        }

    def list_exam_classes(self, query: str = "") -> dict:
        q = query.strip()[:MAX_SEARCH_CHARS]
        norm_q = normalize_class_key(q) if q else ""
        with self.connection() as conn:
            batch = conn.execute(
                "SELECT * FROM exam_batches ORDER BY id DESC LIMIT 1"
            ).fetchone()
            if batch is None:
                return {"batch": None, "classes": []}
            batch_id = int(batch["id"])
            rows = conn.execute(
                """
                SELECT MIN(class_name) AS class_name, class_key, COUNT(*) AS exam_count
                FROM exam_entries
                WHERE batch_id = ?
                GROUP BY class_key
                ORDER BY class_key ASC
                """,
                (batch_id,),
            ).fetchall()
        classes = [
            {
                "className": r["class_name"],
                "classKey": r["class_key"],
                "examCount": int(r["exam_count"]),
            }
            for r in rows
            if not q
            or q.lower() in r["class_name"].lower()
            or (norm_q and norm_q.lower() in r["class_key"].lower())
        ]
        return {
            "batch": self._exam_batch_row(batch),
            "classes": classes,
        }

    def query_student_exams(self, class_name: str, student_id: str = "") -> dict:
        clean_class = class_name.strip()[:80]
        clean_sid = student_id.strip()[:32]
        with self.connection() as conn:
            batch = conn.execute(
                "SELECT * FROM exam_batches ORDER BY id DESC LIMIT 1"
            ).fetchone()
            if batch is None:
                return {
                    "batch": None,
                    "requestedClassName": clean_class,
                    "matchedClassName": "",
                    "matchedClassKey": "",
                    "matchedByStudentId": False,
                    "exams": [],
                }
            batch_id = int(batch["id"])
            key_rows = conn.execute(
                "SELECT DISTINCT class_key FROM exam_entries WHERE batch_id = ?",
                (batch_id,),
            ).fetchall()
            matched_key = find_best_matching_class_key(
                clean_class,
                (r["class_key"] for r in key_rows),
            )
            if not matched_key:
                return {
                    "batch": self._exam_batch_row(batch),
                    "requestedClassName": clean_class,
                    "matchedClassName": "",
                    "matchedClassKey": "",
                    "matchedByStudentId": False,
                    "exams": [],
                }
            entry_rows = conn.execute(
                """
                SELECT * FROM exam_entries
                WHERE batch_id = ? AND class_key = ?
                ORDER BY exam_date ASC, start_time ASC, id ASC
                """,
                (batch_id, matched_key),
            ).fetchall()
        raw_items = [self._exam_entry_row(r) for r in entry_rows]
        filtered, matched_by_sid = filter_exams_for_student(raw_items, matched_key, clean_sid)
        matched_display = raw_items[0]["className"] if raw_items else clean_class
        return {
            "batch": self._exam_batch_row(batch),
            "requestedClassName": clean_class,
            "matchedClassName": matched_display,
            "matchedClassKey": matched_key,
            "matchedByStudentId": matched_by_sid,
            "exams": filtered,
        }

    # ── App 公告系统（服务端管理与客户端下发） ───────────────────────────────

    @staticmethod
    def _announcement_row(row: sqlite3.Row) -> dict:
        return {
            "id": int(row["id"]),
            "title": str(row["title"]),
            "content": str(row["content"]),
            "level": str(row["level"]),
            "pinned": bool(row["pinned"]),
            "active": bool(row["active"]),
            "actionLabel": str(row["action_label"] or ""),
            "actionUrl": str(row["action_url"] or ""),
            "createdBy": str(row["created_by"] or ""),
            "createdAt": int(row["created_at"]),
            "updatedAt": int(row["updated_at"]),
        }

    @staticmethod
    def _validate_announcement_fields(
        title: object,
        content: object,
        level: object = "info",
        pinned: object = False,
        active: object = True,
        action_label: object = "",
        action_url: object = "",
    ) -> dict:
        if not isinstance(title, str) or not 1 <= len(title.strip()) <= 80:
            raise ValidationError("公告标题需为 1 至 80 个字符")
        if not isinstance(content, str) or not 1 <= len(content.strip()) <= 2000:
            raise ValidationError("公告正文需为 1 至 2000 个字符")
        clean_title = title.strip()
        clean_content = content.strip()
        clean_level = str(level or "info").strip().lower()
        if clean_level not in ("info", "important"):
            clean_level = "info"
        clean_label = str(action_label or "").strip()[:24]
        clean_url = str(action_url or "").strip()[:512]
        if clean_url:
            scheme = urlsplit(clean_url).scheme.lower()
            if scheme not in ("http", "https"):
                raise ValidationError("跳转链接仅支持 http:// 或 https://")
            if not clean_label:
                clean_label = "查看详情"
        else:
            clean_label = ""
        return {
            "title": clean_title,
            "content": clean_content,
            "level": clean_level,
            "pinned": 1 if bool(pinned) else 0,
            "active": 1 if bool(active) else 0,
            "action_label": clean_label,
            "action_url": clean_url,
        }

    def list_active_announcements(self, limit: int = 20) -> list[dict]:
        safe_limit = max(1, min(int(limit), 50))
        with self.connection() as conn:
            rows = conn.execute(
                """
                SELECT * FROM app_announcements
                WHERE active = 1
                ORDER BY pinned DESC, updated_at DESC, id DESC
                LIMIT ?
                """,
                (safe_limit,),
            ).fetchall()
        return [self._announcement_row(r) for r in rows]

    def monitor_list_announcements(self, limit: int = 100) -> list[dict]:
        safe_limit = max(1, min(int(limit), 200))
        with self.connection() as conn:
            rows = conn.execute(
                """
                SELECT * FROM app_announcements
                ORDER BY active DESC, pinned DESC, updated_at DESC, id DESC
                LIMIT ?
                """,
                (safe_limit,),
            ).fetchall()
        return [self._announcement_row(r) for r in rows]

    def save_announcement(
        self,
        *,
        announcement_id: int | None,
        title: object,
        content: object,
        level: object = "info",
        pinned: object = False,
        active: object = True,
        action_label: object = "",
        action_url: object = "",
        operator: str = "monitor",
        session_ref: str = "",
    ) -> dict:
        fields = self._validate_announcement_fields(
            title=title,
            content=content,
            level=level,
            pinned=pinned,
            active=active,
            action_label=action_label,
            action_url=action_url,
        )
        now = now_ms()
        with self.connection() as conn:
            if announcement_id is not None and announcement_id > 0:
                existing = conn.execute(
                    "SELECT * FROM app_announcements WHERE id = ?",
                    (announcement_id,),
                ).fetchone()
                if existing is None:
                    raise ValidationError("目标公告不存在")
                updated_ts = max(now, int(existing["updated_at"]) + 1)
                conn.execute(
                    """
                    UPDATE app_announcements
                    SET title = ?, content = ?, level = ?, pinned = ?, active = ?,
                        action_label = ?, action_url = ?, updated_at = ?
                    WHERE id = ?
                    """,
                    (
                        fields["title"],
                        fields["content"],
                        fields["level"],
                        fields["pinned"],
                        fields["active"],
                        fields["action_label"],
                        fields["action_url"],
                        updated_ts,
                        announcement_id,
                    ),
                )
                row = conn.execute(
                    "SELECT * FROM app_announcements WHERE id = ?",
                    (announcement_id,),
                ).fetchone()
                self._audit(
                    conn,
                    action="announcement_update",
                    student_id="system",
                    operator=operator,
                    reason=None,
                    created_at=updated_ts,
                    detail={"id": announcement_id, "title": fields["title"]},
                    session_ref=session_ref,
                )
            else:
                cur = conn.execute(
                    """
                    INSERT INTO app_announcements(
                        title, content, level, pinned, active,
                        action_label, action_url, created_by, created_at, updated_at
                    ) VALUES(?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                    """,
                    (
                        fields["title"],
                        fields["content"],
                        fields["level"],
                        fields["pinned"],
                        fields["active"],
                        fields["action_label"],
                        fields["action_url"],
                        operator,
                        now,
                        now,
                    ),
                )
                new_id = int(cur.lastrowid)
                row = conn.execute(
                    "SELECT * FROM app_announcements WHERE id = ?",
                    (new_id,),
                ).fetchone()
                self._audit(
                    conn,
                    action="announcement_create",
                    student_id="system",
                    operator=operator,
                    reason=None,
                    created_at=now,
                    detail={"id": new_id, "title": fields["title"]},
                    session_ref=session_ref,
                )
            conn.commit()
        return self._announcement_row(row)

    def delete_announcement(
        self,
        *,
        announcement_id: int,
        operator: str = "monitor",
        session_ref: str = "",
    ) -> bool:
        with self.connection() as conn:
            row = conn.execute(
                "SELECT title FROM app_announcements WHERE id = ?",
                (announcement_id,),
            ).fetchone()
            if row is None:
                return False
            conn.execute("DELETE FROM app_announcements WHERE id = ?", (announcement_id,))
            self._audit(
                conn,
                action="announcement_delete",
                student_id="system",
                operator=operator,
                reason=None,
                created_at=now_ms(),
                detail={"id": announcement_id, "title": str(row["title"])},
                session_ref=session_ref,
            )
            conn.commit()
        return True

    def get_control_plane(self) -> dict:
        base = load_default_manifest()
        with self.connection() as conn:
            row = conn.execute(
                "SELECT manifest_json, updated_at FROM control_plane_state WHERE id = 1"
            ).fetchone()
        if row is None:
            return base
        try:
            stored = json.loads(str(row["manifest_json"]))
        except ValueError:
            return base
        return merge_stored_manifest(stored, base_manifest=base)

    def save_control_plane(
        self,
        payload: object,
        *,
        operator: str = "monitor",
        session_ref: str = "",
        mirror_export_path: str | Path | None = None,
    ) -> dict:
        base = load_default_manifest()
        with self.connection() as conn:
            conn.execute("BEGIN IMMEDIATE")
            row = conn.execute(
                "SELECT manifest_json, updated_at FROM control_plane_state WHERE id = 1"
            ).fetchone()
            if row is None:
                current = base
                prev_updated = 0
            else:
                try:
                    current = merge_stored_manifest(json.loads(str(row["manifest_json"])), base_manifest=base)
                except ValueError:
                    current = base
                prev_updated = int(row["updated_at"])
            updated_at = max(now_ms(), prev_updated + 1)
            saved, changed_modules = validate_and_merge_manifest(
                payload,
                current_manifest=current,
                base_manifest=base,
                updated_at=updated_at,
            )
            manifest_json = json.dumps(saved, ensure_ascii=False, separators=(",", ":"))
            conn.execute(
                """
                INSERT INTO control_plane_state(id, revision, manifest_json, updated_by, updated_at)
                VALUES(1, ?, ?, ?, ?)
                ON CONFLICT(id) DO UPDATE SET
                    revision = excluded.revision,
                    manifest_json = excluded.manifest_json,
                    updated_by = excluded.updated_by,
                    updated_at = excluded.updated_at
                """,
                (saved["revision"], manifest_json, operator, updated_at),
            )
            self._audit(
                conn,
                action="control_plane_update",
                student_id="system",
                operator=operator,
                reason=None,
                created_at=updated_at,
                detail={"revision": saved["revision"], "changedModules": changed_modules},
                session_ref=session_ref,
            )
            conn.commit()
        if mirror_export_path:
            export_static_mirror(saved, mirror_export_path)
        return saved

    def reset_control_plane(
        self,
        *,
        operator: str = "monitor",
        session_ref: str = "",
        mirror_export_path: str | Path | None = None,
    ) -> dict:
        base = load_default_manifest()
        with self.connection() as conn:
            conn.execute("BEGIN IMMEDIATE")
            row = conn.execute(
                "SELECT updated_at FROM control_plane_state WHERE id = 1"
            ).fetchone()
            prev_updated = int(row["updated_at"]) if row is not None else 0
            updated_at = max(now_ms(), prev_updated + 1)
            reset_manifest = dict(base)
            reset_manifest["updatedAt"] = updated_at
            manifest_json = json.dumps(reset_manifest, ensure_ascii=False, separators=(",", ":"))
            conn.execute(
                """
                INSERT INTO control_plane_state(id, revision, manifest_json, updated_by, updated_at)
                VALUES(1, ?, ?, ?, ?)
                ON CONFLICT(id) DO UPDATE SET
                    revision = excluded.revision,
                    manifest_json = excluded.manifest_json,
                    updated_by = excluded.updated_by,
                    updated_at = excluded.updated_at
                """,
                (reset_manifest["revision"], manifest_json, operator, updated_at),
            )
            self._audit(
                conn,
                action="control_plane_reset",
                student_id="system",
                operator=operator,
                reason=None,
                created_at=updated_at,
                detail={"revision": reset_manifest["revision"]},
                session_ref=session_ref,
            )
            conn.commit()
        if mirror_export_path:
            export_static_mirror(reset_manifest, mirror_export_path)
        return reset_manifest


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
    """Separate administrator login for the protected management dashboard.

    Chat access is approved per student and device; the disabled legacy shared
    chat password must never grant access to message/user management.
    Administrator sessions are short-lived, opaque random tokens kept only in
    memory (and only as SHA-256 digests).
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

    def operator(self) -> str:
        """Display identity for actions taken by the single admin account."""
        return "管理员"

    def session_ref(self, token: str | None) -> str | None:
        """Non-secret session reference stored alongside admin audit details."""
        if not token or len(token) > 200:
            return None
        digest = token_digest(token)
        now = now_ms()
        with self._lock:
            expires_at = self._sessions.get(digest)
            if expires_at is None or expires_at <= now:
                return None
        return "admin-" + digest[:12]


class ChatHandler(BaseHTTPRequestHandler):
    protocol_version = "HTTP/1.1"
    server_version = "JaptChat/2.0"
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
        has_cache_control = bool(
            extra_headers and any(k.lower() == "cache-control" for k in extra_headers)
        )
        self.send_response(status)
        self.send_header("Content-Type", "application/json; charset=utf-8")
        self.send_header("Content-Length", str(len(body)))
        if not has_cache_control:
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

    def _send_not_modified(self, extra_headers: dict | None = None) -> None:
        self._drain_request_body()
        self.send_response(304)
        self.send_header("Content-Length", "0")
        self.send_header("X-Content-Type-Options", "nosniff")
        self.send_header("Connection", "close")
        if extra_headers:
            for key, value in extra_headers.items():
                self.send_header(key, value)
        self.end_headers()
        self.close_connection = True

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

    def _read_json(self, max_bytes: int = MAX_BODY_BYTES) -> dict | None:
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
        if length > max_bytes:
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

    def _read_optional_json(self) -> dict | None:
        """Allow an omitted/zero-length body, but validate any JSON supplied."""
        raw_length = self.headers.get("Content-Length")
        if raw_length is None:
            return {}
        try:
            length = int(raw_length)
        except ValueError:
            self._fail(400, "请求格式不正确")
            return None
        if length == 0:
            return {}
        return self._read_json()

    def _bearer(self) -> str | None:
        header = self.headers.get("Authorization", "")
        if not header.startswith("Bearer "):
            return None
        token = header[7:].strip()
        return token or None

    def _require_auth(self) -> tuple[str, dict] | None:
        token = self._bearer()
        if token:
            user, reason = self.server.store.authenticate_detail(token)
        else:
            user, reason = None, "invalid"
        if user is None:
            if reason == "blacklisted":
                self._fail(401, "拒绝开启聊天功能")
            else:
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

    def _monitor_actor(self) -> tuple[str, str | None]:
        token = self._monitor_cookie()
        return (
            self.server.monitor_auth.operator(),
            self.server.monitor_auth.session_ref(token),
        )

    def _send_chat_access_error(self, exc: ChatAccessError) -> None:
        payload: dict[str, object] = {"ok": False, "error": exc.message}
        if exc.code in (
            "blacklisted",
            "pending",
            "rejected",
            "none",
            "device_mismatch",
        ):
            payload["status"] = exc.code
        self._send_json(exc.http_status, payload)

    def _verified_student(self, payload: dict) -> str | None:
        """Resolve the claimed id only through a fresh school CAS validation."""
        try:
            return self.server.cas_verifier.verify(
                payload.get("casTicket"), payload.get("studentId")
            )
        except ValidationError as exc:
            self._fail(400, str(exc))
            return None
        except CasVerificationError as exc:
            self._fail(exc.http_status, exc.message)
            return None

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

    @staticmethod
    def _q_str(query: dict[str, list[str]], key: str, default: str = "", strip: bool = True) -> str:
        values = query.get(key)
        if not values:
            return default
        return values[0].strip() if strip else values[0]

    @staticmethod
    def _q_int(
        query: dict[str, list[str]],
        key: str,
        default: int | None,
        lo: int | None = None,
        hi: int | None = None,
    ) -> int | None:
        values = query.get(key)
        if not values:
            return default
        val = int(values[0])
        if (lo is not None and val < lo) or (hi is not None and val > hi):
            raise ValueError
        return val

    @staticmethod
    def _payload_student_id(payload: dict) -> object:
        return payload.get("studentId") if "studentId" in payload else payload.get("student_id")

    def _require_cas_payload(self) -> tuple[dict, str] | None:
        payload = self._read_json()
        if payload is None:
            return None
        student_id = self._verified_student(payload)
        return None if student_id is None else (payload, student_id)

    def _dispatch(self, method: str, fn) -> None:
        try:
            fn()
        except ValidationError as exc:
            self._fail(400, str(exc))
        except (ApplicationNotFoundError, BlacklistNotFoundError) as exc:
            self._fail(404, str(exc))
        except ChatAccessError as exc:
            self._send_chat_access_error(exc)
        except MessageNotFoundError:
            self._fail(404, "消息不存在")
        except MessageForbiddenError:
            self._fail(403, "只能撤回自己的消息")
        except UserMutedError as exc:
            self._send_json(
                403,
                {
                    "ok": False,
                    "error": "你已被禁言，解除时间：" + format_muted_until(exc.muted_until),
                    "mutedUntil": exc.muted_until,
                },
            )
        except Exception as exc:  # keep secrets and stack traces out of responses
            sys.stderr.write(f"[japt-chat] {method} error: {type(exc).__name__}\n")
            self._fail(500, "聊天服务器暂时不可用，请稍后重试")

    def _handle_monitor_snapshot(self) -> None:
        if not self._require_monitor_auth():
            return
        snapshot = self.server.store.monitor_snapshot()
        snapshot.update(
            {
                "ok": True,
                "service": "japt-chat",
                "version": 2,
                "serverTime": now_ms(),
                "uptimeSeconds": max(0, int(time.monotonic() - self.server.started_at)),
            }
        )
        self._send_json(200, snapshot)

    def _handle_monitor_list_applications(self, query: dict[str, list[str]]) -> None:
        if not self._require_monitor_auth():
            return
        applications = self.server.store.monitor_list_applications(
            self._q_str(query, "status", "all", strip=False),
            self._q_str(query, "q"),
        )
        self._send_json(200, {"ok": True, "applications": applications})

    def _handle_monitor_review_application(self) -> None:
        if not self._require_monitor_auth():
            return
        payload = self._read_json()
        if payload is None:
            return
        operator, session_ref = self._monitor_actor()
        application = self.server.store.monitor_review_application(
            payload.get("id"),
            payload.get("action"),
            payload.get("reason"),
            operator,
            session_ref,
        )
        self._send_json(200, {"ok": True, "application": application})

    def _handle_monitor_list_blacklist(self, query: dict[str, list[str]]) -> None:
        if not self._require_monitor_auth():
            return
        entries = self.server.store.monitor_list_blacklist(self._q_str(query, "q"))
        self._send_json(200, {"ok": True, "blacklist": entries})

    def _handle_monitor_add_blacklist(self) -> None:
        if not self._require_monitor_auth():
            return
        payload = self._read_json()
        if payload is None:
            return
        operator, session_ref = self._monitor_actor()
        entry, created = self.server.store.monitor_add_blacklist(
            self._payload_student_id(payload), payload.get("reason"), operator, session_ref
        )
        self._send_json(200, {"ok": True, "entry": entry, "alreadyBlacklisted": not created})

    def _handle_monitor_remove_blacklist(self) -> None:
        if not self._require_monitor_auth():
            return
        payload = self._read_json()
        if payload is None:
            return
        operator, session_ref = self._monitor_actor()
        entry = self.server.store.monitor_remove_blacklist(
            self._payload_student_id(payload), operator, session_ref
        )
        self._send_json(
            200,
            {
                "ok": True,
                "entry": entry,
                "message": "已解除聊天黑名单；该学号需重新申请开通，不会自动恢复权限。",
            },
        )

    def _handle_monitor_blacklist_history(self, query: dict[str, list[str]]) -> None:
        if not self._require_monitor_auth():
            return
        try:
            limit = self._q_int(query, "limit", 100)
        except (ValueError, TypeError):
            self._fail(400, "查询参数无效")
            return
        history = self.server.store.monitor_blacklist_history(self._q_str(query, "q"), limit)
        self._send_json(200, {"ok": True, "history": history})

    def do_GET(self) -> None:
        def route() -> None:
            parsed = urlsplit(self.path)
            path = parsed.path
            if path == "/api/v1/health":
                self._send_json(200, {"ok": True, "service": "japt-chat", "version": 1})
                return
            if path in ("/monitor", "/monitor/"):
                self._handle_monitor_page()
                return
            if path == "/monitor/api/snapshot":
                self._handle_monitor_snapshot()
                return
            query_routes = {
                "/monitor/api/chat-applications": self._handle_monitor_list_applications,
                "/monitor/api/blacklist": self._handle_monitor_list_blacklist,
                "/monitor/api/blacklist/history": self._handle_monitor_blacklist_history,
                "/monitor/api/users": self._handle_monitor_list_users,
                "/monitor/api/messages": self._handle_monitor_search_messages,
                "/monitor/api/exams": self._handle_monitor_exams,
                "/monitor/api/announcements": self._handle_monitor_list_announcements,
                "/monitor/api/control-plane": self._handle_monitor_get_control_plane,
                "/api/v1/config/control-plane": self._handle_public_control_plane,
                "/api/v1/announcements/active": self._handle_public_active_announcements,
                "/api/v1/exams/classes": self._handle_exam_classes,
                "/api/v1/exams/query": self._handle_exam_query,
                "/api/v1/chat/users": self._handle_chat_users,
                "/api/v1/chat/messages": self._handle_list_messages,
            }
            handler = query_routes.get(path)
            if handler is not None:
                handler(parse_qs(parsed.query))
            elif m := MEDIA_DOWNLOAD_PATH_RE.fullmatch(path):
                self._handle_download_media(m.group(1))
            else:
                self._fail(404, "接口不存在")

        self._dispatch("GET", route)

    def do_POST(self) -> None:
        def route() -> None:
            path = urlsplit(self.path).path
            exact_routes = {
                "/api/v1/auth/login": self._handle_login,
                "/monitor/api/login": self._handle_monitor_login,
                "/monitor/api/logout": self._handle_monitor_logout,
                "/monitor/api/chat-applications/review": self._handle_monitor_review_application,
                "/monitor/api/blacklist": self._handle_monitor_add_blacklist,
                "/monitor/api/blacklist/remove": self._handle_monitor_remove_blacklist,
                "/monitor/api/messages/delete": self._handle_monitor_delete_messages,
                "/monitor/api/messages/clear": self._handle_monitor_clear_messages,
                "/monitor/api/messages/pin": self._handle_monitor_pin_message,
                "/monitor/api/exams/upload": self._handle_monitor_exams_upload,
                "/monitor/api/exams/clear": self._handle_monitor_exams_clear,
                "/monitor/api/announcements/save": self._handle_monitor_save_announcement,
                "/monitor/api/announcements/delete": self._handle_monitor_delete_announcement,
                "/monitor/api/control-plane": self._handle_monitor_save_control_plane,
                "/monitor/api/control-plane/reset": self._handle_monitor_reset_control_plane,
                "/api/v1/chat/messages": self._handle_send_message,
                "/api/v1/chat/media": self._handle_upload_media,
                "/api/v1/chat/logout": self._handle_logout,
                "/api/v1/chat/access/apply": self._handle_access_apply,
                "/api/v1/chat/access/status": self._handle_access_status,
                "/api/v1/chat/access/enter": self._handle_access_enter,
                "/api/v1/chat/account/delete": self._handle_delete_account,
            }
            handler = exact_routes.get(path)
            if handler is not None:
                handler()
                return
            if m := MONITOR_MUTE_PATH_RE.fullmatch(path):
                self._handle_monitor_mute(m.group(1))
            elif m := MONITOR_UNMUTE_PATH_RE.fullmatch(path):
                self._handle_monitor_unmute(m.group(1))
            elif m := MESSAGE_RECALL_PATH_RE.fullmatch(path):
                self._handle_recall_message(int(m.group(1)))
            elif m := MESSAGE_EDIT_PATH_RE.fullmatch(path):
                self._handle_edit_message(int(m.group(1)))
            elif m := MESSAGE_REACTION_PATH_RE.fullmatch(path):
                self._handle_toggle_reaction(int(m.group(1)))
            else:
                self._fail(404, "接口不存在")

        self._dispatch("POST", route)

    def do_PATCH(self) -> None:
        def route() -> None:
            if urlsplit(self.path).path == "/api/v1/chat/me":
                self._handle_update_profile()
            else:
                self._fail(404, "接口不存在")

        self._dispatch("PATCH", route)

    def _handle_login(self) -> None:
        # Shared-password login is permanently disabled. Do not parse or
        # validate the password, and never fall back to issuing a session.
        self._fail(410, "聊天已改为申请开通，请更新客户端")

    def _handle_access_apply(self) -> None:
        ctx = self._require_cas_payload()
        if ctx is None:
            return
        payload, student_id = ctx
        application, status, message = self.server.store.apply_chat(
            student_id, payload.get("deviceId")
        )
        # An application response intentionally never contains a bearer token.
        self._send_json(
            200,
            {"ok": True, "application": application, "status": status, "message": message},
        )

    def _handle_access_status(self) -> None:
        ctx = self._require_cas_payload()
        if ctx is None:
            return
        payload, student_id = ctx
        self._send_json(200, self.server.store.access_status(student_id, payload.get("deviceId")))

    def _handle_access_enter(self) -> None:
        ctx = self._require_cas_payload()
        if ctx is None:
            return
        payload, student_id = ctx
        token, expires_at, user = self.server.store.enter_chat(
            student_id, payload.get("deviceId")
        )
        self._send_json(
            200,
            {"ok": True, "status": "approved", "token": token, "expiresAt": expires_at, "user": user},
        )

    def _handle_delete_account(self) -> None:
        ctx = self._require_cas_payload()
        if ctx is None:
            return
        _, student_id = ctx
        self._send_json(200, self.server.store.delete_account(student_id))

    def _handle_list_messages(self, query: dict[str, list[str]]) -> None:
        auth = self._require_auth()
        if auth is None:
            return
        _, user = auth
        try:
            after_revision = self._q_int(query, "after", None, 0, MAX_SQLITE_INT)
            limit = self._q_int(query, "limit", 60, 1, 100)
        except (ValueError, TypeError):
            self._fail(400, "查询参数无效")
            return
        messages, reset_epoch, pinned_msg = self.server.store.list_messages_page(
            after_revision, limit, viewer_id=user["id"]
        )
        self._send_json(
            200,
            {
                "ok": True,
                "messages": messages,
                "online": self.server.store.online_count(),
                "serverTime": now_ms(),
                "me": user,
                "resetEpoch": reset_epoch,
                "pinnedMessage": pinned_msg,
            },
        )

    def _handle_chat_users(self, query: dict[str, list[str]]) -> None:
        if self._require_auth() is None:
            return
        id_values = query.get("ids")
        if not id_values or len(id_values) != 1 or not id_values[0]:
            self._fail(400, "查询参数无效")
            return
        raw_ids = id_values[0].split(",")
        if len(raw_ids) > MAX_CHAT_USERS or any(
            USER_ID_RE.fullmatch(user_id) is None for user_id in raw_ids
        ):
            self._fail(400, "查询参数无效")
            return
        users = self.server.store.get_users(list(dict.fromkeys(raw_ids)))
        self._send_json(200, {"ok": True, "users": users})

    def _handle_upload_media(self) -> None:
        auth = self._require_auth()
        if auth is None:
            return
        _, user = auth
        mime = self.headers.get("Content-Type", "").split(";")[0].strip().lower()
        if mime not in MEDIA_MIME_EXT:
            self._fail(415, "仅支持 JPEG / PNG / WebP / GIF 图片")
            return
        max_allowed = MAX_MEDIA_GIF_BYTES if mime == "image/gif" else MAX_MEDIA_IMAGE_BYTES
        try:
            length = int(self.headers.get("Content-Length", "0"))
        except ValueError:
            self._fail(400, "请求格式不正确")
            return
        if length <= 0:
            self._fail(400, "图片内容不能为空")
            return
        if length > max_allowed:
            self._fail(413, "图片体积超出限制（静态图 ≤600KB，GIF ≤1.5MB）")
            return
        self._request_body_consumed = True
        raw = self.rfile.read(length)
        if len(raw) != length:
            self._fail(400, "图片上传不完整，请重试")
            return
        kind = self.headers.get("X-Media-Kind", "image").strip().lower()
        try:
            width = int(self.headers.get("X-Media-Width", "0") or "0")
            height = int(self.headers.get("X-Media-Height", "0") or "0")
        except ValueError:
            width, height = 0, 0
        try:
            media = self.server.store.save_media(
                user["id"], raw, mime, width=width, height=height, kind=kind
            )
        except UserNotFoundError:
            self._fail(401, "聊天登录状态已失效，请在设置中重新开启")
            return
        self._send_json(200, {"ok": True, "media": media})

    def _handle_download_media(self, media_id: str) -> None:
        if self._require_auth() is None:
            return
        loaded = self.server.store.load_media(media_id)
        if loaded is None:
            self._fail(404, "图片不存在或已过期")
            return
        data, mime = loaded
        self._status = 200
        self.send_response(200)
        self.send_header("Content-Type", mime)
        self.send_header("Content-Length", str(len(data)))
        self.send_header("Cache-Control", "private, max-age=86400")
        self.send_header("X-Content-Type-Options", "nosniff")
        self.send_header("Connection", "close")
        self.end_headers()
        self.wfile.write(data)
        self.close_connection = True

    def _handle_send_message(self) -> None:
        auth = self._require_auth()
        if auth is None:
            return
        _, user = auth
        payload = self._read_json()
        if payload is None:
            return
        raw_type = payload.get("msgType", "text")
        if not isinstance(raw_type, str) or raw_type not in ALLOWED_MESSAGE_TYPES:
            self._fail(400, "消息类型无效")
            return
        msg_type = raw_type
        media_id: str | None = None
        if msg_type == "text":
            text = validate_message(payload.get("text"))
            if text is None:
                self._fail(400, "消息需为 1 至 500 个字符")
                return
        elif msg_type == "emoji_sticker":
            text = validate_emoji_sticker(payload.get("text"))
            if text is None:
                self._fail(400, "表情贴纸无效")
                return
        else:
            raw_media_id = payload.get("mediaId")
            if not isinstance(raw_media_id, str) or not MEDIA_ID_RE.fullmatch(raw_media_id):
                self._fail(400, "缺少有效的图片标识")
                return
            media_id = raw_media_id
            text = validate_optional_caption(payload.get("text"))
            if text is None:
                self._fail(400, "附带文字需在 500 字以内")
                return
        client_id = payload.get("clientId")
        if not isinstance(client_id, str) or not CLIENT_ID_RE.fullmatch(client_id):
            self._fail(400, "消息标识无效")
            return
        raw_reply_id = payload.get("replyToId")
        reply_to_id: int | None = None
        if raw_reply_id is not None:
            if type(raw_reply_id) is not int or not 1 <= raw_reply_id <= MAX_SQLITE_INT:
                self._fail(400, "引用消息标识无效")
                return
            reply_to_id = raw_reply_id
        try:
            message = self.server.store.send_message(
                user["id"],
                client_id,
                text,
                reply_to_id=reply_to_id,
                msg_type=msg_type,
                media_id=media_id,
            )
        except UserNotFoundError:
            self._fail(401, "聊天登录状态已失效，请在设置中重新开启")
            return
        self._send_json(200, {"ok": True, "message": message})

    def _handle_recall_message(self, message_id: int) -> None:
        auth = self._require_auth()
        if auth is None:
            return
        _, user = auth
        if self._read_optional_json() is None:
            return
        message = self.server.store.recall_message(user["id"], message_id)
        self._send_json(200, {"ok": True, "message": message})

    def _handle_edit_message(self, message_id: int) -> None:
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
        try:
            message = self.server.store.edit_message(user["id"], message_id, text)
        except UserNotFoundError:
            self._fail(401, "聊天登录状态已失效，请在设置中重新开启")
            return
        self._send_json(200, {"ok": True, "message": message})

    def _handle_toggle_reaction(self, message_id: int) -> None:
        auth = self._require_auth()
        if auth is None:
            return
        _, user = auth
        payload = self._read_json()
        if payload is None:
            return
        emoji = payload.get("emoji")
        if not isinstance(emoji, str) or emoji not in ALLOWED_REACTION_SET:
            self._fail(400, "不支持的表情回应")
            return
        message = self.server.store.toggle_reaction(user["id"], message_id, emoji)
        self._send_json(200, {"ok": True, "message": message})

    def _handle_update_profile(self) -> None:
        auth = self._require_auth()
        if auth is None:
            return
        _, user = auth
        payload = self._read_json()
        if payload is None:
            return
        has_nickname, has_avatar = "nickname" in payload, "avatar" in payload
        if not has_nickname and not has_avatar:
            self._fail(400, "请提供要更新的昵称或头像")
            return
        nickname = validate_nickname(payload.get("nickname")) if has_nickname else None
        if has_nickname and nickname is None:
            self._fail(400, "昵称需为 1 至 16 个字符")
            return
        avatar = validate_avatar(payload.get("avatar")) if has_avatar else None
        if has_avatar and avatar is None:
            self._fail(400, "头像格式无效或超出大小限制")
            return
        try:
            updated = self.server.store.update_profile(user["id"], nickname=nickname, avatar=avatar)
        except UserNotFoundError:
            self._fail(401, "聊天登录状态已失效，请在设置中重新开启")
            return
        self._send_json(200, {"ok": True, "user": updated})

    def _handle_update_nickname(self) -> None:
        self._handle_update_profile()

    def _handle_monitor_list_users(self, query: dict[str, list[str]]) -> None:
        if not self._require_monitor_auth():
            return
        try:
            search = self._q_str(query, "query")
            if len(search) > MAX_SEARCH_CHARS:
                raise ValueError
            limit = self._q_int(query, "limit", MAX_CHAT_USERS, 1, MAX_CHAT_USERS)
        except (ValueError, TypeError):
            self._fail(400, "查询参数无效")
            return
        self._send_json(200, {"ok": True, "users": self.server.store.monitor_list_users(search, limit)})

    def _handle_monitor_search_messages(self, query: dict[str, list[str]]) -> None:
        if not self._require_monitor_auth():
            return
        try:
            search = self._q_str(query, "query")
            if len(search) > MAX_SEARCH_CHARS:
                raise ValueError
            user_values = query.get("userId")
            user_id = user_values[0] if user_values else None
            if user_id is not None and USER_ID_RE.fullmatch(user_id) is None:
                raise ValueError
            before_id = self._q_int(query, "beforeId", None, 0, MAX_SQLITE_INT)
            limit = self._q_int(query, "limit", MONITOR_MESSAGE_LIMIT, 1, 100)
            messages, has_more = self.server.store.monitor_search_messages(
                search, user_id, before_id, limit
            )
        except (ValueError, TypeError):
            self._fail(400, "查询参数无效")
            return
        self._send_json(200, {"ok": True, "messages": messages, "hasMore": has_more})

    def _handle_monitor_mute(self, user_id: str) -> None:
        if not self._require_monitor_auth():
            return
        payload = self._read_json()
        if payload is None:
            return
        minutes = payload.get("minutes")
        if type(minutes) is not int or not 1 <= minutes <= MAX_MUTE_MINUTES:
            self._fail(400, "禁言时长需为 1 至 43200 分钟")
            return
        try:
            updated = self.server.store.monitor_mute_user(user_id, minutes)
        except UserNotFoundError:
            self._fail(404, "用户不存在")
            return
        self._send_json(200, {"ok": True, "user": updated})

    def _handle_monitor_unmute(self, user_id: str) -> None:
        if not self._require_monitor_auth():
            return
        try:
            updated = self.server.store.monitor_unmute_user(user_id)
        except UserNotFoundError:
            self._fail(404, "用户不存在")
            return
        self._send_json(200, {"ok": True, "user": updated})

    def _handle_monitor_delete_messages(self) -> None:
        if not self._require_monitor_auth():
            return
        payload = self._read_json()
        if payload is None:
            return
        ids = payload.get("ids")
        if not isinstance(ids, list) or not 1 <= len(ids) <= MAX_DELETE_IDS:
            self._fail(400, "消息 ID 列表需包含 1 至 200 个整数")
            return
        if any(type(item) is not int or not 1 <= item <= MAX_SQLITE_INT for item in ids):
            self._fail(400, "消息 ID 列表需包含 1 至 200 个整数")
            return
        deleted = self.server.store.monitor_delete_messages(ids)
        self._send_json(200, {"ok": True, "deleted": deleted})

    def _handle_monitor_clear_messages(self) -> None:
        if not self._require_monitor_auth():
            return
        payload = self._read_json()
        if payload is None:
            return
        if payload.get("confirm") != "CLEAR_ALL":
            self._fail(400, "请输入 CLEAR_ALL 确认清空全部聊天记录")
            return
        reset_epoch, deleted = self.server.store.monitor_clear_messages()
        self._send_json(200, {"ok": True, "resetEpoch": reset_epoch, "deleted": deleted})

    def _handle_monitor_pin_message(self) -> None:
        if not self._require_monitor_auth():
            return
        payload = self._read_json()
        if payload is None:
            return
        raw_id = payload.get("messageId")
        if raw_id is not None and (type(raw_id) is not int or not 1 <= raw_id <= MAX_SQLITE_INT):
            self._fail(400, "消息 ID 无效")
            return
        pinned = self.server.store.monitor_pin_message(raw_id)
        self._send_json(200, {"ok": True, "pinnedMessage": pinned})

    def _handle_logout(self) -> None:
        auth = self._require_auth()
        if auth is None:
            return
        token, _ = auth
        self.server.store.logout(token)
        self._send_json(200, {"ok": True})

    def _handle_monitor_exams(self, query: dict[str, list[str]]) -> None:
        if not self._require_monitor_auth():
            return
        limit = self._q_int(query, "limit", 100, 1, 200)
        if limit is None:
            return
        data = self.server.store.get_exam_overview(self._q_str(query, "q"), limit)
        self._send_json(200, {"ok": True, **data})

    def _handle_monitor_exams_upload(self) -> None:
        if not self._require_monitor_auth():
            return
        operator, session_ref = self._monitor_actor()
        payload = self._read_json(max_bytes=MAX_EXAM_UPLOAD_BODY_BYTES)
        if payload is None:
            return
        b64 = payload.get("contentBase64")
        if not isinstance(b64, str) or not b64.strip():
            self._fail(400, "缺少文件内容")
            return
        filename = payload.get("filename") if isinstance(payload.get("filename"), str) else "exams.xlsx"
        term = payload.get("term") if isinstance(payload.get("term"), str) else ""
        try:
            raw_bytes = base64.b64decode(b64.strip(), validate=True)
        except (ValueError, binascii.Error):
            self._fail(400, "文件编码格式不正确")
            return
        if len(raw_bytes) > MAX_EXAM_XLSX_BYTES:
            self._fail(413, "考试安排表文件不能超过 8 MB")
            return
        try:
            result = self.server.store.upload_exam_schedule(
                raw_bytes=raw_bytes,
                filename=filename,
                operator=operator,
                term_override=term,
                session_ref=session_ref,
            )
        except ExamImportError as exc:
            self._fail(400, str(exc))
            return
        self._send_json(200, {"ok": True, **result})

    def _handle_monitor_exams_clear(self) -> None:
        if not self._require_monitor_auth():
            return
        operator, session_ref = self._monitor_actor()
        if self._read_optional_json() is None:
            return
        result = self.server.store.clear_exam_schedule(
            operator=operator,
            session_ref=session_ref,
        )
        self._send_json(200, {"ok": True, **result})

    def _handle_exam_classes(self, query: dict[str, list[str]]) -> None:
        data = self.server.store.list_exam_classes(self._q_str(query, "q"))
        self._send_json(200, {"ok": True, **data})

    def _handle_exam_query(self, query: dict[str, list[str]]) -> None:
        class_name = self._q_str(query, "className")
        student_id = self._q_str(query, "studentId")
        if not class_name:
            self._fail(400, "请提供班级名称")
            return
        data = self.server.store.query_student_exams(class_name=class_name, student_id=student_id)
        self._send_json(200, {"ok": True, **data})

    def _handle_public_active_announcements(self, _query: dict[str, list[str]]) -> None:
        items = self.server.store.list_active_announcements()
        self._send_json(200, {"ok": True, "serverTime": now_ms(), "announcements": items})

    def _handle_monitor_list_announcements(self, _query: dict[str, list[str]]) -> None:
        if not self._require_monitor_auth():
            return
        items = self.server.store.monitor_list_announcements()
        self._send_json(200, {"ok": True, "serverTime": now_ms(), "announcements": items})

    def _handle_monitor_save_announcement(self) -> None:
        if not self._require_monitor_auth():
            return
        payload = self._read_json()
        if payload is None:
            return
        raw_id = payload.get("id")
        announcement_id: int | None = None
        if raw_id is not None and str(raw_id).strip() != "":
            try:
                announcement_id = int(raw_id)
            except (TypeError, ValueError):
                self._fail(400, "公告编号无效")
                return
        operator, session_ref = self._monitor_actor()
        try:
            saved = self.server.store.save_announcement(
                announcement_id=announcement_id,
                title=payload.get("title"),
                content=payload.get("content"),
                level=payload.get("level", "info"),
                pinned=payload.get("pinned", False),
                active=payload.get("active", True),
                action_label=payload.get("actionLabel", ""),
                action_url=payload.get("actionUrl", ""),
                operator=operator,
                session_ref=session_ref,
            )
        except ValidationError as exc:
            self._fail(400, str(exc))
            return
        self._send_json(200, {"ok": True, "announcement": saved})

    def _handle_monitor_delete_announcement(self) -> None:
        if not self._require_monitor_auth():
            return
        payload = self._read_json()
        if payload is None:
            return
        try:
            announcement_id = int(payload.get("id"))
        except (TypeError, ValueError):
            self._fail(400, "公告编号无效")
            return
        operator, session_ref = self._monitor_actor()
        deleted = self.server.store.delete_announcement(
            announcement_id=announcement_id,
            operator=operator,
            session_ref=session_ref,
        )
        if not deleted:
            self._fail(404, "目标公告不存在")
            return
        self._send_json(200, {"ok": True, "deletedId": announcement_id})

    def _control_plane_mirror_path(self) -> Path | None:
        raw = str(self.server.config.get("control_plane_mirror_path", "") or "").strip()
        return Path(raw) if raw else None

    def _handle_public_control_plane(self, _query: dict[str, list[str]]) -> None:
        manifest = self.server.store.get_control_plane()
        revision = str(manifest.get("revision", ""))
        headers = {
            "ETag": f'"{revision}"',
            "Cache-Control": "public, max-age=60",
        }
        if etag_matches(self.headers.get("If-None-Match"), revision):
            self._send_not_modified(extra_headers=headers)
            return
        self._send_json(200, manifest, extra_headers=headers)

    def _handle_monitor_get_control_plane(self, _query: dict[str, list[str]]) -> None:
        if not self._require_monitor_auth():
            return
        mirror_path = self._control_plane_mirror_path()
        self._send_json(
            200,
            {
                "ok": True,
                "serverTime": now_ms(),
                "controlPlane": self.server.store.get_control_plane(),
                "defaultControlPlane": load_default_manifest(),
                "mirrorExportPath": str(mirror_path) if mirror_path else "",
            },
        )

    def _handle_monitor_save_control_plane(self) -> None:
        if not self._require_monitor_auth():
            return
        payload = self._read_json()
        if payload is None:
            return
        operator, session_ref = self._monitor_actor()
        try:
            saved = self.server.store.save_control_plane(
                payload,
                operator=operator,
                session_ref=session_ref,
                mirror_export_path=self._control_plane_mirror_path(),
            )
        except ValidationError as exc:
            self._fail(400, str(exc))
            return
        self._send_json(200, {"ok": True, "controlPlane": saved})

    def _handle_monitor_reset_control_plane(self) -> None:
        if not self._require_monitor_auth():
            return
        operator, session_ref = self._monitor_actor()
        reset_manifest = self.server.store.reset_control_plane(
            operator=operator,
            session_ref=session_ref,
            mirror_export_path=self._control_plane_mirror_path(),
        )
        self._send_json(200, {"ok": True, "controlPlane": reset_manifest})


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
        cas_verifier: CasIdentityVerifier | None = None,
    ):
        self.store = store
        self.config = config
        self.throttle = throttle or LoginThrottle()
        self.tls_context = tls_context
        self.monitor_auth = monitor_auth or MonitorAuth(config)
        self.monitor_throttle = monitor_throttle or LoginThrottle(max_failures=5, window_seconds=300)
        self.cas_verifier = cas_verifier or CasIdentityVerifier(
            validate_url=str(config.get("cas_validate_url", CAS_DEFAULT_VALIDATE_URL)),
            service=str(config.get("cas_service", CAS_DEFAULT_SERVICE)),
            timeout_seconds=float(config.get("cas_timeout_seconds", 8.0)),
        )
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
    """Legacy compatibility helper. The stored password is never accepted for chat login."""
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
        "--set-password",
        action="store_true",
        help="已停用：仅兼容旧配置（聊天改为学号申请审批开通，不再接受共享密码登录）",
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
        print(
            "Legacy password field updated for compatibility only. "
            "Shared-password chat login is disabled; restart is not required for chat access."
        )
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
