import SwiftUI
import UIKit

struct LibraryView: View {
    @EnvironmentObject private var app: AppModel
    @State private var tab = 0 // 0 搜索, 1 漫游, 2 在借
    @State private var keyword = ""
    @State private var field: LibSearchField = .any
    @State private var onlyHolding = false
    @State private var hotWords: [String] = []
    @State private var searchPage = LibSearchPage()
    @State private var searching = false
    @State private var searchError: String?

    @State private var roamBooks: [LibBook] = []
    @State private var roamCategory = ""
    @State private var roamCode = ""
    @State private var roaming = false

    @State private var loans: [LibLoan] = []
    @State private var loadingLoans = false
    @State private var loansError: String?
    @State private var renewingId: String?

    @State private var selectedBook: LibBook?

    var body: some View {
        ZStack {
            AppBackdrop().ignoresSafeArea()
            VStack(spacing: 10) {
                LiquidSegmentedControl(
                    options: [(value: 0, label: "馆藏检索"), (value: 1, label: "随机漫游"), (value: 2, label: "我的在借")],
                    selection: $tab
                )
                .padding(.horizontal, 16)
                .padding(.top, 6)

                ScrollView {
                    VStack(alignment: .leading, spacing: 14) {
                        switch tab {
                        case 0: searchTab
                        case 1: roamTab
                        default: loansTab
                        }
                    }
                    .padding(.horizontal, 16)
                    .padding(.bottom, 28)
                }
                .refreshable {
                    switch tab {
                    case 0: if !keyword.trimmed.isEmpty { await performSearch(page: 1) }
                    case 1: await performRoam()
                    default: await loadLoans()
                    }
                }
            }
        }
        .navigationTitle("图书馆")
        .navigationBarTitleDisplayMode(.inline)
        .toolbar(.visible, for: .navigationBar)
        .task {
            hotWords = await LibraryClient.shared.hotSearch()
        }
        .onChange(of: tab) { _, next in
            if next == 1 && roamBooks.isEmpty { Task { await performRoam() } }
            if next == 2 && loans.isEmpty && app.session.casConnected { Task { await loadLoans() } }
        }
        .sheet(item: $selectedBook) { book in
            LibraryBookDetailSheet(book: book)
                .environmentObject(app)
                .presentationDetents([.large])
                .presentationDragIndicator(.visible)
        }
    }

    // MARK: - 馆藏检索

