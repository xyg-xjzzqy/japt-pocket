import Foundation

/// 正方成绩解析（对齐 Android 端 ZfGradeParser）。
enum ZfGradeParser {

    private static let nameKeys = ["kcmc", "KCMC", "kcmc_name", "coursename", "COURSENAME"]
    private static let codeKeys = ["kch", "KCH", "kch_id", "kchm"]
    private static let teacherKeys = ["jsxm", "JSXM", "jsxx", "skjsxm", "teacher"]
    private static let scoreKeys = ["bfzcj", "zpcj", "cj", "zzcj", "zscj", "cjmc", "cj_name"]
    private static let gpaKeys = ["jd", "JD", "xfjd", "gradePoint"]
    private static let creditKeys = ["xf", "XF", "credit", "xf_id"]
    private static let examKeys = ["ksxzmc", "ksxzmc_name", "KSXZ", "ksxz", "ksxzdm"]
    private static let courseTypeKeys = ["kcxzmc", "kcxz", "kclbmc", "kklxmc", "kcxzdm"]
    private static let collegeKeys = ["kkbmmc", "yxmc", "kkbm", "kkbmmc_name"]
    private static let noteKeys = ["bz", "cjbz", "BZ", "fxbj"]
    private static let xnmKeys = ["xnm", "XNM", "xnmmc"]
    private static let xqmKeys = ["xqm", "XQM", "xqmmc"]

    private static let labels: [String: String] = [
        "kcmc": "课程名称", "kch": "课程号", "jsxm": "任课教师", "bfzcj": "百分制成绩",
        "cj": "成绩", "jd": "绩点", "xf": "学分", "ksxzmc": "考试性质",
        "kcxzmc": "课程性质", "kkbmmc": "开课学院", "jxbmc": "教学班",
        "qzscj": "期中成绩", "qmcj": "期末成绩", "syqcj": "实验成绩", "cdxqmc": "修读校区",
    ]

    private static let consumedKeys: Set<String> = {
        var s = Set<String>()
        [nameKeys, codeKeys, teacherKeys, scoreKeys, gpaKeys, creditKeys, examKeys, courseTypeKeys, collegeKeys, noteKeys, xnmKeys, xqmKeys].forEach { s.formUnion($0) }
        return s
    }()

    private static let internalKeys: Set<String> = [
        "rownum_", "pageable", "queryModel", "localeKey", "listnav", "totalResult",
        "currentPage", "currentResult", "entityOrField", "limit", "offset", "pageNo",
        "pageSize", "showCount", "sorts", "totalCount", "totalPage", "time", "nd",
        "xm", "xh", "xh_id", "xj_id", "tjbz",
    ]

    static func parse(_ raw: String) -> [Grade] {
        guard let root = JSONUtil.parse(raw) else { return [] }
        return parseElement(root)
    }

    static func parseElement(_ root: Any) -> [Grade] {
        let rows = JSONUtil.pickRows(root) { JSONUtil.hasAny($0, nameKeys) }
        var out: [Grade] = []
        for (index, row) in rows.enumerated() {
            if let g = rowToGrade(row, index: index) { out.append(g) }
        }
        return out
    }

    /// 严格解析成绩响应：空白/非 JSON/业务失败/无数据容器 → failure，绝不当作“真实无成绩”。
    static func parseChecked(_ raw: String) -> RowsResult<[Grade]> {
        if raw.trimmed.isEmpty { return .failure("教务返回了空响应，可能登录已失效，请重新登录后重试。") }
        guard let root = JSONUtil.parse(raw) else {
            return .failure("成绩数据解析失败（响应不是 JSON，可能登录已失效或教务接口变更）。")
        }
        guard root is [String: Any] || root is [Any] else {
            if let f = ZfResponseChecks.businessFailure(root, hasRows: false) { return .failure(f) }
            return .failure("成绩数据格式异常，未更新成绩与缓存。")
        }
        let parsed = parseElement(root)
        if let f = ZfResponseChecks.businessFailure(root, hasRows: !parsed.isEmpty) { return .failure(f) }
        let explicit = ZfResponseChecks.hasAnyArray(root) || ZfResponseChecks.totalIsZero(root)
        if parsed.isEmpty && !explicit {
            return .failure("教务响应中未找到成绩列表，可能登录已失效或接口变更，已保留原成绩缓存。")
        }
        if parsed.isEmpty && !ZfResponseChecks.collectRowObjects(root).isEmpty {
            return .failure("成绩数据格式异常（未识别到课程字段），已保留原成绩缓存，请稍后重试。")
        }
        return .data(parsed)
    }

