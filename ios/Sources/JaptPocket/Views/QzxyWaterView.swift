import SwiftUI
import UIKit

/// 趣智热水：手机号短信登录、钱包/校园卡/账单、设备 MAC 查询绑定、云端设备启停与结算。
/// 注：蓝牙 BLE 直连出水（isBle 设备）暂未移植，本页仅支持云端设备（tcpDevice）。
struct QzxyWaterView: View {
    @EnvironmentObject private var app: AppModel
    @StateObject private var model = QzxyModel()
    @State private var macInput = ""
    @State private var showLogoutConfirm = false
    @State private var bleSheetDevice: QzxyDevice?
    @State private var showBleScan = false
    @State private var showQrScanner = false

    var body: some View {
        ZStack {
            AppBackdrop().ignoresSafeArea()
            ScrollView {
                VStack(alignment: .leading, spacing: 14) {
                    if !model.isLoggedIn {
                        loginSection
                    } else {
                        dashboardSection
                    }
                }
                .padding(.horizontal, 16)
                .padding(.top, 6)
                .padding(.bottom, 28)
            }
            .scrollDismissesKeyboard(.immediately)
        }
        .navigationTitle("趣智热水")
        .navigationBarTitleDisplayMode(.inline)
        .toolbar(.visible, for: .navigationBar)
        .task {
            if model.isLoggedIn && model.wallet == nil {
                await model.refreshAll()
            }
        }
        .alert("退出趣智账号", isPresented: $showLogoutConfirm) {
            Button("取消", role: .cancel) {}
            Button("退出", role: .destructive) {
                withAnimation { model.logout() }
            }
        } message: {
            Text("退出后将清除本机保存的趣智登录状态、设备列表、钱包与订单缓存。")
        }
        .sheet(item: $bleSheetDevice) { device in
            QzxyBleSheet(model: model, device: device)
                .environmentObject(app)
                .presentationDetents([.large])
                .presentationDragIndicator(.visible)
        }
        .sheet(isPresented: $showBleScan) {
            QzxyBleScanSheet(model: model)
                .environmentObject(app)
                .presentationDetents([.large])
                .presentationDragIndicator(.visible)
        }
        .sheet(isPresented: $showQrScanner) {
            QrScannerSheet(title: "扫描趣智设备二维码", hint: "对准水表贴纸上的二维码") { code in
                macInput = code
                Task {
                    await model.lookupDevice(rawInput: code)
                    if model.errorMessage == nil { macInput = "" }
                }
            }
        }
    }

    // MARK: - 登录

