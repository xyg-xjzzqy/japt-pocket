import Foundation

// MARK: - 官网通知公告（博达 VSB CMS `https://www.japt.com.cn`，免登录，对齐 Android data/notice）

struct NoticeChannel: Identifiable, Hashable {
    let id: String
    let name: String
    let path: String

    static let all: [NoticeChannel] = [
        NoticeChannel(id: "school_tzgg", name: "全校通知", path: "/tzgg.htm"),
        NoticeChannel(id: "jwc_tzgg", name: "教务公告", path: "/jwc/tzgg.htm"),
        NoticeChannel(id: "xgc_tzgg", name: "学工公告", path: "/xgc/tzgg.htm"),
        NoticeChannel(id: "xgc_jdzx", name: "奖贷助学", path: "/xgc/jdzx.htm"),
        NoticeChannel(id: "jyxxw_zpxx", name: "招聘实习", path: "/jyxxw/zpxx.htm"),
        NoticeChannel(id: "jwc_bslc", name: "教务办事", path: "/jwc/jxyx/bslc.htm"),
        NoticeChannel(id: "school_jzyw", name: "吉职要闻", path: "/jzyw.htm"),
        NoticeChannel(id: "jwc_jwdt", name: "教务动态", path: "/jwc/jwdt.htm"),
        NoticeChannel(id: "xgc_xljk", name: "心理健康", path: "/xgc/xljk.htm"),
        NoticeChannel(id: "xgc_xgdt", name: "学工动态", path: "/xgc/xgdt.htm"),
    ]
}

struct NoticeItem: Codable, Hashable, Identifiable {
    var id: String
    var title: String
    var url: String
    var dateKey: String = "" // yyyy-MM-dd
    var channelName: String = ""
    var intro: String = ""
    var pinned: Bool = false
}

enum NoticeBlock: Hashable, Identifiable {
    case paragraph(id: String, text: String)
    case image(id: String, url: String)
    case link(id: String, title: String, url: String)

    var id: String {
        switch self {
        case .paragraph(let id, _), .image(let id, _), .link(let id, _, _): return id
        }
    }
}

struct NoticeDetail: Hashable {
    var title: String
    var date: String
    var url: String
    var blocks: [NoticeBlock]
}

// MARK: - 纯逻辑解析器（Linux DevTests 可直接测试）

enum NoticeParser {

    static func parseList(_ html: String, channel: NoticeChannel, baseUrl: String = SchoolConfig.noticeSite) -> (items: [NoticeItem], nextPageUrl: String?) {
        var items: [NoticeItem] = []
        var seen = Set<String>()
        let liPattern = "<li[^>]*>(.*?)</li>"
        let blocks = LibParser.allMatches(html, liPattern, group: 1)
        let candidateSources = blocks.isEmpty ? [html] : blocks

        for chunk in candidateSources {
            guard let href = LibParser.firstMatch(chunk, "<a[^>]*href=[\"']([^\"']*info/\\d+/\\d+\\.htm[^\"']*)[\"']") else { continue }
            guard let idPart = LibParser.firstMatch(href, "info/(\\d+/\\d+)\\.htm") else { continue }
            guard seen.insert(idPart).inserted else { continue }
            let rawTitle = LibParser.firstMatch(chunk, "<a[^>]*title=[\"']([^\"']+)[\"']")
                ?? LibParser.firstMatch(chunk, "<h3[^>]*>(.*?)</h3>")
                ?? LibParser.firstMatch(chunk, "<a[^>]*href=[\"'][^\"']*info/\\d+/\\d+\\.htm[^\"']*[\"'][^>]*>(.*?)</a>")
                ?? ""
            let title = LibParser.cleanText(rawTitle)
                .replacingOccurrences(of: "^20\\d{2}[-./]\\d{1,2}[-./]\\d{1,2}\\s*", with: "", options: .regularExpression)
                .trimmed
            guard !title.isEmpty else { continue }

            let dateKey = extractDate(chunk)
            let resolved = URL(string: href, relativeTo: URL(string: baseUrl + channel.path))?.absoluteURL.absoluteString
                ?? "\(baseUrl)/info/\(idPart).htm"
            items.append(NoticeItem(id: idPart, title: title, url: resolved, dateKey: dateKey, channelName: channel.name))
        }

        // 若某条公告后面出现了严格更新的日期，则说明该条为置顶公告
        var maxAfter = ""
        for i in stride(from: items.count - 1, through: 0, by: -1) {
            let dk = items[i].dateKey
            if !dk.isEmpty && !maxAfter.isEmpty && maxAfter > dk {
                items[i].pinned = true
            }
            if dk > maxAfter { maxAfter = dk }
        }

        let nextHref = LibParser.firstMatch(html, "<a[^>]*href=[\"']([^\"']+)[\"'][^>]*>\\s*(?:下页|下一页)\\s*</a>")
        let nextUrl = nextHref.flatMap { URL(string: $0, relativeTo: URL(string: baseUrl + channel.path))?.absoluteURL.absoluteString }
        return (items, nextUrl)
    }

