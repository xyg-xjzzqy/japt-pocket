import SwiftUI
import UIKit

struct NoticeView: View {
    @EnvironmentObject private var app: AppModel
    @State private var activeChannel: NoticeChannel = NoticeChannel.all[0]
    @State private var searchQuery = ""
    @State private var searchActive = false
    @State private var items: [NoticeItem] = []
    @State private var nextPageUrl: String?
    @State private var loading = false
    @State private var error: String?
    @State private var selectedItem: NoticeItem?

    var body: some View {
        ZStack {
            AppBackdrop().ignoresSafeArea()
            VStack(spacing: 10) {
                searchBar
                if !searchActive { channelBar }
                ScrollView {
                    VStack(alignment: .leading, spacing: 10) {
                        if loading && items.isEmpty {
                            ProgressView("正在加载学校公告…").frame(maxWidth: .infinity).padding(.vertical, 50)
                        } else if let err = error, items.isEmpty {
                            GlassCard(padding: 18, cornerRadius: 22) {
                                VStack(spacing: 10) {
                                    Text(err).font(.subheadline).foregroundStyle(Color(hex: 0xD93025))
                                    Button("重试") { Task { await loadCurrent() } }
                                        .buttonStyle(PrimaryButtonStyle(color: app.accentColor))
                                        .frame(maxWidth: 140)
                                }
                                .frame(maxWidth: .infinity)
                            }
                        } else if items.isEmpty {
                            GlassCard(padding: 18, cornerRadius: 22) {
                                Text("暂无通知公告").font(.subheadline).foregroundStyle(.secondary).frame(maxWidth: .infinity)
                            }
                        } else {
                            ForEach(items) { item in noticeRow(item) }
                            if !searchActive, let next = nextPageUrl {
                                Button {
                                    Task { await loadNextPage(next) }
                                } label: {
                                    Text(loading ? "加载中…" : "加载更多")
                                        .font(.subheadline.weight(.semibold))
                                        .foregroundStyle(app.accentColor)
                                        .frame(maxWidth: .infinity)
                                        .padding(.vertical, 12)
                                        .background { GlassSurface(shape: RoundedRectangle(cornerRadius: 16, style: .continuous), clear: true) }
                                }
                                .buttonStyle(.plain)
                                .disabled(loading)
                            }
                        }
                    }
                    .padding(.horizontal, 16)
                    .padding(.bottom, 28)
                }
                .refreshable { await loadCurrent() }
            }
        }
        .navigationTitle("通知公告")
        .navigationBarTitleDisplayMode(.inline)
        .toolbar(.visible, for: .navigationBar)
        .task(id: activeChannel.id) {
            if !searchActive { await loadCurrent() }
        }
        .sheet(item: $selectedItem) { item in
            NoticeDetailSheet(item: item)
                .environmentObject(app)
                .presentationDetents([.large])
                .presentationDragIndicator(.visible)
        }
    }

    private var searchBar: some View {
        HStack(spacing: 8) {
            Image(systemName: "magnifyingglass").foregroundStyle(app.accentColor)
            TextField("全站搜索官网通知、奖学金、放假安排…", text: $searchQuery)
                .font(.subheadline)
                .submitLabel(.search)
                .onSubmit {
                    guard !searchQuery.trimmed.isEmpty else { return }
                    searchActive = true
                    Task { await runSearch() }
                }
            if !searchQuery.isEmpty || searchActive {
                Button {
                    searchQuery = ""
                    searchActive = false
                    Task { await loadCurrent() }
                } label: {
                    Image(systemName: "xmark.circle.fill").foregroundStyle(.secondary)
                }
                .buttonStyle(.plain)
            }
        }
        .padding(.horizontal, 12).padding(.vertical, 10)
        .background { GlassSurface(shape: RoundedRectangle(cornerRadius: 16, style: .continuous), clear: true) }
        .padding(.horizontal, 16)
        .padding(.top, 6)
    }

    private var channelBar: some View {
        ScrollView(.horizontal, showsIndicators: false) {
            HStack(spacing: 7) {
                ForEach(NoticeChannel.all) { ch in
                    let on = ch.id == activeChannel.id
                    Button {
                        activeChannel = ch
                    } label: {
                        Text(ch.name)
                            .font(.caption.weight(on ? .bold : .medium))
                            .foregroundStyle(on ? Color.white : Color.secondary)
                            .padding(.horizontal, 12).padding(.vertical, 7)
                            .background(Capsule().fill(on ? app.accentColor : Color.primary.opacity(0.06)))
                    }
                    .buttonStyle(.plain)
                }
            }
            .padding(.horizontal, 16)
        }
    }

