#!/usr/bin/env python3
"""Dependency-free .xlsx exam schedule parser and student/class matcher.

Parses official campus final exam spreadsheets (like 吉安职业技术学院期末考试安排表)
using only Python's standard library (zipfile + xml.etree.ElementTree), normalizes
class names, dates, times, and split-room notes, and matches exams for a student's
class name and optional student id.
"""

from __future__ import annotations

import hashlib
import io
import re
import xml.etree.ElementTree as ET
import zipfile
from dataclasses import dataclass
from datetime import date, timedelta
from typing import Iterable


MAX_EXAM_XLSX_BYTES = 8 * 1024 * 1024
MAX_XLSX_XML_BYTES = 32 * 1024 * 1024
EXCEL_EPOCH = date(1899, 12, 30)

_SPREADSHEET_NS = {"s": "http://schemas.openxmlformats.org/spreadsheetml/2006/main"}
_COL_REF_RE = re.compile(r"^([A-Z]+)(\d+)$")
_DATE_YMD_RE = re.compile(r"(20\d{2})\s*[-/.年]\s*(\d{1,2})\s*[-/.月]\s*(\d{1,2})")
_DATE_MDY_RE = re.compile(r"^(\d{1,2})/(\d{1,2})/(20\d{2})$")
_DATE_MD_CN_RE = re.compile(r"(\d{1,2})\s*月\s*(\d{1,2})\s*日")
_TERM_YEARS_RE = re.compile(r"(20\d{2})\s*[-—~至]\s*(20\d{2})")
_TIME_RANGE_RE = re.compile(r"(\d{1,2})\s*[:：]\s*(\d{2})\s*[-—–~至]+\s*(\d{1,2})\s*[:：]\s*(\d{2})")
_SINGLE_TIME_RE = re.compile(r"(\d{1,2})\s*[:：]\s*(\d{2})")
_CLASS_SPLIT_PREFIX_RE = re.compile(r"(?<!^)(?=(?:19|2\d)[\u4e00-\u9fa5])")
_TAG_SUFFIX_RE = re.compile(r"(?:\((木|中韩|中俄|吉医)\)|(中韩|中俄|吉医))$")
_CN_DIGIT_MAP = {"一": "1", "二": "2", "三": "3", "四": "4", "五": "5", "六": "6", "七": "7", "八": "8", "九": "9", "十": "10"}
_CLASS_TAIL_RE = re.compile(
    r"^(?P<head>(?:19|2\d)[\u4e00-\u9fa5A-Za-z]+?)(?P<prog>[二三五本])?"
    r"(?:\(?(?P<num>\d{1,2}|[一二三四五六七八九十])\)?)?班?$"
)
_FULL_ID_RANGE_RE = re.compile(r"(\d{7,14})\s*[-—–~至]+\s*(\d{7,14})")
_CLASS_CLAUSE_RANGE_RE = re.compile(r"(\d{1,2})\s*班\s*学号\s*(\d{1,3})\s*[-—–~至]+\s*(\d{0,3})")
_TAIL_RANGE_RE = re.compile(r"学号\s*(\d{1,3})\s*[-—–~至]+\s*(\d{0,3})")
_FRONT_RANGE_RE = re.compile(r"(?:学号)?前\s*(\d{1,2})\s*(?:号|名)?(?!\s*[-—–~至])")
_HEADER_ALIASES = {
    "class_name": ("班级名称", "班级"),
    "student_count": ("班级人数", "人数"),
    "course_name": ("课程名称", "课程", "科目"),
    "teacher": ("任课老师", "任课教师", "教师"),
    "exam_date": ("考试日期", "日期"),
    "week_no": ("周次",),
    "weekday": ("星期",),
    "exam_time": ("考试时间", "时间"),
    "room_primary": ("考试教室一", "考试教室", "考场", "考试地点", "教室一", "地点"),
    "room_secondary": ("考试教室二", "教室二"),
    "note": ("备注", "说明"),
}