    private var loginSection: some View {
        VStack(alignment: .leading, spacing: 14) {
            GlassCard(padding: 18, cornerRadius: 24) {
                HStack(spacing: 14) {
                    IconBadge(icon: "drop.fill", color: Color(hex: 0x0891B2), size: 52)
                    VStack(alignment: .leading, spacing: 3) {
                        Text("趣智热水").font(.system(size: 19, weight: .heavy, design: .rounded))
                        Text("手机号 + 短信验证码登录趣智校园账号，查看钱包、账单并控制云端热水设备")
                            .font(.caption).foregroundStyle(.secondary).fixedSize(horizontal: false, vertical: true)
                    }
                    Spacer(minLength: 0)
                }
            }

            GlassCard(padding: 4, cornerRadius: 24) {
                VStack(spacing: 0) {
                    HStack(spacing: 12) {
                        IconBadge(icon: "iphone", color: app.accentColor, size: 34)
                        TextField("手机号", text: $model.phone)
                            .keyboardType(.numberPad)
                            .textContentType(.telephoneNumber)
                            .font(.subheadline.weight(.semibold))
                            .onChange(of: model.phone) { _, v in
                                let digits = String(v.filter { $0.isNumber }.prefix(11))
                                if digits != v { model.phone = digits }
                            }
                    }
                    .padding(.horizontal, 14)
                    .padding(.vertical, 12)
                    Divider().opacity(0.5).padding(.leading, 16)
                    HStack(spacing: 12) {
                        IconBadge(icon: "key.fill", color: Color(hex: 0x7C3AED), size: 34)
                        TextField("短信验证码", text: $model.smsCode)
                            .keyboardType(.numberPad)
                            .textContentType(.oneTimeCode)
                            .font(.subheadline.weight(.semibold))
                            .onChange(of: model.smsCode) { _, v in
                                let digits = String(v.filter { $0.isNumber }.prefix(8))
                                if digits != v { model.smsCode = digits }
                            }
                        Button {
                            Task { await model.sendCode() }
                        } label: {
                            HStack(spacing: 4) {
                                if model.busy == "code" { ProgressView().controlSize(.small) }
                                Text(model.smsCountdown > 0 ? "\(model.smsCountdown)s 后重发" : "获取验证码")
                            }
                            .font(.footnote.weight(.bold))
                            .foregroundStyle(model.canSendCode ? app.accentColor : Color.secondary)
                            .padding(.horizontal, 12).padding(.vertical, 8)
                            .background(Capsule().fill((model.canSendCode ? app.accentColor : Color.secondary).opacity(0.12)))
                        }
                        .buttonStyle(.plain)
                        .disabled(!model.canSendCode)
                    }
                    .padding(.horizontal, 14)
                    .padding(.vertical, 10)
                }
            }

            if let err = model.errorMessage { banner(err, isError: true) }
            if let info = model.infoMessage { banner(info, isError: false) }

            Button {
                Task { await model.login() }
            } label: {
                HStack(spacing: 8) {
                    if model.busy == "login" { ProgressView().tint(.white) }
                    Image(systemName: "person.crop.circle.badge.checkmark")
                    Text(model.busy == "login" ? "正在登录…" : "登录 / 注册并登录")
                }
            }
            .buttonStyle(PrimaryButtonStyle(color: app.accentColor))
            .disabled(!model.canLogin)
            .opacity(model.canLogin ? 1 : 0.6)

            GlassCard(padding: 16, cornerRadius: 22) {
                VStack(alignment: .leading, spacing: 10) {
                    ruleRow("1.circle.fill", "未注册的手机号验证通过后将自动注册并登录")
                    ruleRow("2.circle.fill", "登录后扫码或输入设备贴纸上的 12 位 MAC 地址即可绑定设备")
                    ruleRow("3.circle.fill", "云端设备可在 App 内直接启停结算；蓝牙水表（isBle）靠近后可通过「蓝牙开启」连接开阀，停止时自动关阀、采集消费数据、上传结算并写回清表")
                    ruleRow("lock.shield.fill", "登录凭证保存在系统钥匙串；所有请求直连趣智校园官方接口")
                }
            }
        }
    }

    // MARK: - 已登录主页

    @ViewBuilder private var dashboardSection: some View {
        headerCard
        walletCard
        if let active = model.activeOrder {
            activeOrderCard(active)
        }
        if let ble = model.bleActive {
            bleActiveCard(ble)
        }
        if let err = model.errorMessage { banner(err, isError: true) }
        if let info = model.infoMessage { banner(info, isError: false) }
        scanEntryButton
        deviceSection
        billsSection
        Button {
            Task { await model.refreshAll() }
        } label: {
            HStack(spacing: 6) {
                if model.busy == "refresh" { ProgressView().controlSize(.small) } else { Image(systemName: "arrow.clockwise") }
                Text(model.busy == "refresh" ? "正在刷新…" : "刷新余额、账单与设备状态")
            }
            .font(.footnote.weight(.bold))
            .foregroundStyle(app.accentColor)
            .frame(maxWidth: .infinity)
            .padding(.vertical, 12)
            .background(Capsule().fill(app.accentColor.opacity(0.10)))
        }
        .buttonStyle(.plain)
        .disabled(model.isBusy)
    }

    private var headerCard: some View {
        GlassCard(padding: 16, cornerRadius: 24) {
            HStack(spacing: 12) {
                IconBadge(icon: "drop.fill", color: Color(hex: 0x0891B2), size: 46)
                VStack(alignment: .leading, spacing: 3) {
                    Text(model.session?.schoolName.isEmpty == false ? (model.session?.schoolName ?? "趣智校园") : "趣智校园")
                        .font(.headline).lineLimit(1)
                    Text([model.session?.displayName ?? "", model.session?.maskedPhone ?? ""].filter { !$0.isEmpty }.joined(separator: " · "))
                        .font(.caption).foregroundStyle(.secondary).lineLimit(1)
                }
                Spacer(minLength: 4)
                Button("退出") { showLogoutConfirm = true }
                    .font(.caption.weight(.semibold))
                    .foregroundStyle(.secondary)
                    .padding(.horizontal, 12).padding(.vertical, 6)
                    .background(Capsule().fill(Color.primary.opacity(0.06)))
                    .buttonStyle(.plain)
            }
        }
    }

