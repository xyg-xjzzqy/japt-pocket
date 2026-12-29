import Foundation

// MARK: - 图书馆 OPAC 数据模型（与 Android data/library 对齐）

struct LibBook: Codable, Hashable, Identifiable {
    var recno: String
    var title: String
    var author: String = ""
    var publisher: String = ""
    var pubDate: String = ""
    var callNo: String = ""
    var docType: String = ""
    var availability: String = ""
    var detailUrl: String = ""

    var id: String { recno.isEmpty ? "\(title)|\(callNo)" : recno }
}

struct LibHolding: Codable, Hashable, Identifiable {
    var barcode: String
    var callNo: String = ""
    var location: String = ""
    var library: String = ""
    var state: String = ""
    var available: Bool = false
    var totalLoanNum: Int = 0
    var regDate: String = ""

    var id: String { barcode.isEmpty ? "\(callNo)|\(location)|\(state)" : barcode }
}

struct LibBookDetail {
    var recno: String
    var title: String
    var author: String = ""
    var publisher: String = ""
    var pubYear: String = ""
    var isbn: String = ""
    var price: String = ""
    var callNo: String = ""
    var subjects: String = ""
    var summary: String = ""
    var holdings: [LibHolding] = []
    var rawFields: [(String, String)] = []
}

struct LibLoan: Codable, Hashable, Identifiable {
    var title: String
    var barcode: String = ""
    var callNo: String = ""
    var location: String = ""
    var borrowDate: String = ""
    var dueDate: String = ""
    var renewCount: Int = 0
    var renewUrl: String = ""
    var renewArg: String = ""

    var id: String {
        if !barcode.isEmpty { return barcode }
        return "\(title)|\(dueDate)|\(borrowDate)"
    }

    func daysLeft(from now: Date = Date()) -> Int? {
        guard let d = CampusTime.parseDay(String(dueDate.prefix(10))) else { return nil }
        return CampusTime.daysBetween(d, now)
    }
}

struct LibSearchPage {
    var items: [LibBook] = []
    var totalCount: Int = 0
    var totalPages: Int = 1
    var page: Int = 1
    var hasMore: Bool { page < totalPages && !items.isEmpty }
}

enum LibRenewStatus { case success(String), failed(String), pending(String) }

enum LibSearchField: String, CaseIterable {
    case any = ""
    case title = "title"
    case author = "author"
    case isbn = "isbn"
    case callNo = "callno"
    case clc = "class"

    var label: String {
        switch self {
        case .any: return "全部"
        case .title: return "书名"
        case .author: return "作者"
        case .isbn: return "ISBN"
        case .callNo: return "索书号"
        case .clc: return "分类"
        }
    }
}

// MARK: - 纯逻辑解析器（Linux DevTests 可直接测试）

enum LibParser {

    static func cleanText(_ html: String) -> String {
        var s = html
            .replacingOccurrences(of: "(?is)<script[^>]*>.*?</script>", with: " ", options: .regularExpression)
            .replacingOccurrences(of: "(?is)<style[^>]*>.*?</style>", with: " ", options: .regularExpression)
            .replacingOccurrences(of: "(?s)<[^>]+>", with: " ", options: .regularExpression)
        let entities: [(String, String)] = [
            ("&nbsp;", " "), ("&amp;", "&"), ("&lt;", "<"), ("&gt;", ">"),
            ("&quot;", "\""), ("&#39;", "'"), ("&apos;", "'"), ("&mdash;", "—"),
        ]
        for (k, v) in entities { s = s.replacingOccurrences(of: k, with: v) }
        s = s.replacingOccurrences(of: "\\s+", with: " ", options: .regularExpression)
        return s.trimmed
    }

    static func firstMatch(_ text: String, _ pattern: String, group: Int = 1) -> String? {
        guard let re = try? NSRegularExpression(pattern: pattern, options: [.caseInsensitive, .dotMatchesLineSeparators]) else { return nil }
        let ns = text as NSString
        guard let m = re.firstMatch(in: text, range: NSRange(location: 0, length: ns.length)),
              group < m.numberOfRanges, m.range(at: group).location != NSNotFound else { return nil }
        return ns.substring(with: m.range(at: group))
    }