    static func currentAcademicYear(_ date: Date = Date()) -> Int {
        let c = CampusTime.components(date)
        let y = c.year ?? 2026
        let m = c.month ?? 1
        return m >= 9 ? y : y - 1
    }

    /// 推算当前实际所处学期（9-1 月为第 1 学期 xqm=3，2-8 月为第 2 学期 xqm=12）。
    static func currentSemester(_ date: Date = Date()) -> SemesterOption {
        let c = CampusTime.components(date)
        let m = c.month ?? 9
        let xqm = (2...8).contains(m) ? "12" : "3"
        return SemesterOption(xnm: String(currentAcademicYear(date)), xqm: xqm)
    }

    /// 本地兜底学期列表：「全部学期」置顶，其次按时间倒序仅列已开始的当前与历史学期。
    static func fallbackSemesters(_ date: Date = Date(), years: Int = 4) -> [SemesterOption] {
        let start = currentAcademicYear(date)
        let inSecondTerm = (2...8).contains(CampusTime.components(date).month ?? 9)
        var list: [SemesterOption] = [.all]
        for y in stride(from: start, through: start - years + 1, by: -1) {
            if y < start || inSecondTerm { list.append(SemesterOption(xnm: String(y), xqm: "12")) }
            list.append(SemesterOption(xnm: String(y), xqm: "3"))
        }
        return list
    }

    /// 从全部学期成绩中反推真实有成绩的学期列表（按时间倒序）。
    static func extractSemestersFromGrades(_ grades: [Grade]) -> [SemesterOption] {
        var seen = Set<String>()
        var list: [SemesterOption] = []
        for g in grades {
            let y = g.xnm.trimmed
            guard Int(y) != nil, let q = SemesterOption.normalizeXqm(g.xqm) else { continue }
            let opt = SemesterOption(xnm: y, xqm: q)
            if seen.insert(opt.id).inserted { list.append(opt) }
        }
        return list.sorted { a, b in
            let ya = Int(a.xnm) ?? 0, yb = Int(b.xnm) ?? 0
            if ya != yb { return ya > yb }
            return (Int(a.xqm) ?? 0) > (Int(b.xqm) ?? 0)
        }
    }

    private static func rowToGrade(_ row: [String: Any], index: Int) -> Grade? {
        let name = (JSONUtil.text(row, nameKeys) ?? "").trimmed
        if name.isEmpty { return nil }
        let scoreText = (JSONUtil.text(row, scoreKeys) ?? "").trimmed
        let extra: [GradeField] = row.keys.sorted().compactMap { key in
            guard !consumedKeys.contains(key), !internalKeys.contains(key) else { return nil }
            let v = JSONUtil.displayValue(row[key])
            guard !v.isEmpty else { return nil }
            return GradeField(label: labels[key] ?? key, value: String(v.prefix(200)))
        }
        let score = Double(scoreText).flatMap { $0.isFinite && $0 >= 0 ? $0 : nil }
        let gp = JSONUtil.text(row, gpaKeys).flatMap { Double($0) }.flatMap { $0.isFinite && $0 >= 0 ? $0 : nil }
        let credit = JSONUtil.text(row, creditKeys).flatMap { Double($0) }.flatMap { $0.isFinite && $0 >= 0 ? $0 : nil }
        let xnm = JSONUtil.text(row, xnmKeys) ?? ""
        let xqm = JSONUtil.text(row, xqmKeys) ?? ""
        let examType = JSONUtil.text(row, examKeys) ?? ""
        let rowKey = "g-\(index)-\(name)-\(xnm)-\(xqm)-\(scoreText)-\(examType)"
        return Grade(
            name: name,
            code: JSONUtil.text(row, codeKeys) ?? "",
            teacher: JSONUtil.text(row, teacherKeys) ?? "",
            scoreText: scoreText,
            score: score,
            gradePoint: gp,
            credit: credit,
            examType: examType,
            courseType: JSONUtil.text(row, courseTypeKeys) ?? "",
            college: JSONUtil.text(row, collegeKeys) ?? "",
            note: JSONUtil.text(row, noteKeys) ?? "",
            xnm: xnm,
            xqm: xqm,
            extra: extra,
            rowKey: rowKey
        )
    }

    static func stats(_ grades: [Grade]) -> GradeStats { GradeStatistics.stats(grades) }
}
