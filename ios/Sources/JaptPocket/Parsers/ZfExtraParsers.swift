import Foundation

// MARK: - 选课名单

struct ZfEnrolledCourse: Codable, Hashable, Identifiable {
    var courseName: String
    var courseCode: String = ""
    var credit: String = ""
    var category: String = ""
    var teacher: String = ""
    var college: String = ""
    var className: String = ""
    var scheduleText: String = ""
    var locationText: String = ""
    var isRetake: Bool = false

    var id: String { "\(courseCode)|\(courseName)|\(className)" }
    var creditValue: Double { Double(credit) ?? 0.0 }
}

/// 学业扩展数据解析：选课名单（N255010）、评教任务（N401605）、学业预警（N105505）。
/// 与 Android 端 ZfAcademicParser 中对应函数同语义。
enum ZfAcademicExtraParser {

    private static let enrolledKeys = ["kcmc", "KCMC"]
    private static let evalKeys = ["kcmc", "jxb_id", "pjzt", "kcmc_name"]
    private static let warningKeys = ["yjlxmc", "yjyy", "yjnr", "tjsj", "xnm", "yjyy"]

    private static func checkedRoot(_ raw: String, label: String) -> RowsResult<Any> {
        if raw.trimmed.isEmpty {
            return .failure("\(label)接口返回空响应，可能登录已失效，请重新登录后重试。")
        }
        guard let root = JSONUtil.parse(raw) else {
            return .failure("\(label)数据解析失败（响应不是 JSON，可能登录已失效或教务接口变更）。")
        }
        guard root is [String: Any] || root is [Any] else {
            return .failure("\(label)返回了空数据或格式异常，可能登录已失效，请重新登录后重试。")
        }
        let explicit = ZfResponseChecks.hasAnyArray(root) || ZfResponseChecks.totalIsZero(root)
        if !explicit {
            return .failure("\(label)响应中未找到数据列表，可能登录已失效或接口变更。")
        }
        if let f = ZfResponseChecks.businessFailure(root, hasRows: false) {
            return .failure(f)
        }
        return .data(root)
    }

    private static func parseTeacherFromJsxx(_ raw: String) -> String {
        if raw.trimmed.isEmpty { return "" }
        var out: [String] = []
        let parts = raw.components(separatedBy: CharacterSet(charactersIn: ";；,"))
        for part in parts {
            let segs = part.components(separatedBy: "/").map { $0.trimmed }.filter { !$0.isEmpty && $0 != "无" }
            let name: String?
            if segs.count >= 2 { name = segs[1] }
            else if segs.count == 1 { name = segs[0] }
            else { name = nil }
            if let n = name, !out.contains(n) { out.append(n) }
        }
        return out.joined(separator: "、")
    }

    static func parseEnrolledCoursesChecked(_ raw: String) -> RowsResult<[ZfEnrolledCourse]> {
        let root: Any
        switch checkedRoot(raw, label: "选课名单") {
        case .failure(let m): return .failure(m)
        case .data(let r): root = r
        }
        let rowObjects = ZfResponseChecks.collectRowObjects(root)
        let rows = JSONUtil.pickRows(root) { JSONUtil.hasAny($0, enrolledKeys) }
        if !rowObjects.isEmpty && rows.isEmpty {
            return .failure("选课名单数据格式异常（未识别到课程字段），已保留原有数据，请稍后重试。")
        }
        var seen = Set<String>()
        var parsed: [ZfEnrolledCourse] = []
        for obj in rows {
            guard let name = JSONUtil.text(obj, ["kcmc", "KCMC"])?.trimmed, !name.isEmpty else { continue }
            let teacherRaw = JSONUtil.text(obj, ["jsxx", "jsxm", "JSXM"]) ?? ""
            let rawCategory = JSONUtil.text(obj, ["kcxzmc", "kclbmc", "kklxmc"]) ?? ""
            let category = rawCategory == "无" ? "" : rawCategory
            let rawLocation = JSONUtil.text(obj, ["jxdd", "cdmc"]) ?? ""
            var seenLoc = Set<String>()
            var locs: [String] = []
            for part in rawLocation.components(separatedBy: ";") {
                let t = part.trimmed
                if !t.isEmpty && seenLoc.insert(t).inserted { locs.append(t) }
            }
            let item = ZfEnrolledCourse(
                courseName: name,
                courseCode: JSONUtil.text(obj, ["kch", "KCH"]) ?? "",
                credit: JSONUtil.text(obj, ["xf", "XF"]) ?? "",
                category: category,
                teacher: parseTeacherFromJsxx(teacherRaw),
                college: JSONUtil.text(obj, ["kkxymc", "jgmc", "kkbmmc"]) ?? "",
                className: JSONUtil.text(obj, ["jxbmc", "JXBMC"]) ?? "",
                scheduleText: (JSONUtil.text(obj, ["sksj", "qsjsz"]) ?? "").replacingOccurrences(of: ";", with: " · "),
                locationText: locs.joined(separator: " / "),
                isRetake: { let v = JSONUtil.text(obj, ["cxbj"]) ?? ""; return v == "是" || v == "1" }()
            )
            if seen.insert(item.id).inserted { parsed.append(item) }
        }
        if !rows.isEmpty && parsed.isEmpty {
            return .failure("选课名单数据格式异常（课程名称为空），已保留原有数据，请稍后重试。")
        }
        return .data(parsed)
    }