    static func allMatches(_ text: String, _ pattern: String, group: Int = 1) -> [String] {
        guard let re = try? NSRegularExpression(pattern: pattern, options: [.caseInsensitive, .dotMatchesLineSeparators]) else { return [] }
        let ns = text as NSString
        return re.matches(in: text, range: NSRange(location: 0, length: ns.length)).compactMap { m in
            guard group < m.numberOfRanges, m.range(at: group).location != NSNotFound else { return nil }
            return ns.substring(with: m.range(at: group))
        }
    }

    static func isSessionExpired(finalUrl: String, html: String) -> Bool {
        let lowUrl = finalUrl.lowercased()
        if lowUrl.contains("lyuapserver/login") || lowUrl.contains("/opac/reader/login") { return true }
        let signedInMarkers = ["欢迎您", "退出系统", "退出登录", "注销", "当前借阅"]
        if signedInMarkers.contains(where: { html.contains($0) }) { return false }
        let low = html.lowercased()
        if low.contains("lyuapserver/login") { return true }
        if low.contains("type=\"password\"") || low.contains("type='password'") {
            let hints = ["读者登录", "读者证号", "读者证条码", "dologin", "readerlogin"]
            if hints.contains(where: { low.contains($0) }) { return true }
        }
        return false
    }

    static func parseSearchPage(_ html: String, page: Int, baseUrl: String = SchoolConfig.libraryBase) -> LibSearchPage {
        let total = firstMatch(html, "numFound\\s*=\\s*(\\d+)").flatMap(Int.init)
            ?? firstMatch(html, "共\\s*(\\d+)\\s*条").flatMap(Int.init)
            ?? 0
        let totalPages = firstMatch(html, "共\\s*(\\d+)\\s*页").flatMap(Int.init)
            ?? max(1, (total + 19) / 20)

        let ns = html as NSString
        let blockRe = try? NSRegularExpression(
            pattern: "<div\\b[^>]*class\\s*=\\s*[\"'][^\"']*\\bbookmeta\\b[^\"']*[\"'][^>]*>",
            options: [.caseInsensitive, .dotMatchesLineSeparators]
        )
        let matches = blockRe?.matches(in: html, range: NSRange(location: 0, length: ns.length)) ?? []
        var books: [LibBook] = []
        var seen = Set<String>()
        for i in 0..<matches.count {
            let start = matches[i].range.location
            let end = (i + 1 < matches.count) ? matches[i + 1].range.location : min(ns.length, start + 12_000)
            let block = ns.substring(with: NSRange(location: start, length: max(0, end - start)))
            let recno = firstMatch(block, "bookrecno\\s*=\\s*[\"'](\\d+)[\"']")
                ?? firstMatch(block, "/opac/book/(\\d+)")
                ?? ""
            let rawTitle = firstMatch(block, "class=[\"'][^\"']*bookmetaTitle[^\"']*[\"'][^>]*>.*?<a[^>]*>(.*?)</a>")
                ?? firstMatch(block, "<a[^>]*class=[\"'][^\"']*title-link[^\"']*[\"'][^>]*>(.*?)</a>")
                ?? firstMatch(block, "<a[^>]*id=[\"']title_\\d+[\"'][^>]*>(.*?)</a>")
                ?? firstMatch(block, "<a[^>]*href=[\"'][^\"']*/opac/book/\\d+[^\"']*[\"'][^>]*>(.*?)</a>")
                ?? ""
            let title = cleanText(rawTitle)
            guard !title.isEmpty else { continue }
            let key = recno.isEmpty ? title : recno
            guard seen.insert(key).inserted else { continue }

            let plain = cleanText(block)
            let author = firstMatch(plain, "著者[:：]\\s*([^出索文馆]+)")?.trimmed ?? ""
            let publisher = firstMatch(plain, "出版社[:：]\\s*([^出索文馆]+)")?.trimmed ?? ""
            let pubDate = firstMatch(plain, "出版日期[:：]\\s*([0-9\\-\\.]+)")?.trimmed ?? ""
            let callNo = cleanText(firstMatch(block, "class=[\"'][^\"']*callnosSpan[^\"']*[\"'][^>]*>(.*?)</span>") ?? "")
            let docType = firstMatch(plain, "文献类型[:：]\\s*([^\\s]+)")?.trimmed ?? ""
            let avail = cleanText(firstMatch(block, "class=[\"'][^\"']*biblios_ordering[^\"']*[\"'][^>]*>(.*?)</span>") ?? "")

            books.append(LibBook(
                recno: recno,
                title: title,
                author: author,
                publisher: publisher,
                pubDate: pubDate,
                callNo: callNo,
                docType: docType,
                availability: avail,
                detailUrl: recno.isEmpty ? "" : "\(baseUrl)/opac/book/\(recno)"
            ))
        }
        return LibSearchPage(items: books, totalCount: max(total, books.count), totalPages: max(1, totalPages), page: page)
    }

