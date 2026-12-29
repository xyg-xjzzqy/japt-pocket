import SwiftUI
import UIKit

/// 宿舍电费：完美校园「智能水电」免登录查询（学号绑定房间 / 房间验证码），
/// 展示剩余电量、今日用电、单价、日均与预计可用天数、近 7 天日耗电、全部绑定电表与同宿舍预付费水表。
struct ElectricityView: View {
    @EnvironmentObject private var app: AppModel
    @StateObject private var model = ElectricityModel()

    var body: some View {
        ZStack {
            AppBackdrop().ignoresSafeArea()
            ScrollView {
                VStack(alignment: .leading, spacing: 14) {
                    headerCard
                    configCard
                    if let err = model.errorMessage { banner(err, isError: true) }
                    if let info = model.infoMessage { banner(info, isError: false) }
                    if model.loading { loadingCard }
                    if let snap = model.snapshot, let latest = snap.latest {
                        balanceCard(snap, latest)
                        if !snap.weeklyDailyUses.isEmpty { weeklyCard(snap.weeklyDailyUses, title: "近 7 天日耗电") }
                        if !snap.boundMeters.isEmpty { metersSection(snap) }
                        if let w = snap.waterMeter { waterCard(w) }
                        if snap.history.count > 1 { historyCard(snap.history) }
                        refreshButton
                    } else if !model.loading {
                        emptyHintCard
                    }
                    footnote
                }
                .padding(.horizontal, 16)
                .padding(.top, 6)
                .padding(.bottom, 28)
            }
            .scrollDismissesKeyboard(.immediately)
        }
        .navigationTitle("宿舍电费")
        .navigationBarTitleDisplayMode(.inline)
        .toolbar(.visible, for: .navigationBar)
        .onAppear { model.prefill(account: app.session.casAccount) }
        .refreshable { await model.refresh() }
    }

    // MARK: - 顶部与配置

    private var headerCard: some View {
        GlassCard(padding: 18, cornerRadius: 24) {
            HStack(spacing: 14) {
                IconBadge(icon: "bolt.fill", color: Color(hex: 0xF59E0B), size: 52)
                VStack(alignment: .leading, spacing: 3) {
                    Text("宿舍电费").font(.system(size: 19, weight: .heavy, design: .rounded))
                    Text("完美校园 · 智能水电免登录查询：用学号读取已绑定宿舍的电表读数、近 7 天日耗电与同宿舍水表。")
                        .font(.caption).foregroundStyle(.secondary).fixedSize(horizontal: false, vertical: true)
                }
                Spacer(minLength: 0)
            }
        }
    }

