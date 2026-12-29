"""Remote Control Plane (circuit-breaker & endpoint config) for JAPT Pocket.

Zero external dependencies. Consumes the repository's single-source-of-truth
contract at ``contracts/remote-config/control-plane.v1.json`` when present and
falls back to an identical embedded copy when ``server/chat/`` is deployed
standalone on a VPS.
"""

from __future__ import annotations

import copy
import hashlib
import json
import os
import re
import unicodedata
from pathlib import Path
from urllib.parse import urlsplit

try:
    from validators import ValidationError
except ImportError:
    from .validators import ValidationError


CONTROL_PLANE_SCHEMA_VERSION = 1
MIN_TTL_SECONDS = 30
MAX_TTL_SECONDS = 86_400
MAX_GLOBAL_NOTICE_CHARS = 300
MAX_MODULE_NOTICE_CHARS = 240
MAX_FALLBACK_LABEL_CHARS = 40
MAX_URL_CHARS = 512
MAX_MIRROR_URLS = 8
MAX_ENDPOINTS_PER_MODULE = 16
MIN_VERSION_CODE = 1
MAX_VERSION_CODE = 1_000_000

ALLOWED_MODULE_STATUSES = ("enabled", "degraded", "fallback_only", "disabled")
ALLOWED_FALLBACK_TYPES = ("none", "wechat_miniprogram", "alipay_miniprogram", "url")
ENDPOINT_KEY_RE = re.compile(r"^[A-Za-z0-9_.-]{1,40}$")
CONTRACT_MANIFEST_PATH = (
    Path(__file__).resolve().parents[2]
    / "contracts"
    / "remote-config"
    / "control-plane.v1.json"
)