    private var walletCard: some View {
        let w = model.wallet
        return GlassCard(padding: 16, cornerRadius: 24) {
            VStack(alignment: .leading, spacing: 12) {
                HStack(spacing: 8) {
                    Pill(text: "趣智钱包", icon: "creditcard.fill", color: app.accentColor)
                    if w?.campusSigned == true { Pill(text: "已签一卡通免密", icon: "checkmark.seal.fill", color: Color(hex: 0x16A34A)) }
                    Spacer()
                    if let t = w?.updatedAt, t > 0 {
                        Text("更新于 \(Self.timeText(t))").font(.caption2).foregroundStyle(.tertiary)
                    }
                }
                HStack(alignment: .top, spacing: 0) {
                    VStack(alignment: .leading, spacing: 3) {
                        Text(w?.walletYuan.map { String(format: "¥%.2f", $0) } ?? "¥—")
                            .font(.system(size: 26, weight: .heavy, design: .rounded))
                            .foregroundStyle(app.accentColor)
                            .lineLimit(1).minimumScaleFactor(0.7)
                        Text("趣智钱包余额").font(.caption).foregroundStyle(.secondary)
                    }
                    .frame(maxWidth: .infinity, alignment: .leading)
                    VStack(alignment: .leading, spacing: 3) {
                        Text(w?.campusSigned == true ? (w?.campusCardYuan.map { String(format: "¥%.2f", $0) } ?? "¥—") : "未开通")
                            .font(.system(size: 26, weight: .heavy, design: .rounded))
                            .foregroundStyle(Color(hex: 0x7C3AED))
                            .lineLimit(1).minimumScaleFactor(0.7)
                        Text("校园一卡通余额").font(.caption).foregroundStyle(.secondary)
                    }
                    .frame(maxWidth: .infinity, alignment: .leading)
                }
                if w == nil {
                    Text("正在读取钱包信息…").font(.caption).foregroundStyle(.secondary)
                }
            }
        }
    }

    private func activeOrderCard(_ active: QzxyActiveOrder) -> some View {
        GlassCard(padding: 16, cornerRadius: 24) {
            VStack(alignment: .leading, spacing: 12) {
                HStack(spacing: 8) {
                    Pill(text: "正在使用", icon: "bolt.fill", color: Color(hex: 0x16A34A))
                    Text(active.device.deviceName).font(.subheadline.weight(.bold)).lineLimit(1)
                    Spacer(minLength: 4)
                    Pill(text: active.device.kindLabel, color: app.accentColor)
                }
                TimelineView(.periodic(from: .now, by: 1)) { context in
                    Text(Self.elapsedText(sinceMillis: active.startedAtMillis, now: context.date))
                        .font(.system(size: 34, weight: .heavy, design: .rounded))
                        .monospacedDigit()
                        .foregroundStyle(app.accentColor)
                        .frame(maxWidth: .infinity, alignment: .center)
                }
                Text("订单号 \(active.orderNo) · MAC \(active.device.macPlain)")
                    .font(.caption2).foregroundStyle(.secondary)
                    .frame(maxWidth: .infinity, alignment: .center)
                Button {
                    Task { await model.stop() }
                } label: {
                    HStack(spacing: 8) {
                        if model.busy == "stop" { ProgressView().tint(.white) }
                        Image(systemName: "stop.fill")
                        Text(model.busy == "stop" ? "正在停止并核对设备状态…" : "停止设备并结算")
                    }
                }
                .buttonStyle(PrimaryButtonStyle(color: Color(hex: 0xD93025)))
                .disabled(model.isBusy)
                Text("停止会先关阀，再轮询确认设备空闲并查询消费金额；网络异常时请到设备现场确认，切勿重复关水。")
                    .font(.caption2).foregroundStyle(.tertiary).fixedSize(horizontal: false, vertical: true)
            }
        }
    }