    private func noticeRow(_ item: NoticeItem) -> some View {
        Button {
            selectedItem = item
        } label: {
            GlassCard(padding: 14, cornerRadius: 22) {
                VStack(alignment: .leading, spacing: 6) {
                    HStack(alignment: .top, spacing: 6) {
                        if item.pinned { Pill(text: "置顶", color: Color(hex: 0xE8710A)) }
                        Text(item.title)
                            .font(.subheadline.weight(.semibold))
                            .foregroundStyle(.primary)
                            .multilineTextAlignment(.leading)
                            .lineLimit(2)
                        Spacer(minLength: 0)
                    }
                    if !item.intro.isEmpty {
                        Text(item.intro).font(.caption).foregroundStyle(.secondary).lineLimit(2)
                    }
                    HStack {
                        Text(item.channelName).font(.caption2.weight(.medium)).foregroundStyle(app.accentColor)
                        Spacer()
                        Text(item.dateKey.isEmpty ? "官网通知" : item.dateKey).font(.caption2).foregroundStyle(.tertiary)
                    }
                }
                .frame(maxWidth: .infinity, alignment: .leading)
            }
        }
        .buttonStyle(.plain)
    }

    private func loadCurrent() async {
        loading = true
        error = nil
        defer { loading = false }
        do {
            let res = try await NoticeClient.shared.fetchChannel(activeChannel)
            items = res.items
            nextPageUrl = res.nextPageUrl
        } catch {
            self.error = AppError.userMessage(error)
        }
    }

    private func loadNextPage(_ url: String) async {
        loading = true
        defer { loading = false }
        if let res = try? await NoticeClient.shared.fetchChannel(activeChannel, pageUrl: url) {
            for item in res.items where !items.contains(where: { $0.id == item.id }) {
                items.append(item)
            }
            nextPageUrl = res.nextPageUrl
        }
    }

    private func runSearch() async {
        loading = true
        error = nil
        defer { loading = false }
        do {
            let res = try await NoticeClient.shared.search(keyword: searchQuery)
            items = res.items
            nextPageUrl = nil
        } catch {
            self.error = AppError.userMessage(error)
        }
    }
}

private struct NoticeDetailSheet: View {
    @EnvironmentObject private var app: AppModel
    @Environment(\.dismiss) private var dismiss
    let item: NoticeItem

    @State private var detail: NoticeDetail?
    @State private var loading = true
    @State private var error: String?

    var body: some View {
        NavigationStack {
            ZStack {
                AppBackdrop().ignoresSafeArea()
                ScrollView {
                    VStack(alignment: .leading, spacing: 14) {
                        if loading {
                            ProgressView("正在加载正文…").frame(maxWidth: .infinity).padding(.vertical, 60)
                        } else if let err = error {
                            Text(err).font(.subheadline).foregroundStyle(Color(hex: 0xD93025)).padding()
                        } else if let d = detail {
                            GlassCard(padding: 16, cornerRadius: 24) {
                                VStack(alignment: .leading, spacing: 10) {
                                    Text(d.title).font(.headline).fixedSize(horizontal: false, vertical: true)
                                    if !d.date.isEmpty {
                                        Text("\(item.channelName) · \(d.date)").font(.caption).foregroundStyle(.secondary)
                                    }
                                    Divider().opacity(0.45)
                                    ForEach(d.blocks) { block in
                                        switch block {
                                        case .paragraph(_, let text):
                                            Text(text)
                                                .font(.subheadline)
                                                .lineSpacing(5)
                                                .fixedSize(horizontal: false, vertical: true)
                                        case .image(_, let urlStr):
                                            if let u = URL(string: urlStr) {
                                                AsyncImage(url: u) { img in
                                                    img.resizable().scaledToFit()
                                                        .clipShape(RoundedRectangle(cornerRadius: 12, style: .continuous))
                                                } placeholder: {
                                                    ProgressView().frame(maxWidth: .infinity).frame(height: 120)
                                                }
                                            }
                                        case .link(_, let label, let urlStr):
                                            if let u = URL(string: urlStr) {
                                                Button { UIApplication.shared.open(u) } label: {
                                                    HStack(spacing: 8) {
                                                        Image(systemName: "paperclip").foregroundStyle(app.accentColor)
                                                        Text(label).font(.footnote.weight(.semibold)).foregroundStyle(app.accentColor).multilineTextAlignment(.leading)
                                                        Spacer()
                                                        Image(systemName: "arrow.up.right").font(.caption).foregroundStyle(app.accentColor)
                                                    }
                                                    .padding(10)
                                                    .background(RoundedRectangle(cornerRadius: 12, style: .continuous).fill(app.accentColor.opacity(0.09)))
                                                }
                                                .buttonStyle(.plain)
                                            }
                                        }
                                    }
                                }
                                .frame(maxWidth: .infinity, alignment: .leading)
                            }
                            if let u = URL(string: item.url) {
                                Button { UIApplication.shared.open(u) } label: {
                                    Label("在浏览器中查看原文", systemImage: "safari")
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
            .navigationTitle("公告详情")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .topBarTrailing) { Button("关闭") { dismiss() } }
            }
            .task {
                do {
                    detail = try await NoticeClient.shared.fetchDetail(item)
                } catch {
                    self.error = AppError.userMessage(error)
                }
                loading = false
            }
        }
    }
}