    private var configCard: some View {
        GlassCard(padding: 16, cornerRadius: 24) {
            VStack(alignment: .leading, spacing: 12) {
                HStack(spacing: 8) {
                    Pill(text: "吉安职业技术学院", icon: "building.columns.fill", color: app.accentColor)
                    Pill(text: "学校编码 3109", color: Color(hex: 0x0891B2))
                    Spacer(minLength: 0)
                }
                HStack(spacing: 12) {
                    IconBadge(icon: "person.text.rectangle.fill", color: app.accentColor, size: 34)
                    TextField("学号（完美校园绑定的学号）", text: $model.accountInput)
                        .keyboardType(.numbersAndPunctuation)
                        .textInputAutocapitalization(.never)
                        .autocorrectionDisabled()
                        .font(.subheadline.weight(.semibold))
                        .onChange(of: model.accountInput) { _, v in
                            let t = String(v.filter { !$0.isWhitespace }.prefix(20))
                            if t != v { model.accountInput = t }
                        }
                    if !model.accountInput.isEmpty {
                        Button { model.accountInput = "" } label: { Image(systemName: "xmark.circle.fill").foregroundStyle(.secondary) }.buttonStyle(.plain)
                    }
                }
                .padding(.horizontal, 12).padding(.vertical, 10)
                .background { GlassSurface(shape: RoundedRectangle(cornerRadius: 14, style: .continuous), clear: true) }

                HStack(spacing: 12) {
                    IconBadge(icon: "door.left.hand.open", color: Color(hex: 0x0891B2), size: 34)
                    TextField("房间验证码 roomverify（选填）", text: $model.roomVerifyInput)
                        .textInputAutocapitalization(.never)
                        .autocorrectionDisabled()
                        .font(.subheadline.weight(.semibold))
                        .onChange(of: model.roomVerifyInput) { _, v in
                            let t = String(v.filter { !$0.isWhitespace }.prefix(64))
                            if t != v { model.roomVerifyInput = t }
                        }
                    if !model.roomVerifyInput.isEmpty {
                        Button { model.roomVerifyInput = "" } label: { Image(systemName: "xmark.circle.fill").foregroundStyle(.secondary) }.buttonStyle(.plain)
                    }
                }
                .padding(.horizontal, 12).padding(.vertical, 10)
                .background { GlassSurface(shape: RoundedRectangle(cornerRadius: 14, style: .continuous), clear: true) }

                Button {
                    Task { await model.saveAndRefresh() }
                } label: {
                    HStack(spacing: 8) {
                        if model.loading { ProgressView().tint(.white) } else { Image(systemName: "magnifyingglass") }
                        Text(model.loading ? (model.progress ?? "正在查询…") : "保存并查询电费")
                    }
                }
                .buttonStyle(PrimaryButtonStyle(color: app.accentColor))
                .disabled(model.loading)
                .opacity(model.loading ? 0.75 : 1)

                Text("只读查询：学号走 getbindroom → h5_getstuindexpage 读取完美校园「智能水电」已绑定的宿舍；不会绑定/修改任何房间，也不会发起充值。未填学号时可直接用房间验证码查单个房间。")
                    .font(.caption2).foregroundStyle(.tertiary).fixedSize(horizontal: false, vertical: true)
            }
        }
    }

    private var loadingCard: some View {
        HStack(spacing: 10) {
            ProgressView()
            Text(model.progress ?? "正在查询…").font(.footnote.weight(.medium)).foregroundStyle(app.accentColor)
            Spacer(minLength: 0)
        }
        .padding(.horizontal, 14).padding(.vertical, 11)
        .background(RoundedRectangle(cornerRadius: 16, style: .continuous).fill(app.accentColor.opacity(0.08)))
    }

    // MARK: - 余额主卡

    private func balanceCard(_ snap: ElectricitySnapshot, _ latest: ElectricityReading) -> some View {
        GlassCard(padding: 18, cornerRadius: 26) {
            VStack(alignment: .leading, spacing: 12) {
                HStack(spacing: 8) {
                    Pill(text: latest.roomFullName.isEmpty ? (snap.config.roomDisplayName.isEmpty ? "当前房间" : snap.config.roomDisplayName) : latest.roomFullName, icon: "house.fill", color: app.accentColor)
                    if !latest.lineStatusLabel.isEmpty {
                        Pill(text: latest.lineStatusLabel, color: latest.lineStatusLabel.contains("断") ? Color(hex: 0xD93025) : Color(hex: 0x16A34A))
                    }
                    Spacer(minLength: 0)
                }
                VStack(alignment: .leading, spacing: 2) {
                    HStack(alignment: .firstTextBaseline, spacing: 6) {
                        Text(String(format: "%.2f", latest.remainingKwh))
                            .font(.system(size: 46, weight: .heavy, design: .rounded))
                            .foregroundStyle(snap.isLowBalance ? Color(hex: 0xD93025) : app.accentColor)
                            .minimumScaleFactor(0.5).lineLimit(1)
                        Text("度").font(.title3.weight(.bold)).foregroundStyle(.secondary)
                    }
                    Text("剩余电量").font(.caption).foregroundStyle(.secondary)
                }
                if snap.isLowBalance {
                    HStack(spacing: 6) {
                        Image(systemName: "exclamationmark.triangle.fill")
                        Text(String(format: "余额偏低：不高于 %.0f 度，请及时充值", snap.config.lowBalanceThreshold)).font(.caption.weight(.semibold))
                    }
                    .foregroundStyle(Color(hex: 0xD93025))
                    .padding(.horizontal, 10).padding(.vertical, 7)
                    .background(RoundedRectangle(cornerRadius: 12, style: .continuous).fill(Color(hex: 0xD93025).opacity(0.08)))
                }
                HStack(alignment: .top, spacing: 0) {
                    metric(latest.todayUseKwh.map { String(format: "%.2f", $0) + "度" } ?? "—", "今日用电")
                    metric(latest.unitPriceYuan.map { String(format: "¥%.3f", $0) } ?? "—", "单价")
                    metric(snap.dailyAverageKwh().map { String(format: "%.2f", $0) + "度" } ?? "—", "日均用电")
                    metric(snap.estimatedDaysLeft().map { "约 \($0) 天" } ?? "—", "预计可用")
                }
                HStack {
                    Text("更新于 \(timeText(snap.updatedAtMillis)) · 来源：\(latest.sourceLabel)").font(.caption2).foregroundStyle(.tertiary)
                    Spacer(minLength: 4)
                    Button {
                        if let u = URL(string: SchoolConfig.wanxiaoDormRechargeURL) {
                            UIApplication.shared.open(u)
                        }
                    } label: {
                        Label("支付宝充值", systemImage: "bolt.circle.fill")
                            .font(.caption.weight(.bold))
                            .foregroundStyle(.white)
                            .padding(.horizontal, 12).padding(.vertical, 6)
                            .background(Capsule().fill(app.accentColor))
                    }
                    .buttonStyle(.plain)
                }
            }
        }
    }