    private func bleActiveCard(_ active: QzxyBleActiveOrder) -> some View {
        GlassCard(padding: 16, cornerRadius: 24) {
            VStack(alignment: .leading, spacing: 12) {
                HStack(spacing: 8) {
                    Pill(text: active.isPending ? "蓝牙 · 待确认" : "蓝牙 · 正在出水", icon: "bolt.fill", color: active.isPending ? Color(hex: 0xE8710A) : Color(hex: 0x16A34A))
                    Text(active.device.deviceName).font(.subheadline.weight(.bold)).lineLimit(1)
                    Spacer(minLength: 4)
                    Pill(text: "蓝牙直连", icon: "antenna.radiowaves.left.and.right", color: app.accentColor)
                }
                TimelineView(.periodic(from: .now, by: 1)) { context in
                    Text(Self.elapsedText(sinceMillis: active.startedAtMillis, now: context.date))
                        .font(.system(size: 34, weight: .heavy, design: .rounded))
                        .monospacedDigit()
                        .foregroundStyle(active.isPending ? Color(hex: 0xE8710A) : app.accentColor)
                        .frame(maxWidth: .infinity, alignment: .center)
                }
                Text("订单号 \(active.orderNo) · 水表 \(active.peripheralName.isEmpty ? active.device.macPlain : active.peripheralName)")
                    .font(.caption2).foregroundStyle(.secondary)
                    .frame(maxWidth: .infinity, alignment: .center)
                if active.isPending {
                    Text(active.pending == QzxyModel.blePendingStartUnconfirmed
                         ? "上次开阀未收到水表明确应答，水表可能已开始出水。请靠近水表点击「刷新水表状态」确认，切勿重复开启。"
                         : "上次关阀未收到水表明确应答。请靠近水表点击「刷新水表状态」确认，切勿盲目重复关阀。")
                        .font(.caption).foregroundStyle(Color(hex: 0xE8710A)).fixedSize(horizontal: false, vertical: true)
                }
                if let p = model.bleProgress, model.busy == "ble-refresh" || model.busy == "ble-stop" {
                    HStack(spacing: 6) {
                        ProgressView().controlSize(.small)
                        Text(p).font(.caption).foregroundStyle(.secondary)
                    }
                }
                HStack(spacing: 8) {
                    Button {
                        Task { await model.refreshBleState() }
                    } label: {
                        HStack(spacing: 5) {
                            if model.busy == "ble-refresh" { ProgressView().controlSize(.small) } else { Image(systemName: "arrow.clockwise") }
                            Text("刷新水表状态")
                        }
                        .font(.footnote.weight(.bold))
                        .foregroundStyle(app.accentColor)
                        .frame(maxWidth: .infinity)
                        .padding(.vertical, 10)
                        .background(RoundedRectangle(cornerRadius: 14, style: .continuous).fill(app.accentColor.opacity(0.12)))
                    }
                    .buttonStyle(.plain)
                    .disabled(model.isBusy)

                    Button {
                        Task { await model.stopBleValve() }
                    } label: {
                        HStack(spacing: 5) {
                            if model.busy == "ble-stop" { ProgressView().tint(.white).scaleEffect(0.7) } else { Image(systemName: "stop.fill") }
                            Text(model.busy == "ble-stop" ? "关阀中…" : "关阀停止")
                        }
                        .font(.footnote.weight(.bold))
                        .foregroundStyle(.white)
                        .frame(maxWidth: .infinity)
                        .padding(.vertical, 10)
                        .background(RoundedRectangle(cornerRadius: 14, style: .continuous).fill(Color(hex: 0xD93025).opacity(0.90)))
                    }
                    .buttonStyle(.plain)
                    .disabled(model.isBusy)
                }
                Text("点「关阀停止」会依次：关阀 → 断开重连 → 采集消费数据 → 上传账单结算 → 写回清表并确认空闲；完成后显示本次消费。中途失败会保留待确认状态，靠近水表点「刷新水表状态」可继续结算。")
                    .font(.caption2).foregroundStyle(.tertiary).fixedSize(horizontal: false, vertical: true)
            }
        }
    }