_EMBEDDED_DEFAULT_MANIFEST: dict = {
    "schemaVersion": 1,
    "revision": "7b2db9d068d5e95e",
    "updatedAt": 0,
    "ttlSeconds": 300,
    "globalNotice": "",
    "channels": {
        "primaryUrl": "",
        "mirrorUrls": [
            "https://gh-proxy.com/https://raw.githubusercontent.com/xyg-xjzzqy/japt-pocket/main/contracts/remote-config/control-plane.v1.json",
            "https://raw.githubusercontent.com/xyg-xjzzqy/japt-pocket/main/contracts/remote-config/control-plane.v1.json",
        ],
    },
    "modules": {
        "qzxy": {
            "id": "qzxy",
            "name": "趣智热水",
            "tier": "payment",
            "status": "enabled",
            "notice": "",
            "minAndroidVersionCode": 11,
            "minIosBuild": 1,
            "fallbackAction": {
                "type": "wechat_miniprogram",
                "label": "打开趣智校园官方入口",
                "target": "趣智校园",
            },
            "allowedHosts": ["v3-api.china-qzxy.cn", "china-qzxy.cn"],
            "endpoints": {"apiBase": "https://v3-api.china-qzxy.cn"},
        },
        "qiekj": {
            "id": "qiekj",
            "name": "胖乖生活",
            "tier": "payment",
            "status": "enabled",
            "notice": "",
            "minAndroidVersionCode": 11,
            "minIosBuild": 1,
            "fallbackAction": {
                "type": "alipay_miniprogram",
                "label": "前往胖乖生活小程序",
                "target": "胖乖生活",
            },
            "allowedHosts": ["userapi.qiekj.com", "qiekj.com"],
            "endpoints": {"apiBase": "https://userapi.qiekj.com"},
        },
        "charging": {
            "id": "charging",
            "name": "闪开充电",
            "tier": "payment",
            "status": "enabled",
            "notice": "",
            "minAndroidVersionCode": 11,
            "minIosBuild": 1,
            "fallbackAction": {
                "type": "wechat_miniprogram",
                "label": "打开闪开来电小程序",
                "target": "闪开来电",
            },
            "allowedHosts": ["wemp.issks.com", "issks.com"],
            "endpoints": {"apiBase": "https://wemp.issks.com"},
        },
        "wanxiao_card": {
            "id": "wanxiao_card",
            "name": "完美校园卡",
            "tier": "payment",
            "status": "enabled",
            "notice": "",
            "minAndroidVersionCode": 11,
            "minIosBuild": 1,
            "fallbackAction": {
                "type": "wechat_miniprogram",
                "label": "前往完美校园",
                "target": "完美校园",
            },
            "allowedHosts": [
                "server.59wanmei.com",
                "server.17wanxiao.com",
                "app.17wanxiao.com",
                "app.59wanmei.com",
            ],
            "endpoints": {
                "xykPrimary": "https://server.59wanmei.com/YKT_Interface/xyk",
                "xykFallback": "https://server.17wanxiao.com/YKT_Interface/xyk",
            },
        },
        "campus_code": {
            "id": "campus_code",
            "name": "吉职码",
            "tier": "payment",
            "status": "enabled",
            "notice": "",
            "minAndroidVersionCode": 11,
            "minIosBuild": 1,
            "fallbackAction": {
                "type": "wechat_miniprogram",
                "label": "前往智慧吉职小程序",
                "target": "智慧吉职",
            },
            "allowedHosts": ["ecardh5.17wanxiao.com", "17wanxiao.com"],
            "endpoints": {},
        },
        "electricity": {
            "id": "electricity",
            "name": "宿舍水电",
            "tier": "payment",
            "status": "enabled",
            "notice": "",
            "minAndroidVersionCode": 11,
            "minIosBuild": 1,
            "fallbackAction": {
                "type": "wechat_miniprogram",
                "label": "前往完美校园水电",
                "target": "完美校园",
            },
            "allowedHosts": [
                "xqh5.17wanxiao.com",
                "compush5.17wanxiao.com",
                "17wanxiao.com",
                "59wanmei.com",
            ],
            "endpoints": {},
        },
        "parcel_pdd": {
            "id": "parcel_pdd",
            "name": "快递 · 拼多多",
            "tier": "express",
            "status": "enabled",
            "notice": "",
            "minAndroidVersionCode": 11,
            "minIosBuild": 1,
            "fallbackAction": {
                "type": "wechat_miniprogram",
                "label": "打开拼多多查看取件码",
                "target": "拼多多",
            },
            "allowedHosts": [
                "mobile.yangkeduo.com",
                "api.pinduoduo.com",
                "yangkeduo.com",
                "pinduoduo.com",
            ],
            "endpoints": {},
        },
        "parcel_taobao": {
            "id": "parcel_taobao",
            "name": "快递 · 淘宝/菜鸟",
            "tier": "express",
            "status": "enabled",
            "notice": "",
            "minAndroidVersionCode": 11,
            "minIosBuild": 1,
            "fallbackAction": {
                "type": "alipay_miniprogram",
                "label": "打开菜鸟查看取件码",
                "target": "菜鸟",
            },
            "allowedHosts": [
                "h5api.m.taobao.com",
                "login.m.taobao.com",
                "taobao.com",
                "cainiao.com",
            ],
            "endpoints": {},
        },
        "parcel_jd": {
            "id": "parcel_jd",
            "name": "快递 · 京东",
            "tier": "express",
            "status": "enabled",
            "notice": "",
            "minAndroidVersionCode": 11,
            "minIosBuild": 1,
            "fallbackAction": {
                "type": "wechat_miniprogram",
                "label": "打开京东快递小程序",
                "target": "京东快递",
            },
            "allowedHosts": ["lop-proxy.jd.com", "jd.com"],
            "endpoints": {},
        },
        "parcel_sf": {
            "id": "parcel_sf",
            "name": "快递 · 顺丰",
            "tier": "express",
            "status": "enabled",
            "notice": "",
            "minAndroidVersionCode": 11,
            "minIosBuild": 1,
            "fallbackAction": {
                "type": "wechat_miniprogram",
                "label": "打开顺丰速运小程序",
                "target": "顺丰速运+",
            },
            "allowedHosts": ["mimp.sf-express.com", "sf-express.com"],
            "endpoints": {},
        },
        "zf_academic": {
            "id": "zf_academic",
            "name": "教务课表与成绩",
            "tier": "campus",
            "status": "enabled",
            "notice": "",
            "minAndroidVersionCode": 1,
            "minIosBuild": 1,
            "fallbackAction": {"type": "none", "label": "", "target": ""},
            "allowedHosts": ["japt.com.cn"],
            "endpoints": {},
        },
        "portal": {
            "id": "portal",
            "name": "智慧门户与消息",
            "tier": "campus",
            "status": "enabled",
            "notice": "",
            "minAndroidVersionCode": 1,
            "minIosBuild": 1,
            "fallbackAction": {"type": "none", "label": "", "target": ""},
            "allowedHosts": ["japt.com.cn"],
            "endpoints": {},
        },
        "library": {
            "id": "library",
            "name": "图书馆借阅",
            "tier": "campus",
            "status": "enabled",
            "notice": "",
            "minAndroidVersionCode": 1,
            "minIosBuild": 1,
            "fallbackAction": {"type": "none", "label": "", "target": ""},
            "allowedHosts": ["japt.com.cn"],
            "endpoints": {},
        },
        "bpm_leave": {
            "id": "bpm_leave",
            "name": "办事大厅与请假",
            "tier": "campus",
            "status": "enabled",
            "notice": "",
            "minAndroidVersionCode": 1,
            "minIosBuild": 1,
            "fallbackAction": {"type": "none", "label": "", "target": ""},
            "allowedHosts": ["japt.com.cn"],
            "endpoints": {},
        },
        "exam_sync": {
            "id": "exam_sync",
            "name": "期末考试同步",
            "tier": "campus",
            "status": "enabled",
            "notice": "",
            "minAndroidVersionCode": 1,
            "minIosBuild": 1,
            "fallbackAction": {"type": "none", "label": "", "target": ""},
            "allowedHosts": [],
            "endpoints": {},
        },
        "chat": {
            "id": "chat",
            "name": "校园聊天室",
            "tier": "community",
            "status": "enabled",
            "notice": "",
            "minAndroidVersionCode": 1,
            "minIosBuild": 1,
            "fallbackAction": {"type": "none", "label": "", "target": ""},
            "allowedHosts": [],
            "endpoints": {},
        },
        "bus": {
            "id": "bus",
            "name": "实时公交",
            "tier": "community",
            "status": "enabled",
            "notice": "",
            "minAndroidVersionCode": 1,
            "minIosBuild": 1,
            "fallbackAction": {"type": "none", "label": "", "target": ""},
            "allowedHosts": ["chelaile.net.cn", "atbus.cn"],
            "endpoints": {},
        },
        "train": {
            "id": "train",
            "name": "火车余票查询",
            "tier": "community",
            "status": "enabled",
            "notice": "",
            "minAndroidVersionCode": 1,
            "minIosBuild": 1,
            "fallbackAction": {
                "type": "url",
                "label": "前往 12306 官网",
                "target": "https://www.12306.cn",
            },
            "allowedHosts": ["kyfw.12306.cn", "12306.cn"],
            "endpoints": {},
        },
    },
}