    private func metric(_ value: String, _ label: String) -> some View {
        VStack(alignment: .leading, spacing: 2) {
            Text(value)
                .font(.system(size: 15, weight: .heavy, design: .rounded))
                .monospacedDigit()
                .lineLimit(1).minimumScaleFactor(0.6)
            Text(label).font(.caption2).foregroundStyle(.secondary).lineLimit(1)
        }
        .frame(maxWidth: .infinity, alignment: .leading)
    }

    // MARK: - 近 7 天日耗电 / 用水

    private func weeklyCard(_ uses: [DailyElectricUse], title: String, unit: String = "度") -> some View {
        let maxV = max(uses.map { $0.dayUseKwh }.max() ?? 0, 0.01)
        return GlassCard(padding: 16, cornerRadius: 24) {
            VStack(alignment: .leading, spacing: 10) {
                HStack {
                    Text(title).font(.subheadline.weight(.bold))
                    Spacer()
                    Text(String(format: "合计 %.2f %@", uses.reduce(0) { $0 + max(0, $1.dayUseKwh) }, unit)).font(.caption2).foregroundStyle(.secondary)
                }
                ForEach(uses) { u in
                    HStack(spacing: 8) {
                        Text(shortDate(u.dayDate)).font(.caption2).foregroundStyle(.secondary).frame(width: 44, alignment: .leading).lineLimit(1)
                        Text(u.weekday).font(.caption2).foregroundStyle(.tertiary).frame(width: 30, alignment: .leading).lineLimit(1)
                        GeometryReader { geo in
                            ZStack(alignment: .leading) {
                                Capsule().fill(Color.primary.opacity(0.06))
                                Capsule()
                                    .fill(LinearGradient(colors: [Color(hex: 0xF59E0B), app.accentColor], startPoint: .leading, endPoint: .trailing))
                                    .frame(width: max(4, geo.size.width * CGFloat(max(0, u.dayUseKwh) / maxV)))
                            }
                        }
                        .frame(height: 8)
                        Text(String(format: "%.2f", u.dayUseKwh)).font(.caption.weight(.semibold)).monospacedDigit().frame(width: 52, alignment: .trailing)
                    }
                }
            }
        }
    }

    // MARK: - 绑定电表