    /// 主入口：像 Android 端一样直接扫描周围蓝牙水表并开启（无需先在设备列表里查找）。
    private var scanEntryButton: some View {
        Button {
            showBleScan = true
        } label: {
            HStack(spacing: 10) {
                Image(systemName: "dot.radiowaves.left.and.right").font(.system(size: 18, weight: .semibold))
                VStack(alignment: .leading, spacing: 1) {
                    Text("扫描周围蓝牙开热水").font(.subheadline.weight(.bold))
                    Text("靠近水表 → 自动识别 → 一键开阀，无需先查设备").font(.caption2).opacity(0.88)
                }
                Spacer(minLength: 4)
                Image(systemName: "chevron.right").font(.caption.weight(.bold))
            }
            .foregroundStyle(.white)
            .padding(.horizontal, 16).padding(.vertical, 13)
            .background(RoundedRectangle(cornerRadius: 20, style: .continuous).fill(LinearGradient(colors: [Color(hex: 0x0891B2), app.accentColor], startPoint: .leading, endPoint: .trailing)))
        }
        .buttonStyle(.plain)
        .disabled(model.isBusy)
        .opacity(model.isBusy ? 0.6 : 1)
    }

    // MARK: - 设备区

    private var deviceSection: some View {
        VStack(alignment: .leading, spacing: 10) {
            SectionHeader(title: "我的设备", trailing: model.devices.isEmpty ? nil : "\(model.devices.count) 台")
            GlassCard(padding: 14, cornerRadius: 24) {
                VStack(alignment: .leading, spacing: 10) {
                    HStack(spacing: 8) {
                        Image(systemName: "qrcode.viewfinder").foregroundStyle(app.accentColor)
                        TextField("设备贴纸上的 12 位 MAC，如 12:34:56:78:9A:BC", text: $macInput)
                            .textInputAutocapitalization(.characters)
                            .autocorrectionDisabled()
                            .font(.subheadline)
                        if !macInput.isEmpty {
                            Button { macInput = "" } label: { Image(systemName: "xmark.circle.fill").foregroundStyle(.secondary) }.buttonStyle(.plain)
                        }
                    }
                    .padding(.horizontal, 12).padding(.vertical, 10)
                    .background { GlassSurface(shape: RoundedRectangle(cornerRadius: 14, style: .continuous), clear: true) }

                    HStack(spacing: 8) {
                        Button {
                            showQrScanner = true
                        } label: {
                            Label("扫码", systemImage: "qrcode.viewfinder")
                                .font(.footnote.weight(.semibold))
                                .foregroundStyle(app.accentColor)
                                .padding(.horizontal, 12).padding(.vertical, 8)
                                .background(Capsule().fill(app.accentColor.opacity(0.10)))
                        }
                        .buttonStyle(.plain)
                        .disabled(model.isBusy)
                        Button {
                            if let s = UIPasteboard.general.string { macInput = s.trimmed }
                        } label: {
                            Label("粘贴", systemImage: "doc.on.clipboard")
                                .font(.footnote.weight(.semibold))
                                .foregroundStyle(app.accentColor)
                                .padding(.horizontal, 12).padding(.vertical, 8)
                                .background(Capsule().fill(app.accentColor.opacity(0.10)))
                        }
                        .buttonStyle(.plain)
                        Spacer()
                        Button {
                            Task {
                                await model.lookupDevice(rawInput: macInput)
                                if model.errorMessage == nil { macInput = "" }
                            }
                        } label: {
                            HStack(spacing: 6) {
                                if model.busy == "lookup" { ProgressView().tint(.white).scaleEffect(0.7) } else { Image(systemName: "magnifyingglass") }
                                Text(model.busy == "lookup" ? "查询中…" : "查询并添加")
                            }
                            .font(.footnote.weight(.bold))
                            .foregroundStyle(.white)
                            .padding(.horizontal, 16).padding(.vertical, 9)
                            .background(Capsule().fill(macInput.trimmed.isEmpty ? Color.secondary.opacity(0.4) : app.accentColor))
                        }
                        .buttonStyle(.plain)
                        .disabled(macInput.trimmed.isEmpty || model.isBusy)
                    }
                    Text("可粘贴扫码得到的设备链接（自动识别其中的 MAC），或手动输入 12 位 MAC 地址。")
                        .font(.caption2).foregroundStyle(.tertiary)
                }
            }

            if model.devices.isEmpty {
                GlassCard(padding: 16, cornerRadius: 22) {
                    HStack(spacing: 12) {
                        IconBadge(icon: "drop.triangle.fill", color: .secondary, size: 40)
                        VStack(alignment: .leading, spacing: 2) {
                            Text("还没有绑定设备").font(.subheadline.weight(.semibold))
                            Text("扫描热水设备贴纸上的二维码，或输入设备 MAC 地址后查询添加").font(.caption).foregroundStyle(.secondary)
                        }
                        Spacer(minLength: 0)
                    }
                }
            } else {
                ForEach(model.devices) { device in
                    QzxyDeviceCard(
                        device: device,
                        isActive: model.activeDeviceMac == device.macPlain,
                        isBleActive: model.bleActive?.device.macPlain == device.macPlain,
                        busy: model.busy,
                        onStart: { Task { await model.start(device: device) } },
                        onStop: { Task { await model.stop() } },
                        onBleStart: { bleSheetDevice = device },
                        onRemove: { model.removeDevice(device) }
                    )
                }
            }
        }
    }