    private var searchTab: some View {
        VStack(alignment: .leading, spacing: 12) {
            GlassCard(padding: 14, cornerRadius: 24) {
                VStack(alignment: .leading, spacing: 10) {
                    HStack(spacing: 8) {
                        Image(systemName: "magnifyingglass").foregroundStyle(app.accentColor)
                        TextField("输入书名、作者、ISBN 或索书号", text: $keyword)
                            .submitLabel(.search)
                            .onSubmit { Task { await performSearch(page: 1) } }
                        if !keyword.isEmpty {
                            Button { keyword = "" } label: { Image(systemName: "xmark.circle.fill").foregroundStyle(.secondary) }.buttonStyle(.plain)
                        }
                    }
                    .padding(.horizontal, 12).padding(.vertical, 10)
                    .background { GlassSurface(shape: RoundedRectangle(cornerRadius: 14, style: .continuous), clear: true) }

                    ScrollView(.horizontal, showsIndicators: false) {
                        HStack(spacing: 6) {
                            ForEach(LibSearchField.allCases.filter { $0 != .clc }, id: \.self) { f in
                                let on = field == f
                                Button { field = f } label: {
                                    Text(f.label)
                                        .font(.caption.weight(on ? .bold : .medium))
                                        .foregroundStyle(on ? Color.white : Color.secondary)
                                        .padding(.horizontal, 10).padding(.vertical, 5)
                                        .background(Capsule().fill(on ? app.accentColor : Color.primary.opacity(0.06)))
                                }
                                .buttonStyle(.plain)
                            }
                            Button { onlyHolding.toggle() } label: {
                                HStack(spacing: 3) {
                                    Image(systemName: onlyHolding ? "checkmark.circle.fill" : "circle").font(.caption2)
                                    Text("仅看有馆藏")
                                }
                                .font(.caption.weight(onlyHolding ? .bold : .medium))
                                .foregroundStyle(onlyHolding ? Color.white : Color.secondary)
                                .padding(.horizontal, 10).padding(.vertical, 5)
                                .background(Capsule().fill(onlyHolding ? Color(hex: 0x16A34A) : Color.primary.opacity(0.06)))
                            }
                            .buttonStyle(.plain)
                        }
                    }

                    Button {
                        Task { await performSearch(page: 1) }
                    } label: {
                        HStack(spacing: 6) {
                            if searching { ProgressView().tint(.white).scaleEffect(0.8) } else { Image(systemName: "magnifyingglass") }
                            Text(searching ? "检索中…" : "检索馆藏")
                        }
                    }
                    .buttonStyle(PrimaryButtonStyle(color: app.accentColor))
                    .disabled(keyword.trimmed.isEmpty || searching)
                }
            }

            if !hotWords.isEmpty && searchPage.items.isEmpty {
                GlassCard(padding: 14, cornerRadius: 22) {
                    VStack(alignment: .leading, spacing: 8) {
                        Text("热门检索").font(.caption.weight(.bold)).foregroundStyle(.secondary)
                        LazyVGrid(columns: [GridItem(.adaptive(minimum: 74), spacing: 8)], spacing: 8) {
                            ForEach(hotWords, id: \.self) { word in
                                Button {
                                    keyword = word
                                    Task { await performSearch(page: 1) }
                                } label: {
                                    Text(word)
                                        .font(.caption.weight(.medium))
                                        .foregroundStyle(.primary)
                                        .lineLimit(1)
                                        .padding(.horizontal, 10).padding(.vertical, 6)
                                        .frame(maxWidth: .infinity)
                                        .background(Capsule().fill(Color.primary.opacity(0.06)))
                                }
                                .buttonStyle(.plain)
                            }
                        }
                    }
                }
            }

            if let err = searchError {
                errorBanner(err)
            }

            if !searchPage.items.isEmpty {
                SectionHeader(title: "检索结果", trailing: "共 \(searchPage.totalCount) 条")
                ForEach(searchPage.items) { book in
                    bookRow(book)
                }
                if searchPage.hasMore {
                    Button {
                        Task { await performSearch(page: searchPage.page + 1) }
                    } label: {
                        Text(searching ? "加载中…" : "加载下一页（第 \(searchPage.page + 1)/\(searchPage.totalPages) 页）")
                            .font(.subheadline.weight(.semibold))
                            .foregroundStyle(app.accentColor)
                            .frame(maxWidth: .infinity)
                            .padding(.vertical, 12)
                            .background { GlassSurface(shape: RoundedRectangle(cornerRadius: 16, style: .continuous), clear: true) }
                    }
                    .buttonStyle(.plain)
                    .disabled(searching)
                }
            }
        }
    }

    // MARK: - 随机漫游

    private var roamTab: some View {
        VStack(alignment: .leading, spacing: 12) {
            GlassCard(padding: 14, cornerRadius: 24) {
                HStack(spacing: 12) {
                    IconBadge(icon: "sparkles", color: Color(hex: 0x7C3AED), size: 42)
                    VStack(alignment: .leading, spacing: 2) {
                        Text(roamCategory.isEmpty ? "随机发现好书" : "当前分类：\(roamCategory)").font(.subheadline.weight(.bold))
                        Text("按中图法 12 大类随机抽选有馆藏的馆藏书目").font(.caption).foregroundStyle(.secondary)
                    }
                    Spacer(minLength: 4)
                    Button {
                        Task { await performRoam() }
                    } label: {
                        HStack(spacing: 4) {
                            if roaming { ProgressView().tint(.white).scaleEffect(0.7) } else { Image(systemName: "shuffle") }
                            Text("换一批")
                        }
                        .font(.caption.weight(.bold))
                        .foregroundStyle(.white)
                        .padding(.horizontal, 12).padding(.vertical, 8)
                        .background(Capsule().fill(app.accentColor))
                    }
                    .buttonStyle(.plain)
                    .disabled(roaming)
                }
            }
            if roaming && roamBooks.isEmpty {
                ProgressView().frame(maxWidth: .infinity).padding(.vertical, 40)
            } else {
                ForEach(roamBooks) { book in bookRow(book) }
            }
        }
    }