    static func parseHotSearch(_ html: String) -> [String] {
        guard let re = try? NSRegularExpression(pattern: "<a[^>]*href=[\"'][^\"']*/opac/search\\?q=[^\"']*[\"'][^>]*>(.*?)</a>", options: [.caseInsensitive, .dotMatchesLineSeparators]) else {
            return []
        }
        let ns = html as NSString
        var out: [String] = []
        for m in re.matches(in: html, range: NSRange(location: 0, length: ns.length)) {
            var word = cleanText(ns.substring(with: m.range(at: 1)))
            word = word.replacingOccurrences(of: "\\(\\d+\\)$", with: "", options: .regularExpression).trimmed
            guard word.count >= 2 && word.count <= 16 else { continue }
            let low = word.lowercased()
            if low.contains("http") || low.contains("www.") || low.contains(".com") || low.contains(".cn") { continue }
            if !out.contains(word) { out.append(word) }
            if out.count >= 10 { break }
        }
        return out
    }

    static func parseBookDetailHtml(_ html: String, recno: String, fallbackTitle: String = "") -> LibBookDetail {
        let h2 = cleanText(firstMatch(html, "<h2[^>]*>(.*?)</h2>") ?? "")
        var pairs: [(String, String)] = []
        if let trRe = try? NSRegularExpression(pattern: "<tr[^>]*>(.*?)</tr>", options: [.caseInsensitive, .dotMatchesLineSeparators]),
           let tdRe = try? NSRegularExpression(pattern: "<t[dh][^>]*>(.*?)</t[dh]>", options: [.caseInsensitive, .dotMatchesLineSeparators]) {
            let ns = html as NSString
            for m in trRe.matches(in: html, range: NSRange(location: 0, length: ns.length)) {
                let tr = ns.substring(with: m.range(at: 1))
                let trNs = tr as NSString
                let cells = tdRe.matches(in: tr, range: NSRange(location: 0, length: trNs.length))
                    .map { cleanText(trNs.substring(with: $0.range(at: 1))) }
                if cells.count >= 2 {
                    let k = cells[0].trimmingCharacters(in: CharacterSet(charactersIn: " :："))
                    let v = cells[1].trimmed
                    if !k.isEmpty && !v.isEmpty && k.count <= 24 {
                        pairs.append((k, v))
                    }
                }
            }
        }
        func field(_ keys: [String]) -> String {
            for k in keys {
                if let p = pairs.first(where: { $0.0.contains(k) }) { return p.1 }
            }
            return ""
        }
        let titleResp = field(["题名/责任者", "题名与责任", "题名"])
        let splitTitle = titleResp.components(separatedBy: " / ")
        let title = !h2.isEmpty ? h2 : (splitTitle.first?.trimmed.isEmpty == false ? splitTitle[0].trimmed : fallbackTitle)
        let author = splitTitle.count >= 2 ? splitTitle.dropFirst().joined(separator: " / ").trimmed : field(["主要责任者", "责任者", "著者"])
        let pubFull = field(["出版发行", "出版社"])
        let isbnRaw = field(["ISBN", "标准号"])
        let isbn = firstMatch(isbnRaw.isEmpty ? html : isbnRaw, "(97[89][-\\d]{9,17}|\\b\\d{10}\\b)") ?? isbnRaw
        let price = firstMatch(isbnRaw + " " + pubFull, "价格[:：]?\\s*([^\\s<]{1,20})") ?? field(["价格"])
        let callNo = field(["索书号", "中图分类法", "分类号"])
        let subjects = field(["主题词", "学科主题"])
        let summary = field(["豆瓣内容简介", "内容简介", "提要文摘", "摘要"])
        return LibBookDetail(
            recno: recno,
            title: title,
            author: author,
            publisher: pubFull,
            pubYear: firstMatch(pubFull, "(\\d{4})") ?? "",
            isbn: isbn,
            price: price,
            callNo: callNo,
            subjects: subjects,
            summary: summary,
            holdings: [],
            rawFields: pairs
        )
    }