    static func parseEvalPendingChecked(_ raw: String) -> RowsResult<Int> {
        let root: Any
        switch checkedRoot(raw, label: "评教任务") {
        case .failure(let m): return .failure(m)
        case .data(let r): root = r
        }
        let rowObjects = ZfResponseChecks.collectRowObjects(root)
        let rows = JSONUtil.pickRows(root) { JSONUtil.hasAny($0, evalKeys) }
        if !rowObjects.isEmpty && rows.isEmpty {
            return .failure("评教任务数据格式异常（未识别到评教字段），暂无法确认待评教数量，请稍后重试。")
        }
        let count = rows.filter { row in
            let st = JSONUtil.text(row, ["tjzt", "pjzt", "zt"]) ?? ""
            return !st.contains("已评") && !st.contains("已提交") && st != "1"
        }.count
        return .data(count)
    }

    static func parseAcademicWarningsChecked(_ raw: String) -> RowsResult<[String]> {
        let root: Any
        switch checkedRoot(raw, label: "学业预警") {
        case .failure(let m): return .failure(m)
        case .data(let r): root = r
        }
        let rowObjects = ZfResponseChecks.collectRowObjects(root)
        let rows = JSONUtil.pickRows(root) { JSONUtil.hasAny($0, warningKeys) }
        if !rowObjects.isEmpty && rows.isEmpty {
            return .failure("学业预警数据格式异常（未识别到预警字段），暂无法确认预警状态，请稍后重试。")
        }
        let parsed: [String] = rows.compactMap { row in
            let parts: [String] = [
                JSONUtil.text(row, ["yjlxmc", "yjmc"]),
                JSONUtil.text(row, ["yjyy", "yjnr", "bz"]),
                JSONUtil.text(row, ["xnmc", "xnm"]),
            ].compactMap { $0 }.filter { !$0.isEmpty }
            let s = parts.joined(separator: " · ")
            return s.isEmpty ? nil : s
        }
        if !rows.isEmpty && parsed.isEmpty {
            return .failure("学业预警数据格式异常（预警内容为空），暂无法确认预警状态，请稍后重试。")
        }
        return .data(parsed)
    }

    /// N105505 在“无预警”时真实返回空体或字面量 null，这是合法空集合。
    static func parseAcademicWarnings(_ raw: String) -> RowsResult<[String]> {
        let trimmed = raw.trimmed
        if trimmed.isEmpty || trimmed == "null" { return .data([]) }
        return parseAcademicWarningsChecked(trimmed)
    }
}

// MARK: - 空闲教室

struct RoomEntry: Codable, Hashable, Identifiable {
    var name: String
    var building: String
    var statusText: String
    var id: String = ""
    var campusCode: String = ""

    var key: String { "\(name)|\(building)" }
}