class ExamImportError(ValueError):
    """Raised when an uploaded exam spreadsheet cannot be safely parsed."""


@dataclass(frozen=True)
class ParsedExamRow:
    source_key: str
    class_name: str
    class_key: str
    student_count: str
    course_name: str
    teacher: str
    exam_date: str
    week_no: str
    weekday: str
    time_range: str
    start_time: str
    room_primary: str
    room_secondary: str
    note: str


@dataclass(frozen=True)
class ParsedExamWorkbook:
    term: str
    rows: list[ParsedExamRow]
    class_count: int
    warnings: list[str]


def _col_letters_to_index(letters: str) -> int:
    idx = 0
    for ch in letters:
        idx = idx * 26 + (ord(ch) - ord("A") + 1)
    return idx - 1


def _read_zip_member_bounded(zf: zipfile.ZipFile, name: str) -> bytes:
    info = zf.getinfo(name)
    if info.file_size > MAX_XLSX_XML_BYTES:
        raise ExamImportError("表格内部 XML 过大，已拒绝解析")
    with zf.open(info, "r") as stream:
        data = stream.read(MAX_XLSX_XML_BYTES + 1)
    if len(data) > MAX_XLSX_XML_BYTES:
        raise ExamImportError("表格解压体积超限，已拒绝解析")
    return data


def _read_shared_strings(zf: zipfile.ZipFile) -> list[str]:
    if "xl/sharedStrings.xml" not in zf.namelist():
        return []
    raw = _read_zip_member_bounded(zf, "xl/sharedStrings.xml")
    root = ET.fromstring(raw)
    result: list[str] = []
    for si in root.findall("s:si", _SPREADSHEET_NS):
        parts = [node.text or "" for node in si.iter() if node.tag.endswith("}t") or node.tag == "t"]
        result.append("".join(parts))
    return result


def _resolve_first_sheet_path(zf: zipfile.ZipFile) -> str:
    names = set(zf.namelist())
    if "xl/worksheets/sheet1.xml" in names:
        return "xl/worksheets/sheet1.xml"
    sheets = sorted(n for n in names if n.startswith("xl/worksheets/sheet") and n.endswith(".xml"))
    if not sheets:
        raise ExamImportError("未在 .xlsx 文件中找到工作表")
    return sheets[0]


def _extract_sheet_rows(raw_bytes: bytes) -> list[list[str]]:
    if len(raw_bytes) == 0:
        raise ExamImportError("上传的文件为空")
    if len(raw_bytes) > MAX_EXAM_XLSX_BYTES:
        raise ExamImportError("考试安排表文件不能超过 8 MB")
    try:
        zf = zipfile.ZipFile(io.BytesIO(raw_bytes), "r")
    except zipfile.BadZipFile as exc:
        raise ExamImportError("文件不是有效的 .xlsx 表格（请先另存为 .xlsx 格式）") from exc

    with zf:
        shared_strings = _read_shared_strings(zf)
        sheet_path = _resolve_first_sheet_path(zf)
        sheet_xml = _read_zip_member_bounded(zf, sheet_path)

    try:
        root = ET.fromstring(sheet_xml)
    except ET.ParseError as exc:
        raise ExamImportError("工作表 XML 结构损坏，无法解析") from exc

    sheet_data = root.find("s:sheetData", _SPREADSHEET_NS)
    if sheet_data is None:
        raise ExamImportError("工作表缺少数据区域")

    rows: list[list[str]] = []
    for row_el in sheet_data.findall("s:row", _SPREADSHEET_NS):
        cells: dict[int, str] = {}
        max_col = -1
        for cell_el in row_el.findall("s:c", _SPREADSHEET_NS):
            ref = cell_el.attrib.get("r", "")
            m = _COL_REF_RE.match(ref)
            col_idx = _col_letters_to_index(m.group(1)) if m else (max_col + 1)
            max_col = max(max_col, col_idx)
            cell_type = cell_el.attrib.get("t", "")
            val = ""
            if cell_type == "s":
                v_el = cell_el.find("s:v", _SPREADSHEET_NS)
                if v_el is not None and v_el.text is not None:
                    try:
                        s_idx = int(v_el.text.strip())
                        if 0 <= s_idx < len(shared_strings):
                            val = shared_strings[s_idx]
                    except ValueError:
                        val = ""
            elif cell_type == "inlineStr":
                parts = [
                    node.text or ""
                    for node in cell_el.iter()
                    if node.tag.endswith("}t") or node.tag == "t"
                ]
                val = "".join(parts)
            else:
                v_el = cell_el.find("s:v", _SPREADSHEET_NS)
                if v_el is not None and v_el.text is not None:
                    val = v_el.text
            cells[col_idx] = val
        if max_col >= 0:
            row_vals = [cells.get(i, "") for i in range(max_col + 1)]
            if any(c.strip() for c in row_vals):
                rows.append(row_vals)
    return rows


