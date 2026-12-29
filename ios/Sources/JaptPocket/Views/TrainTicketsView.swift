import SwiftUI

// MARK: - ViewModel

@MainActor
final class TrainTicketsModel: ObservableObject {
    @Published var fromStation: TrainStation? = TrainClient.stations.first(where: { $0.name == "吉安" })
        ?? TrainClient.stations.first(where: { $0.name == "吉安西" })
    @Published var toStation: TrainStation?
    @Published var date: Date = CampusTime.startOfDay(Date())
    @Published var studentTicket: Bool = false
    @Published var tickets: [TrainTicket] = []
    @Published var loading: Bool = false
    @Published var errorMessage: String?
    @Published var hasSearched: Bool = false

    var canSearch: Bool {
        guard let f = fromStation, let t = toStation else { return false }
        return f.telecode != t.telecode && !loading
    }

    func swapStations() {
        let f = fromStation
        fromStation = toStation
        toStation = f
    }

    func search() async {
        guard let from = fromStation, let to = toStation else {
            errorMessage = "请选择出发站和到达站"
            return
        }
        guard from.telecode != to.telecode else {
            errorMessage = "出发站和到达站不能相同"
            return
        }
        loading = true
        errorMessage = nil
        defer { loading = false }
        do {
            let dateString = CampusTime.dayString(date)
            let result = try await TrainClient.shared.search(
                dateString: dateString, from: from, to: to, studentTicket: studentTicket
            )
            tickets = result
            hasSearched = true
        } catch {
            tickets = []
            hasSearched = false
            errorMessage = (error as? TrainQueryError)?.message ?? "查询失败，请稍后重试"
        }
    }
}

// MARK: - View

/// 火车票查询：12306 实时余票（只读公众查询，不登录 12306、不保存乘客信息、不发起下单）。
struct TrainTicketsView: View {
    @EnvironmentObject private var app: AppModel
    @StateObject private var model = TrainTicketsModel()
    @State private var pickerTarget: StationPickerTarget?

    private enum StationPickerTarget: String, Identifiable {
        case from, to
        var id: String { rawValue }
    }

    private var dateRange: ClosedRange<Date> {
        let start = CampusTime.startOfDay(Date())
        return start...CampusTime.addDays(15, to: start).addingTimeInterval(-1)
    }

    var body: some View {
        ZStack {
            AppBackdrop().ignoresSafeArea()
            ScrollView {
                VStack(alignment: .leading, spacing: 14) {
                    searchCard
                    if let err = model.errorMessage, !err.isEmpty {
                        errorCard(err)
                    }
                    if model.loading {
                        loadingCard
                    } else if model.hasSearched {
                        resultsSection
                    } else if model.errorMessage == nil {
                        introCard
                    }
                }
                .padding(.horizontal, 16)
                .padding(.top, 6)
                .padding(.bottom, 28)
            }
            .scrollDismissesKeyboard(.immediately)
        }
        .navigationTitle("火车票查询")
        .navigationBarTitleDisplayMode(.inline)
        .toolbar(.visible, for: .navigationBar)
        .sheet(item: $pickerTarget) { target in
            StationPickerSheet(
                title: target == .from ? "选择出发站" : "选择到达站",
                exclude: target == .from ? model.toStation : model.fromStation
            ) { station in
                if target == .from { model.fromStation = station } else { model.toStation = station }
            }
            .presentationDetents([.large])
            .presentationDragIndicator(.visible)
        }
    }

    // MARK: 查询表单