    static func parseHoldingsJson(_ jsonData: Data) -> [LibHolding] {
        guard let root = JSONUtil.parse(jsonData) as? [String: Any],
              let list = root["holdingList"] as? [[String: Any]] else { return [] }
        let stateMap = root["holdStateMap"] as? [String: Any] ?? [:]
        let localMap = root["localMap"] as? [String: Any] ?? [:]
        let libMap = root["libcodeMap"] as? [String: Any] ?? [:]

        return list.map { row in
            let stateCode = JSONUtil.stringValue(row["state"]) ?? ""
            let stateObj = stateMap[stateCode] as? [String: Any]
            let stateName = JSONUtil.stringValue(stateObj?["stateName"]) ?? JSONUtil.stringValue(row["stateName"]) ?? stateCode
            let localCode = JSONUtil.stringValue(row["curlocal"]) ?? ""
            let localName = JSONUtil.stringValue(localMap[localCode]) ?? JSONUtil.stringValue(row["curlocalName"]) ?? localCode
            let libCode = JSONUtil.stringValue(row["curlib"]) ?? ""
            let libName = JSONUtil.stringValue(libMap[libCode]) ?? libCode
            let avail = stateName.contains("在馆") || stateName.contains("可借")
            return LibHolding(
                barcode: JSONUtil.stringValue(row["barcode"]) ?? "",
                callNo: JSONUtil.stringValue(row["callno"]) ?? "",
                location: localName,
                library: libName,
                state: stateName.isEmpty ? "未知" : stateName,
                available: avail,
                totalLoanNum: JSONUtil.stringValue(row["totalLoanNum"]).flatMap(Int.init) ?? 0,
                regDate: JSONUtil.stringValue(row["regdate"]) ?? JSONUtil.stringValue(row["indate"]) ?? ""
            )
        }
    }

    /// 解析当前在借列表（兼容 OPAC HTML 表格与 Portal JSON 两种来源）。
    static func parseLoansFromHtml(_ html: String, baseUrl: String = SchoolConfig.libraryBase) -> [LibLoan] {
        var out: [LibLoan] = []
        var seen = Set<String>()
        guard let trRe = try? NSRegularExpression(pattern: "<tr[^>]*>(.*?)</tr>", options: [.caseInsensitive, .dotMatchesLineSeparators]),
              let tdRe = try? NSRegularExpression(pattern: "<td[^>]*>(.*?)</td>", options: [.caseInsensitive, .dotMatchesLineSeparators]) else {
            return []
        }
        let ns = html as NSString
        for m in trRe.matches(in: html, range: NSRange(location: 0, length: ns.length)) {
            let tr = ns.substring(with: m.range(at: 1))
            let trNs = tr as NSString
            let rawCells = tdRe.matches(in: tr, range: NSRange(location: 0, length: trNs.length))
                .map { trNs.substring(with: $0.range(at: 1)) }
            guard rawCells.count >= 3 else { continue }
            let texts = rawCells.map { cleanText($0) }
            let dates = allMatches(texts.joined(separator: " "), "(20\\d{2}[-./]\\d{1,2}[-./]\\d{1,2})")
            guard !dates.isEmpty else { continue }
            let bookTitle = cleanText(firstMatch(tr, "<a[^>]*href=[\"'][^\"']*/opac/book/\\d+[^\"']*[\"'][^>]*>(.*?)</a>") ?? "")
                .isEmpty ? (texts.first(where: { $0.count >= 2 && !$0.allSatisfy({ $0.isNumber || $0 == "-" }) && !$0.contains("202") }) ?? "")
                         : cleanText(firstMatch(tr, "<a[^>]*href=[\"'][^\"']*/opac/book/\\d+[^\"']*[\"'][^>]*>(.*?)</a>") ?? "")
            guard !bookTitle.isEmpty else { continue }
            let barcode = texts.first(where: { $0.count >= 5 && $0.count <= 20 && $0.allSatisfy({ $0.isLetter || $0.isNumber }) && $0 != bookTitle }) ?? ""
            let borrowDate = dates.count >= 2 ? dates[0].replacingOccurrences(of: "/", with: "-") : ""
            let dueDate = (dates.count >= 2 ? dates[1] : dates[0]).replacingOccurrences(of: "/", with: "-")
            let renewHref = firstMatch(tr, "<a[^>]*href=[\"']([^\"']*renew[^\"']*)[\"']") ?? ""
            let renewUrl: String
            if !renewHref.isEmpty, let u = URL(string: renewHref, relativeTo: URL(string: baseUrl + "/"))?.absoluteString,
               u.lowercased().hasPrefix(baseUrl.lowercased()) {
                renewUrl = u
            } else {
                renewUrl = ""
            }
            let renewArg = firstMatch(tr, "(?:renew|xujie|xj)\\w*\\(['\"]([^'\"]+)['\"]\\)") ?? barcode
            let loan = LibLoan(
                title: bookTitle,
                barcode: barcode,
                callNo: "",
                location: texts.first(where: { $0.contains("馆") || $0.contains("室") || $0.contains("库") }) ?? "",
                borrowDate: borrowDate,
                dueDate: dueDate,
                renewCount: 0,
                renewUrl: renewUrl,
                renewArg: renewArg
            )
            if seen.insert(loan.id).inserted { out.append(loan) }
        }
        return out
    }