    // MARK: - 我的在借

    private var loansTab: some View {
        VStack(alignment: .leading, spacing: 12) {
            if !app.session.casConnected {
                GlassCard(padding: 22, cornerRadius: 24) {
                    VStack(spacing: 12) {
                        IconBadge(icon: "books.vertical.fill", color: .secondary, size: 52)
                        Text("请先登录校园账号").font(.headline)
                        Text("查看在借图书与续借需要统一身份认证会话。").font(.caption).foregroundStyle(.secondary)
                        Button("去登录") { app.showLogin = true }
                            .buttonStyle(PrimaryButtonStyle(color: app.accentColor))
                            .frame(maxWidth: 160)
                    }
                    .frame(maxWidth: .infinity)
                }
            } else if loadingLoans && loans.isEmpty {
                ProgressView("正在同步在借图书…").frame(maxWidth: .infinity).padding(.vertical, 44)
            } else {
                if let err = loansError { errorBanner(err) }
                if loans.isEmpty {
                    GlassCard(padding: 20, cornerRadius: 24) {
                        HStack(spacing: 12) {
                            IconBadge(icon: "checkmark.circle.fill", color: Color(hex: 0x16A34A), size: 42)
                            VStack(alignment: .leading, spacing: 2) {
                                Text("当前没有在借图书").font(.subheadline.weight(.bold))
                                Text("下拉可刷新图书馆借阅记录").font(.caption).foregroundStyle(.secondary)
                            }
                            Spacer()
                        }
                    }
                } else {
                    SectionHeader(title: "在借图书", trailing: "共 \(loans.count) 册")
                    ForEach(loans) { loan in loanRow(loan) }
                }
            }
        }
    }

    private func bookRow(_ book: LibBook) -> some View {
        Button {
            selectedBook = book
        } label: {
            GlassCard(padding: 14, cornerRadius: 22) {
                VStack(alignment: .leading, spacing: 6) {
                    Text(book.title)
                        .font(.subheadline.weight(.bold))
                        .foregroundStyle(.primary)
                        .multilineTextAlignment(.leading)
                        .lineLimit(2)
                    let meta = [book.author, book.publisher, book.pubDate].filter { !$0.isEmpty }.joined(separator: " · ")
                    if !meta.isEmpty {
                        Text(meta).font(.caption).foregroundStyle(.secondary).lineLimit(1)
                    }
                    HStack(spacing: 6) {
                        if !book.callNo.isEmpty { Pill(text: book.callNo, color: app.accentColor) }
                        if !book.availability.isEmpty { Pill(text: book.availability, color: Color(hex: 0x16A34A)) }
                        Spacer()
                        Image(systemName: "chevron.right").font(.caption2.weight(.semibold)).foregroundStyle(.tertiary)
                    }
                }
                .frame(maxWidth: .infinity, alignment: .leading)
            }
        }
        .buttonStyle(.plain)
    }

