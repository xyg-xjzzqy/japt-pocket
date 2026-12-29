import Foundation

/// 图书馆 OPAC（图创 interlib `https://lib.japt.com.cn:8090`）独立会话客户端，对齐 Android `data/library/LibClient.kt`。
final class LibraryClient {
    static let shared = LibraryClient()

    static let roamCategories: [(code: String, name: String)] = [
        ("I", "文学"), ("T", "工业技术"), ("K", "历史地理"), ("F", "经济"),
        ("H", "语言文字"), ("B", "哲学心理"), ("G", "文化教育"), ("J", "艺术"),
        ("C", "社会科学"), ("D", "政治法律"), ("O", "数理科学"), ("R", "医药卫生"),
    ]

    private final class RedirectBlocker: NSObject, URLSessionTaskDelegate {
        func urlSession(_ session: URLSession, task: URLSessionTask, willPerformHTTPRedirection response: HTTPURLResponse,
                        newRequest request: URLRequest, completionHandler: @escaping (URLRequest?) -> Void) {
            completionHandler(nil)
        }
    }

    private let blocker = RedirectBlocker()
    private let mutex = AsyncMutex()
    private var session: URLSession
    private var syncedCasVersion = -1
    private var authed = false
    private var cachedHotWords: [String] = []

    private init() {
        session = LibraryClient.makeSession(delegate: blocker)
    }

    private static func makeSession(delegate: RedirectBlocker) -> URLSession {
        let cfg = URLSessionConfiguration.ephemeral
        cfg.timeoutIntervalForRequest = 18
        cfg.timeoutIntervalForResource = 40
        cfg.requestCachePolicy = .reloadIgnoringLocalAndRemoteCacheData
        cfg.urlCache = nil
        cfg.httpShouldSetCookies = true
        cfg.httpCookieAcceptPolicy = .always
        cfg.waitsForConnectivity = false
        return URLSession(configuration: cfg, delegate: delegate, delegateQueue: nil)
    }

    func resetSession() {
        session.invalidateAndCancel()
        session = LibraryClient.makeSession(delegate: blocker)
        syncedCasVersion = -1
        authed = false
    }

    // MARK: - 免登录公共检索

    func search(keyword: String, field: LibSearchField = .any, page: Int = 1, onlyHolding: Bool = false, sortWay: String = "score") async throws -> LibSearchPage {
        let q = keyword.trimmed
        guard !q.isEmpty else { return LibSearchPage() }
        var comps = URLComponents(string: "\(SchoolConfig.libraryBase)/opac/search")!
        var items: [URLQueryItem] = [
            URLQueryItem(name: "q", value: q),
            URLQueryItem(name: "scWay", value: "dim"),
            URLQueryItem(name: "sortWay", value: sortWay),
            URLQueryItem(name: "sortOrder", value: sortWay == "title_sort" ? "asc" : "desc"),
            URLQueryItem(name: "rows", value: "20"),
            URLQueryItem(name: "page", value: String(max(1, page))),
            URLQueryItem(name: "isFacet", value: "false"),
        ]
        if !field.rawValue.isEmpty { items.append(URLQueryItem(name: "searchWay", value: field.rawValue)) }
        if onlyHolding { items.append(URLQueryItem(name: "hasholding", value: "1")) }
        comps.queryItems = items
        let (_, body, _) = try await getFollowingSameOrigin(url: comps.url!.absoluteString, ajax: false)
        return LibParser.parseSearchPage(body, page: page)
    }

    func hotSearch() async -> [String] {
        if !cachedHotWords.isEmpty { return cachedHotWords }
        guard let (_, body, _) = try? await getFollowingSameOrigin(url: "\(SchoolConfig.libraryBase)/opac/hotsearch", ajax: false) else {
            return ["Python", "高等数学", "三体", "心理学", "Java", "英语"]
        }
        let words = LibParser.parseHotSearch(body)
        if !words.isEmpty { cachedHotWords = words }
        return words.isEmpty ? ["Python", "高等数学", "三体", "心理学", "Java", "英语"] : words
    }

