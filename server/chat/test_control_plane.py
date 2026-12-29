import http.client
import json
import sqlite3
import tempfile
import threading
import unittest
from pathlib import Path

from chat_server import ChatHTTPServer, ChatStore, hash_password
from control_plane import (
    CONTRACT_MANIFEST_PATH,
    compute_revision,
    etag_matches,
    evaluate_effective_status,
    is_endpoint_url_allowed,
    load_default_manifest,
)


REPO_ROOT = Path(__file__).resolve().parents[2]
GOLDEN_FIXTURE_PATH = REPO_ROOT / "contracts" / "fixtures" / "control-plane-golden.json"


class ControlPlaneContractTest(unittest.TestCase):
    def test_checked_in_contract_manifest_matches_computed_revision(self) -> None:
        self.assertTrue(CONTRACT_MANIFEST_PATH.is_file(), "contracts manifest must exist")
        raw = json.loads(CONTRACT_MANIFEST_PATH.read_text(encoding="utf-8"))
        self.assertEqual(raw["schemaVersion"], 1)
        self.assertEqual(raw["revision"], compute_revision(raw))
        self.assertGreaterEqual(len(raw["modules"]), 18)

        # Every default endpoint in the checked-in manifest must satisfy its own allowlist.
        for mod_id, mod in raw["modules"].items():
            self.assertEqual(mod["id"], mod_id)
            allowed_hosts = mod.get("allowedHosts", [])
            for key, url in mod.get("endpoints", {}).items():
                self.assertTrue(
                    is_endpoint_url_allowed(url, allowed_hosts),
                    f"default endpoint {mod_id}.{key}={url} violates allowedHosts {allowed_hosts}",
                )

    def test_golden_effective_status_vectors(self) -> None:
        fixture = json.loads(GOLDEN_FIXTURE_PATH.read_text(encoding="utf-8"))
        cases = fixture["effectiveStatusCases"]
        self.assertGreaterEqual(len(cases), 7)
        for case in cases:
            with self.subTest(case=case["name"]):
                status, allow_write = evaluate_effective_status(
                    case["moduleStatus"],
                    case["minVersion"],
                    case["clientVersion"],
                    case["hasFallback"],
                )
                self.assertEqual(status, case["expectedStatus"])
                self.assertEqual(allow_write, case["allowNativeWrite"])

    def test_golden_endpoint_allowlist_vectors(self) -> None:
        fixture = json.loads(GOLDEN_FIXTURE_PATH.read_text(encoding="utf-8"))
        cases = fixture["endpointAllowlistCases"]
        self.assertGreaterEqual(len(cases), 6)
        for case in cases:
            with self.subTest(case=case["name"]):
                actual = is_endpoint_url_allowed(case["url"], case["allowedHosts"])
                self.assertEqual(actual, case["expectedAllowed"])

    def test_etag_matching_variants(self) -> None:
        rev = "f3b1e6a85cf77191"
        self.assertTrue(etag_matches(f'"{rev}"', rev))
        self.assertTrue(etag_matches(f'W/"{rev}"', rev))
        self.assertTrue(etag_matches(rev, rev))
        self.assertTrue(etag_matches(f'"other", "{rev}"', rev))
        self.assertTrue(etag_matches("*", rev))
        self.assertFalse(etag_matches('"deadbeef12345678"', rev))
        self.assertFalse(etag_matches(None, rev))
        self.assertFalse(etag_matches("", rev))