def _clean_text(value: str) -> str:
    return re.sub(r"[ \t\r]+", " ", value).strip()


def _clean_note(value: str) -> str:
    lines = [re.sub(r"[ \t]+", " ", line).strip() for line in value.replace("\r", "").split("\n")]
    cleaned = "\n".join(line for line in lines if line)
    if cleaned in ("否", "无", "-", "/"):
        return ""
    return cleaned


def _infer_term_years(title: str) -> tuple[int, int] | None:
    m = _TERM_YEARS_RE.search(title)
    if not m:
        return None
    return int(m.group(1)), int(m.group(2))


def _parse_exam_date(
    raw: str,
    banner_date: date | None,
    term_years: tuple[int, int] | None,
) -> str:
    text = raw.strip()
    if not text:
        return banner_date.isoformat() if banner_date else ""

    # 1. Excel serial date (e.g. 46391 -> 2027-01-04)
    if re.fullmatch(r"\d+(?:\.\d+)?", text):
        try:
            serial = float(text)
            if 35_000 <= serial <= 70_000:
                return (EXCEL_EPOCH + timedelta(days=int(serial))).isoformat()
        except ValueError:
            pass

    # 2. YYYY-M-D / YYYY/M/D / YYYY年M月D日
    m = _DATE_YMD_RE.search(text)
    if m:
        try:
            return date(int(m.group(1)), int(m.group(2)), int(m.group(3))).isoformat()
        except ValueError:
            return ""

    # 3. M/D/YYYY (e.g. 1/6/2027)
    m = _DATE_MDY_RE.match(text)
    if m:
        try:
            return date(int(m.group(3)), int(m.group(1)), int(m.group(2))).isoformat()
        except ValueError:
            return ""

    # 4. M月D日 (infer year from section banner or term title)
    m = _DATE_MD_CN_RE.search(text)
    if m:
        month, day = int(m.group(1)), int(m.group(2))
        year = banner_date.year if banner_date else None
        if year is None and term_years is not None:
            year = term_years[1] if month <= 7 else term_years[0]
        if year is not None:
            try:
                return date(year, month, day).isoformat()
            except ValueError:
                return ""
    return ""


def _parse_banner_date(row_text: str) -> date | None:
    m = _DATE_YMD_RE.search(row_text)
    if not m:
        return None
    try:
        return date(int(m.group(1)), int(m.group(2)), int(m.group(3)))
    except ValueError:
        return None


def _normalize_time_range(raw: str) -> tuple[str, str]:
    text = raw.strip()
    if not text:
        return "", ""
    m = _TIME_RANGE_RE.search(text)
    if m:
        sh, sm, eh, em = int(m.group(1)), int(m.group(2)), int(m.group(3)), int(m.group(4))
        if 0 <= sh <= 23 and 0 <= sm <= 59 and 0 <= eh <= 23 and 0 <= em <= 59:
            start = f"{sh:02d}:{sm:02d}"
            end = f"{eh:02d}:{em:02d}"
            return f"{start}-{end}", start
    m = _SINGLE_TIME_RE.search(text)
    if m:
        sh, sm = int(m.group(1)), int(m.group(2))
        if 0 <= sh <= 23 and 0 <= sm <= 59:
            start = f"{sh:02d}:{sm:02d}"
            return start, start
    return _clean_text(text), ""


