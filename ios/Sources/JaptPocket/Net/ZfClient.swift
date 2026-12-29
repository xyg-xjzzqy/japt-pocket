import Foundation

struct KbFetchResult {
    var entries: [KbEntry]
    var profile: ZfStudentProfile?
}

/// 正方教务客户端（新教务 jwglxt，纯原生 HTTP，Cookie 由系统 HTTPCookieStorage 维护）。
/// 会话建立：CAS TGT → 教务专用 ST → GET /sso/lyiotlogin?ticket=ST-... → 教务会话 Cookie。
struct ZfClient {
    private let ua = SchoolConfig.mobileUserAgent
    private let origin = "https://jwxt.japt.com.cn"

    // MARK: 会话

    /// 使用统一认证签发的教务 ST 免密建立正方会话（自动跟随 302 链，Cookie 自动落盘）。
    func loginWithServiceTicket(_ ticket: String) async throws {
        let t = ticket.trimmed
        guard t.uppercased().hasPrefix("ST-") else {
            throw AppError.business("统一认证未返回有效的教务票据，请重新登录统一认证后再试。")
        }
        guard var comps = URLComponents(string: SchoolConfig.zfSSOURL) else { throw AppError.parse("教务地址无效") }
        comps.queryItems = [URLQueryItem(name: "ticket", value: t)]
        guard let url = comps.url else { throw AppError.parse("教务地址无效") }
        let req = HTTP.request(url, headers: [
            "User-Agent": ua,
            "Accept": "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8",
        ])
        let (code, data, finalURL) = try await HTTP.send(req)
        let html = HTTP.text(data)
        let finalUrl = finalURL?.absoluteString ?? url.absoluteString
        if (200..<300).contains(code) && ZfAuthParser.isAuthenticatedLanding(finalUrl: finalUrl, html: html) {
            return
        }
        // 登录落点异常时，清掉本次可能写入的半截教务 Cookie，避免污染后续请求
        HTTP.clearCookies(domain: "jwxt.japt.com.cn")
        throw AppError.reLogin("教务系统未接受统一认证票据（HTTP \(code)），请重新登录统一认证后再试。")
    }

    /// 轻量探活：访问首页，若最终落到登录页则视为会话失效。
    func probeSession() async -> Bool {
        guard let url = URL(string: SchoolConfig.zfHomeURL) else { return false }
        let req = HTTP.request(url, headers: ["User-Agent": ua, "Referer": SchoolConfig.zfHomeURL])
        guard let (code, data, finalURL) = try? await HTTP.send(req), (200..<300).contains(code) else { return false }
        let finalUrl = finalURL?.absoluteString ?? url.absoluteString
        if finalUrl.localizedCaseInsensitiveContains(SchoolConfig.zfLocalLoginMark) { return false }
        let html = HTTP.text(data)
        return !html.contains("name=\"yhm\"") && !html.contains("name='yhm'")
    }

    // MARK: 学业数据

    /// 从课表入口页解析学校当前默认选中的学年/学期（如 2026 / 3）。
    func fetchActiveTerm() async throws -> (xnm: String, xqm: String)? {
        guard let html = try await authorizedPage(SchoolConfig.zfScheduleURL) else { return nil }
        return ZfAcademicParser.parseSelectedTermFromHtml(html)
    }

    /// 官方校历（Y210501）：真实开学日期、结课日期、总周数与上课日清单。
    func fetchCalendar(xnm: String = "", xqm: String = "") async throws -> ZfCalendarInfo? {
        guard let html = try await authorizedPage(SchoolConfig.zfCalendarURL) else { return nil }
        return ZfAcademicParser.parseCalendarHtml(html, xnm: xnm, xqm: xqm)
    }

    /// 本学期课表（N2151）+ 课表响应内嵌的学生摘要（xsxx）。
    func fetchKb(xnm: String, xqm: String) async throws -> KbFetchResult {
        let fields: [(String, String)] = [
            ("xnm", xnm),
            ("xqm", xqm),
            ("gnmkdm", SchoolConfig.zfKBGnmkdm),
        ]
        let (code, raw) = try await postForm(
            endpoint: SchoolConfig.zfKBPath,
            gnmkdm: SchoolConfig.zfKBGnmkdm,
            referer: SchoolConfig.zfScheduleURL,
            fields: fields
        )
        let body = try checkEnvelope(code: code, body: raw, label: "课表")
        switch ZfScheduleParser.parseChecked(body) {
        case .data(let entries):
            return KbFetchResult(entries: entries, profile: ZfAcademicParser.parseStudentProfileFromKbJson(body))
        case .failure(let message):
            throw AppError.parse(message)
        }
    }

