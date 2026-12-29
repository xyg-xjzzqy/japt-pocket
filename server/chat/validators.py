"""Pure stateless validators, hashing helpers, and domain exceptions for JAPT server."""

from __future__ import annotations

import base64
import binascii
import hashlib
import hmac
import re
import time
import unicodedata
from datetime import datetime, timedelta, timezone

MAX_AVATAR_BYTES = 32_768
MAX_MEDIA_IMAGE_BYTES = 600 * 1024
MAX_MEDIA_GIF_BYTES = 1_572_864
MAX_MESSAGE_CHARS = 500
MAX_NICKNAME_CHARS = 16
MAX_REASON_CHARS = 200
MAX_DEVICE_ID_CHARS = 128
MAX_REPLY_PREVIEW_CHARS = 80

DEVICE_ID_RE = re.compile(r"^[A-Za-z0-9_-]{16,64}$")
STUDENT_ID_RE = re.compile(r"^[A-Za-z0-9]{4,32}$")
CLIENT_ID_RE = re.compile(r"^[A-Za-z0-9_-]{8,64}$")
USER_ID_RE = re.compile(r"^u_[A-Za-z0-9_-]{1,60}$")
LEGACY_NICKNAME_RE = re.compile(r"^吉职同学([0-9]{4})$")
AVATAR_DATA_URL_RE = re.compile(r"^data:image/(jpeg|png|webp);base64,([A-Za-z0-9+/]*={0,2})$")
CHINA_TZ = timezone(timedelta(hours=8))


class UserMutedError(Exception):
    def __init__(self, muted_until: int):
        super().__init__("user is muted")
        self.muted_until = int(muted_until)


class UserNotFoundError(LookupError):
    pass


class MessageNotFoundError(LookupError):
    pass


class MessageForbiddenError(PermissionError):
    pass


class ValidationError(ValueError):
    """A user-facing validation failure (HTTP 400)."""


class ChatAccessError(Exception):
    """A denied chat-access operation with a stable machine-readable state."""

    def __init__(self, code: str, message: str, http_status: int = 403):
        super().__init__(message)
        self.code = code
        self.message = message
        self.http_status = http_status


class ApplicationNotFoundError(LookupError):
    pass


class BlacklistNotFoundError(LookupError):
    pass


class CasVerificationError(Exception):
    """The CAS ticket could not prove the claimed student's identity."""

    def __init__(self, message: str, http_status: int = 401):
        super().__init__(message)
        self.message = message
        self.http_status = http_status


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


def validate_student_id(value: object) -> str:
    if not isinstance(value, str):
        raise ValidationError("学号需为 4 至 32 位字母或数字")
    text = value.strip()
    if STUDENT_ID_RE.fullmatch(text) is None:
        raise ValidationError("学号需为 4 至 32 位字母或数字")
    return text


def validate_device_id(value: object) -> str:
    """Validate the opaque device supplied by a chat client.

    The approval flow intentionally does not require a particular device-id
    format; clients in the wild already send ids shorter than the legacy
    login format. Keep it printable, bounded and non-empty instead.
    """
    if not isinstance(value, str):
        raise ValidationError("设备标识无效")
    text = value.strip()
    if not 1 <= len(text) <= MAX_DEVICE_ID_CHARS:
        raise ValidationError("设备标识无效")
    if any(ord(ch) < 33 or ord(ch) > 126 for ch in text):
        raise ValidationError("设备标识无效")
    return text


def validate_reason(value: object, *, required: bool = True) -> str:
    if value is None and not required:
        return ""
    if not isinstance(value, str):
        raise ValidationError("请填写原因")
    text = value.strip()
    if not text or len(text) > MAX_REASON_CHARS:
        raise ValidationError("请填写原因（1 至 200 个字符）")
    if any(unicodedata.category(ch)[0] == "C" for ch in text):
        raise ValidationError("原因包含无效字符")
    return text