    private func metersSection(_ snap: ElectricitySnapshot) -> some View {
        VStack(alignment: .leading, spacing: 10) {
            SectionHeader(title: "绑定的宿舍电表", trailing: "\(snap.boundMeters.count) 块")
            ForEach(snap.boundMeters) { m in
                let active = m.roomVerify == snap.config.roomVerify
                Button {
                    Task { await model.selectMeter(m) }
                } label: {
                    GlassCard(padding: 14, cornerRadius: 22) {
                        HStack(alignment: .center, spacing: 10) {
                            IconBadge(icon: "bolt.fill", color: active ? Color(hex: 0xF59E0B) : .secondary, size: 40)
                            VStack(alignment: .leading, spacing: 3) {
                                Text(m.roomName).font(.subheadline.weight(.semibold)).foregroundStyle(.primary).lineLimit(1)
                                Text([m.deviceName.isEmpty ? nil : m.deviceName, m.statusLabel.isEmpty ? nil : m.statusLabel].compactMap { $0 }.joined(separator: " · "))
                                    .font(.caption2).foregroundStyle(.secondary).lineLimit(1)
                            }
                            Spacer(minLength: 4)
                            VStack(alignment: .trailing, spacing: 2) {
                                Text(m.remainingKwh.map { String(format: "%.2f 度", $0) } ?? "—")
                                    .font(.system(size: 15, weight: .heavy, design: .rounded))
                                    .foregroundStyle(active ? app.accentColor : .primary)
                                if let t = m.todayUseKwh {
                                    Text(String(format: "今日 %.2f 度", t)).font(.caption2).foregroundStyle(.secondary)
                                }
                            }
                            if active {
                                Pill(text: "当前", color: Color(hex: 0x16A34A))
                            } else {
                                Image(systemName: "chevron.right").font(.caption.weight(.semibold)).foregroundStyle(.tertiary)
                            }
                        }
                    }
                }
                .buttonStyle(.plain)
                .disabled(model.loading)
            }
            Text("同一学号可能绑定多个房间或多块电表（含空调表）；点按其它电表即可切换当前查看的宿舍，数据会重新从完美校园读取。")
                .font(.caption2).foregroundStyle(.tertiary).fixedSize(horizontal: false, vertical: true)
        }
    }

    // MARK: - 同宿舍预付费水表

    private func waterCard(_ w: DormWaterMeter) -> some View {
        VStack(alignment: .leading, spacing: 10) {
            SectionHeader(title: "同宿舍预付费水表")
            GlassCard(padding: 16, cornerRadius: 24) {
                VStack(alignment: .leading, spacing: 12) {
                    HStack(spacing: 8) {
                        Pill(text: w.deviceName.isEmpty ? "水表" : w.deviceName, icon: "drop.fill", color: Color(hex: 0x0891B2))
                        if !w.statusLabel.isEmpty { Pill(text: w.statusLabel, color: Color(hex: 0x16A34A)) }
                        Spacer(minLength: 0)
                    }
                    HStack(alignment: .firstTextBaseline, spacing: 6) {
                        Text(String(format: "%.2f", w.remainingTons)).font(.system(size: 30, weight: .heavy, design: .rounded)).foregroundStyle(Color(hex: 0x0891B2))
                        Text("吨").font(.subheadline.weight(.bold)).foregroundStyle(.secondary)
                    }
                    Text("剩余水量").font(.caption).foregroundStyle(.secondary)
                    HStack(alignment: .top, spacing: 0) {
                        metric(w.todayUseTons.map { String(format: "%.2f", $0) + "吨" } ?? "—", "今日用水")
                        metric(w.unitPriceYuan.map { String(format: "¥%.3f", $0) } ?? "—", "单价")
                        Spacer(minLength: 0)
                    }
                }
            }
            if !w.weeklyDailyUses.isEmpty {
                weeklyCard(w.weeklyDailyUses, title: "水表近 7 天日用水", unit: "吨")
            }
        }
    }

    // MARK: - 本地抄表历史