def compute_revision(manifest: dict) -> str:
    """Compute a deterministic 16-hex content revision (excluding volatile timestamps)."""
    canonical = {
        "schemaVersion": int(manifest.get("schemaVersion", CONTROL_PLANE_SCHEMA_VERSION)),
        "ttlSeconds": int(manifest.get("ttlSeconds", 300)),
        "globalNotice": str(manifest.get("globalNotice", "")),
        "channels": manifest.get("channels", {}),
        "modules": manifest.get("modules", {}),
    }
    encoded = json.dumps(
        canonical,
        ensure_ascii=False,
        sort_keys=True,
        separators=(",", ":"),
    ).encode("utf-8")
    return hashlib.sha256(encoded).hexdigest()[:16]


def is_valid_https_url(url: object) -> bool:
    """Return True only for strict https:// URLs with a valid hostname and no userinfo."""
    if not isinstance(url, str):
        return False
    clean = url.strip()
    if not clean or len(clean) > MAX_URL_CHARS or clean != url:
        return False
    if any(ch.isspace() or unicodedata.category(ch)[0] == "C" for ch in clean):
        return False
    parsed = urlsplit(clean)
    if parsed.scheme.lower() != "https":
        return False
    if not parsed.netloc or "@" in parsed.netloc:
        return False
    if parsed.username is not None or parsed.password is not None:
        return False
    host = (parsed.hostname or "").strip().lower().rstrip(".")
    if not host or "." not in host:
        return False
    return True


def is_endpoint_url_allowed(url: object, allowed_hosts: list[str] | tuple[str, ...]) -> bool:
    """Check whether a dynamic endpoint override satisfies the HTTPS + domain allowlist invariant."""
    if not allowed_hosts or not is_valid_https_url(url):
        return False
    parsed = urlsplit(str(url))
    host = (parsed.hostname or "").strip().lower().rstrip(".")
    if not host:
        return False
    for raw_allowed in allowed_hosts:
        if not isinstance(raw_allowed, str):
            continue
        allowed = raw_allowed.strip().lower().rstrip(".")
        if not allowed:
            continue
        if host == allowed or host.endswith("." + allowed):
            return True
    return False