def mask_device_id(value: str) -> str:
    """Return a short non-reversible-looking fingerprint for the dashboard."""
    if len(value) <= 2:
        # Keep even very short opaque client identifiers out of the dashboard.
        return f"已隐藏（{len(value)} 位）"
    if len(value) <= 8:
        return value[:1] + "…" + value[-1:]
    return value[:4] + "…" + value[-4:]


def validate_avatar(value: object) -> str | None:
    """Validate an avatar data URL and its decoded image signature."""
    if not isinstance(value, str):
        return None
    if value == "":
        return ""
    match = AVATAR_DATA_URL_RE.fullmatch(value)
    if match is None:
        return None
    mime = match.group(1)
    encoded = match.group(2)
    if not encoded or len(encoded) % 4 != 0:
        return None
    try:
        raw = base64.b64decode(encoded, validate=True)
    except (binascii.Error, ValueError):
        return None
    if not 1 <= len(raw) <= MAX_AVATAR_BYTES:
        return None
    # Reject non-canonical base64 so clients and the database agree byte-for-byte.
    if base64.b64encode(raw).decode("ascii") != encoded:
        return None
    if mime == "jpeg":
        if not raw.startswith(b"\xff\xd8\xff"):
            return None
    elif mime == "png":
        if not raw.startswith(b"\x89PNG\r\n\x1a\n"):
            return None
    elif mime == "webp":
        if len(raw) < 12 or raw[:4] != b"RIFF" or raw[8:12] != b"WEBP":
            return None
    else:
        return None
    return value


def validate_message(value: object) -> str | None:
    if not isinstance(value, str):
        return None
    text = value.replace("\r\n", "\n").replace("\r", "\n").strip()
    if not text or len(text) > MAX_MESSAGE_CHARS:
        return None
    if any(unicodedata.category(ch)[0] == "C" and ch not in ("\n", "\t") for ch in text):
        return None
    return text


def validate_optional_caption(value: object) -> str | None:
    if value is None or value == "":
        return ""
    return validate_message(value)


def validate_emoji_sticker(value: object) -> str | None:
    if not isinstance(value, str):
        return None
    text = value.strip()
    if not text or len(text) > 16:
        return None
    if any(unicodedata.category(ch)[0] == "C" for ch in text):
        return None
    return text


def validate_media_bytes(raw: bytes, mime: str) -> bool:
    if not raw:
        return False
    if mime == "image/jpeg":
        return len(raw) <= MAX_MEDIA_IMAGE_BYTES and raw.startswith(b"\xff\xd8\xff")
    if mime == "image/png":
        return len(raw) <= MAX_MEDIA_IMAGE_BYTES and raw.startswith(b"\x89PNG\r\n\x1a\n")
    if mime == "image/webp":
        return (
            len(raw) <= MAX_MEDIA_IMAGE_BYTES
            and len(raw) >= 12
            and raw[:4] == b"RIFF"
            and raw[8:12] == b"WEBP"
        )
    if mime == "image/gif":
        return len(raw) <= MAX_MEDIA_GIF_BYTES and (
            raw.startswith(b"GIF87a") or raw.startswith(b"GIF89a")
        )
    return False


def format_media_preview(msg_type: str, text: str) -> str:
    clean = (text or "").strip()
    if clean:
        return clean[:MAX_REPLY_PREVIEW_CHARS] + "…" if len(clean) > MAX_REPLY_PREVIEW_CHARS else clean
    if msg_type == "image":
        return "[图片]"
    if msg_type == "sticker":
        return "[表情包]"
    return ""


def format_muted_until(muted_until: int) -> str:
    moment = datetime.fromtimestamp(muted_until / 1000.0, tz=CHINA_TZ)
    return moment.strftime("%Y-%m-%d %H:%M")


def escape_like(value: str) -> str:
    return value.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_")


def like_pattern(value: str) -> str:
    return "%" + escape_like(value.lower()) + "%"
