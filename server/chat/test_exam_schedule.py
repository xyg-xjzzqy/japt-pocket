#!/usr/bin/env python3
"""Tests for .xlsx exam schedule parsing, class/student matching, and monitor/app HTTP APIs."""

from __future__ import annotations

import base64
import http.client
import io
import json
import secrets
import tempfile
import threading
import unittest
import xml.sax.saxutils as saxutils
import zipfile
from pathlib import Path

import chat_server
from chat_server import ChatHTTPServer, ChatStore, LoginThrottle, hash_password
from exam_schedule import (
    ExamImportError,
    filter_exams_for_student,
    find_best_matching_class_key,
    normalize_class_key,
    parse_exam_xlsx,
    split_class_names,
)
from test_support import FakeCasVerifier


def _build_minimal_xlsx(rows: list[list[object]]) -> bytes:
    """Create a valid .xlsx workbook in memory using shared strings + numeric cells."""
    shared: list[str] = []
    shared_index: dict[str, int] = {}

    def intern(text: str) -> int:
        if text not in shared_index:
            shared_index[text] = len(shared)
            shared.append(text)
        return shared_index[text]

    def col_letter(idx: int) -> str:
        out = ""
        n = idx + 1
        while n > 0:
            n, rem = divmod(n - 1, 26)
            out = chr(ord("A") + rem) + out
        return out

    row_xml_parts: list[str] = []
    for r_i, row in enumerate(rows, start=1):
        cell_parts: list[str] = []
        for c_i, val in enumerate(row):
            if val is None or val == "":
                continue
            ref = f"{col_letter(c_i)}{r_i}"
            if isinstance(val, (int, float)):
                cell_parts.append(f'<c r="{ref}"><v>{val}</v></c>')
            else:
                s_idx = intern(str(val))
                cell_parts.append(f'<c r="{ref}" t="s"><v>{s_idx}</v></c>')
        row_xml_parts.append(f'<row r="{r_i}">{"".join(cell_parts)}</row>')

    sheet_xml = (
        '<?xml version="1.0" encoding="UTF-8" standalone="yes"?>'
        '<worksheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main">'
        f'<sheetData>{"".join(row_xml_parts)}</sheetData>'
        "</worksheet>"
    )
    ss_items = "".join(f"<si><t>{saxutils.escape(s)}</t></si>" for s in shared)
    ss_xml = (
        '<?xml version="1.0" encoding="UTF-8" standalone="yes"?>'
        '<sst xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main">'
        f"{ss_items}</sst>"
    )

    buf = io.BytesIO()
    with zipfile.ZipFile(buf, "w", zipfile.ZIP_DEFLATED) as zf:
        zf.writestr("xl/sharedStrings.xml", ss_xml.encode("utf-8"))
        zf.writestr("xl/worksheets/sheet1.xml", sheet_xml.encode("utf-8"))
    return buf.getvalue()


SAMPLE_XLSX_ROWS: list[list[object]] = [
    ["", "吉安职业技术学院 2026-2027学年第1学期期末考试安排表"],
    ["序号", "班级名称", "班级人数", "课程名称", "任课老师", "考试日期", "周次", "星期", "考试时间", "考试教室一", "考试教室二", "备注"],
    ["2027/1/4 235场"],
    [1, "26物联网三(1)班", 53, "职业英语1", "", "2027-1-4", 19, "一", "9:00-11:00", "3号教学楼A201", "", "学号1733260101-1733260130(28人）"],
    [2, "26物联网三(1)班", 53, "职业英语1", "", "2027-1-4", 19, "一", "9:00-11:00", "3号教学楼A202", "", "学号1733260131-1733260155(25人）"],
    [3, "26电子三(1)班(木)", 48, "职业英语1", "", "2027-1-4", 19, "一", "9:00-11:00", "木林森2#226", "", ""],
    [4, "26电子三(1)班", 45, "职业英语1", "", "2027-1-4", 19, "一", "9:00-11:00", "3号教学楼B501", "", ""],
    [5, "25人工智能三（1）班", 45, "数据库技术与应用", "黄敏超", "2027-1-4", 19, "一", "14:30-16:30", "公共实训基地401", "", "学号1-30"],
    [6, "25人工智能三（1）班\n25人工智能三（2）班", "", "数据库技术与应用", "", "2027-1-4", 19, "一", "14:30-16:30", "公共实训基地403", "", "1班学号31-45\n2班学号31-42\n（27人）"],
    [7, "25新能源三（1）25新能源\n三（2）", "19+17", "汽车营销策划", "邹欢", "2027-1-4", 19, "一", "14:30—16:30", "实训楼3-401", "", "学号31-"],
    [8, "26畜牧三一班", 35, "动物环境卫生", "黎建平", "2027-1-4", 19, "一", "14：00-16：00", "3号教学楼C201", "", "否"],
    ["2027/1/6 80场"],
    [9, "26网络营销与直播电商\n三（1）班", 44, "管理学基础", "刘晓安", "1月6日", 19, "三", "9:00-11:00", "1号教学楼C403", "", ""],
    [10, "25园林工程三（1）班", 42, "园林植物2", "张秋英", 46393, 19, "三", "9:00-11:00", "建环楼311", "建环楼312", "前30号在311，其他在312"],
    [11, "26护理三（1）班", 46, "人体机能学", "张瑜", "1/6/2027", 19, "三", "14:30—16:30", "5号实训楼211", "", "学号前30"],
    [12, "26护理三（1）班", 46, "人体机能学", "张瑜", "1/6/2027", 19, "三", "14:30—16:30", "5号实训楼302", "", "学号后16"],
    ["备注：1.各教学部门在填写安排表时，请严格按照范例格式填写"],
]


