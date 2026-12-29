import SwiftUI
import UIKit

/// 胖乖生活（企鹅科技）：短信登录 / Token 导入、余额与小票积分、签到、常用设备与订单、
/// 扫码或 SN 绑定设备、设备详情与档位费率查询。下单/支付/设备启停流程未移植。
struct QiekjLifeView: View {
    @EnvironmentObject private var app: AppModel
    @StateObject private var model = QiekjModel()
    @State private var showLogoutConfirm = false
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
            .refreshable {
                if model.isLoggedIn { await model.refreshAll() }
            }
            .scrollDismissesKeyboard(.immediately)
        }
        .navigationTitle("胖乖生活")
        .navigationBarTitleDisplayMode(.inline)
        .toolbar(.visible, for: .navigationBar)
        .task {
            if model.isLoggedIn && model.devices.isEmpty && model.orders.isEmpty {
                await model.refreshAll()
            }
        }
        .sheet(isPresented: Binding(
            get: { model.inspection != nil },
            set: { if !$0 { model.clearInspection() } }
        )) {
            QiekjInspectSheet(model: model)
                .environmentObject(app)
                .presentationDetents([.large])
                .presentationDragIndicator(.visible)
        }
        .sheet(isPresented: $showQrScanner) {
            QrScannerSheet(title: "扫描胖乖设备二维码", hint: "对准饮水机/洗衣机屏幕或机身二维码") { code in
                model.deviceInput = code
                Task { await model.addDevice() }
            }
        }
        .alert("退出胖乖账号", isPresented: $showLogoutConfirm) {
            Button("取消", role: .cancel) {}
            Button("退出", role: .destructive) { withAnimation { model.logout() } }
        } message: {
            Text("退出后将清除本机保存的登录 Token、账户快照、设备与订单缓存。")
        }
    }

    // MARK: - 登录

    private var loginSection: some View {
        VStack(alignment: .leading, spacing: 14) {
            GlassCard(padding: 18, cornerRadius: 24) {
                HStack(spacing: 14) {
                    IconBadge(icon: "washer.fill", color: Color(hex: 0x7C3AED), size: 52)
                    VStack(alignment: .leading, spacing: 3) {
                        Text("胖乖生活").font(.system(size: 19, weight: .heavy, design: .rounded))
                        Text("校园洗衣、洗鞋、烘干、饮水、淋浴与吹风设备。手机号短信登录，或从 Android 端导入登录 Token。")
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
                    .padding(.horizontal, 14).padding(.vertical, 12)
                    Divider().opacity(0.5).padding(.leading, 16)
                    HStack(spacing: 12) {
                        IconBadge(icon: "key.fill", color: Color(hex: 0xE8710A), size: 34)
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
                    .padding(.horizontal, 14).padding(.vertical, 10)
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

            GlassCard(padding: 14, cornerRadius: 24) {
                VStack(alignment: .leading, spacing: 10) {
                    HStack(spacing: 8) {
                        IconBadge(icon: "key.horizontal.fill", color: Color(hex: 0x0891B2), size: 34)
                        VStack(alignment: .leading, spacing: 1) {
                            Text("从 Android 端导入登录 Token").font(.subheadline.weight(.semibold))
                            Text("粘贴 Android 端导出的 Token 或 qiekj-login:1|… 迁移串").font(.caption2).foregroundStyle(.secondary)
                        }
                        Spacer(minLength: 0)
                    }
                    HStack(spacing: 8) {
                        TextField("登录 Token / 迁移串", text: $model.tokenInput)
                            .textInputAutocapitalization(.never)
                            .autocorrectionDisabled()
                            .font(.footnote)
                            .padding(.horizontal, 12).padding(.vertical, 10)
                            .background { GlassSurface(shape: RoundedRectangle(cornerRadius: 14, style: .continuous), clear: true) }
                        if !model.tokenInput.isEmpty {
                            Button { model.tokenInput = "" } label: { Image(systemName: "xmark.circle.fill").foregroundStyle(.secondary) }.buttonStyle(.plain)
                        }
                        Button {
                            Task { await model.importToken() }
                        } label: {
                            if model.busy == "import" { ProgressView().controlSize(.small) } else { Text("导入").font(.footnote.weight(.bold)).foregroundStyle(.white).padding(.horizontal, 14).padding(.vertical, 9).background(Capsule().fill(model.canImportToken ? app.accentColor : Color.secondary.opacity(0.4))) }
                        }
                        .buttonStyle(.plain)
                        .disabled(!model.canImportToken)
                    }
                }
            }

            GlassCard(padding: 16, cornerRadius: 22) {
                VStack(alignment: .leading, spacing: 9) {
                    ruleRow("1.circle.fill", "未注册的手机号验证通过后将自动注册并登录胖乖账号")
                    ruleRow("2.circle.fill", "登录后扫描/粘贴设备二维码、NQT/SN 或纯 SN 码即可绑定设备，并查看可用档位与费率")
                    ruleRow("3.circle.fill", "设备可用：饮水机/淋浴后付解锁，结束用水自动核对账单并扣款一次；洗衣机/洗鞋机/烘干机/吹风机/充电桩下单后自动支付并启动。余额不足的待支付订单可手动重试支付或复制订单号到官方小程序支付宝直付")
                    ruleRow("lock.shield.fill", "登录 Token 保存在系统钥匙串；请求按官方 App 同款签名直连胖乖服务")
                }
            }
        }
    }

    // MARK: - 已登录

    @ViewBuilder private var dashboardSection: some View {
        headerCard
        accountCard
        if let err = model.errorMessage { banner(err, isError: true) }
        if let info = model.infoMessage { banner(info, isError: false) }
        if let p = model.payProgress { progressBanner(p) }
        if let run = model.activeRun { activeRunCard(run) }
        if let p = model.prepayOutcome { prepayOutcomeCard(p) }
        deviceAddCard
        devicesSection
        ordersSection
        Button {
            Task { await model.refreshAll() }
        } label: {
            HStack(spacing: 6) {
                if model.busy == "refresh" { ProgressView().controlSize(.small) } else { Image(systemName: "arrow.clockwise") }
                Text(model.busy == "refresh" ? "正在刷新…" : "刷新账户、设备与订单")
            }
            .font(.footnote.weight(.bold))
            .foregroundStyle(app.accentColor)
            .frame(maxWidth: .infinity)
            .padding(.vertical, 12)
            .background(Capsule().fill(app.accentColor.opacity(0.10)))
        }
        .buttonStyle(.plain)
        .disabled(model.isBusy)
        Text("支持：饮水机/淋浴后付解锁与结束自动结算；洗衣机/洗鞋机/烘干机/吹风机/充电桩 下单 → 自动支付 → 启动。余额不足的待支付订单可在本页手动重试支付，或复制订单号到胖乖官方小程序用支付宝直付。")
            .font(.caption2).foregroundStyle(.tertiary).padding(.horizontal, 4).fixedSize(horizontal: false, vertical: true)
    }

    // MARK: - 使用中 / 支付结果

    private func progressBanner(_ text: String) -> some View {
        HStack(spacing: 8) {
            ProgressView().controlSize(.small)
            Text(text).font(.footnote.weight(.medium)).foregroundStyle(app.accentColor).fixedSize(horizontal: false, vertical: true)
            Spacer(minLength: 0)
        }
        .padding(.horizontal, 14).padding(.vertical, 10)
        .frame(maxWidth: .infinity, alignment: .leading)
        .background(RoundedRectangle(cornerRadius: 16, style: .continuous).fill(app.accentColor.opacity(0.08)))
    }

    private func activeRunCard(_ run: QiekjActiveRun) -> some View {
        GlassCard(padding: 16, cornerRadius: 24) {
            VStack(alignment: .leading, spacing: 12) {
                HStack(spacing: 8) {
                    Pill(text: run.stopPendingConfirmation ? "停止 · 待核对" : "正在使用", icon: "bolt.fill", color: run.stopPendingConfirmation ? Color(hex: 0xE8710A) : Color(hex: 0x16A34A))
                    Text(run.device.goodsName).font(.subheadline.weight(.bold)).lineLimit(1)
                    Spacer(minLength: 4)
                    Pill(text: run.device.category.labelZh, color: app.accentColor)
                }
                if !run.stopPendingConfirmation {
                    TimelineView(.periodic(from: .now, by: 1)) { context in
                        Text(Self.elapsedText(sinceMillis: run.startedAtMillis, now: context.date))
                            .font(.system(size: 34, weight: .heavy, design: .rounded))
                            .monospacedDigit()
                            .foregroundStyle(app.accentColor)
                            .frame(maxWidth: .infinity, alignment: .center)
                    }
                }
                if !run.orderNo.isEmpty {
                    Text("订单号 \(run.orderNo)").font(.caption2).foregroundStyle(.secondary).frame(maxWidth: .infinity, alignment: .center)
                }
                if run.stopPendingConfirmation {
                    Text(model.lastStopResult?.message.isEmpty == false ? (model.lastStopResult?.message ?? "") : "上一次停止或结算结果仍在核对中，请勿重复停止或支付；稍后下拉刷新订单列表查看结果。")
                        .font(.caption).foregroundStyle(Color(hex: 0xE8710A)).fixedSize(horizontal: false, vertical: true)
                } else {
                    Button {
                        Task { await model.stopActiveRun() }
                    } label: {
                        HStack(spacing: 8) {
                            if model.busy == "stop" { ProgressView().tint(.white).scaleEffect(0.8) } else { Image(systemName: "stop.fill") }
                            Text(model.busy == "stop" ? (model.payProgress ?? "正在停止并结算…") : (run.device.category == .shower ? "结束淋浴并结算" : "结束用水并结算"))
                        }
                        .font(.footnote.weight(.bold))
                        .foregroundStyle(.white)
                        .frame(maxWidth: .infinity)
                        .padding(.vertical, 11)
                        .background(RoundedRectangle(cornerRadius: 14, style: .continuous).fill(Color(hex: 0xD93025).opacity(0.90)))
                    }
                    .buttonStyle(.plain)
                    .disabled(model.isBusy)
                    Text(run.device.category == .shower
                         ? "结束时会下发淋浴远程结束指令，随后核对后付账单并自动用余额/小票扣款一次。"
                         : "结束后会确认设备停水 → 生成并核对后付账单 → 自动用余额/小票扣款一次。中途任何一步不确定都会保留本卡片待核对，不会重复扣款。")
                        .font(.caption2).foregroundStyle(.tertiary).fixedSize(horizontal: false, vertical: true)
                }
            }
        }
    }

    private func prepayOutcomeCard(_ p: QiekjPrepayOutcome) -> some View {
        GlassCard(padding: 16, cornerRadius: 24) {
            VStack(alignment: .leading, spacing: 10) {
                HStack(spacing: 8) {
                    Pill(
                        text: p.paidAndStarted ? "已支付已启动" : (p.paymentStatus == .confirmed ? "已扣款 · 待确认启动" : (p.paymentStatus == .rejected ? "待支付" : "支付待核对")),
                        icon: p.paidAndStarted ? "checkmark.circle.fill" : "exclamationmark.triangle.fill",
                        color: p.paidAndStarted ? Color(hex: 0x16A34A) : (p.paymentStatus == .rejected ? Color(hex: 0xE8710A) : Color(hex: 0xD93025))
                    )
                    Spacer()
                    Button { model.dismissPrepayOutcome() } label: { Image(systemName: "xmark").font(.caption.weight(.bold)).foregroundStyle(.secondary) }.buttonStyle(.plain)
                }
                Text(p.deviceName.isEmpty ? "预付费设备订单" : p.deviceName).font(.subheadline.weight(.bold)).lineLimit(1)
                Text(p.message).font(.caption).foregroundStyle(.secondary).fixedSize(horizontal: false, vertical: true)
                if !p.orderNo.isEmpty {
                    HStack(spacing: 6) {
                        Text("订单号 \(p.orderNo)").font(.caption2).foregroundStyle(.primary).textSelection(.enabled)
                        Button {
                            UIPasteboard.general.string = p.orderNo
                            model.infoMessage = "订单号已复制，可到胖乖官方小程序用支付宝直付"
                        } label: {
                            Image(systemName: "doc.on.doc").font(.caption).foregroundStyle(app.accentColor)
                        }.buttonStyle(.plain)
                    }
                }
                if p.canRetryPaymentManually {
                    Button {
                        Task { await model.retryPendingPayment() }
                    } label: {
                        HStack(spacing: 6) {
                            if model.busy == "pay" { ProgressView().tint(.white).scaleEffect(0.8) } else { Image(systemName: "creditcard.fill") }
                            Text(model.busy == "pay" ? "正在重试支付…" : "手动重试余额/小票支付")
                        }
                        .font(.footnote.weight(.bold)).foregroundStyle(.white).frame(maxWidth: .infinity).padding(.vertical, 11)
                        .background(RoundedRectangle(cornerRadius: 14, style: .continuous).fill(app.accentColor))
                    }.buttonStyle(.plain).disabled(model.isBusy)
                    Text("只在上一轮明确未扣款时提供；同一订单只尝试一次统一通道（prePay → pay），失败不会循环或换通道。")
                        .font(.caption2).foregroundStyle(.tertiary).fixedSize(horizontal: false, vertical: true)
                }
                if p.canRetryStartManually {
                    Button {
                        Task { await model.retryPrepayStart() }
                    } label: {
                        HStack(spacing: 6) {
                            if model.busy == "pay" { ProgressView().tint(.white).scaleEffect(0.8) } else { Image(systemName: "play.fill") }
                            Text(model.busy == "pay" ? "正在核对启动状态…" : "重试启动（不再扣款）")
                        }
                        .font(.footnote.weight(.bold)).foregroundStyle(.white).frame(maxWidth: .infinity).padding(.vertical, 11)
                        .background(RoundedRectangle(cornerRadius: 14, style: .continuous).fill(Color(hex: 0x7C3AED)))
                    }.buttonStyle(.plain).disabled(model.isBusy)
                    Text("已确认扣款，仅查询设备状态并按需补发一次启动指令，绝不再次支付。")
                        .font(.caption2).foregroundStyle(.tertiary).fixedSize(horizontal: false, vertical: true)
                }
            }
        }
    }

    private static func elapsedText(sinceMillis: Int64, now: Date) -> String {
        let started = Double(sinceMillis) / 1000.0
        let seconds = max(0, Int(now.timeIntervalSince1970 - started))
        return String(format: "%02d:%02d:%02d", seconds / 3600, (seconds % 3600) / 60, seconds % 60)
    }

    private var headerCard: some View {
        GlassCard(padding: 16, cornerRadius: 24) {
            HStack(spacing: 12) {
                IconBadge(icon: "washer.fill", color: Color(hex: 0x7C3AED), size: 46)
                VStack(alignment: .leading, spacing: 3) {
                    Text(model.account.campusName.isEmpty ? "胖乖生活" : model.account.campusName)
                        .font(.headline).lineLimit(1)
                    Text([model.account.userName, Self.maskPhone(model.account.phone)].filter { !$0.isEmpty }.joined(separator: " · "))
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

    private var accountCard: some View {
        GlassCard(padding: 16, cornerRadius: 24) {
            VStack(alignment: .leading, spacing: 12) {
                HStack(spacing: 8) {
                    Pill(text: "胖乖钱包", icon: "creditcard.fill", color: app.accentColor)
                    if model.account.signedInToday {
                        Pill(text: "今日已签", icon: "checkmark.seal.fill", color: Color(hex: 0x16A34A))
                    } else {
                        Pill(text: "今日未签", color: Color(hex: 0xE8710A))
                    }
                    Spacer()
                }
                HStack(alignment: .top, spacing: 0) {
                    metric("¥\(model.account.balanceYuan)", "账户余额", app.accentColor)
                    metric("¥\(model.account.tokenCoin)", "小票余额", Color(hex: 0xE8710A))
                    metric(model.account.integral, "胖乖积分", Color(hex: 0x7C3AED))
                }
                Button {
                    Task { await model.doSignIn() }
                } label: {
                    HStack(spacing: 6) {
                        if model.busy == "signin" { ProgressView().controlSize(.small) } else { Image(systemName: "calendar.badge.checkmark") }
                        Text(model.busy == "signin" ? "签到中…" : (model.account.signedInToday ? "再试一次每日签到" : "每日一键签到领积分"))
                    }
                    .font(.footnote.weight(.bold))
                    .foregroundStyle(app.accentColor)
                    .frame(maxWidth: .infinity)
                    .padding(.vertical, 10)
                    .background(Capsule().fill(app.accentColor.opacity(0.10)))
                }
                .buttonStyle(.plain)
                .disabled(model.isBusy)
            }
        }
    }

    private func metric(_ value: String, _ label: String, _ tint: Color) -> some View {
        VStack(alignment: .leading, spacing: 3) {
            Text(value)
                .font(.system(size: 22, weight: .heavy, design: .rounded))
                .foregroundStyle(tint)
                .lineLimit(1).minimumScaleFactor(0.6)
            Text(label).font(.caption).foregroundStyle(.secondary)
        }
        .frame(maxWidth: .infinity, alignment: .leading)
    }

    // MARK: - 添加设备

    private var deviceAddCard: some View {
        GlassCard(padding: 14, cornerRadius: 24) {
            VStack(alignment: .leading, spacing: 10) {
                HStack(spacing: 8) {
                    IconBadge(icon: "qrcode.viewfinder", color: app.accentColor, size: 36)
                    VStack(alignment: .leading, spacing: 1) {
                        Text("添加胖乖设备").font(.subheadline.weight(.semibold))
                        Text("粘贴设备二维码链接 / NQT / SN / 纯 SN 码，或从 Android 端复制）。").font(.caption2).foregroundStyle(.secondary)
                    }
                    Spacer(minLength: 0)
                }
                HStack(spacing: 8) {
                    Image(systemName: "number").foregroundStyle(app.accentColor)
                    TextField("设备二维码链接 / NQT / SN / 纯 SN 码", text: $model.deviceInput)
                        .textInputAutocapitalization(.never)
                        .autocorrectionDisabled()
                        .font(.subheadline)
                    if !model.deviceInput.isEmpty {
                        Button { model.deviceInput = "" } label: { Image(systemName: "xmark.circle.fill").foregroundStyle(.secondary) }.buttonStyle(.plain)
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
                        if let s = UIPasteboard.general.string { model.deviceInput = s.trimmed }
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
                        Task { await model.addDevice() }
                    } label: {
                        HStack(spacing: 6) {
                            if model.busy == "scan" { ProgressView().tint(.white).scaleEffect(0.7) } else { Image(systemName: "plus.viewfinder") }
                            Text(model.busy == "scan" ? "解析中…" : "解析并添加")
                        }
                        .font(.footnote.weight(.bold))
                        .foregroundStyle(.white)
                        .padding(.horizontal, 16).padding(.vertical, 9)
                        .background(Capsule().fill(model.deviceInput.trimmed.isEmpty ? Color.secondary.opacity(0.4) : app.accentColor))
                    }
                    .buttonStyle(.plain)
                    .disabled(model.deviceInput.trimmed.isEmpty || model.isBusy)
                }
            }
        }
    }

    // MARK: - 设备列表

    private var devicesSection: some View {
        VStack(alignment: .leading, spacing: 10) {
            SectionHeader(title: "常用设备", trailing: model.devices.isEmpty ? nil : "\(model.devices.count) 台")
            if model.devices.isEmpty {
                GlassCard(padding: 16, cornerRadius: 22) {
                    HStack(spacing: 12) {
                        IconBadge(icon: "washer.fill", color: .secondary, size: 40)
                        VStack(alignment: .leading, spacing: 2) {
                            Text("还没有常用设备").font(.subheadline.weight(.semibold))
                            Text("在上方粘贴设备二维码链接 / SN 添加设备，添加后会同步到胖乖账号").font(.caption).foregroundStyle(.secondary)
                        }
                        Spacer(minLength: 0)
                    }
                }
            } else {
                ForEach(model.devices) { device in
                    QiekjDeviceCard(device: device, busy: model.busy) {
                        Task { await model.inspect(device: device) }
                    }
                }
            }
        }
    }

    // MARK: - 订单

    @ViewBuilder private var ordersSection: some View {
        if !model.orders.isEmpty {
            VStack(alignment: .leading, spacing: 10) {
                SectionHeader(title: "最近订单", trailing: "\(model.orders.count) 条")
                GlassCard(padding: 4, cornerRadius: 24) {
                    VStack(spacing: 0) {
                        ForEach(Array(model.orders.prefix(12).enumerated()), id: \.element.id) { idx, order in
                            HStack(alignment: .top, spacing: 10) {
                                IconBadge(icon: "receipt.fill", color: Color(hex: 0x0891B2), size: 34)
                                VStack(alignment: .leading, spacing: 2) {
                                    Text(order.machineName).font(.subheadline.weight(.semibold)).lineLimit(1)
                                    Text([order.functionName, order.shopName].filter { !$0.isEmpty }.joined(separator: " · "))
                                        .font(.caption2).foregroundStyle(.secondary).lineLimit(1)
                                    if !order.createTime.isEmpty {
                                        Text(order.createTime).font(.caption2).foregroundStyle(.tertiary).lineLimit(1)
                                    }
                                }
                                Spacer(minLength: 4)
                                VStack(alignment: .trailing, spacing: 3) {
                                    Text("¥\(order.payPrice)").font(.system(size: 15, weight: .heavy, design: .rounded))
                                    Text(order.statusLabel).font(.caption2)
                                        .foregroundStyle(order.orderStatus == 0 ? Color(hex: 0xE8710A) : (order.orderStatus == 1 || order.orderStatus == 2 ? Color(hex: 0x16A34A) : .secondary))
                                }
                            }
                            .padding(.horizontal, 14).padding(.vertical, 10)
                            if idx != min(model.orders.count, 12) - 1 {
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

    private static func maskPhone(_ phone: String) -> String {
        let t = phone.trimmed
        guard t.count == 11 else { return t }
        return String(t.prefix(3)) + "****" + String(t.suffix(4))
    }
}

// MARK: - 设备卡片

struct QiekjDeviceCard: View {
    @EnvironmentObject private var app: AppModel
    let device: QiekjDevice
    let busy: String?
    let onInspect: () -> Void

    private var icon: String {
        switch device.category {
        case .water: return "drop.fill"
        case .shower: return "humidity.fill"
        case .wash, .shoe, .dryer, .hair: return "sparkles"
        case .charge: return "bolt.fill"
        default: return "square.grid.2x2.fill"
        }
    }

    var body: some View {
        Button(action: onInspect) {
            GlassCard(padding: 14, cornerRadius: 22) {
                HStack(alignment: .center, spacing: 12) {
                    IconBadge(icon: icon, color: Color(hex: 0x7C3AED), size: 42)
                    VStack(alignment: .leading, spacing: 3) {
                        Text(device.goodsName).font(.subheadline.weight(.semibold)).foregroundStyle(.primary).lineLimit(2).multilineTextAlignment(.leading)
                        if !device.locationLabel.isEmpty {
                            Text(device.locationLabel).font(.caption2).foregroundStyle(.secondary).lineLimit(1)
                        }
                        HStack(spacing: 6) {
                            Pill(text: device.category.labelZh, color: app.accentColor)
                            Pill(text: device.workStatusLabel, color: device.workStatus == 2 ? Color(hex: 0xE8710A) : (device.workStatus == 1 ? Color(hex: 0x16A34A) : .secondary))
                        }
                    }
                    Spacer(minLength: 4)
                    if busy == "inspect" {
                        ProgressView().controlSize(.small)
                    } else {
                        Image(systemName: "chevron.right").font(.caption.weight(.semibold)).foregroundStyle(.tertiary)
                    }
                }
            }
        }
        .buttonStyle(.plain)
        .disabled(busy != nil)
    }
}

// MARK: - 设备详情 / 档位 Sheet

struct QiekjInspectSheet: View {
    @EnvironmentObject private var app: AppModel
    @Environment(\.dismiss) private var dismiss
    @ObservedObject var model: QiekjModel

    var body: some View {
        NavigationStack {
            ZStack {
                AppBackdrop().ignoresSafeArea()
                ScrollView {
                    VStack(alignment: .leading, spacing: 14) {
                        if let result = model.inspection {
                            switch result {
                            case .ready(let device, let skus):
                                deviceHeader(device)
                                infoCard(device)
                                if let p = model.payProgress { progressRow(p) }
                                if let err = model.errorMessage { sheetBanner(err, isError: true) }
                                if let info = model.infoMessage { sheetBanner(info, isError: false) }
                                skuSection(device, skus)
                            case .unpaid(_, let orderNo, _, let message):
                                GlassCard(padding: 16, cornerRadius: 24) {
                                    VStack(alignment: .leading, spacing: 8) {
                                        HStack(spacing: 10) {
                                            IconBadge(icon: "exclamationmark.triangle.fill", color: Color(hex: 0xE8710A), size: 40)
                                            Text("存在未支付订单").font(.headline)
                                        }
                                        Text(message).font(.subheadline).fixedSize(horizontal: false, vertical: true)
                                        if !orderNo.isEmpty {
                                            Text("订单号：\(orderNo)").font(.caption).foregroundStyle(.secondary)
                                        }
                                        Text("请先在 Android 端或胖乖官方小程序结清未支付订单，再回到这里查看档位。")
                                            .font(.caption).foregroundStyle(.secondary).fixedSize(horizontal: false, vertical: true)
                                    }
                                }
                            }
                        } else {
                            HStack(spacing: 10) {
                                ProgressView()
                                Text("正在读取设备详情与档位…").font(.subheadline).foregroundStyle(.secondary)
                            }
                            .padding(.top, 40)
                            .frame(maxWidth: .infinity)
                        }
                    }
                    .padding(18)
                }
            }
            .navigationTitle("设备详情")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar(.visible, for: .navigationBar)
            .toolbar {
                ToolbarItem(placement: .topBarLeading) {
                    Button("关闭") { dismiss() }
                }
            }
        }
    }

    private func deviceHeader(_ device: QiekjDevice) -> some View {
        HStack(spacing: 12) {
            IconBadge(icon: "washer.fill", color: Color(hex: 0x7C3AED), size: 52)
            VStack(alignment: .leading, spacing: 3) {
                Text(device.goodsName).font(.system(size: 19, weight: .heavy, design: .rounded)).fixedSize(horizontal: false, vertical: true)
                Text("\(device.category.labelZh) · \(device.workStatusLabel)").font(.caption).foregroundStyle(.secondary)
            }
            Spacer(minLength: 0)
        }
    }

    private func infoCard(_ device: QiekjDevice) -> some View {
        GlassCard(padding: 16, cornerRadius: 24) {
            VStack(alignment: .leading, spacing: 10) {
                infoRow("设备编号", device.goodsId)
                if !device.sn.isEmpty { infoRow("SN", device.sn) }
                if !device.imei.isEmpty { infoRow("IMEI", device.imei) }
                if !device.locationLabel.isEmpty { infoRow("位置", device.locationLabel) }
                if device.isBluetooth { infoRow("连接方式", "蓝牙设备") }
            }
        }
    }

    private func infoRow(_ label: String, _ value: String) -> some View {
        HStack(alignment: .top) {
            Text(label).font(.caption).foregroundStyle(.secondary).frame(width: 64, alignment: .leading)
            Text(value).font(.caption.weight(.medium)).frame(maxWidth: .infinity, alignment: .leading).fixedSize(horizontal: false, vertical: true)
        }
    }

    private func progressRow(_ text: String) -> some View {
        HStack(spacing: 8) {
            ProgressView().controlSize(.small)
            Text(text).font(.footnote.weight(.medium)).foregroundStyle(app.accentColor).fixedSize(horizontal: false, vertical: true)
            Spacer(minLength: 0)
        }
        .padding(.horizontal, 14).padding(.vertical, 10)
        .frame(maxWidth: .infinity, alignment: .leading)
        .background(RoundedRectangle(cornerRadius: 16, style: .continuous).fill(app.accentColor.opacity(0.08)))
    }

    private func sheetBanner(_ text: String, isError: Bool) -> some View {
        HStack(alignment: .top, spacing: 8) {
            Image(systemName: isError ? "exclamationmark.triangle.fill" : "checkmark.circle.fill")
            Text(text).font(.footnote.weight(.medium)).fixedSize(horizontal: false, vertical: true)
            Spacer(minLength: 4)
        }
        .foregroundStyle(isError ? Color(hex: 0xD93025) : Color(hex: 0x16A34A))
        .padding(.horizontal, 14).padding(.vertical, 10)
        .frame(maxWidth: .infinity, alignment: .leading)
        .background(RoundedRectangle(cornerRadius: 16, style: .continuous).fill((isError ? Color(hex: 0xD93025) : Color(hex: 0x16A34A)).opacity(0.09)))
    }

    private func skuSection(_ device: QiekjDevice, _ skus: [QiekjSkuOption]) -> some View {
        VStack(alignment: .leading, spacing: 10) {
            SectionHeader(title: "可用档位 / 费率", trailing: "\(skus.count) 项")
            GlassCard(padding: 4, cornerRadius: 24) {
                VStack(spacing: 0) {
                    ForEach(Array(skus.enumerated()), id: \.element.id) { idx, sku in
                        HStack(spacing: 10) {
                            IconBadge(icon: "tag.fill", color: sku.available ? app.accentColor : .secondary, size: 34)
                            VStack(alignment: .leading, spacing: 2) {
                                Text(sku.name).font(.subheadline.weight(.semibold)).lineLimit(1)
                                HStack(spacing: 6) {
                                    if !sku.durationLabel.isEmpty {
                                        Text("时长 \(sku.durationLabel)").font(.caption2).foregroundStyle(.secondary)
                                    }
                                    if !sku.available {
                                        Pill(text: "暂不可用", color: .secondary)
                                    }
                                }
                            }
                            Spacer(minLength: 4)
                            VStack(alignment: .trailing, spacing: 1) {
                                Text("¥\(sku.priceYuan)\(sku.billingUnit)").font(.system(size: 15, weight: .heavy, design: .rounded)).foregroundStyle(app.accentColor)
                                Text(sku.billingUnit.isEmpty ? "每档" : "计价单位").font(.caption2).foregroundStyle(.tertiary)
                            }
                            if sku.available {
                                Button {
                                    Task {
                                        await model.startDevice(device: device, sku: sku)
                                        if model.activeRun != nil || model.prepayOutcome != nil || model.errorMessage == nil {
                                            dismiss()
                                        }
                                    }
                                } label: {
                                    HStack(spacing: 4) {
                                        if model.busy == "start" { ProgressView().tint(.white).scaleEffect(0.7) } else { Image(systemName: "play.fill").font(.caption2) }
                                        Text(model.busy == "start" ? "启动中" : "启动").font(.footnote.weight(.bold))
                                    }
                                    .foregroundStyle(.white)
                                    .padding(.horizontal, 12).padding(.vertical, 8)
                                    .background(Capsule().fill(model.isBusy ? Color.secondary.opacity(0.45) : Color(hex: 0x7C3AED)))
                                }
                                .buttonStyle(.plain)
                                .disabled(model.isBusy)
                            }
                        }
                        .padding(.horizontal, 14).padding(.vertical, 10)
                        if idx != skus.count - 1 {
                            Divider().opacity(0.5).padding(.leading, 62)
                        }
                    }
                }
            }
            GlassCard(padding: 14, cornerRadius: 20) {
                HStack(alignment: .top, spacing: 8) {
                    Image(systemName: "info.circle.fill").foregroundStyle(app.accentColor)
                    Text("以上为设备当前上报的档位与费率。点档位右侧「启动」：饮水机/淋浴为后付解锁（结束用水后在首页卡片点结束，自动核对账单并扣款一次）；洗衣机/洗鞋机/烘干机/吹风机/充电桩为先下单并自动支付、再启动设备。")
                        .font(.caption).foregroundStyle(.secondary).fixedSize(horizontal: false, vertical: true)
                }
            }
        }
    }
}