    private var searchCard: some View {
        GlassCard(padding: 16, cornerRadius: 24) {
            VStack(alignment: .leading, spacing: 14) {
                HStack(spacing: 8) {
                    stationSelector(title: "出发站", station: model.fromStation, icon: "location.circle.fill", tint: app.accentColor) {
                        pickerTarget = .from
                    }
                    Button {
                        UIImpactFeedbackGenerator(style: .light).impactOccurred()
                        withAnimation(.spring(response: 0.32, dampingFraction: 0.8)) { model.swapStations() }
                    } label: {
                        Image(systemName: "arrow.left.arrow.right")
                            .font(.system(size: 14, weight: .bold))
                            .foregroundStyle(app.accentColor)
                            .frame(width: 36, height: 36)
                            .background { GlassSurface(shape: Circle(), interactive: true, clear: true) }
                    }
                    .buttonStyle(.plain)
                    .accessibilityLabel("交换出发站和到达站")
                    stationSelector(title: "到达站", station: model.toStation, icon: "mappin.and.ellipse", tint: Color(hex: 0xE11D48)) {
                        pickerTarget = .to
                    }
                }

                Divider().opacity(0.5)

                HStack(spacing: 12) {
                    IconBadge(icon: "calendar", color: Color(hex: 0x2563EB), size: 34)
                    VStack(alignment: .leading, spacing: 1) {
                        Text("乘车日期").font(.subheadline.weight(.semibold))
                        Text("可查询今天起 15 天内的车次").font(.caption2).foregroundStyle(.secondary)
                    }
                    Spacer(minLength: 6)
                    DatePicker("", selection: $model.date, in: dateRange, displayedComponents: .date)
                        .labelsHidden()
                        .environment(\.timeZone, CampusTime.zone)
                        .environment(\.locale, Locale(identifier: "zh_CN"))
                }

                Divider().opacity(0.5)

                HStack(spacing: 12) {
                    IconBadge(icon: "graduationcap.fill", color: Color(hex: 0x7C3AED), size: 34)
                    VStack(alignment: .leading, spacing: 1) {
                        Text("学生票").font(.subheadline.weight(.semibold))
                        Text("开启后按学生票查询余票（purpose_codes=0X00）").font(.caption2).foregroundStyle(.secondary)
                    }
                    Spacer(minLength: 6)
                    Toggle("", isOn: $model.studentTicket).labelsHidden().tint(app.accentColor)
                }

                Button {
                    Task { await model.search() }
                } label: {
                    HStack(spacing: 8) {
                        if model.loading { ProgressView().tint(.white) }
                        Image(systemName: "magnifyingglass")
                        Text(model.loading ? "正在查询…" : "查询余票")
                    }
                }
                .buttonStyle(PrimaryButtonStyle(color: app.accentColor))
                .disabled(!model.canSearch)
                .opacity(model.canSearch ? 1 : 0.6)
            }
        }
    }

    private func stationSelector(title: String, station: TrainStation?, icon: String, tint: Color, action: @escaping () -> Void) -> some View {
        Button(action: action) {
            VStack(alignment: .leading, spacing: 4) {
                HStack(spacing: 4) {
                    Image(systemName: icon).font(.system(size: 10)).foregroundStyle(tint)
                    Text(title).font(.caption2).foregroundStyle(.secondary)
                }
                HStack(spacing: 4) {
                    Text(station?.name ?? "请选择")
                        .font(.system(size: 20, weight: .heavy, design: .rounded))
                        .foregroundStyle(station == nil ? Color.secondary : Color.primary)
                        .lineLimit(1)
                        .minimumScaleFactor(0.6)
                    Spacer(minLength: 0)
                    Image(systemName: "chevron.down").font(.system(size: 10, weight: .bold)).foregroundStyle(.tertiary)
                }
            }
            .padding(.horizontal, 12)
            .padding(.vertical, 10)
            .frame(maxWidth: .infinity, alignment: .leading)
            .background { GlassSurface(shape: RoundedRectangle(cornerRadius: 16, style: .continuous), clear: true) }
            .contentShape(RoundedRectangle(cornerRadius: 16, style: .continuous))
        }
        .buttonStyle(.plain)
    }

    // MARK: 状态卡片

    private var introCard: some View {
        GlassCard(padding: 18, cornerRadius: 24) {
            VStack(spacing: 12) {
                IconBadge(icon: "tram.fill", color: app.accentColor, size: 58)
                Text("12306 实时余票查询").font(.headline)
                Text("选好出发站、到达站和乘车日期，就能查看当天实时余票与席别。\n只读公众查询：不登录 12306、不保存乘客信息、不发起下单。")
                    .font(.caption)
                    .foregroundStyle(.secondary)
                    .multilineTextAlignment(.center)
                    .lineSpacing(3)
            }
            .frame(maxWidth: .infinity)
        }
    }

    private var loadingCard: some View {
        GlassCard(padding: 18, cornerRadius: 24) {
            HStack(spacing: 12) {
                ProgressView()
                Text("正在查询 12306 实时余票…").font(.subheadline).foregroundStyle(.secondary)
                Spacer()
            }
        }
    }

    private func errorCard(_ message: String) -> some View {
        GlassCard(padding: 16, cornerRadius: 24) {
            VStack(alignment: .leading, spacing: 10) {
                HStack(alignment: .top, spacing: 10) {
                    Image(systemName: "exclamationmark.triangle.fill").foregroundStyle(Color(hex: 0xE8710A))
                    Text(message).font(.subheadline).fixedSize(horizontal: false, vertical: true)
                    Spacer(minLength: 0)
                }
                Button {
                    Task { await model.search() }
                } label: {
                    Text("重新查询").font(.footnote.weight(.bold)).foregroundStyle(app.accentColor)
                }
                .buttonStyle(.plain)
                .disabled(!model.canSearch)
            }
        }
    }

    // MARK: 查询结果