class ExamScheduleParserTests(unittest.TestCase):
    def test_class_name_splitting_and_normalization(self) -> None:
        self.assertEqual(
            split_class_names("26网络营销与直播电商\n三（1）班"),
            ["26网络营销与直播电商三（1）班"],
        )
        self.assertEqual(
            split_class_names("25人工智能三（1）班\n25人工智能三（2）班"),
            ["25人工智能三（1）班", "25人工智能三（2）班"],
        )
        self.assertEqual(
            split_class_names("25新能源三（1）25新能源\n三（2）"),
            ["25新能源三（1）", "25新能源三（2）"],
        )
        self.assertEqual(normalize_class_key("26畜牧三一班"), normalize_class_key("26畜牧三（1）班"))
        self.assertEqual(normalize_class_key("26旅游三（1）班中韩"), normalize_class_key("26旅游三(1)班(中韩)"))
        self.assertNotEqual(normalize_class_key("26电子三(1)班(木)"), normalize_class_key("26电子三(1)班"))

    def test_parses_real_school_sheet_quirks(self) -> None:
        xlsx = _build_minimal_xlsx(SAMPLE_XLSX_ROWS)
        wb = parse_exam_xlsx(xlsx)
        self.assertIn("2026-2027", wb.term)
        # Rows 6 and 7 each expand into 2 classes -> 12 original rows + 2 split = 14 rows
        self.assertEqual(len(wb.rows), 14)

        by_course = {(r.class_key, r.course_name, r.room_primary): r for r in wb.rows}
        # 1月6日 inferred year from 2027/1/6 banner
        live_row = by_course[(normalize_class_key("26网络营销与直播电商三(1)班"), "管理学基础", "1号教学楼C403")]
        self.assertEqual(live_row.exam_date, "2027-01-06")
        self.assertEqual(live_row.time_range, "09:00-11:00")

        # Excel serial 46393 -> 2027-01-06, dual rooms preserved
        garden_row = by_course[(normalize_class_key("25园林工程三(1)班"), "园林植物2", "建环楼311")]
        self.assertEqual(garden_row.exam_date, "2027-01-06")
        self.assertEqual(garden_row.room_secondary, "建环楼312")

        # '否' placeholder note stripped & fullwidth time normalized
        animal_row = by_course[(normalize_class_key("26畜牧三(1)班"), "动物环境卫生", "3号教学楼C201")]
        self.assertEqual(animal_row.note, "")
        self.assertEqual(animal_row.time_range, "14:00-16:00")

    def test_fuzzy_class_matching_and_student_id_split_filtering(self) -> None:
        available = [normalize_class_key("26网络营销与直播电商三(1)班"), normalize_class_key("26电子三(1)班(木)")]
        self.assertEqual(
            find_best_matching_class_key("26直播三(1)班", available),
            normalize_class_key("26网络营销与直播电商三(1)班"),
        )
        # Campus tag (木) must not bleed into non-(木) class
        self.assertIsNone(find_best_matching_class_key("26电子三(1)班", [normalize_class_key("26电子三(1)班(木)")]))

        rows = [
            {"courseName": "职业英语1", "examDate": "2027-01-04", "timeRange": "09:00-11:00", "location": "A201", "note": "学号1733260101-1733260130(28人）"},
            {"courseName": "职业英语1", "examDate": "2027-01-04", "timeRange": "09:00-11:00", "location": "A202", "note": "学号1733260131-1733260155(25人）"},
        ]
        matched, by_sid = filter_exams_for_student(rows, normalize_class_key("26物联网三(1)班"), "1733260142")
        self.assertTrue(by_sid)
        self.assertEqual([r["location"] for r in matched], ["A202"])

        # Multi-class clause split
        ai_rows = [
            {"courseName": "数据库技术与应用", "examDate": "2027-01-04", "timeRange": "14:30-16:30", "location": "401", "note": "学号1-30"},
            {"courseName": "数据库技术与应用", "examDate": "2027-01-04", "timeRange": "14:30-16:30", "location": "403", "note": "1班学号31-45\n2班学号31-42"},
        ]
        matched_ai, by_sid_ai = filter_exams_for_student(ai_rows, normalize_class_key("25人工智能三(1)班"), "1725260135")
        self.assertTrue(by_sid_ai)
        self.assertEqual([r["location"] for r in matched_ai], ["403"])

        # Ambiguous '学号后16' keeps both rooms rather than hiding the exam
        nurse_rows = [
            {"courseName": "人体机能学", "examDate": "2027-01-06", "timeRange": "14:30-16:30", "location": "211", "note": "学号前30"},
            {"courseName": "人体机能学", "examDate": "2027-01-06", "timeRange": "14:30-16:30", "location": "302", "note": "学号后16"},
        ]
        matched_n, by_sid_n = filter_exams_for_student(nurse_rows, normalize_class_key("26护理三(1)班"), "4001260140")
        self.assertFalse(by_sid_n)
        self.assertEqual(len(matched_n), 2)

    def test_invalid_file_rejected(self) -> None:
        with self.assertRaises(ExamImportError):
            parse_exam_xlsx(b"not a zip file")