def evaluate_effective_status(
    module_status: object,
    min_version: int,
    client_version: int,
    has_fallback: bool,
) -> tuple[str, bool]:
    """Evaluate a module's effective runtime status and whether native writes are allowed.

    Matches ``contracts/fixtures/control-plane-golden.json`` across Android, iOS, and Server.
    """
    status = str(module_status or "").strip().lower()
    if status == "disabled":
        return ("disabled", False)
    if status == "fallback_only":
        return ("fallback_only", False)
    if status not in ("enabled", "degraded"):
        return ("degraded", True)
    if int(client_version) < int(min_version):
        return ("fallback_only", False) if bool(has_fallback) else ("disabled", False)
    return (status, True)


def _clean_text(value: object, *, max_len: int, field_label: str, allow_newlines: bool = True) -> str:
    if value is None:
        return ""
    if not isinstance(value, str):
        raise ValidationError(f"{field_label}必须是文本")
    text = value.replace("\r\n", "\n").replace("\r", "\n").strip()
    if len(text) > max_len:
        raise ValidationError(f"{field_label}不能超过 {max_len} 个字符")
    for ch in text:
        if unicodedata.category(ch)[0] == "C":
            if allow_newlines and ch in ("\n", "\t"):
                continue
            raise ValidationError(f"{field_label}包含无效控制字符")
    return text


def _clean_int(value: object, *, min_value: int, max_value: int, field_label: str) -> int:
    if isinstance(value, bool) or not isinstance(value, int):
        raise ValidationError(f"{field_label}必须是整数")
    if not (min_value <= value <= max_value):
        raise ValidationError(f"{field_label}必须在 {min_value} 至 {max_value} 之间")
    return value


def _validate_fallback_action(raw: object, *, module_label: str) -> dict:
    if not isinstance(raw, dict):
        raise ValidationError(f"模块「{module_label}」的降级动作格式无效")
    action_type = str(raw.get("type", "none")).strip().lower()
    if action_type not in ALLOWED_FALLBACK_TYPES:
        raise ValidationError(f"模块「{module_label}」的降级类型不受支持")
    if action_type == "none":
        return {"type": "none", "label": "", "target": ""}
    label = _clean_text(
        raw.get("label", ""),
        max_len=MAX_FALLBACK_LABEL_CHARS,
        field_label=f"模块「{module_label}」降级按钮文案",
        allow_newlines=False,
    )
    target = _clean_text(
        raw.get("target", ""),
        max_len=MAX_URL_CHARS,
        field_label=f"模块「{module_label}」降级目标",
        allow_newlines=False,
    )
    if action_type == "url" and target and not is_valid_https_url(target):
        raise ValidationError(f"模块「{module_label}」的跳转链接必须为有效的 HTTPS 地址")
    return {"type": action_type, "label": label, "target": target}


def _validate_endpoints(
    raw: object,
    *,
    allowed_hosts: list[str],
    module_label: str,
) -> dict[str, str]:
    if raw is None:
        return {}
    if not isinstance(raw, dict):
        raise ValidationError(f"模块「{module_label}」的端点配置格式无效")
    if len(raw) > MAX_ENDPOINTS_PER_MODULE:
        raise ValidationError(f"模块「{module_label}」端点数量过多")
    cleaned: dict[str, str] = {}
    for raw_key, raw_url in raw.items():
        if not isinstance(raw_key, str) or ENDPOINT_KEY_RE.fullmatch(raw_key.strip()) is None:
            raise ValidationError(f"模块「{module_label}」包含无效的端点键名")
        key = raw_key.strip()
        if not isinstance(raw_url, str):
            raise ValidationError(f"模块「{module_label}」端点 {key} 必须是 HTTPS URL")
        url = raw_url.strip()
        if not url:
            continue
        if not is_endpoint_url_allowed(url, allowed_hosts):
            raise ValidationError(
                f"模块「{module_label}」端点 {key} 不在允许的 HTTPS 域名白名单内"
            )
        cleaned[key] = url
    return cleaned


def load_default_manifest() -> dict:
    """Load and normalize the default manifest from ``contracts/`` or embedded fallback."""
    raw = None
    if CONTRACT_MANIFEST_PATH.is_file():
        try:
            loaded = json.loads(CONTRACT_MANIFEST_PATH.read_text(encoding="utf-8"))
            if isinstance(loaded, dict) and isinstance(loaded.get("modules"), dict):
                raw = loaded
        except (OSError, ValueError):
            raw = None
    manifest = copy.deepcopy(raw if raw is not None else _EMBEDDED_DEFAULT_MANIFEST)
    manifest["schemaVersion"] = CONTROL_PLANE_SCHEMA_VERSION
    manifest["updatedAt"] = int(manifest.get("updatedAt", 0) or 0)
    manifest["revision"] = compute_revision(manifest)
    return manifest


