import SwiftUI

/// 空教室查询：按周次、星期与节次向正方教务（N2155）查询空闲教室。
struct FreeRoomView: View {
    @EnvironmentObject private var app: AppModel
    @State private var week: Int = 1
    @State private var weekday: Int = 1
    @State private var selectedSections: Set<Int> = [1, 2]
    @State private var rooms: [RoomEntry] = []
    @State private var loading = false
    @State private var hasSearched = false
    @State private var errorMessage: String?
    @State private var didInit = false

    private let sectionChoices = Array(1...10)
    private let weekdays = Array(1...7)

    var body: some View {
        ZStack {
            AppBackdrop().ignoresSafeArea()
            ScrollView {
                VStack(alignment: .leading, spacing: 14) {
                    if !app.session.zfConnected && !app.session.casConnected {
                        loginPrompt
                    } else {
                        conditionCard
                        if loading {
                            loadingCard
                        } else if let errorMessage {
                            errorCard(errorMessage)
                        } else if hasSearched {
                            resultsSection
                        }
                    }
                }
                .padding(.horizontal, 16)
                .padding(.top, 6)
                .padding(.bottom, 28)
            }
        }
        .navigationTitle("空教室")
        .navigationBarTitleDisplayMode(.inline)
        .toolbar(.visible, for: .navigationBar)
        .onAppear {
            if !didInit {
                didInit = true
                week = app.currentWeek
                weekday = CampusTime.weekdayIndex(Date())
            }
        }
        .task(id: app.session.zfConnected) {
            guard app.session.zfConnected else { return }
            await search()
        }
    }

    // MARK: - 条件选择

    private var conditionCard: some View {
        GlassCard(padding: 16, cornerRadius: 24) {
            VStack(alignment: .leading, spacing: 16) {
                HStack {
                    IconBadge(icon: "building.columns.fill", color: app.accentColor, size: 40)
                    VStack(alignment: .leading, spacing: 2) {
                        Text("查找空闲教室").font(.headline)
                        Text("第 \(week) 周 · \(Self.weekdayName(weekday)) · \(selectedSectionsText)")
                            .font(.caption).foregroundStyle(.secondary)
                    }
                    Spacer()
                }

                // 周次
                HStack(spacing: 10) {
                    Text("周次").font(.subheadline.weight(.semibold)).frame(width: 40, alignment: .leading)
                    Button {
                        week = max(1, week - 1)
                    } label: {
                        Image(systemName: "minus").font(.footnote.weight(.bold)).frame(width: 32, height: 32).background(Circle().fill(Color.primary.opacity(0.07)))
                    }
                    .buttonStyle(.plain)
                    .disabled(week <= 1)

                    Text("第 \(week) 周").font(.subheadline.weight(.bold)).frame(minWidth: 66)
                    Button {
                        week = min(max(app.activeSemester.totalWeeks, 1), week + 1)
                    } label: {
                        Image(systemName: "plus").font(.footnote.weight(.bold)).frame(width: 32, height: 32).background(Circle().fill(Color.primary.opacity(0.07)))
                    }
                    .buttonStyle(.plain)
                    .disabled(week >= max(app.activeSemester.totalWeeks, 1))
                    if week == app.currentWeek {
                        Pill(text: "本周", color: app.accentColor)
                    }
                    Spacer()
                }

                // 星期
                HStack(spacing: 6) {
                    Text("星期").font(.subheadline.weight(.semibold)).frame(width: 40, alignment: .leading)
                    ForEach(weekdays, id: \.self) { d in
                        Button {
                            weekday = d
                        } label: {
                            Text(Self.weekdayShort(d))
                                .font(.footnote.weight(.semibold))
                                .foregroundStyle(weekday == d ? .white : .primary)
                                .frame(width: 34, height: 34)
                                .background(RoundedRectangle(cornerRadius: 10, style: .continuous).fill(weekday == d ? app.accentColor : Color.primary.opacity(0.065)))
                        }
                        .buttonStyle(.plain)
                    }
                }

                // 节次
                VStack(alignment: .leading, spacing: 8) {
                    HStack {
                        Text("节次（可多选）").font(.subheadline.weight(.semibold))
                        Spacer()
                        if !selectedSections.isEmpty {
                            Button("清空") { selectedSections.removeAll() }
                                .font(.caption.weight(.semibold)).foregroundStyle(app.accentColor)
                                .buttonStyle(.plain)
                        }
                    }
                    LazyVGrid(columns: Array(repeating: GridItem(.flexible(), spacing: 6), count: 5), spacing: 6) {
                        ForEach(sectionChoices, id: \.self) { s in
                            let on = selectedSections.contains(s)
                            Button {
                                if on { selectedSections.remove(s) } else { selectedSections.insert(s) }
                            } label: {
                                HStack(spacing: 3) {
                                    Text("\(s)").font(.system(size: 13, weight: .bold, design: .rounded))
                                    if let slot = app.slots.first(where: { $0.index == s }), let start = slot.startMinutes {
                                        Text(CampusTime.hmString(start)).font(.system(size: 8, design: .monospaced)).opacity(0.75)
                                    }
                                }
                                .foregroundStyle(on ? .white : .primary)
                                .frame(maxWidth: .infinity)
                                .padding(.vertical, 7)
                                .background(RoundedRectangle(cornerRadius: 10, style: .continuous).fill(on ? app.accentColor : Color.primary.opacity(0.065)))
                            }
                            .buttonStyle(.plain)
                        }
                    }
                }

                Button {
                    Task { await search() }
                } label: {
                    HStack(spacing: 8) {
                        if loading { ProgressView().tint(.white) }
                        Image(systemName: "magnifyingglass")
                        Text(loading ? "正在查询…" : "查询空教室")
                    }
                }
                .buttonStyle(PrimaryButtonStyle(color: app.accentColor))
                .disabled(loading || selectedSections.isEmpty || !app.session.zfConnected)

                if !app.session.zfConnected {
                    Text("教务尚未连接，请先回到首页点击「重试连接」或重新登录。")
                        .font(.caption).foregroundStyle(Color(hex: 0xE8710A))
                }
            }
        }
    }