    func randomDiscovery(excludingCode: String? = nil) async throws -> (categoryName: String, code: String, books: [LibBook]) {
        let pool = Self.roamCategories.filter { $0.code != excludingCode }
        let pick = pool.randomElement() ?? Self.roamCategories[0]
        let sorts = ["loannum_sort", "pubdate_sort", "score"]
        let sort = sorts.randomElement() ?? "loannum_sort"
        let page = Int.random(in: 1...5)
        var res = try await search(keyword: pick.code, field: .clc, page: page, onlyHolding: true, sortWay: sort)
        if res.items.isEmpty && page > 1 {
            res = try await search(keyword: pick.code, field: .clc, page: 1, onlyHolding: true, sortWay: sort)
        }
        if res.items.isEmpty {
            res = try await search(keyword: "I", field: .clc, page: 1, onlyHolding: false, sortWay: "loannum_sort")
        }
        let unique = Array(res.items.shuffled().prefix(12))
        return (pick.name, pick.code, unique)
    }

    func fetchBookDetail(recno: String, fallbackTitle: String = "") async throws -> LibBookDetail {
        let detailUrl = "\(SchoolConfig.libraryBase)/opac/book/\(recno)"
        let holdingUrl = "\(SchoolConfig.libraryBase)/opac/api/holding/\(recno)?limitLibcodes=&isCluster=false"
        async let htmlTask = getFollowingSameOrigin(url: detailUrl, ajax: false)
        async let holdingTask = getFollowingSameOrigin(url: holdingUrl, ajax: true)
        let (_, html, _) = try await htmlTask
        var detail = LibParser.parseBookDetailHtml(html, recno: recno, fallbackTitle: fallbackTitle)
        if let (_, holdingRaw, _) = try? await holdingTask {
            detail.holdings = LibParser.parseHoldingsJson(Data(holdingRaw.utf8))
        }
        return detail
    }

    // MARK: - 需 CAS 认证的读者空间（在借图书 & 续借）

    func fetchCurrentLoans(casVersion: Int, ticketProvider: @escaping (String) async throws -> String) async throws -> [LibLoan] {
        var opacLoans: [LibLoan] = []
        var opacSucceeded = false
        do {
            try await ensureSession(casVersion: casVersion, force: false, ticketProvider: ticketProvider)
            let candidates = [
                "\(SchoolConfig.libraryBase)/opac/loan/currentLoanList",
                "\(SchoolConfig.libraryBase)/opac/loan/renewList",
                "\(SchoolConfig.libraryBase)/opac/reader/space?loanType=1&reservationType=1",
                "\(SchoolConfig.libraryBase)/opac/reader/space",
            ]
            for url in candidates {
                let (code, body, finalUrl) = try await getFollowingSameOrigin(url: url, ajax: false)
                if LibParser.isSessionExpired(finalUrl: finalUrl, html: body) {
                    try await ensureSession(casVersion: casVersion, force: true, ticketProvider: ticketProvider)
                    continue
                }
                guard (200..<300).contains(code) else { continue }
                let parsed = LibParser.parseLoansFromHtml(body)
                if !parsed.isEmpty {
                    opacLoans = parsed
                    opacSucceeded = true
                    break
                }
                let emptyHints = ["找不到符合的记录", "没有符合条件的记录", "没有任何记录", "无借阅记录", "暂无借阅"]
                if emptyHints.contains(where: { body.contains($0) }) {
                    opacSucceeded = true
                }
            }
        } catch let e as AppError where e.isReLogin {
            throw e
        } catch {
            opacSucceeded = false
        }

        if !opacLoans.isEmpty {
            return opacLoans.sorted { ($0.daysLeft() ?? 9999) < ($1.daysLeft() ?? 9999) }
        }

        // 兜底：智慧门户借阅接口
        for path in ["api/uppcard/library/currentBorrow", "api/uppexcard/bookBorrow/getBookBorrow/"] {
            let params: [(String, String)] = path.contains("currentBorrow") ? [("pageNum", "1"), ("pageSize", "50")] : []
            if let env = try? await PortalClient.shared.get(path, params: params), env.success {
                let fallback = LibParser.parseLoansFromPortalJson(env.data)
                if !fallback.isEmpty {
                    return fallback.sorted { ($0.daysLeft() ?? 9999) < ($1.daysLeft() ?? 9999) }
                }
                opacSucceeded = true
            }
        }
        if opacSucceeded { return [] }
        throw AppError.network("读取在借图书失败，请稍后下拉重试")
    }