/// 空闲教室解析（对齐 Android 端 ZfRoomParser）。
enum ZfRoomParser {
    private static let roomNameKeys = ["CDMC", "cdmc", "JASMC", "jasmc", "JSMC", "jsmc", "JSH", "jsh", "JASH", "jash"]
    private static let negatedOrOccupied = ["非空闲", "不空闲", "无空闲", "未空闲", "非空教室", "不可用", "不空", "已占用", "被占用", "上课", "有课", "已借", "维修", "停用", "禁用"]
    private static let explicitlyFree = ["空闲", "未占用", "无人", "空教室", "可用"]

    static func parseChecked(_ raw: String) -> RowsResult<[RoomEntry]> {
        if raw.trimmed.isEmpty {
            return .failure("空闲教室接口返回空响应，可能登录已失效，请重新登录后重试。")
        }
        guard let root = JSONUtil.parse(raw) else {
            return .failure("空闲教室数据解析失败（响应不是 JSON，可能登录已失效或教务接口变更）。")
        }
        guard root is [String: Any] || root is [Any] else {
            return .failure("空闲教室数据格式异常，请稍后重试。")
        }
        let explicit = ZfResponseChecks.hasAnyArray(root) || ZfResponseChecks.totalIsZero(root)
        if !explicit {
            return .failure("空闲教室响应中未找到教室列表，可能登录已失效或接口变更，请重新登录后重试。")
        }
        let rowObjects = ZfResponseChecks.collectRowObjects(root)
        if let f = ZfResponseChecks.businessFailure(root, hasRows: !rowObjects.isEmpty) {
            return .failure(f)
        }
        let roomRows = rowObjects.filter { JSONUtil.hasAny($0, roomNameKeys) }
        if !rowObjects.isEmpty && roomRows.isEmpty {
            return .failure("空闲教室数据格式异常（未识别到教室字段），请稍后重试。")
        }
        var seen = Set<String>()
        var entries: [RoomEntry] = []
        for row in roomRows {
            if let e = rowToEntry(row), seen.insert(e.key).inserted { entries.append(e) }
        }
        if !roomRows.isEmpty && entries.isEmpty {
            return .failure("空闲教室数据格式异常（教室名称为空），请稍后重试。")
        }
        return .data(entries)
    }

    private static func rowToEntry(_ row: [String: Any]) -> RoomEntry? {
        guard let name = JSONUtil.text(row, roomNameKeys)?.trimmed, !name.isEmpty else { return nil }
        var buildingParts: [String] = []
        for v in [JSONUtil.text(row, ["XQMC", "xqmc"]), JSONUtil.text(row, ["JXLMC", "jxlmc", "LH", "lh", "JXL", "jxl", "JXLDM", "jxldm"])] {
            if let v = v?.trimmed, !v.isEmpty, !buildingParts.contains(v) { buildingParts.append(v) }
        }
        let explicitStatus = (JSONUtil.text(row, ["SYZT", "syzt", "SFQY", "sfqy", "ZT", "zt", "KX", "kx", "SYZTM", "syztm"]) ?? "").trimmed
        var parts: [String] = ["空闲"]
        if let v = JSONUtil.text(row, ["ZWS", "zws"])?.trimmed, !v.isEmpty, v != "0" { parts.append("\(v)座") }
        if let c = JSONUtil.text(row, ["CDLBMC", "cdlbmc"])?.trimmed, !c.isEmpty { parts.append(c) }
        let status = explicitStatus.isEmpty ? parts.joined(separator: " · ") : explicitStatus
        let building = buildingParts.joined(separator: " · ")
        let rawId = (JSONUtil.text(row, ["CD_ID", "cd_id", "CDID", "cdid"]) ?? "").trimmed
        return RoomEntry(
            name: name,
            building: building,
            statusText: status,
            id: rawId.isEmpty ? "\(name)|\(building)" : rawId,
            campusCode: (JSONUtil.text(row, ["XQH_ID", "xqh_id", "XQHID", "xqhid"]) ?? "").trimmed
        )
    }

    /// 状态文案归一：先排除“非空闲/不空闲/不可用/已占用”等明确不可用语义，再识别明确“空闲”。
    static func isFree(statusText: String) -> Bool? {
        let t = statusText.trimmed
        if t.isEmpty { return nil }
        if negatedOrOccupied.contains(where: { t.contains($0) }) { return false }
        if explicitlyFree.contains(where: { t.contains($0) }) { return true }
        return t.contains("占用") ? false : nil
    }
}