    // MARK: - 账单

    @ViewBuilder private var billsSection: some View {
        if let bills = model.wallet?.bills, !bills.isEmpty {
            VStack(alignment: .leading, spacing: 10) {
                SectionHeader(title: "最近消费", trailing: "近两个月 \(bills.count) 条")
                GlassCard(padding: 4, cornerRadius: 24) {
                    VStack(spacing: 0) {
                        ForEach(Array(bills.prefix(12).enumerated()), id: \.element.id) { idx, bill in
                            HStack(alignment: .top, spacing: 10) {
                                IconBadge(icon: "drop.fill", color: Color(hex: 0x0891B2), size: 34)
                                VStack(alignment: .leading, spacing: 2) {
                                    Text(bill.description).font(.subheadline.weight(.semibold)).lineLimit(1)
                                    Text(bill.consumeDate).font(.caption2).foregroundStyle(.secondary).lineLimit(1)
                                }
                                Spacer(minLength: 4)
                                Text("-¥\(bill.consumeMoneyYuan)")
                                    .font(.system(size: 15, weight: .heavy, design: .rounded))
                                    .foregroundStyle(Color(hex: 0xD93025))
                            }
                            .padding(.horizontal, 14).padding(.vertical, 10)
                            if idx != min(bills.count, 12) - 1 {
                                Divider().opacity(0.5).padding(.leading, 62)
                            }
                        }
                    }
                }
            }
        }
    }

    // MARK: - 小组件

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

    private func ruleRow(_ icon: String, _ text: String) -> some View {
        HStack(alignment: .top, spacing: 9) {
            Image(systemName: icon).font(.footnote).foregroundStyle(app.accentColor).frame(width: 18)
            Text(text).font(.caption).foregroundStyle(.secondary).fixedSize(horizontal: false, vertical: true)
            Spacer(minLength: 0)
        }
    }

    private static func elapsedText(sinceMillis: Int64, now: Date) -> String {
        let started = Double(sinceMillis) / 1000.0
        let seconds = max(0, Int(now.timeIntervalSince1970 - started))
        return String(format: "%02d:%02d:%02d", seconds / 3600, (seconds % 3600) / 60, seconds % 60)
    }

    private static func timeText(_ t: TimeInterval) -> String {
        let date = Date(timeIntervalSince1970: t)
        let c = CampusTime.calendar.dateComponents([.hour, .minute], from: date)
        return String(format: "%02d:%02d", c.hour ?? 0, c.minute ?? 0)
    }
}

// MARK: - 设备卡片

struct QzxyDeviceCard: View {
    @EnvironmentObject private var app: AppModel
    let device: QzxyDevice
    let isActive: Bool
    var isBleActive: Bool = false
    let busy: String?
    let onStart: () -> Void
    let onStop: () -> Void
    var onBleStart: () -> Void = {}
    let onRemove: () -> Void

    private var icon: String {
        if device.isHairDryer { return "wind" }
        if device.isDrinkingWater { return "cup.and.saucer.fill" }
        return "drop.fill"
    }