    private var resultsSection: some View {
        VStack(alignment: .leading, spacing: 10) {
            HStack(alignment: .firstTextBaseline) {
                Text("查询结果").font(.system(size: 19, weight: .bold, design: .rounded))
                Text("\(model.tickets.count) 趟").font(.footnote).foregroundStyle(.secondary)
                Spacer()
                Text(summaryLine).font(.caption).foregroundStyle(.secondary).lineLimit(1)
            }
            if model.tickets.isEmpty {
                GlassCard(padding: 18, cornerRadius: 24) {
                    VStack(spacing: 8) {
                        IconBadge(icon: "tram", color: .secondary, size: 48)
                        Text("没有找到符合条件的车次").font(.subheadline.weight(.semibold))
                        Text("可以更换日期、出发站或到达站后再试；部分车次可能已停运或不在预售期内。")
                            .font(.caption).foregroundStyle(.secondary).multilineTextAlignment(.center)
                    }
                    .frame(maxWidth: .infinity)
                }
            } else {
                ForEach(model.tickets) { ticket in
                    TrainTicketCard(ticket: ticket, accent: app.accentColor)
                }
                Text("余票与票价以铁路12306官方为准；本页仅提供余票查询，不提供购票服务。")
                    .font(.caption2).foregroundStyle(.tertiary).padding(.horizontal, 4)
            }
        }
    }

    private var summaryLine: String {
        let from = model.fromStation?.name ?? "?"
        let to = model.toStation?.name ?? "?"
        let c = CampusTime.components(model.date)
        return "\(String(format: "%02d-%02d", c.month ?? 0, c.day ?? 0)) \(from)→\(to)"
    }
}

// MARK: - 车次卡片

struct TrainTicketCard: View {
    let ticket: TrainTicket
    let accent: Color

    var body: some View {
        GlassCard(padding: 14, cornerRadius: 22) {
            VStack(alignment: .leading, spacing: 10) {
                HStack(spacing: 8) {
                    Text(ticket.trainCode)
                        .font(.system(size: 18, weight: .heavy, design: .rounded))
                    Pill(text: TrainTicketFormatting.trainTypeLabel(ticket.trainCode), color: accent)
                    if ticket.bookable {
                        Pill(text: "可预订", icon: "checkmark.circle.fill", color: Color(hex: 0x16A34A))
                    } else {
                        Pill(text: ticket.purchaseHint.isEmpty ? "暂不可购" : ticket.purchaseHint, color: .secondary)
                    }
                    Spacer(minLength: 0)
                    if !ticket.trainNo.isEmpty {
                        Text(ticket.trainNo).font(.system(size: 10, design: .monospaced)).foregroundStyle(.tertiary).lineLimit(1)
                    }
                }

                HStack(alignment: .center, spacing: 6) {
                    VStack(alignment: .leading, spacing: 2) {
                        Text(ticket.departTime)
                            .font(.system(size: 24, weight: .heavy, design: .rounded))
                            .monospacedDigit()
                        Text(ticket.fromStation).font(.footnote.weight(.semibold)).foregroundStyle(.secondary).lineLimit(1)
                    }
                    .frame(minWidth: 70, alignment: .leading)

                    VStack(spacing: 4) {
                        Text(TrainTicketFormatting.formatTrainDuration(ticket.duration))
                            .font(.system(size: 11, weight: .medium))
                            .foregroundStyle(.secondary)
                        HStack(spacing: 2) {
                            Rectangle().fill(Color.secondary.opacity(0.35)).frame(height: 1)
                            Image(systemName: "chevron.right").font(.system(size: 8, weight: .bold)).foregroundStyle(.secondary)
                        }
                        Text("历时").font(.system(size: 9)).foregroundStyle(.tertiary)
                    }
                    .frame(maxWidth: .infinity)

                    VStack(alignment: .trailing, spacing: 2) {
                        HStack(alignment: .top, spacing: 3) {
                            Text(ticket.arriveTime)
                                .font(.system(size: 24, weight: .heavy, design: .rounded))
                                .monospacedDigit()
                            if ticket.arriveDayOffset > 0 {
                                Text("+\(ticket.arriveDayOffset)天")
                                    .font(.system(size: 9, weight: .bold))
                                    .foregroundStyle(Color(hex: 0xE8710A))
                                    .padding(.top, 3)
                            }
                        }
                        Text(ticket.toStation).font(.footnote.weight(.semibold)).foregroundStyle(.secondary).lineLimit(1)
                    }
                    .frame(minWidth: 70, alignment: .trailing)
                }

                if !ticket.seats.isEmpty {
                    LazyVGrid(columns: [GridItem(.adaptive(minimum: 72), spacing: 6, alignment: .leading)], alignment: .leading, spacing: 6) {
                        ForEach(ticket.seats) { seat in
                            VStack(spacing: 1) {
                                Text(seat.label).font(.system(size: 9, weight: .medium)).foregroundStyle(.secondary)
                                Text(seat.availability)
                                    .font(.system(size: 12, weight: .bold, design: .rounded))
                                    .foregroundStyle(seat.isAvailable ? Color(hex: 0x16A34A) : Color.secondary)
                                    .lineLimit(1)
                                    .minimumScaleFactor(0.7)
                            }
                            .frame(maxWidth: .infinity)
                            .padding(.vertical, 5)
                            .background(
                                RoundedRectangle(cornerRadius: 9, style: .continuous)
                                    .fill((seat.isAvailable ? Color(hex: 0x16A34A) : Color.secondary).opacity(0.09))
                            )
                        }
                    }
                }

                if ticket.startStation != ticket.fromStation || ticket.endStation != ticket.toStation {
                    Text("始发 \(ticket.startStation) · 终到 \(ticket.endStation)")
                        .font(.caption2).foregroundStyle(.tertiary).lineLimit(1)
                }
            }
        }
    }
}