    /// 单发续借（非幂等写操作，绝不自动重放）。
    func renew(loan: LibLoan, casVersion: Int, ticketProvider: @escaping (String) async throws -> String) async throws -> LibRenewStatus {
        try await ensureSession(casVersion: casVersion, force: false, ticketProvider: ticketProvider)
        if !loan.renewUrl.isEmpty, loan.renewUrl.lowercased().hasPrefix(SchoolConfig.libraryBase.lowercased()) {
            let (code, body, _) = try await getFollowingSameOrigin(url: loan.renewUrl, ajax: false)
            return LibParser.parseRenewResult(statusCode: code, body: body)
        }
        let barcode = loan.renewArg.isEmpty ? loan.barcode : loan.renewArg
        guard !barcode.isEmpty else { return .failed("缺少图书条码，无法续借") }
        let url = URL(string: "\(SchoolConfig.libraryBase)/opac/loan/renew")!
        var req = URLRequest(url: url)
        req.httpMethod = "POST"
        req.httpBody = HTTP.formBody([("barcode", barcode)])
        req.setValue("application/x-www-form-urlencoded; charset=UTF-8", forHTTPHeaderField: "Content-Type")
        for (k, v) in headers(ajax: true) { req.setValue(v, forHTTPHeaderField: k) }
        let (data, resp) = try await session.data(for: req)
        let code = (resp as? HTTPURLResponse)?.statusCode ?? 0
        return LibParser.parseRenewResult(statusCode: code, body: HTTP.text(data))
    }

    // MARK: - CAS SSO 握手与单跳请求

    private func ensureSession(casVersion: Int, force: Bool, ticketProvider: @escaping (String) async throws -> String) async throws {
        if authed && !force && syncedCasVersion == casVersion { return }
        await mutex.acquire()
        defer { mutex.release() }
        if authed && !force && syncedCasVersion == casVersion { return }
        if force || syncedCasVersion != casVersion { resetSession() }

        let probeUrl = SchoolConfig.librarySSOURL
        var req = URLRequest(url: URL(string: probeUrl)!)
        req.httpMethod = "GET"
        for (k, v) in headers(ajax: false) { req.setValue(v, forHTTPHeaderField: k) }
        let (_, resp) = try await session.data(for: req)
        guard let http = resp as? HTTPURLResponse else { throw AppError.network("图书馆服务返回异常") }
        let loc = http.value(forHTTPHeaderField: "Location")
        if (200..<300).contains(http.statusCode) {
            authed = true
            syncedCasVersion = casVersion
            return
        }
        if let loc, PortalWire.looksLikeCasLogin(loc) {
            let service = PortalWire.casServiceFrom(loc) ?? probeUrl
            guard service.lowercased().hasPrefix(SchoolConfig.libraryBase.lowercased()) else {
                throw AppError.business("图书馆 SSO 跳转域名异常")
            }
            let st = try await ticketProvider(service)
            let (_, body, finalUrl) = try await getFollowingSameOrigin(url: PortalWire.appendCasTicket(service, st), ajax: false)
            if LibParser.isSessionExpired(finalUrl: finalUrl, html: body) {
                throw AppError.reLogin("图书馆未接受统一认证票据，请重新登录")
            }
            authed = true
            syncedCasVersion = casVersion
            return
        }
        authed = true
        syncedCasVersion = casVersion
    }

    private func getFollowingSameOrigin(url: String, ajax: Bool) async throws -> (Int, String, String) {
        var current = url
        for _ in 0..<5 {
            guard let u = URL(string: current) else { throw AppError.parse("图书馆请求地址无效") }
            var req = URLRequest(url: u)
            req.httpMethod = "GET"
            for (k, v) in headers(ajax: ajax) { req.setValue(v, forHTTPHeaderField: k) }
            let (data, resp) = try await session.data(for: req)
            guard let http = resp as? HTTPURLResponse else { throw AppError.network("图书馆服务返回异常") }
            if [301, 302, 303, 307, 308].contains(http.statusCode),
               let loc = http.value(forHTTPHeaderField: "Location"), !loc.isEmpty,
               let next = URL(string: loc, relativeTo: u)?.absoluteURL {
                if !next.absoluteString.lowercased().hasPrefix(SchoolConfig.libraryBase.lowercased()) {
                    return (http.statusCode, HTTP.text(data), next.absoluteString)
                }
                current = next.absoluteString
                continue
            }
            return (http.statusCode, HTTP.text(data), http.url?.absoluteString ?? current)
        }
        return (302, "", current)
    }

    private func headers(ajax: Bool) -> [String: String] {
        var h: [String: String] = [
            "User-Agent": SchoolConfig.mobileUserAgent,
            "Accept": ajax ? "application/json, text/javascript, application/xml, text/xml, */*; q=0.01"
                           : "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8",
            "Accept-Language": "zh-CN,zh;q=0.9,en;q=0.8",
            "Referer": SchoolConfig.libraryURL,
        ]
        if ajax { h["X-Requested-With"] = "XMLHttpRequest" }
        return h
    }
}