def split_class_names(raw: str) -> list[str]:
    """Split single-cell multi-class strings while preserving wrapped single class names."""
    if not raw or not raw.strip():
        return []
    # Join hard line breaks cleanly, then normalize separators before splitting by 2-digit grade prefix.
    compact = re.sub(r"[\r\n]+", "", raw)
    compact = re.sub(r"[ \t]+", "", compact)
    rough_parts = [p.strip() for p in re.split(r"[、,，;；]+", compact) if p.strip()]
    result: list[str] = []
    for part in rough_parts:
        subparts = [s.strip() for s in _CLASS_SPLIT_PREFIX_RE.split(part) if s.strip()]
        result.extend(subparts)
    return result


def normalize_class_key(name: str) -> str:
    """Produce a canonical comparison key for a campus class name.

    Examples:
      '25物联网三（1）班' -> '25物联网三(1)'
      '26畜牧三一班'       -> '26畜牧三(1)'
      '26旅游三（1）班中韩' -> '26旅游三(1)[中韩]'
      '26电子三(1)班(木)'   -> '26电子三(1)[木]'
    """
    text = name.replace("（", "(").replace("）", ")")
    text = re.sub(r"\s+", "", text)
    if not text:
        return ""
    tags: list[str] = []
    while True:
        m = _TAG_SUFFIX_RE.search(text)
        if not m:
            break
        tag = m.group(1) or m.group(2)
        tags.append(tag)
        text = text[: m.start()]

    m = _CLASS_TAIL_RE.match(text)
    if m:
        head = m.group("head")
        prog = m.group("prog") or ""
        num_raw = m.group("num") or ""
        if num_raw in _CN_DIGIT_MAP:
            num_raw = _CN_DIGIT_MAP[num_raw]
        if num_raw:
            core = f"{head}{prog}({int(num_raw)})"
        else:
            core = f"{head}{prog}"
    else:
        core = text.rstrip("班")

    if tags:
        core += "".join(f"[{t}]" for t in reversed(tags))
    return core


def _extract_class_parts(class_key: str) -> tuple[str, str, str, str]:
    """Return (grade2, major_text, class_num, tag_suffix) from a canonical class_key."""
    tags = "".join(re.findall(r"\[[^\]]+\]", class_key))
    base = re.sub(r"\[[^\]]+\]", "", class_key)
    m = re.match(r"^(19|2\d)([\u4e00-\u9fa5A-Za-z]+?)(?:\((\d{1,2})\))?$", base)
    if not m:
        return "", base, "", tags
    return m.group(1), m.group(2), m.group(3) or "", tags


def _match_header_columns(row: list[str]) -> dict[str, int] | None:
    normalized = [re.sub(r"\s+", "", cell) for cell in row]
    mapping: dict[str, int] = {}
    for field, aliases in _HEADER_ALIASES.items():
        for idx, header in enumerate(normalized):
            if any(header == alias for alias in aliases):
                mapping[field] = idx
                break
    if "class_name" in mapping and "course_name" in mapping:
        return mapping
    return None