    static func parseDetail(_ html: String, url: String, fallbackTitle: String = "", fallbackDate: String = "") -> NoticeDetail {
        let scope = LibParser.firstMatch(html, "(<form[^>]*name=[\"']_newscontent_fromname[\"'][^>]*>.*?</form>)") ?? html
        let body = LibParser.firstMatch(scope, "(<div[^>]*id=[\"']vsb_content[^\"']*[\"'][^>]*>.*?</div>\\s*(?:</div>)?)", group: 1)
            ?? LibParser.firstMatch(scope, "(<div[^>]*class=[\"'][^\"']*v_news_content[^\"']*[\"'][^>]*>.*?</div>)", group: 1)
            ?? scope

        let title = LibParser.cleanText(
            LibParser.firstMatch(scope, "<h[123][^>]*>(.*?)</h[123]>")
                ?? LibParser.firstMatch(html, "<title[^>]*>(.*?)</title>")
                ?? fallbackTitle
        )
        let date = fallbackDate.isEmpty ? extractDate(scope) : fallbackDate
        let baseURL = URL(string: url) ?? URL(string: SchoolConfig.noticeSite)!

        var blocks: [NoticeBlock] = []
        var idx = 0

        // 提取正文图片
        for imgTag in LibParser.allMatches(body, "(<img[^>]+>)", group: 1) {
            let src = LibParser.firstMatch(imgTag, "(?:orisrc|data-src|src)=[\"']([^\"']+)[\"']") ?? ""
            guard !src.isEmpty, !src.lowercased().hasPrefix("data:"),
                  !src.contains("spacer.gif"), !src.contains("/images/icon"), !src.contains("cont-tit-") else { continue }
            if let resolved = URL(string: src, relativeTo: baseURL)?.absoluteURL.absoluteString {
                blocks.append(.image(id: "img-\(idx)", url: resolved))
                idx += 1
            }
        }

        // 提取段落正文
        let paras = LibParser.allMatches(body, "<(?:p|div|li|tr)[^>]*>(.*?)</(?:p|div|li|tr)>", group: 1)
            .map { LibParser.cleanText($0) }
            .filter { $0.count >= 2 }
        var seenP = Set<String>()
        if !paras.isEmpty {
            for p in paras where seenP.insert(p).inserted {
                blocks.append(.paragraph(id: "p-\(idx)", text: p))
                idx += 1
            }
        } else {
            let fallbackText = LibParser.cleanText(body)
            if !fallbackText.isEmpty {
                blocks.append(.paragraph(id: "p-\(idx)", text: fallbackText))
                idx += 1
            }
        }

        // 提取附件 / PDF 链接
        var seenLinks = Set<String>()
        let linkRegex = try? NSRegularExpression(pattern: "<a[^>]*href=[\"']([^\"']+)[\"'][^>]*>(.*?)</a>", options: [.caseInsensitive, .dotMatchesLineSeparators])
        if let linkRegex {
            let ns = scope as NSString
            for m in linkRegex.matches(in: scope, range: NSRange(location: 0, length: ns.length)) {
                let href = ns.substring(with: m.range(at: 1)).trimmed
                let label = LibParser.cleanText(ns.substring(with: m.range(at: 2)))
                let low = href.lowercased()
                let isAttach = low.contains("download.jsp") || low.contains("downloadattachurl")
                    || [".pdf", ".doc", ".docx", ".xls", ".xlsx", ".ppt", ".pptx", ".zip", ".rar", ".7z"].contains { low.contains($0) }
                guard isAttach, let resolved = URL(string: href, relativeTo: baseURL)?.absoluteURL.absoluteString else { continue }
                if seenLinks.insert(resolved).inserted {
                    blocks.append(.link(id: "lnk-\(idx)", title: label.isEmpty ? "下载附件" : label, url: resolved))
                    idx += 1
                }
            }
        }
        // 内嵌 PDF 预览
        for pdfPath in LibParser.allMatches(scope, "showVsbpdfIframe\\([\"']([^\"']+)[\"']", group: 1) {
            if let resolved = URL(string: pdfPath, relativeTo: baseURL)?.absoluteURL.absoluteString,
               seenLinks.insert(resolved).inserted {
                blocks.append(.link(id: "pdf-\(idx)", title: "查看正文 PDF 文档", url: resolved))
                idx += 1
            }
        }

        return NoticeDetail(title: title.isEmpty ? fallbackTitle : title, date: date, url: url, blocks: blocks)
    }