    static func parseLoansFromPortalJson(_ data: Any?) -> [LibLoan] {
        var rows: [[String: Any]] = []
        if let arr = data as? [[String: Any]] {
            rows = arr
        } else if let dict = data as? [String: Any] {
            for k in ["list", "rows", "records", "data", "items"] {
                if let arr = dict[k] as? [[String: Any]] { rows = arr; break }
            }
        }
        var out: [LibLoan] = []
        var seen = Set<String>()
        for row in rows {
            let title = JSONUtil.text(row, ["title", "bookName", "ztm", "tm", "sm"]) ?? ""
            guard !title.isEmpty else { continue }
            let loan = LibLoan(
                title: title,
                barcode: JSONUtil.text(row, ["barcode", "txm", "barCode", "id"]) ?? "",
                callNo: JSONUtil.text(row, ["callNo", "ssh", "callno"]) ?? "",
                location: JSONUtil.text(row, ["location", "gcd", "libName"]) ?? "",
                borrowDate: String((JSONUtil.text(row, ["borrowDate", "jyrq", "loanDate"]) ?? "").prefix(10)),
                dueDate: String((JSONUtil.text(row, ["dueDate", "yhrq", "returnDate", "normReturnDate"]) ?? "").prefix(10)),
                renewCount: JSONUtil.text(row, ["renewCount", "xjcs"]).flatMap(Int.init) ?? 0
            )
            if seen.insert(loan.id).inserted { out.append(loan) }
        }
        return out
    }

    static func parseRenewResult(statusCode: Int, body: String) -> LibRenewStatus {
        guard (200..<300).contains(statusCode) else {
            return .pending("续借结果待确认（HTTP \(statusCode)），请刷新在借列表核对")
        }
        let plain = cleanText(body)
        if plain.isEmpty { return .pending("续借响应为空，请刷新在借列表核对") }
        let failWords = ["不能续借", "不可续借", "无法续借", "续借失败", "已超期", "超期", "逾期", "被预约", "超过", "续借次数不足", "续借次数已用完", "失败"]
        if let hit = failWords.first(where: { plain.contains($0) }) {
            return .failed("续借未通过：\(hit)")
        }
        let okWords = ["续借成功", "已续借", "操作成功", "成功"]
        if okWords.contains(where: { plain.contains($0) }) {
            let newDue = allMatches(plain, "(20\\d{2}[-./]\\d{1,2}[-./]\\d{1,2})").last
            if let d = newDue { return .success("续借成功，新应还日期 \(d)") }
            return .success("续借成功")
        }
        return .pending("续借结果暂未明确，请刷新在借列表确认")
    }
}