def parse_exam_xlsx(raw_bytes: bytes, fallback_title: str = "") -> ParsedExamWorkbook:
    sheet_rows = _extract_sheet_rows(raw_bytes)
    if not sheet_rows:
        raise ExamImportError("表格中没有可解析的数据行")

    header_idx = -1
    col_map: dict[str, int] | None = None
    title = ""
    for idx, row in enumerate(sheet_rows[:10]):
        found = _match_header_columns(row)
        if found is not None:
            header_idx = idx
            col_map = found
            break
        joined = " ".join(c.strip() for c in row if c.strip())
        if joined and not title:
            title = joined

    if col_map is None or header_idx < 0:
        raise ExamImportError("未识别到表头（需包含「班级名称」与「课程名称」列）")

    term = _clean_text(title) or _clean_text(fallback_title) or "期末考试安排"
    term_years = _infer_term_years(term)

    def cell(row: list[str], field: str) -> str:
        idx = col_map.get(field)
        if idx is None or idx >= len(row):
            return ""
        return row[idx]

    parsed_rows: list[ParsedExamRow] = []
    warnings: list[str] = []
    banner_date: date | None = None
    seen_keys: set[str] = set()

    for row in sheet_rows[header_idx + 1 :]:
        first_non_empty = next((c.strip() for c in row if c.strip()), "")
        if not first_non_empty:
            continue
        if first_non_empty.startswith("备注：") or first_non_empty.startswith("备注:"):
            continue

        raw_class = cell(row, "class_name").strip()
        raw_course = _clean_text(cell(row, "course_name"))
        if not raw_class and not raw_course:
            maybe_banner = _parse_banner_date(first_non_empty)
            if maybe_banner is not None:
                banner_date = maybe_banner
            continue
        if not raw_class or not raw_course:
            continue

        exam_date = _parse_exam_date(cell(row, "exam_date"), banner_date, term_years)
        if not exam_date:
            warnings.append(f"跳过无有效日期的行：{raw_class} / {raw_course}")
            continue

        time_range, start_time = _normalize_time_range(cell(row, "exam_time"))
        teacher = _clean_text(cell(row, "teacher"))
        student_count = _clean_text(cell(row, "student_count"))
        week_no = _clean_text(cell(row, "week_no"))
        weekday = _clean_text(cell(row, "weekday"))
        room1 = _clean_text(cell(row, "room_primary"))
        room2 = _clean_text(cell(row, "room_secondary"))
        note = _clean_note(cell(row, "note"))

        for single_class in split_class_names(raw_class):
            class_key = normalize_class_key(single_class)
            if not class_key:
                continue
            dedup_seed = f"{term}|{class_key}|{raw_course}|{exam_date}|{time_range}|{room1}|{room2}|{note}"
            source_key = "srv_exam_" + hashlib.sha256(dedup_seed.encode("utf-8")).hexdigest()[:20]
            if source_key in seen_keys:
                continue
            seen_keys.add(source_key)
            parsed_rows.append(
                ParsedExamRow(
                    source_key=source_key,
                    class_name=single_class,
                    class_key=class_key,
                    student_count=student_count,
                    course_name=raw_course,
                    teacher=teacher,
                    exam_date=exam_date,
                    week_no=week_no,
                    weekday=weekday,
                    time_range=time_range,
                    start_time=start_time,
                    room_primary=room1,
                    room_secondary=room2,
                    note=note,
                )
            )

    if not parsed_rows:
        raise ExamImportError("表格中未解析出任何有效考试安排行")

    class_count = len({r.class_key for r in parsed_rows})
    return ParsedExamWorkbook(
        term=term,
        rows=parsed_rows,
        class_count=class_count,
        warnings=warnings[:20],
    )


def _student_tail_number(student_id: str) -> int | None:
    digits = re.sub(r"\D+", "", student_id)
    if len(digits) < 2:
        return None
    return int(digits[-2:])