    private var selectedSectionsText: String {
        let sorted = selectedSections.sorted()
        guard let first = sorted.first, let last = sorted.last else { return "未选节次" }
        return first == last ? "第\(first)节" : "第\(first)-\(last)节"
    }

    // MARK: - 状态

    private var loginPrompt: some View {
        GlassCard(padding: 20) {
            VStack(alignment: .leading, spacing: 12) {
                HStack(spacing: 12) {
                    IconBadge(icon: "building.columns.fill", color: app.accentColor, size: 46)
                    VStack(alignment: .leading, spacing: 3) {
                        Text("登录后查询空闲教室").font(.headline)
                        Text("按周次、星期与节次筛选全校空闲教室，找自习室更方便").font(.caption).foregroundStyle(.secondary)
                    }
                }
                Button("去登录") { app.showLogin = true }
                    .buttonStyle(PrimaryButtonStyle(color: app.accentColor))
            }
        }
    }

    private var loadingCard: some View {
        GlassCard(padding: 18) {
            HStack(spacing: 12) {
                ProgressView()
                Text("正在向教务查询空闲教室…").font(.subheadline).foregroundStyle(.secondary)
                Spacer()
            }
        }
    }

    private func errorCard(_ message: String) -> some View {
        GlassCard(padding: 16) {
            VStack(alignment: .leading, spacing: 10) {
                HStack(alignment: .top, spacing: 10) {
                    Image(systemName: "exclamationmark.triangle.fill").foregroundStyle(Color(hex: 0xE8710A))
                    Text(message).font(.subheadline).fixedSize(horizontal: false, vertical: true)
                    Spacer(minLength: 0)
                }
                Button("重新查询") { Task { await search() } }
                    .font(.footnote.weight(.bold)).foregroundStyle(app.accentColor)
                    .buttonStyle(.plain)
            }
        }
    }

    private var resultsSection: some View {
        VStack(alignment: .leading, spacing: 10) {
            SectionHeader(title: "查询结果", trailing: "共 \(rooms.count) 间")
            if rooms.isEmpty {
                GlassCard(padding: 16) {
                    HStack(spacing: 12) {
                        IconBadge(icon: "door.left.hand.open", color: .secondary, size: 42)
                        VStack(alignment: .leading, spacing: 2) {
                            Text("该时段没有查到空闲教室").font(.subheadline.weight(.semibold))
                            Text("可以换个节次或周次再试试，结果以教务系统实时数据为准").font(.caption).foregroundStyle(.secondary)
                        }
                        Spacer(minLength: 0)
                    }
                }
            } else {
                GlassCard(padding: 4, cornerRadius: 22) {
                    VStack(spacing: 0) {
                        ForEach(Array(rooms.enumerated()), id: \.element.key) { idx, room in
                            RoomRow(room: room, tint: app.accentColor)
                            if idx != rooms.count - 1 { Divider().padding(.leading, 62) }
                        }
                    }
                }
            }
        }
    }

    // MARK: - Actions

    private func search() async {
        guard app.session.zfConnected else {
            errorMessage = "教务尚未连接，请先在首页重试连接或重新登录"
            return
        }
        guard !selectedSections.isEmpty else {
            errorMessage = "请至少选择一个节次"
            return
        }
        loading = true
        errorMessage = nil
        hasSearched = false
        defer { loading = false }
        do {
            let term = app.currentTerm
            let result = try await app.zfCall { client in
                try await client.fetchFreeRooms(
                    xnm: term.xnm, xqm: term.xqm,
                    zc: week, xqj: weekday,
                    jcdm: selectedSections.sorted()
                )
            }
            rooms = result
            hasSearched = true
        } catch {
            rooms = []
            hasSearched = false
            errorMessage = AppError.userMessage(error)
        }
    }

    private static func weekdayShort(_ d: Int) -> String {
        ["一", "二", "三", "四", "五", "六", "日"][max(0, min(6, d - 1))]
    }

    private static func weekdayName(_ d: Int) -> String {
        ["周一", "周二", "周三", "周四", "周五", "周六", "周日"][max(0, min(6, d - 1))]
    }
}

struct RoomRow: View {
    let room: RoomEntry
    let tint: Color

    private var free: Bool? { ZfRoomParser.isFree(statusText: room.statusText) }

    var body: some View {
        HStack(spacing: 12) {
            IconBadge(icon: "door.left.hand.open", color: tint, size: 38)
            VStack(alignment: .leading, spacing: 2) {
                Text(room.name).font(.subheadline.weight(.semibold)).lineLimit(1)
                if !room.building.isEmpty {
                    Text(room.building).font(.caption).foregroundStyle(.secondary).lineLimit(1)
                }
            }
            Spacer(minLength: 4)
            if let f = free {
                Pill(text: f ? (room.statusText.isEmpty ? "空闲" : room.statusText) : room.statusText,
                     icon: f ? "checkmark.circle.fill" : "xmark.circle.fill",
                     color: f ? Color(hex: 0x16A34A) : Color(hex: 0x9CA3AF))
            } else if !room.statusText.isEmpty {
                Text(room.statusText).font(.caption).foregroundStyle(.secondary).lineLimit(1)
            }
        }
        .padding(.horizontal, 12)
        .padding(.vertical, 10)
    }
}