    static func parseSearchResponse(_ data: Data) -> (items: [NoticeItem], total: Int) {
        guard let root = JSONUtil.parse(data) as? [String: Any],
              let d = root["data"] as? [String: Any],
              let page = d["page"] as? [String: Any],
              let records = page["records"] as? [[String: Any]] else {
            return ([], 0)
        }
        let total = JSONUtil.stringValue(page["total"]).flatMap(Int.init) ?? records.count
        var out: [NoticeItem] = []
        for r in records {
            let rawTitle = JSONUtil.stringValue(r["title"]) ?? ""
            let title = LibParser.cleanText(rawTitle)
            let url = JSONUtil.stringValue(r["url"]) ?? ""
            guard !title.isEmpty, !url.isEmpty else { continue }
            let resolved = URL(string: url, relativeTo: URL(string: SchoolConfig.noticeSite)!)?.absoluteURL.absoluteString ?? url
            let id = JSONUtil.stringValue(r["id"]) ?? resolved
            let date = String((JSONUtil.stringValue(r["createDate"]) ?? "").prefix(10))
            let intro = LibParser.cleanText(JSONUtil.stringValue(r["intro"]) ?? "")
            let col = JSONUtil.stringValue(r["columnName"]) ?? JSONUtil.stringValue(r["source"]) ?? "官网"
            let top = JSONUtil.stringValue(r["top"]).flatMap(Int.init) ?? 0
            out.append(NoticeItem(id: id, title: title, url: resolved, dateKey: date, channelName: col, intro: intro, pinned: top > 0))
        }
        return (out, total)
    }

    private static func extractDate(_ text: String) -> String {
        if let ymd = LibParser.firstMatch(text, "(20\\d{2})[-./年](\\d{1,2})[-./月](\\d{1,2})", group: 0) {
            let nums = LibParser.allMatches(ymd, "(\\d+)")
            if nums.count >= 3, let y = Int(nums[0]), let m = Int(nums[1]), let d = Int(nums[2]) {
                return String(format: "%04d-%02d-%02d", y, m, d)
            }
        }
        if let ym = LibParser.firstMatch(text, "<b>(\\d{1,2})</b>\\s*<span[^>]*>(20\\d{2})[-.](\\d{1,2})", group: 0) {
            let nums = LibParser.allMatches(ym, "(\\d+)")
            if nums.count >= 3, let d = Int(nums[0]), let y = Int(nums[1]), let m = Int(nums[2]) {
                return String(format: "%04d-%02d-%02d", y, m, d)
            }
        }
        return ""
    }
}