def _matches_student_note(note: str, student_id: str, class_num: str) -> bool | None:
    """Return True/False if note defines an unambiguous student-id range, else None."""
    if not note or not student_id:
        return None
    clean_sid = re.sub(r"\D+", "", student_id)
    if not clean_sid:
        return None

    # 1. Full student-id range(s), e.g. 学号1733260101-1733260130
    full_ranges = _FULL_ID_RANGE_RE.findall(note)
    if full_ranges:
        try:
            sid_int = int(clean_sid)
        except ValueError:
            return None
        for lo_s, hi_s in full_ranges:
            if len(lo_s) == len(clean_sid) and len(hi_s) == len(clean_sid):
                if int(lo_s) <= sid_int <= int(hi_s):
                    return True
        # Only return False if at least one range had the same digit length.
        if any(len(lo_s) == len(clean_sid) and len(hi_s) == len(clean_sid) for lo_s, hi_s in full_ranges):
            return False
        return None

    tail = _student_tail_number(clean_sid)
    if tail is None:
        return None

    # 2. Multi-class split clause, e.g. "1班学号31-45\n2班学号31-42"
    class_clauses = _CLASS_CLAUSE_RANGE_RE.findall(note)
    if class_clauses and class_num:
        matched_clause = False
        for c_num, lo_s, hi_s in class_clauses:
            if str(int(c_num)) == str(int(class_num)):
                matched_clause = True
                lo = int(lo_s)
                hi = int(hi_s) if hi_s else 999
                if lo <= tail <= hi:
                    return True
        if matched_clause:
            return False

    # 3. Generic tail number range, e.g. "学号1-30", "学号31-", "学号2-33（30人）"
    # Avoid ranking-based splits like "按学号排，前1-20名" or "学号后16" which depend on roster rank.
    if "按学号排" in note or "后" in note:
        return None
    tail_ranges = _TAIL_RANGE_RE.findall(note)
    if tail_ranges:
        for lo_s, hi_s in tail_ranges:
            lo = int(lo_s)
            hi = int(hi_s) if hi_s else 999
            if lo <= tail <= hi:
                return True
        return False

    m_front = _FRONT_RANGE_RE.search(note)
    if m_front and "其他" not in note:
        return tail <= int(m_front.group(1))

    return None


def find_best_matching_class_key(query_class: str, available_keys: Iterable[str]) -> str | None:
    target_key = normalize_class_key(query_class)
    if not target_key:
        return None
    key_set = set(available_keys)
    if target_key in key_set:
        return target_key

    # Fuzzy fallback: same grade + same class number + same campus tag + overlapping major tokens.
    t_grade, t_major, t_num, t_tags = _extract_class_parts(target_key)
    if not t_grade or not t_major:
        return None

    best_key: str | None = None
    best_score = 0
    for candidate in sorted(key_set):
        c_grade, c_major, c_num, c_tags = _extract_class_parts(candidate)
        if c_grade != t_grade or c_num != t_num or c_tags != t_tags:
            continue
        if t_major in c_major or c_major in t_major:
            score = 100 + min(len(t_major), len(c_major))
        else:
            common = set(t_major) & set(c_major)
            # Require at least 2 meaningful shared characters in major name.
            score = len(common) * 10 if len(common) >= 2 else 0
        if score > best_score:
            best_score = score
            best_key = candidate
    return best_key


def filter_exams_for_student(
    rows: list[dict],
    class_key: str,
    student_id: str = "",
) -> tuple[list[dict], bool]:
    """Filter split-room rows by student_id when unambiguous; never drop an exam on ambiguity."""
    if not rows:
        return [], False
    _, _, class_num, _ = _extract_class_parts(class_key)
    grouped: dict[tuple[str, str, str], list[dict]] = {}
    order: list[tuple[str, str, str]] = []
    for row in rows:
        gk = (row["courseName"], row["examDate"], row["timeRange"])
        if gk not in grouped:
            grouped[gk] = []
            order.append(gk)
        grouped[gk].append(row)

    result: list[dict] = []
    any_filtered = False
    for gk in order:
        group = grouped[gk]
        if len(group) == 1 or not student_id.strip():
            result.extend(group)
            continue
        matches = []
        all_decided = True
        for row in group:
            verdict = _matches_student_note(row.get("note", ""), student_id, class_num)
            if verdict is True:
                matches.append(row)
            elif verdict is None:
                all_decided = False
        if len(matches) == 1:
            result.append(matches[0])
            any_filtered = True
        elif all_decided and len(matches) > 1:
            result.extend(matches)
            any_filtered = True
        else:
            # Ambiguous split (e.g. "学号后16" or rank-based): keep all candidate rooms with notes.
            result.extend(group)

    return result, any_filtered