    private func loanRow(_ loan: LibLoan) -> some View {
        let days = loan.daysLeft()
        let tint: Color = {
            guard let d = days else { return app.accentColor }
            if d < 0 { return Color(hex: 0xD93025) }
            if d <= 5 { return Color(hex: 0xE8710A) }
            return Color(hex: 0x16A34A)
        }()
        return GlassCard(padding: 14, cornerRadius: 22) {
            VStack(alignment: .leading, spacing: 8) {
                HStack(alignment: .top, spacing: 8) {
                    VStack(alignment: .leading, spacing: 3) {
                        Text(loan.title).font(.subheadline.weight(.bold)).lineLimit(2)
                        if !loan.barcode.isEmpty {
                            Text("条码 \(loan.barcode)\(loan.location.isEmpty ? "" : " · " + loan.location)")
                                .font(.caption2).foregroundStyle(.secondary)
                        }
                    }
                    Spacer(minLength: 4)
                    if let d = days {
                        Pill(text: d < 0 ? "已超期 \(-d) 天" : (d == 0 ? "今天到期" : "剩 \(d) 天"), color: tint)
                    }
                }
                HStack {
                    Text("应还：\(loan.dueDate.isEmpty ? "—" : loan.dueDate)")
                        .font(.caption).foregroundStyle(.secondary)
                    Spacer()
                    Button {
                        Task { await renewLoan(loan) }
                    } label: {
                        HStack(spacing: 4) {
                            if renewingId == loan.id { ProgressView().controlSize(.small) }
                            Text(renewingId == loan.id ? "续借中…" : "续借")
                        }
                        .font(.caption.weight(.bold))
                        .foregroundStyle(app.accentColor)
                        .padding(.horizontal, 12).padding(.vertical, 6)
                        .background(Capsule().fill(app.accentColor.opacity(0.12)))
                    }
                    .buttonStyle(.plain)
                    .disabled(renewingId != nil)
                }
            }
        }
    }

    private func errorBanner(_ msg: String) -> some View {
        HStack(spacing: 8) {
            Image(systemName: "exclamationmark.triangle.fill")
            Text(msg).font(.caption).fixedSize(horizontal: false, vertical: true)
            Spacer()
        }
        .foregroundStyle(Color(hex: 0xD93025))
        .padding(12)
        .background(RoundedRectangle(cornerRadius: 16, style: .continuous).fill(Color(hex: 0xD93025).opacity(0.09)))
    }

    // MARK: - Actions

    private func performSearch(page: Int) async {
        let q = keyword.trimmed
        guard !q.isEmpty else { return }
        searching = true
        searchError = nil
        defer { searching = false }
        do {
            let res = try await LibraryClient.shared.search(keyword: q, field: field, page: page, onlyHolding: onlyHolding)
            if page == 1 {
                searchPage = res
            } else {
                var merged = searchPage.items
                for b in res.items where !merged.contains(where: { $0.id == b.id }) { merged.append(b) }
                searchPage = LibSearchPage(items: merged, totalCount: res.totalCount, totalPages: res.totalPages, page: res.page)
            }
            if searchPage.items.isEmpty { searchError = "未找到匹配书目，可尝试更换关键词或关闭「仅看有馆藏」" }
        } catch {
            searchError = AppError.userMessage(error)
        }
    }

    private func performRoam() async {
        roaming = true
        defer { roaming = false }
        if let res = try? await LibraryClient.shared.randomDiscovery(excludingCode: roamCode) {
            roamCategory = res.categoryName
            roamCode = res.code
            roamBooks = res.books
        }
    }

    private func loadLoans() async {
        loadingLoans = true
        loansError = nil
        defer { loadingLoans = false }
        do {
            let ver = Int((app.session.casTgtIssuedAt * 1000).rounded())
            loans = try await LibraryClient.shared.fetchCurrentLoans(casVersion: ver) { svc in
                try await app.portalServiceTicket(svc)
            }
        } catch {
            loansError = AppError.userMessage(error)
        }
    }

    private func renewLoan(_ loan: LibLoan) async {
        renewingId = loan.id
        defer { renewingId = nil }
        do {
            let ver = Int((app.session.casTgtIssuedAt * 1000).rounded())
            let status = try await LibraryClient.shared.renew(loan: loan, casVersion: ver) { svc in
                try await app.portalServiceTicket(svc)
            }
            switch status {
            case .success(let msg):
                app.toast(msg)
                await loadLoans()
            case .failed(let msg):
                app.toast(msg)
            case .pending(let msg):
                app.toast(msg)
                await loadLoans()
            }
        } catch {
            app.toast(AppError.userMessage(error))
        }
    }
}

private struct LibraryBookDetailSheet: View {
    @EnvironmentObject private var app: AppModel
    @Environment(\.dismiss) private var dismiss
    let book: LibBook

    @State private var detail: LibBookDetail?
    @State private var loading = true
    @State private var error: String?