    /// 成绩明细（N305005）。xnm/xqm 传空串表示全部学期。
    func fetchGrades(xnm: String, xqm: String) async throws -> [Grade] {
        let showCount = (xnm.isEmpty && xqm.isEmpty) ? "500" : "100"
        let fields: [(String, String)] = [
            ("xnm", xnm),
            ("xqm", xqm),
            ("_search", "false"),
            ("nd", Self.nowMillis()),
            ("queryModel.showCount", showCount),
            ("queryModel.currentPage", "1"),
            ("queryModel.sortName", ""),
            ("queryModel.sortOrder", "asc"),
            ("time", "0"),
            ("gnmkdm", SchoolConfig.zfGradeGnmkdm),
        ]
        var lastMessage: String? = nil
        for endpoint in [SchoolConfig.zfGradePath, "/cjcx/cjcx_cxXsgrcj.html"] {
            do {
                let (code, raw) = try await postForm(
                    endpoint: endpoint,
                    gnmkdm: SchoolConfig.zfGradeGnmkdm,
                    referer: SchoolConfig.zfGradeURL,
                    fields: fields,
                    extraQuery: "doType=query"
                )
                let body = try checkEnvelope(code: code, body: raw, label: "成绩")
                switch ZfGradeParser.parseChecked(body) {
                case .data(let grades): return grades
                case .failure(let message):
                    lastMessage = message
                    continue
                }
            } catch let e as AppError {
                switch e {
                case .parse(let m): lastMessage = m; continue
                case .business(let m):
                    if ZfResponseChecks.isPermissionDeniedMessage(m) { throw e }
                    lastMessage = m; continue
                default: throw e
                }
            }
        }
        throw AppError.parse(lastMessage ?? "成绩接口未返回有效数据")
    }

    // MARK: 学业扩展（选课名单 / 评教 / 学业预警）

    /// 本学期已选课程与学分（N255010）。
    func fetchEnrolledCourses(xnm: String, xqm: String) async throws -> [ZfEnrolledCourse] {
        let fields: [(String, String)] = [
            ("xnm", xnm), ("xqm", xqm), ("_search", "false"), ("nd", Self.nowMillis()),
            ("queryModel.showCount", "100"), ("queryModel.currentPage", "1"),
            ("queryModel.sortName", ""), ("queryModel.sortOrder", "asc"), ("time", "0"),
            ("gnmkdm", SchoolConfig.zfEnrolledGnmkdm),
        ]
        let (code, raw) = try await postForm(
            endpoint: SchoolConfig.zfEnrolledPath,
            gnmkdm: SchoolConfig.zfEnrolledGnmkdm,
            referer: SchoolConfig.zfEnrolledURL,
            fields: fields,
            extraQuery: "doType=query"
        )
        let body = try checkEnvelope(code: code, body: raw, label: "选课名单")
        switch ZfAcademicExtraParser.parseEnrolledCoursesChecked(body) {
        case .data(let v): return v
        case .failure(let m): throw AppError.parse(m)
        }
    }

    /// 学生评教待评任务数（N401605）。
    func fetchEvalPendingCount() async throws -> Int {
        let fields: [(String, String)] = [
            ("_search", "false"), ("nd", Self.nowMillis()),
            ("queryModel.showCount", "50"), ("queryModel.currentPage", "1"),
            ("gnmkdm", SchoolConfig.zfEvalGnmkdm),
        ]
        let (code, raw) = try await postForm(
            endpoint: SchoolConfig.zfEvalPath,
            gnmkdm: SchoolConfig.zfEvalGnmkdm,
            referer: SchoolConfig.zfEvalURL,
            fields: fields,
            extraQuery: "doType=query"
        )
        let body = try checkEnvelope(code: code, body: raw, label: "评教任务")
        switch ZfAcademicExtraParser.parseEvalPendingChecked(body) {
        case .data(let v): return v
        case .failure(let m): throw AppError.parse(m)
        }
    }

    /// 学业预警（N105505）。无预警时接口真实返回空体或 null，视为合法空集合。
    func fetchAcademicWarnings() async throws -> [String] {
        let fields: [(String, String)] = [
            ("xnm", ""), ("xqm", ""), ("_search", "false"), ("nd", Self.nowMillis()),
            ("queryModel.showCount", "50"), ("queryModel.currentPage", "1"),
            ("gnmkdm", SchoolConfig.zfWarningGnmkdm),
        ]
        let (code, raw) = try await postForm(
            endpoint: SchoolConfig.zfWarningPath,
            gnmkdm: SchoolConfig.zfWarningGnmkdm,
            referer: SchoolConfig.zfWarningURL,
            fields: fields,
            extraQuery: "doType=query"
        )
        let body = try checkEnvelope(code: code, body: raw, label: "学业预警")
        switch ZfAcademicExtraParser.parseAcademicWarnings(body) {
        case .data(let v): return v
        case .failure(let m): throw AppError.parse(m)
        }
    }

    // MARK: 空闲教室（N2155，新版周次/节次位掩码查询）