// MARK: - 车站选择

struct StationPickerSheet: View {
    @Environment(\.dismiss) private var dismiss
    let title: String
    let exclude: TrainStation?
    let onPick: (TrainStation) -> Void

    @State private var query = ""

    private var allStations: [TrainStation] { TrainClient.stations }

    private var filtered: [TrainStation] {
        let list = TrainTicketFormatting.filterStations(allStations, query: query)
        return list.filter { $0.telecode != exclude?.telecode }
    }

    private var shown: [TrainStation] { Array(filtered.prefix(150)) }

    var body: some View {
        NavigationStack {
            ZStack {
                AppBackdrop().ignoresSafeArea()
                VStack(spacing: 0) {
                    HStack(spacing: 8) {
                        Image(systemName: "magnifyingglass").foregroundStyle(.secondary)
                        TextField("站名 / 全拼 / 简拼，如 jax → 吉安西", text: $query)
                            .textInputAutocapitalization(.never)
                            .autocorrectionDisabled()
                            .font(.subheadline)
                        if !query.isEmpty {
                            Button { query = "" } label: {
                                Image(systemName: "xmark.circle.fill").foregroundStyle(.secondary)
                            }
                            .buttonStyle(.plain)
                        }
                    }
                    .padding(.horizontal, 14)
                    .padding(.vertical, 10)
                    .background { GlassSurface(shape: Capsule(style: .continuous), clear: true) }
                    .padding(.horizontal, 16)
                    .padding(.top, 8)
                    .padding(.bottom, 6)

                    Text(query.trimmed.isEmpty
                         ? "共 \(allStations.count) 个车站，输入关键字筛选（支持站名、全拼、简拼与电报码）"
                         : "找到 \(filtered.count) 个车站" + (filtered.count > shown.count ? "，仅显示前 \(shown.count) 个" : ""))
                        .font(.caption2).foregroundStyle(.tertiary)
                        .frame(maxWidth: .infinity, alignment: .leading)
                        .padding(.horizontal, 20)
                        .padding(.bottom, 6)

                    ScrollView {
                        LazyVStack(spacing: 0) {
                            ForEach(shown) { station in
                                Button {
                                    onPick(station)
                                    dismiss()
                                } label: {
                                    HStack(spacing: 10) {
                                        VStack(alignment: .leading, spacing: 2) {
                                            Text(station.name).font(.subheadline.weight(.semibold)).foregroundStyle(.primary)
                                            Text("\(station.pinyin) · \(station.shortPinyin) · \(station.telecode)")
                                                .font(.caption2).foregroundStyle(.secondary).lineLimit(1)
                                        }
                                        Spacer(minLength: 4)
                                        Image(systemName: "chevron.right").font(.caption2.weight(.semibold)).foregroundStyle(.tertiary)
                                    }
                                    .padding(.horizontal, 18)
                                    .padding(.vertical, 10)
                                    .contentShape(Rectangle())
                                }
                                .buttonStyle(.plain)
                            }
                            if filtered.isEmpty {
                                VStack(spacing: 8) {
                                    IconBadge(icon: "magnifyingglass", color: .secondary, size: 46)
                                    Text("没有找到匹配的车站").font(.subheadline.weight(.semibold))
                                    Text("试试输入完整的站名或拼音首字母，例如 jianxi / jax").font(.caption).foregroundStyle(.secondary)
                                }
                                .padding(.top, 40)
                            }
                        }
                        .padding(.bottom, 24)
                    }
                    .scrollDismissesKeyboard(.immediately)
                }
            }
            .navigationTitle(title)
            .navigationBarTitleDisplayMode(.inline)
            .toolbar(.visible, for: .navigationBar)
            .toolbar {
                ToolbarItem(placement: .topBarLeading) {
                    Button("取消") { dismiss() }
                }
            }
        }
    }
}