def merge_stored_manifest(stored: dict | None, base_manifest: dict | None = None) -> dict:
    """Safely overlay a stored JSON manifest onto the current default contract manifest.

    Ensures newly introduced modules in ``base_manifest`` always appear with defaults,
    and immutable metadata (``id``, ``name``, ``tier``, ``allowedHosts``) stays anchored
    to the repository contract.
    """
    base = copy.deepcopy(base_manifest if base_manifest is not None else load_default_manifest())
    if not isinstance(stored, dict):
        return base
    try:
        updated_at = max(0, int(stored.get("updatedAt", 0) or 0))
    except (TypeError, ValueError):
        updated_at = 0
    try:
        merged, _ = validate_and_merge_manifest(
            stored,
            current_manifest=base,
            base_manifest=base,
            updated_at=updated_at,
        )
        return merged
    except ValidationError:
        return base


def validate_and_merge_manifest(
    payload: object,
    *,
    current_manifest: dict,
    base_manifest: dict | None = None,
    updated_at: int,
) -> tuple[dict, list[str]]:
    """Validate an incoming full or partial control-plane update against security invariants.

    Returns ``(normalized_manifest, changed_module_ids)``.
    """
    if not isinstance(payload, dict):
        raise ValidationError("总控配置必须是 JSON 对象")

    base = copy.deepcopy(base_manifest if base_manifest is not None else load_default_manifest())
    merged = copy.deepcopy(current_manifest)
    merged["schemaVersion"] = CONTROL_PLANE_SCHEMA_VERSION

    if "ttlSeconds" in payload:
        merged["ttlSeconds"] = _clean_int(
            payload["ttlSeconds"],
            min_value=MIN_TTL_SECONDS,
            max_value=MAX_TTL_SECONDS,
            field_label="缓存有效期（ttlSeconds）",
        )
    else:
        merged["ttlSeconds"] = int(merged.get("ttlSeconds", base["ttlSeconds"]))

    if "globalNotice" in payload:
        merged["globalNotice"] = _clean_text(
            payload["globalNotice"],
            max_len=MAX_GLOBAL_NOTICE_CHARS,
            field_label="全局提示",
            allow_newlines=True,
        )
    else:
        merged["globalNotice"] = str(merged.get("globalNotice", ""))

    if "channels" in payload:
        raw_channels = payload["channels"]
        if not isinstance(raw_channels, dict):
            raise ValidationError("分发通道配置格式无效")
        primary_url = _clean_text(
            raw_channels.get("primaryUrl", merged.get("channels", {}).get("primaryUrl", "")),
            max_len=MAX_URL_CHARS,
            field_label="主通道地址",
            allow_newlines=False,
        )
        if primary_url and not is_valid_https_url(primary_url):
            raise ValidationError("主通道地址必须为有效的 HTTPS URL")
        raw_mirrors = raw_channels.get(
            "mirrorUrls",
            merged.get("channels", {}).get("mirrorUrls", []),
        )
        if not isinstance(raw_mirrors, list):
            raise ValidationError("静态镜像地址列表格式无效")
        if len(raw_mirrors) > MAX_MIRROR_URLS:
            raise ValidationError(f"静态镜像地址最多配置 {MAX_MIRROR_URLS} 条")
        mirrors: list[str] = []
        seen_mirrors: set[str] = set()
        for item in raw_mirrors:
            clean_mirror = _clean_text(
                item,
                max_len=MAX_URL_CHARS,
                field_label="静态镜像地址",
                allow_newlines=False,
            )
            if not clean_mirror:
                continue
            if not is_valid_https_url(clean_mirror):
                raise ValidationError(f"静态镜像地址无效（仅允许 HTTPS）：{clean_mirror}")
            if clean_mirror not in seen_mirrors:
                seen_mirrors.add(clean_mirror)
                mirrors.append(clean_mirror)
        merged["channels"] = {
            "primaryUrl": primary_url,
            "mirrorUrls": mirrors,
        }

    # Ensure merged["modules"] contains every canonical module from base
    canonical_modules: dict[str, dict] = {}
    for mod_id, base_mod in base["modules"].items():
        existing_mod = copy.deepcopy(merged.get("modules", {}).get(mod_id, base_mod))
        # Always anchor immutable contract fields to base_mod
        existing_mod["id"] = base_mod["id"]
        existing_mod["name"] = base_mod["name"]
        existing_mod["tier"] = base_mod["tier"]
        existing_mod["allowedHosts"] = list(base_mod.get("allowedHosts", []))
        canonical_modules[mod_id] = existing_mod

    changed_modules: list[str] = []
    if "modules" in payload:
        raw_modules = payload["modules"]
        if not isinstance(raw_modules, dict):
            raise ValidationError("模块配置格式无效")
        for mod_id, patch in raw_modules.items():
            if mod_id not in canonical_modules:
                raise ValidationError(f"未知模块标识：{mod_id}")
            if not isinstance(patch, dict):
                raise ValidationError(f"模块「{mod_id}」配置必须是对象")
            base_mod = base["modules"][mod_id]
            prev_mod = copy.deepcopy(canonical_modules[mod_id])
            mod_label = base_mod["name"]
            allowed_hosts = list(base_mod.get("allowedHosts", []))

            updated_mod = copy.deepcopy(prev_mod)
            if "status" in patch:
                raw_status = str(patch["status"] or "").strip().lower()
                if raw_status not in ALLOWED_MODULE_STATUSES:
                    raise ValidationError(f"模块「{mod_label}」的状态值无效")
                updated_mod["status"] = raw_status
            if "notice" in patch:
                updated_mod["notice"] = _clean_text(
                    patch["notice"],
                    max_len=MAX_MODULE_NOTICE_CHARS,
                    field_label=f"模块「{mod_label}」提示文案",
                    allow_newlines=True,
                )
            if "minAndroidVersionCode" in patch:
                updated_mod["minAndroidVersionCode"] = _clean_int(
                    patch["minAndroidVersionCode"],
                    min_value=MIN_VERSION_CODE,
                    max_value=MAX_VERSION_CODE,
                    field_label=f"模块「{mod_label}」最低 Android 版本号",
                )
            if "minIosBuild" in patch:
                updated_mod["minIosBuild"] = _clean_int(
                    patch["minIosBuild"],
                    min_value=MIN_VERSION_CODE,
                    max_value=MAX_VERSION_CODE,
                    field_label=f"模块「{mod_label}」最低 iOS 构建号",
                )
            if "fallbackAction" in patch:
                updated_mod["fallbackAction"] = _validate_fallback_action(
                    patch["fallbackAction"],
                    module_label=mod_label,
                )
            if "endpoints" in patch:
                updated_mod["endpoints"] = _validate_endpoints(
                    patch["endpoints"],
                    allowed_hosts=allowed_hosts,
                    module_label=mod_label,
                )

            # Re-anchor immutable contract fields
            updated_mod["id"] = base_mod["id"]
            updated_mod["name"] = base_mod["name"]
            updated_mod["tier"] = base_mod["tier"]
            updated_mod["allowedHosts"] = allowed_hosts

            if updated_mod != prev_mod:
                changed_modules.append(mod_id)
            canonical_modules[mod_id] = updated_mod

    merged["modules"] = canonical_modules
    merged["updatedAt"] = int(updated_at)
    merged["revision"] = compute_revision(merged)
    return merged, changed_modules


def export_static_mirror(manifest: dict, mirror_path: str | Path) -> Path:
    """Atomically write a formatted static-mirror JSON snapshot for CDN/GitHub fallback."""
    target = Path(mirror_path)
    target.parent.mkdir(parents=True, exist_ok=True)
    temp = target.with_name(f".{target.name}.{os.getpid()}.tmp")
    content = json.dumps(manifest, ensure_ascii=False, indent=2) + "\n"
    temp.write_text(content, encoding="utf-8")
    os.replace(temp, target)
    return target


def etag_matches(if_none_match: str | None, revision: str) -> bool:
    """Return True if an HTTP If-None-Match header matches the given revision."""
    if not if_none_match or not revision:
        return False
    for raw_tag in if_none_match.split(","):
        tag = raw_tag.strip()
        if not tag:
            continue
        if tag == "*":
            return True
        if tag.startswith("W/"):
            tag = tag[2:].strip()
        if len(tag) >= 2 and tag[0] == '"' and tag[-1] == '"':
            tag = tag[1:-1]
        if tag == revision:
            return True
    return False