    private func historyCard(_ history: [ElectricityReading]) -> some View {
        let rows = Array(history.suffix(10).reversed())
        return VStack(alignment: .leading, spacing: 10) {
            SectionHeader(title: "本地抄表记录", trailing: "最近 \(rows.count) 条")
            GlassCard(padding: 4, cornerRadius: 24) {
                VStack(spacing: 0) {
                    ForEach(Array(rows.enumerated()), id: \.offset) { idx, r in
                        HStack(alignment: .center, spacing: 10) {
                            IconBadge(icon: "bolt.fill", color: Color(hex: 0xF59E0B), size: 32)
                            VStack(alignment: .leading, spacing: 2) {
                                Text(r.dateKey).font(.subheadline.weight(.semibold)).monospacedDigit()
                                Text("\(timeText(Double(r.timestampMillis) / 1000)) 抄表" + (r.todayUseKwh.map { String(format: " · 当日 %.2f 度", $0) } ?? "")).font(.caption2).foregroundStyle(.secondary).lineLimit(1)
                            }
                            Spacer(minLength: 4)
                            Text(String(format: "%.2f 度", r.remainingKwh)).font(.system(size: 15, weight: .heavy, design: .rounded)).foregroundStyle(app.accentColor)
                        }
                        .padding(.horizontal, 14).padding(.vertical, 10)
                        if idx != rows.count - 1 { Divider().opacity(0.5).padding(.leading, 62) }
                    }
                }
            }
            Text("同一电表每天保留最近一次抄表；只统计相邻两次间隔 0.2～30 天且电量下降的区间来估算日均，充值导致的电量跳升会被忽略。")
                .font(.caption2).foregroundStyle(.tertiary).fixedSize(horizontal: false, vertical: true)
        }
    }

    // MARK: - 其它

    private var refreshButton: some View {
        Button {
            Task { await model.refresh() }
        } label: {
            HStack(spacing: 6) {
                if model.loading { ProgressView().controlSize(.small) } else { Image(systemName: "arrow.clockwise") }
                Text(model.loading ? "正在刷新…" : "刷新电费")
            }
            .font(.footnote.weight(.bold))
            .foregroundStyle(app.accentColor)
            .frame(maxWidth: .infinity)
            .padding(.vertical, 12)
            .background(Capsule().fill(app.accentColor.opacity(0.10)))
        }
        .buttonStyle(.plain)
        .disabled(model.loading)
    }

    private var emptyHintCard: some View {
        GlassCard(padding: 16, cornerRadius: 22) {
            HStack(spacing: 12) {
                IconBadge(icon: "bolt.slash.fill", color: .secondary, size: 40)
                VStack(alignment: .leading, spacing: 2) {
                    Text("还没有电费数据").font(.subheadline.weight(.semibold))
                    Text("填写学号后点「保存并查询电费」。首次会依次读取学号绑定的宿舍与每块电表的读数，请稍候。")
                        .font(.caption).foregroundStyle(.secondary).fixedSize(horizontal: false, vertical: true)
                }
                Spacer(minLength: 0)
            }
        }
    }

    private var footnote: some View {
        Text("数据来自完美校园「智能水电」公开查询接口（与学号在完美校园中绑定的宿舍一致）；本页只读，不负责充值。若学号查不到绑定宿舍，请先在完美校园「智能水电」中绑定，或向宿管确认房间验证码后直接填写查询。")
            .font(.caption2).foregroundStyle(.tertiary).fixedSize(horizontal: false, vertical: true)
            .padding(.horizontal, 4)
    }

    private func banner(_ text: String, isError: Bool) -> some View {
        HStack(alignment: .top, spacing: 8) {
            Image(systemName: isError ? "exclamationmark.triangle.fill" : "checkmark.circle.fill")
            Text(text).font(.footnote.weight(.medium)).fixedSize(horizontal: false, vertical: true)
            Spacer(minLength: 4)
            Button { model.clearMessages() } label: { Image(systemName: "xmark") }.buttonStyle(.plain)
        }
        .foregroundStyle(isError ? Color(hex: 0xD93025) : Color(hex: 0x16A34A))
        .padding(.horizontal, 14).padding(.vertical, 10)
        .frame(maxWidth: .infinity, alignment: .leading)
        .background(RoundedRectangle(cornerRadius: 16, style: .continuous).fill((isError ? Color(hex: 0xD93025) : Color(hex: 0x16A34A)).opacity(0.09)))
    }

    private func shortDate(_ raw: String) -> String {
        let t = raw.trimmed
        return t.count >= 5 ? String(t.suffix(5)) : t
    }

    private func timeText(_ ts: Double) -> String {
        guard ts > 0 else { return "—" }
        let c = CampusTime.calendar.dateComponents([.month, .day, .hour, .minute], from: Date(timeIntervalSince1970: ts))
        return String(format: "%02d-%02d %02d:%02d", c.month ?? 0, c.day ?? 0, c.hour ?? 0, c.minute ?? 0)
    }
}