// MARK: - 网络客户端

final class NoticeClient {
    static let shared = NoticeClient()

    private let session: URLSession = {
        let cfg = URLSessionConfiguration.ephemeral
        cfg.timeoutIntervalForRequest = 16
        cfg.timeoutIntervalForResource = 35
        cfg.httpMaximumConnectionsPerHost = 4
        return URLSession(configuration: cfg)
    }()

    private init() {}

    func fetchChannel(_ channel: NoticeChannel, pageUrl: String? = nil) async throws -> (items: [NoticeItem], nextPageUrl: String?) {
        let target = pageUrl ?? (SchoolConfig.noticeSite + channel.path)
        guard let url = URL(string: target) else { throw AppError.parse("公告链接无效") }
        var req = URLRequest(url: url)
        req.setValue(SchoolConfig.mobileUserAgent, forHTTPHeaderField: "User-Agent")
        req.setValue("close", forHTTPHeaderField: "Connection")
        let (data, resp) = try await session.data(for: req)
        let code = (resp as? HTTPURLResponse)?.statusCode ?? 0
        guard (200..<300).contains(code) else { throw AppError.network("官网通知请求失败（HTTP \(code)）") }
        return NoticeParser.parseList(HTTP.text(data), channel: channel)
    }

    func fetchDetail(_ item: NoticeItem) async throws -> NoticeDetail {
        guard let url = URL(string: item.url) else { throw AppError.parse("公告链接无效") }
        var req = URLRequest(url: url)
        req.setValue(SchoolConfig.mobileUserAgent, forHTTPHeaderField: "User-Agent")
        req.setValue(SchoolConfig.noticeSite, forHTTPHeaderField: "Referer")
        let (data, resp) = try await session.data(for: req)
        let code = (resp as? HTTPURLResponse)?.statusCode ?? 0
        guard (200..<300).contains(code) else { throw AppError.network("公告详情加载失败（HTTP \(code)）") }
        return NoticeParser.parseDetail(HTTP.text(data), url: item.url, fallbackTitle: item.title, fallbackDate: item.dateKey)
    }

    func search(keyword: String, pageIndex: Int = 0) async throws -> (items: [NoticeItem], total: Int) {
        let url = URL(string: "\(SchoolConfig.noticeSite)/aop_component/webber/search/search/search/queryPage")!
        let payload: [String: Any] = [
            "aliasName": "article_data,open_data",
            "keyWord": keyword.trimmed,
            "showId": "3aa72a5699760607f14f50b399d94478",
            "orderType": "date",
            "searchType": "text",
            "searchScope": "1",
            "searchOperator": 1,
            "searchDateType": "",
            "auditing": ["1", "5"],
            "owner": "2041085161",
            "token": "tourist",
            "urlPrefix": "/aop_component/",
            "filterTerm": ["wbsourceid": ["0", "6"]],
            "page": ["current": pageIndex, "size": 15],
            "lang": "i18n_zh_CN",
        ]
        var req = URLRequest(url: url)
        req.httpMethod = "POST"
        req.httpBody = try JSONSerialization.data(withJSONObject: payload)
        req.setValue("application/json; charset=utf-8", forHTTPHeaderField: "Content-Type")
        req.setValue("tourist", forHTTPHeaderField: "Authorization")
        req.setValue("2041085161", forHTTPHeaderField: "owner")
        req.setValue("app-search", forHTTPHeaderField: "appId")
        req.setValue("\(SchoolConfig.noticeSite)/aop_views/search/modules/resultpc/soso.html", forHTTPHeaderField: "Referer")
        req.setValue(SchoolConfig.mobileUserAgent, forHTTPHeaderField: "User-Agent")
        let (data, resp) = try await session.data(for: req)
        let code = (resp as? HTTPURLResponse)?.statusCode ?? 0
        guard (200..<300).contains(code) else { throw AppError.network("官网全文检索失败（HTTP \(code)）") }
        return NoticeParser.parseSearchResponse(data)
    }
}