    var body: some View {
        NavigationStack {
            ZStack {
                AppBackdrop().ignoresSafeArea()
                ScrollView {
                    VStack(alignment: .leading, spacing: 14) {
                        if loading {
                            ProgressView("正在读取馆藏详情…").frame(maxWidth: .infinity).padding(.vertical, 60)
                        } else if let err = error {
                            Text(err).font(.subheadline).foregroundStyle(Color(hex: 0xD93025)).padding()
                        } else if let d = detail {
                            GlassCard(padding: 16, cornerRadius: 24) {
                                VStack(alignment: .leading, spacing: 8) {
                                    Text(d.title).font(.title3.weight(.heavy))
                                    if !d.author.isEmpty { detailLine("作者", d.author) }
                                    if !d.publisher.isEmpty { detailLine("出版", d.publisher) }
                                    if !d.isbn.isEmpty { detailLine("ISBN", d.isbn) }
                                    if !d.callNo.isEmpty { detailLine("索书号", d.callNo) }
                                    if !d.subjects.isEmpty { detailLine("主题", d.subjects) }
                                }
                                .frame(maxWidth: .infinity, alignment: .leading)
                            }
                            if !d.summary.isEmpty {
                                GlassCard(padding: 16, cornerRadius: 24) {
                                    VStack(alignment: .leading, spacing: 6) {
                                        Text("内容简介").font(.subheadline.weight(.bold))
                                        Text(d.summary).font(.footnote).foregroundStyle(.secondary).lineSpacing(4)
                                    }
                                    .frame(maxWidth: .infinity, alignment: .leading)
                                }
                            }
                            SectionHeader(title: "馆藏分布", trailing: "\(d.holdings.count) 册")
                            if d.holdings.isEmpty {
                                GlassCard(padding: 14, cornerRadius: 20) {
                                    Text("暂无馆藏复本信息").font(.caption).foregroundStyle(.secondary)
                                }
                            } else {
                                ForEach(d.holdings) { h in
                                    GlassCard(padding: 12, cornerRadius: 20) {
                                        HStack(spacing: 10) {
                                            VStack(alignment: .leading, spacing: 3) {
                                                Text(h.location.isEmpty ? "图书馆" : h.location).font(.subheadline.weight(.semibold))
                                                Text([h.callNo, h.barcode].filter { !$0.isEmpty }.joined(separator: " · "))
                                                    .font(.caption2).foregroundStyle(.secondary)
                                            }
                                            Spacer()
                                            Pill(text: h.state, color: h.available ? Color(hex: 0x16A34A) : .secondary)
                                        }
                                    }
                                }
                            }
                            if !book.detailUrl.isEmpty, let u = URL(string: book.detailUrl) {
                                Button {
                                    UIApplication.shared.open(u)
                                } label: {
                                    Label("在浏览器中打开 OPAC 原页（预约 / 预借）", systemImage: "safari")
                                        .font(.subheadline.weight(.semibold))
                                        .foregroundStyle(app.accentColor)
                                        .frame(maxWidth: .infinity)
                                        .padding(.vertical, 12)
                                        .background { GlassSurface(shape: RoundedRectangle(cornerRadius: 16, style: .continuous), clear: true) }
                                }
                                .buttonStyle(.plain)
                            }
                        }
                    }
                    .padding(16)
                }
            }
            .navigationTitle("图书详情")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .topBarTrailing) {
                    Button("关闭") { dismiss() }
                }
            }
            .task {
                guard !book.recno.isEmpty else {
                    detail = LibBookDetail(recno: "", title: book.title, author: book.author, publisher: book.publisher, callNo: book.callNo)
                    loading = false
                    return
                }
                do {
                    detail = try await LibraryClient.shared.fetchBookDetail(recno: book.recno, fallbackTitle: book.title)
                } catch {
                    self.error = AppError.userMessage(error)
                }
                loading = false
            }
        }
    }

    private func detailLine(_ label: String, _ value: String) -> some View {
        HStack(alignment: .top, spacing: 8) {
            Text(label).font(.caption.weight(.semibold)).foregroundStyle(.secondary).frame(width: 46, alignment: .leading)
            Text(value).font(.caption).foregroundStyle(.primary).fixedSize(horizontal: false, vertical: true)
        }
    }
}