    func fetchFreeRooms(xnm: String, xqm: String, zc: Int, xqj: Int, jcdm: [Int]) async throws -> [RoomEntry] {
        let week = min(max(zc, 1), 30)
        let zcdMask: UInt64 = 1 << UInt64(week - 1)
        var jcdMask: UInt64 = 0
        for s in Set(jcdm.filter { (1...20).contains($0) }) { jcdMask |= (1 << UInt64(s - 1)) }
        if jcdMask == 0 { jcdMask = 1 }
        let fields: [(String, String)] = [
            ("fwzt", "cx"), ("xqh_id", ""), ("xnm", xnm), ("xqm", xqm),
            ("cdlb_id", ""), ("cdejlb_id", ""), ("qszws", ""), ("jszws", ""), ("cdmc", ""), ("lh", ""),
            ("jyfs", "0"), ("cdjylx", ""), ("sfbhkc", ""),
            ("zcd", String(zcdMask)), ("xqj", String(xqj)), ("jcd", String(jcdMask)),
            ("_search", "false"), ("nd", Self.nowMillis()),
            ("queryModel.showCount", "300"), ("queryModel.currentPage", "1"),
            ("queryModel.sortName", "cdbh"), ("queryModel.sortOrder", "asc"),
            ("time", "0"), ("gnmkdm", SchoolConfig.zfFreeRoomGnmkdm),
        ]
        let (code, raw) = try await postForm(
            endpoint: SchoolConfig.zfFreeRoomPath,
            gnmkdm: SchoolConfig.zfFreeRoomGnmkdm,
            referer: SchoolConfig.zfFreeRoomURL,
            fields: fields,
            extraQuery: "doType=query"
        )
        let body = try checkEnvelope(code: code, body: raw, label: "空闲教室")
        switch ZfRoomParser.parseChecked(body) {
        case .data(let v): return v
        case .failure(let m): throw AppError.parse(m)
        }
    }

    // MARK: 请求底层

    /// 检查正方接口信封：HTTP 状态、会话失效、权限码。
    private func checkEnvelope(code: Int, body: String, label: String) throws -> String {
        if code == 910 {
            throw AppError.server(910, "学校教务系统未对学生端开放该功能权限")
        }
        if Self.isSessionReject(code: code, body: body) {
            throw AppError.reLogin("教务会话已失效（HTTP \(code)），请重新登录教务系统")
        }
        if !(200..<300).contains(code) {
            throw AppError.server(code, "无法连接正方教务系统（HTTP \(code)），请稍后重试")
        }
        return body
    }

    static func isSessionReject(code: Int, body: String) -> Bool {
        if code == 901 || code == 401 || code == 403 { return true }
        let t = String(body.drop(while: { $0.isWhitespace }))
        if t.isEmpty { return !(200..<300).contains(code) }
        if body.localizedCaseInsensitiveContains("lyuapServer/login") { return true }
        if t.hasPrefix("<") {
            let lower = String(t.prefix(1500)).lowercased()
            for token in ["login_slogin", "lyuapserver", "用户登录", "会话超时", "登录超时", "请重新登录", "<form"] {
                if lower.contains(token) { return true }
            }
            return false
        }
        if t.hasPrefix("{") && t.count <= 600, let parsed = JSONUtil.parse(t), !ZfResponseChecks.hasRecognizedDomainRow(parsed) {
            let lower = t.lowercased()
            for token in ["会话超时", "登录超时", "会话已失效", "请重新登录", "login_slogin", "未登录"] {
                if lower.contains(token) { return true }
            }
        }
        return false
    }

    /// 通过 GET 访问已授权页面；落到登录页/会话失效返回 nil。
    private func authorizedPage(_ urlString: String) async throws -> String? {
        guard let url = URL(string: urlString) else { return nil }
        let req = HTTP.request(url, headers: ["User-Agent": ua, "Referer": SchoolConfig.zfHomeURL])
        let (code, data, finalURL) = try await HTTP.send(req)
        let finalUrl = finalURL?.absoluteString ?? urlString
        if code == 901 || code == 401 || code == 403 { return nil }
        if finalUrl.localizedCaseInsensitiveContains(SchoolConfig.zfLocalLoginMark) { return nil }
        if finalUrl.localizedCaseInsensitiveContains("lyuapserver") { return nil }
        if !(200..<300).contains(code) {
            throw AppError.server(code, "无法连接正方教务系统（HTTP \(code)），请稍后重试")
        }
        let html = HTTP.text(data)
        if html.count < 200 { return nil }
        return html
    }

    private func postForm(
        endpoint: String,
        gnmkdm: String,
        referer: String,
        fields: [(String, String)],
        extraQuery: String = ""
    ) async throws -> (Int, String) {
        var urlString = SchoolConfig.zfBase + endpoint + "?"
        if !extraQuery.isEmpty { urlString += extraQuery + "&" }
        urlString += "gnmkdm=" + gnmkdm
        guard let url = URL(string: urlString) else { throw AppError.parse("教务接口地址无效") }
        let req = HTTP.request(url, method: "POST", headers: [
            "User-Agent": ua,
            "Referer": referer,
            "Origin": origin,
            "X-Requested-With": "XMLHttpRequest",
            "Accept": "application/json, text/javascript, */*; q=0.01",
            "Content-Type": "application/x-www-form-urlencoded; charset=UTF-8",
        ], body: HTTP.formBody(fields))
        let (code, data, _) = try await HTTP.send(req)
        return (code, HTTP.text(data))
    }

    private static func nowMillis() -> String {
        String(Int64(Date().timeIntervalSince1970 * 1000))
    }
}