    var body: some View {
        GlassCard(padding: 14, cornerRadius: 22) {
            VStack(alignment: .leading, spacing: 10) {
                HStack(spacing: 10) {
                    IconBadge(icon: icon, color: device.isBle ? Color(hex: 0xE8710A) : Color(hex: 0x0891B2), size: 40)
                    VStack(alignment: .leading, spacing: 2) {
                        Text(device.deviceName).font(.subheadline.weight(.semibold)).lineLimit(1)
                        Text("\(device.kindLabel) · MAC \(device.macPlain)").font(.caption2).foregroundStyle(.secondary).lineLimit(1)
                    }
                    Spacer(minLength: 4)
                    if isActive || isBleActive {
                        Pill(text: "使用中", icon: "bolt.fill", color: app.accentColor)
                    } else if device.isBle {
                        Pill(text: "蓝牙设备", color: Color(hex: 0xE8710A))
                    } else {
                        Pill(text: device.isOnline ? "在线" : "离线", color: device.isOnline ? Color(hex: 0x16A34A) : .secondary)
                    }
                }
                HStack(spacing: 8) {
                    if isActive {
                        Button(action: onStop) {
                            HStack(spacing: 6) {
                                if busy == "stop" { ProgressView().tint(.white).scaleEffect(0.7) } else { Image(systemName: "stop.fill") }
                                Text(busy == "stop" ? "正在停止…" : "停止设备并结算")
                            }
                            .font(.footnote.weight(.bold))
                            .foregroundStyle(.white)
                            .frame(maxWidth: .infinity)
                            .padding(.vertical, 10)
                            .background(RoundedRectangle(cornerRadius: 14, style: .continuous).fill(Color(hex: 0xD93025).opacity(0.90)))
                        }
                        .buttonStyle(.plain)
                        .disabled(busy != nil)
                    } else if isBleActive {
                        Text("蓝牙出水计时中 · 见上方订单卡片")
                            .font(.footnote.weight(.semibold))
                            .foregroundStyle(Color(hex: 0xE8710A))
                            .frame(maxWidth: .infinity)
                            .padding(.vertical, 10)
                            .background(RoundedRectangle(cornerRadius: 14, style: .continuous).fill(Color(hex: 0xE8710A).opacity(0.10)))
                    } else if device.isBle {
                        Button(action: onBleStart) {
                            HStack(spacing: 6) {
                                if busy == "ble-start" { ProgressView().tint(.white).scaleEffect(0.7) } else { Image(systemName: "antenna.radiowaves.left.and.right") }
                                Text(busy == "ble-start" ? "蓝牙开启中…" : "蓝牙开启")
                            }
                            .font(.footnote.weight(.bold))
                            .foregroundStyle(.white)
                            .frame(maxWidth: .infinity)
                            .padding(.vertical, 10)
                            .background(RoundedRectangle(cornerRadius: 14, style: .continuous).fill(app.accentColor))
                        }
                        .buttonStyle(.plain)
                        .disabled(busy != nil)
                    } else {
                        Button(action: onStart) {
                            HStack(spacing: 6) {
                                if busy == "start" { ProgressView().tint(.white).scaleEffect(0.7) } else { Image(systemName: "play.fill") }
                                Text(busy == "start" ? "正在启动…" : (device.isOnline ? "启动设备" : "设备离线"))
                            }
                            .font(.footnote.weight(.bold))
                            .foregroundStyle(.white)
                            .frame(maxWidth: .infinity)
                            .padding(.vertical, 10)
                            .background(RoundedRectangle(cornerRadius: 14, style: .continuous).fill(device.isOnline ? app.accentColor : Color.secondary.opacity(0.5)))
                        }
                        .buttonStyle(.plain)
                        .disabled(busy != nil || !device.isOnline)
                    }
                    Button(action: onRemove) {
                        Image(systemName: "trash")
                            .font(.footnote.weight(.semibold))
                            .foregroundStyle(.secondary)
                            .frame(width: 38, height: 36)
                            .background(RoundedRectangle(cornerRadius: 12, style: .continuous).fill(Color.primary.opacity(0.06)))
                    }
                    .buttonStyle(.plain)
                    .disabled(busy != nil || isActive || isBleActive)
                    .opacity((isActive || isBleActive) ? 0.35 : 1)
                    .accessibilityLabel("移除设备")
                }
            }
        }
    }
}