class ExamScheduleApiTests(unittest.TestCase):
    def setUp(self) -> None:
        self.temp_dir = tempfile.TemporaryDirectory()
        self.monitor_password = "monitor-password-456"
        chat_salt = secrets.token_bytes(16).hex()
        monitor_salt = secrets.token_bytes(16).hex()
        self.config = {
            "password_salt": chat_salt,
            "password_hash": hash_password("chat-pass-123", chat_salt, 1_000),
            "pbkdf2_iterations": 1_000,
            "monitor_password_salt": monitor_salt,
            "monitor_password_hash": hash_password(self.monitor_password, monitor_salt, 1_000),
            "monitor_pbkdf2_iterations": 1_000,
        }
        self.store = ChatStore(Path(self.temp_dir.name) / "chat.db")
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

    def request(self, method: str, path: str, payload=None, headers=None):
        req_headers = dict(headers or {})
        body = None
        if payload is not None:
            body = json.dumps(payload).encode("utf-8")
            req_headers["Content-Type"] = "application/json"
        conn = http.client.HTTPConnection("127.0.0.1", self.port, timeout=5)
        try:
            conn.request(method, path, body=body, headers=req_headers)
            resp = conn.getresponse()
            raw = resp.read().decode("utf-8")
            parsed = json.loads(raw) if raw else {}
            return resp.status, dict(resp.getheaders()), parsed
        finally:
            conn.close()

    def monitor_login(self) -> str:
        status, headers, body = self.request(
            "POST",
            "/monitor/api/login",
            {"password": self.monitor_password},
        )
        self.assertEqual(status, 200)
        self.assertTrue(body["ok"])
        set_cookie = headers.get("Set-Cookie") or headers.get("set-cookie") or ""
        return set_cookie.split(";", 1)[0]

    def test_upload_requires_monitor_auth_and_student_query_is_public(self) -> None:
        xlsx_b64 = base64.b64encode(_build_minimal_xlsx(SAMPLE_XLSX_ROWS)).decode("ascii")

        # 1. Unauthenticated upload is rejected
        status, _, _ = self.request(
            "POST",
            "/monitor/api/exams/upload",
            {"filename": "exam.xlsx", "contentBase64": xlsx_b64},
        )
        self.assertEqual(status, 401)

        # 2. Monitor login + upload succeeds
        cookie = self.monitor_login()
        status, _, body = self.request(
            "POST",
            "/monitor/api/exams/upload",
            {"filename": "期末考试安排表.xlsx", "contentBase64": xlsx_b64},
            headers={"Cookie": cookie},
        )
        self.assertEqual(status, 200)
        self.assertTrue(body["ok"])
        self.assertEqual(body["batch"]["rowCount"], 14)

        # 3. Monitor search overview works
        status, _, overview = self.request(
            "GET",
            "/monitor/api/exams?q=%E7%89%A9%E8%81%94%E7%BD%91",
            headers={"Cookie": cookie},
        )
        self.assertEqual(status, 200)
        self.assertEqual(overview["totalMatched"], 2)

        # 4. Student public classes endpoint works without chat auth
        status, _, cls_resp = self.request("GET", "/api/v1/exams/classes?q=%E7%94%B5%E5%AD%90")
        self.assertEqual(status, 200)
        self.assertEqual(len(cls_resp["classes"]), 2)

        # 5. Student public query matches class + studentId split room without chat auth
        status, _, q_resp = self.request(
            "GET",
            "/api/v1/exams/query?className=26%E7%89%A9%E8%81%94%E7%BD%91%E4%B8%89%EF%BC%881%EF%BC%89%E7%8F%AD&studentId=1733260112",
        )
        self.assertEqual(status, 200)
        self.assertTrue(q_resp["matchedByStudentId"])
        self.assertEqual(len(q_resp["exams"]), 1)
        self.assertEqual(q_resp["exams"][0]["location"], "3号教学楼A201")

        # 6. Monitor clear removes all entries
        status, _, cleared = self.request(
            "POST",
            "/monitor/api/exams/clear",
            {},
            headers={"Cookie": cookie},
        )
        self.assertEqual(status, 200)
        self.assertEqual(cleared["deletedRows"], 14)

        status, _, after_clear = self.request("GET", "/api/v1/exams/classes")
        self.assertEqual(status, 200)
        self.assertIsNone(after_clear["batch"])
        self.assertEqual(after_clear["classes"], [])


if __name__ == "__main__":
    unittest.main()