class ControlPlaneHttpTest(unittest.TestCase):
    def setUp(self) -> None:
        self._tmp = tempfile.TemporaryDirectory()
        root = Path(self._tmp.name)
        self.db_path = root / "chat.db"
        self.mirror_path = root / "mirror" / "control-plane.v1.json"
        self.store = ChatStore(self.db_path)
        self.admin_password = "monitor-admin-strong-password-42"
        salt = "11223344556677889900aabbccddeeff"
        self.config = {
            "monitor_password_salt": salt,
            "monitor_password_hash": hash_password(self.admin_password, salt, 10_000),
            "monitor_pbkdf2_iterations": 10_000,
            "control_plane_mirror_path": str(self.mirror_path),
        }
        self.httpd = ChatHTTPServer(("127.0.0.1", 0), self.store, self.config)
        self.port = self.httpd.server_address[1]
        self.thread = threading.Thread(target=self.httpd.serve_forever, daemon=True)
        self.thread.start()

    def tearDown(self) -> None:
        self.httpd.shutdown()
        self.httpd.server_close()
        self.thread.join(timeout=3)
        self._tmp.cleanup()

    def _request(
        self,
        method: str,
        path: str,
        body: dict | None = None,
        headers: dict[str, str] | None = None,
    ) -> tuple[int, dict[str, str], bytes]:
        conn = http.client.HTTPConnection("127.0.0.1", self.port, timeout=5)
        try:
            req_headers = dict(headers or {})
            raw = None
            if body is not None:
                raw = json.dumps(body, ensure_ascii=False).encode("utf-8")
                req_headers["Content-Type"] = "application/json"
                req_headers["Content-Length"] = str(len(raw))
            conn.request(method, path, body=raw, headers=req_headers)
            resp = conn.getresponse()
            resp_headers = {k.lower(): v for k, v in resp.getheaders()}
            data = resp.read()
            return resp.status, resp_headers, data
        finally:
            conn.close()

    def _login_monitor(self) -> str:
        status, headers, raw = self._request(
            "POST",
            "/monitor/api/login",
            {"password": self.admin_password},
        )
        self.assertEqual(status, 200, raw.decode("utf-8", errors="replace"))
        cookie_header = headers.get("set-cookie", "")
        self.assertIn("japt_monitor_session=", cookie_header)
        return cookie_header.split(";", 1)[0]

    def test_public_endpoint_etag_304_and_schema(self) -> None:
        status, headers, raw = self._request("GET", "/api/v1/config/control-plane")
        self.assertEqual(status, 200)
        manifest = json.loads(raw.decode("utf-8"))
        default_manifest = load_default_manifest()
        self.assertEqual(manifest["revision"], default_manifest["revision"])
        self.assertEqual(headers.get("etag"), f'"{default_manifest["revision"]}"')
        self.assertIn("max-age=60", headers.get("cache-control", ""))
        self.assertIn("qzxy", manifest["modules"])

        # Re-request with matching If-None-Match -> 304 Not Modified with empty body.
        status_304, headers_304, raw_304 = self._request(
            "GET",
            "/api/v1/config/control-plane",
            headers={"If-None-Match": headers["etag"]},
        )
        self.assertEqual(status_304, 304)
        self.assertEqual(raw_304, b"")
        self.assertEqual(headers_304.get("etag"), headers["etag"])

    def test_monitor_endpoints_require_auth(self) -> None:
        s1, _, _ = self._request("GET", "/monitor/api/control-plane")
        s2, _, _ = self._request("POST", "/monitor/api/control-plane", {"globalNotice": "x"})
        s3, _, _ = self._request("POST", "/monitor/api/control-plane/reset", {})
        self.assertEqual(s1, 401)
        self.assertEqual(s2, 401)
        self.assertEqual(s3, 401)

    def test_monitor_update_persists_audits_exports_mirror_and_resets(self) -> None:
        cookie = self._login_monitor()
        auth_headers = {"Cookie": cookie}

        # Trip qzxy to fallback_only + bump minAndroidVersionCode + add globalNotice
        status, _, raw = self._request(
            "POST",
            "/monitor/api/control-plane",
            {
                "globalNotice": "热水协议维护中，已自动切换官方入口",
                "ttlSeconds": 120,
                "modules": {
                    "qzxy": {
                        "status": "fallback_only",
                        "notice": "趣智接口升级，请暂用官方小程序",
                        "minAndroidVersionCode": 14,
                        "endpoints": {
                            "apiBase": "https://v4-api.china-qzxy.cn"
                        },
                        # Attempt to widen allowedHosts must be silently ignored/anchored to contract!
                        "allowedHosts": ["evil.example.com"],
                    }
                },
            },
            headers=auth_headers,
        )
        self.assertEqual(status, 200, raw.decode("utf-8", errors="replace"))
        updated = json.loads(raw.decode("utf-8"))["controlPlane"]
        self.assertEqual(updated["globalNotice"], "热水协议维护中，已自动切换官方入口")
        self.assertEqual(updated["ttlSeconds"], 120)
        self.assertEqual(updated["modules"]["qzxy"]["status"], "fallback_only")
        self.assertEqual(updated["modules"]["qzxy"]["minAndroidVersionCode"], 14)
        self.assertEqual(
            updated["modules"]["qzxy"]["endpoints"]["apiBase"],
            "https://v4-api.china-qzxy.cn",
        )
        # Immutable allowlist invariant: allowedHosts remained anchored to contract!
        self.assertEqual(
            updated["modules"]["qzxy"]["allowedHosts"],
            ["v3-api.china-qzxy.cn", "china-qzxy.cn"],
        )

        # Static mirror file was atomically exported and matches updated revision.
        self.assertTrue(self.mirror_path.is_file())
        mirrored = json.loads(self.mirror_path.read_text(encoding="utf-8"))
        self.assertEqual(mirrored["revision"], updated["revision"])
        self.assertEqual(mirrored["modules"]["qzxy"]["status"], "fallback_only")

        # Public endpoint now serves new revision and old ETag misses.
        pub_status, pub_headers, pub_raw = self._request(
            "GET",
            "/api/v1/config/control-plane",
            headers={"If-None-Match": f'"{load_default_manifest()["revision"]}"'},
        )
        self.assertEqual(pub_status, 200)
        self.assertEqual(pub_headers.get("etag"), f'"{updated["revision"]}"')
        self.assertEqual(json.loads(pub_raw.decode("utf-8"))["modules"]["qzxy"]["status"], "fallback_only")

        # Persisted across a fresh ChatStore instance on the same SQLite DB.
        reopened = ChatStore(self.db_path)
        reloaded = reopened.get_control_plane()
        self.assertEqual(reloaded["revision"], updated["revision"])
        self.assertEqual(reloaded["modules"]["qzxy"]["status"], "fallback_only")

        # Reject spoofed / HTTP / userinfo endpoint overrides.
        for bad_url in (
            "http://v3-api.china-qzxy.cn",
            "https://evil-china-qzxy.cn/api",
            "https://v3-api.china-qzxy.cn@attacker.example/steal",
        ):
            bad_status, _, bad_raw = self._request(
                "POST",
                "/monitor/api/control-plane",
                {"modules": {"qzxy": {"endpoints": {"apiBase": bad_url}}}},
                headers=auth_headers,
            )
            self.assertEqual(bad_status, 400, f"expected 400 for {bad_url}, got {bad_raw}")

        # Reset returns to default revision and records both audit entries.
        reset_status, _, reset_raw = self._request(
            "POST",
            "/monitor/api/control-plane/reset",
            {},
            headers=auth_headers,
        )
        self.assertEqual(reset_status, 200)
        reset_manifest = json.loads(reset_raw.decode("utf-8"))["controlPlane"]
        self.assertEqual(reset_manifest["revision"], load_default_manifest()["revision"])
        self.assertEqual(reset_manifest["modules"]["qzxy"]["status"], "enabled")

        conn = sqlite3.connect(self.db_path)
        try:
            actions = [
                row[0]
                for row in conn.execute(
                    "SELECT action FROM audit_logs WHERE action LIKE 'control_plane_%' ORDER BY id ASC"
                ).fetchall()
            ]
        finally:
            conn.close()
        self.assertEqual(actions, ["control_plane_update", "control_plane_reset"])


if __name__ == "__main__":
    unittest.main()
