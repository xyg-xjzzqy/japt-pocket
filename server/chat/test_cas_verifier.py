#!/usr/bin/env python3
"""Validate the server's CAS ticket redemption boundary without external I/O."""

import threading
import unittest
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from urllib.parse import parse_qs, urlsplit

from chat_server import (
    CasIdentityVerifier,
    CasVerificationError,
    ValidationError,
)


NS = "http://www.yale.edu/tp/cas"


def success_xml(user: str) -> bytes:
    return (
        f'<cas:serviceResponse xmlns:cas="{NS}"><cas:authenticationSuccess>'
        f"<cas:user>{user}</cas:user></cas:authenticationSuccess></cas:serviceResponse>"
    ).encode()


class CasEndpointHandler(BaseHTTPRequestHandler):
    def log_message(self, format, *args):
        return

    def do_GET(self):
        parsed = urlsplit(self.path)
        self.server.calls.append((parsed.path, parse_qs(parsed.query)))
        if parsed.path == "/validate/redirect":
            self.send_response(302)
            self.send_header("Location", "/redirect-target")
            self.end_headers()
            return
        if parsed.path == "/redirect-target":
            self.server.redirect_hits += 1
            self._reply(200, success_xml("2026MATCH001"))
            return
        if parsed.path == "/validate/match":
            self._reply(200, success_xml("2026MATCH001"))
        elif parsed.path == "/validate/other":
            self._reply(200, success_xml("2026OTHER001"))
        elif parsed.path == "/validate/failure":
            self._reply(
                200,
                (
                    f'<cas:serviceResponse xmlns:cas="{NS}"><cas:authenticationFailure code="INVALID_TICKET">'
                    "ticket expired</cas:authenticationFailure></cas:serviceResponse>"
                ).encode(),
            )
        elif parsed.path == "/validate/malformed":
            self._reply(200, b"<cas:serviceResponse><broken>")
        elif parsed.path == "/validate/doctype":
            self._reply(
                200,
                b'<!DOCTYPE x [<!ENTITY e SYSTEM "file:///etc/passwd">]>'
                + success_xml("2026MATCH001"),
            )
        elif parsed.path == "/validate/large":
            self._reply(200, success_xml("2026MATCH001") + b" " * 65_537)
        elif parsed.path == "/validate/invalid-utf8":
            self._reply(200, success_xml("2026MATCH001") + b"\xff")
        elif parsed.path == "/validate/invalid-principal":
            self._reply(200, success_xml("not-a-valid-student"))
        else:
            self.send_error(404)

    def _reply(self, status: int, body: bytes):
        self.send_response(status)
        self.send_header("Content-Type", "application/xml")
        self.send_header("Content-Length", str(len(body)))
        self.end_headers()
        self.wfile.write(body)


class CasIdentityVerifierTests(unittest.TestCase):
    def setUp(self):
        self.httpd = ThreadingHTTPServer(("127.0.0.1", 0), CasEndpointHandler)
        self.httpd.calls = []
        self.httpd.redirect_hits = 0
        self.thread = threading.Thread(target=self.httpd.serve_forever, daemon=True)
        self.thread.start()
        self.addCleanup(self._stop)
        self.base = f"http://127.0.0.1:{self.httpd.server_address[1]}"
        self.service = "http://zhjz.japt.com.cn:14106/"

    def _stop(self):
        self.httpd.shutdown()
        self.httpd.server_close()
        self.thread.join(timeout=2)

    def verifier(self, endpoint: str) -> CasIdentityVerifier:
        return CasIdentityVerifier(
            validate_url=f"{self.base}/validate/{endpoint}",
            service=self.service,
            timeout_seconds=2.0,
        )

    def test_matching_success_returns_canonical_claimed_id_and_binds_service(self):
        verifier = self.verifier("match")
        ticket = "ST-valid-local-0001"
        self.assertEqual(verifier.verify(f"  {ticket}  ", " 2026MATCH001 "), "2026MATCH001")
        path, query = self.httpd.calls[0]
        self.assertEqual(path, "/validate/match")
        self.assertEqual(query["service"], [self.service])
        self.assertEqual(query["ticket"], [ticket])

    def test_success_for_another_principal_is_rejected_even_for_optimal_claimed_id(self):
        with self.assertRaises(CasVerificationError) as raised:
            self.verifier("other").verify("ST-valid-local-0001", "2026MATCH001")
        self.assertEqual(raised.exception.http_status, 403)
        self.assertIn("不一致", raised.exception.message)

    def test_matching_principal_does_not_allow_claiming_a_different_id(self):
        with self.assertRaises(CasVerificationError) as raised:
            self.verifier("match").verify("ST-valid-local-0001", "2026OTHER001")
        self.assertEqual(raised.exception.http_status, 403)

    def test_authentication_failure_is_rejected_without_accepting_partial_xml(self):
        with self.assertRaises(CasVerificationError) as raised:
            self.verifier("failure").verify("ST-valid-local-0001", "2026MATCH001")
        self.assertEqual(raised.exception.http_status, 401)
        self.assertIn("已过期", raised.exception.message)

    def test_invalid_tickets_and_invalid_claimed_ids_never_leave_the_process(self):
        verifier = CasIdentityVerifier(
            validate_url="http://127.0.0.1:1/never", timeout_seconds=0.2
        )
        for ticket in (None, "", "not-a-ticket", "ST-short", "ST-" + "a" * 513):
            with self.assertRaises(CasVerificationError) as raised:
                verifier.verify(ticket, "2026MATCH001")
            self.assertEqual(raised.exception.http_status, 401)
        with self.assertRaises(ValidationError):
            verifier.verify("ST-valid-local-0001", "1")
        self.assertEqual(self.httpd.calls, [])

    def test_malformed_doctype_encoding_principal_and_oversized_responses_fail_closed(self):
        for endpoint in ("malformed", "doctype", "large", "invalid-utf8", "invalid-principal"):
            with self.subTest(endpoint=endpoint):
                with self.assertRaises(CasVerificationError) as raised:
                    self.verifier(endpoint).verify("ST-valid-local-0001", "2026MATCH001")
                self.assertEqual(raised.exception.http_status, 503)

    def test_redirects_are_not_followed_so_ticket_is_not_forwarded(self):
        with self.assertRaises(CasVerificationError) as raised:
            self.verifier("redirect").verify("ST-valid-local-0001", "2026MATCH001")
        self.assertEqual(raised.exception.http_status, 503)
        self.assertEqual(self.httpd.redirect_hits, 0)
        self.assertEqual([call[0] for call in self.httpd.calls], ["/validate/redirect"])


if __name__ == "__main__":
    unittest.main()
