import SwiftUI
import CoreImage.CIFilterBuiltins
import UIKit

/// 校园卡与吉职码：完美校园短信/密码登录、校园卡余额、近两月消费明细、动态吉职码（自动倒计时刷新）与支付宝充值直达。
struct CampusCardView: View {
    @EnvironmentObject private var app: AppModel
    @Environment(\.scenePhase) private var scenePhase
    @State private var tab = 0 // 0 校园卡与账单, 1 吉职码
    @State private var session: WanxiaoSession? = WanxiaoCardClient.shared.loadSession()
    @State private var snapshot: CampusCardSnapshot = WanxiaoCardClient.shared.loadSnapshot() ?? CampusCardSnapshot()

    // 登录表单
    @State private var loginMode = 0 // 0 短信, 1 密码
    @State private var phone = ""
    @State private var smsCode = ""
    @State private var password = ""
    @State private var smsCountdown = 0
    @State private var countdownTask: Task<Void, Never>?

    @State private var loading = false
    @State private var error: String?
    @State private var showLogoutConfirm = false

    // 吉职码状态
    @State private var codeState: CampusCodeState = .idle
    @State private var remainingSec = 0
    @State private var isRefreshingCode = false
    @State private var lastCodeLoadedAt: Double = 0
    @State private var vcardSmsCode = ""
    @State private var vcardPassword = ""
    @State private var codeTickerTask: Task<Void, Never>?
    @State private var savedBrightness: CGFloat?

    var body: some View {
        ZStack {
            AppBackdrop().ignoresSafeArea()
            VStack(spacing: 10) {
                LiquidSegmentedControl(
                    options: [(value: 0, label: "校园卡与账单"), (value: 1, label: "吉职码")],
                    selection: $tab
                )
                .padding(.horizontal, 16)
                .padding(.top, 6)

                ScrollView {
                    VStack(alignment: .leading, spacing: 14) {
                        if let err = error { errorCard(err) }
                        if tab == 0 {
                            cardTab
                        } else {
                            campusCodeTab
                        }
                    }
                    .padding(.horizontal, 16)
                    .padding(.bottom, 28)
                }
                .refreshable {
                    if tab == 0 { await refreshCard() }
                    else { await refreshCampusCode(forceBootstrap: false) }
                }
            }
        }
        .navigationTitle("校园卡与吉职码")
        .navigationBarTitleDisplayMode(.inline)
        .toolbar(.visible, for: .navigationBar)
        .toolbar {
            if session?.isLoggedIn == true {
                ToolbarItem(placement: .topBarTrailing) {
                    Button { showLogoutConfirm = true } label: {
                        Image(systemName: "rectangle.portrait.and.arrow.right")
                    }
                    .accessibilityLabel("退出完美校园账号")
                }
            }
        }
        .task {
            if session?.isLoggedIn == true {
                await refreshCard()
            } else if app.session.casConnected {
                await loadPortalFallback()
            }
        }
        .onChange(of: tab) { _, next in
            if next == 1 {
                boostBrightness()
                if case .idle = codeState { Task { await refreshCampusCode(forceBootstrap: false) } }
            } else {
                restoreBrightness()
                codeTickerTask?.cancel()
            }
        }
        .onChange(of: scenePhase) { _, phase in
            if phase == .active && tab == 1 && session?.isLoggedIn == true {
                if case .ready(let res) = codeState {
                    if Date().timeIntervalSince1970 - lastCodeLoadedAt >= Double(max(res.refreshSeconds, 15)) {
                        Task { await refreshCampusCode(forceBootstrap: false) }
                    }
                }
            }
        }
        .onDisappear {
            restoreBrightness()
            codeTickerTask?.cancel()
            countdownTask?.cancel()
        }
        .alert("解绑完美校园账号？", isPresented: $showLogoutConfirm) {
            Button("取消", role: .cancel) {}
            Button("解绑", role: .destructive) {
                WanxiaoCardClient.shared.clearSession()
                session = nil
                snapshot = CampusCardSnapshot()
                codeState = .idle
                app.campusCardBalanceYuan = nil
                app.toast("已退出完美校园账号")
            }
        }
    }

    // MARK: - Tab 0: 校园卡与账单

    @ViewBuilder private var cardTab: some View {
        if snapshot.info.updatedAt > 0 || session?.isLoggedIn == true {
            balanceHero
        }
        if session?.isLoggedIn != true {
            loginCard
        }
        if !snapshot.bills.isEmpty {
            SectionHeader(title: "近期消费明细", trailing: "近两月 \(snapshot.bills.count) 笔")
            GlassCard(padding: 4, cornerRadius: 24) {
                VStack(spacing: 0) {
                    ForEach(Array(snapshot.bills.enumerated()), id: \.element.id) { idx, bill in
                        billRow(bill)
                        if idx < snapshot.bills.count - 1 { Divider().padding(.leading, 56).opacity(0.45) }
                    }
                }
            }
        }
    }

    private var balanceHero: some View {
        let info = snapshot.info
        return GlassCard(padding: 20, cornerRadius: 28) {
            VStack(alignment: .leading, spacing: 14) {
                HStack {
                    Pill(text: info.sourceLabel, icon: "creditcard.fill", color: app.accentColor)
                    Pill(text: info.statusLabel, color: info.statusLabel == "正常" ? Color(hex: 0x16A34A) : Color(hex: 0xE8710A))
                    Spacer()
                    if loading { ProgressView().controlSize(.small) }
                }
                HStack(alignment: .firstTextBaseline, spacing: 4) {
                    Text("¥").font(.title3.weight(.bold)).foregroundStyle(.secondary)
                    Text(String(format: "%.2f", info.totalBalanceYuan))
                        .font(.system(size: 38, weight: .heavy, design: .rounded))
                        .monospacedDigit()
                        .foregroundStyle(app.accentColor)
                }
                HStack(spacing: 14) {
                    Text(String(format: "主账户 ¥%.2f", info.mainBalanceYuan)).font(.caption).foregroundStyle(.secondary)
                    if info.subsidyBalanceYuan > 0 {
                        Text(String(format: "补助 ¥%.2f", info.subsidyBalanceYuan)).font(.caption).foregroundStyle(.secondary)
                    }
                    if !info.cardNo.isEmpty {
                        Text("卡号 \(info.cardNo)").font(.caption).foregroundStyle(.tertiary)
                    }
                }
                HStack(spacing: 10) {
                    Button {
                        openAlipayRecharge()
                    } label: {
                        Label("支付宝充值", systemImage: "bolt.circle.fill")
                            .font(.subheadline.weight(.bold))
                            .foregroundStyle(.white)
                            .frame(maxWidth: .infinity)
                            .padding(.vertical, 11)
                            .background(Capsule().fill(app.accentColor))
                    }
                    .buttonStyle(.plain)

                    Button {
                        tab = 1
                    } label: {
                        Label("出示吉职码", systemImage: "qrcode")
                            .font(.subheadline.weight(.bold))
                            .foregroundStyle(app.accentColor)
                            .frame(maxWidth: .infinity)
                            .padding(.vertical, 11)
                            .background(Capsule().fill(app.accentColor.opacity(0.12)))
                    }
                    .buttonStyle(.plain)
                }
            }
        }
    }

    private func billRow(_ bill: CampusCardBill) -> some View {
        HStack(spacing: 12) {
            IconBadge(
                icon: bill.isExpense ? "cart.fill" : "arrow.down.circle.fill",
                color: bill.isExpense ? Color(hex: 0xEA580C) : Color(hex: 0x16A34A),
                size: 36
            )
            VStack(alignment: .leading, spacing: 2) {
                Text(bill.title).font(.subheadline.weight(.semibold)).lineLimit(1)
                Text([bill.merchant, bill.timeText].filter { !$0.isEmpty }.joined(separator: " · "))
                    .font(.caption2).foregroundStyle(.secondary).lineLimit(1)
            }
            Spacer(minLength: 4)
            VStack(alignment: .trailing, spacing: 2) {
                Text(String(format: "%@¥%.2f", bill.isExpense ? "-" : "+", bill.amountYuan))
                    .font(.subheadline.weight(.bold))
                    .monospacedDigit()
                    .foregroundStyle(bill.isExpense ? .primary : Color(hex: 0x16A34A))
                if let bal = bill.balanceAfterYuan {
                    Text(String(format: "余额 ¥%.2f", bal)).font(.caption2).foregroundStyle(.tertiary)
                }
            }
        }
        .padding(.horizontal, 12).padding(.vertical, 10)
    }

    // MARK: - Tab 1: 吉职码

    @ViewBuilder private var campusCodeTab: some View {
        if session?.isLoggedIn != true {
            loginCard
        } else {
            switch codeState {
            case .idle, .loading:
                GlassCard(padding: 28, cornerRadius: 28) {
                    VStack(spacing: 14) {
                        ProgressView().controlSize(.large)
                        Text( { if case .loading(let m) = codeState { return m }; return "正在生成动态吉职码…" }() )
                            .font(.subheadline).foregroundStyle(.secondary)
                    }
                    .frame(maxWidth: .infinity)
                }
            case .ready(let res):
                GlassCard(padding: 22, cornerRadius: 28) {
                    VStack(spacing: 14) {
                        HStack {
                            Pill(text: res.title, icon: "qrcode", color: app.accentColor)
                            Spacer()
                            Text("\(max(remainingSec, 0))s 后刷新")
                                .font(.caption.weight(.semibold))
                                .monospacedDigit()
                                .foregroundStyle(.secondary)
                        }
                        if let qrImg = Self.makeQRCode(res.payCode) {
                            Image(uiImage: qrImg)
                                .interpolation(.none)
                                .resizable()
                                .scaledToFit()
                                .frame(width: 228, height: 228)
                                .padding(14)
                                .background(RoundedRectangle(cornerRadius: 22, style: .continuous).fill(Color.white))
                                .onTapGesture { Task { await refreshCampusCode(forceBootstrap: false) } }
                        }
                        if !res.holderName.isEmpty || !res.studentNo.isEmpty {
                            Text([res.holderName, res.studentNo].filter { !$0.isEmpty }.joined(separator: " · "))
                                .font(.footnote.weight(.semibold))
                        }
                        Text("点击二维码刷新")
                            .font(.caption2).foregroundStyle(.tertiary)
                        Button("立即刷新吉职码") {
                            Task { await refreshCampusCode(forceBootstrap: false) }
                        }
                        .buttonStyle(PrimaryButtonStyle(color: app.accentColor))
                    }
                    .frame(maxWidth: .infinity)
                }
            case .needsSms(let mobile, let hint):
                GlassCard(padding: 18, cornerRadius: 24) {
                    VStack(alignment: .leading, spacing: 12) {
                        Text("短信安全校验").font(.headline)
                        Text("\(hint)（手机号 \(mobile)）").font(.caption).foregroundStyle(.secondary)
                        HStack(spacing: 8) {
                            TextField("输入短信验证码", text: $vcardSmsCode)
                                .keyboardType(.numberPad)
                                .padding(.horizontal, 12).padding(.vertical, 10)
                                .background { GlassSurface(shape: RoundedRectangle(cornerRadius: 14, style: .continuous), clear: true) }
                            Button("发送") {
                                Task {
                                    do {
                                        try await WanxiaoCardClient.shared.sendVcardSms(mobile: mobile)
                                        app.toast("安全验证码已发送")
                                    } catch {
                                        app.toast(AppError.userMessage(error))
                                    }
                                }
                            }
                            .font(.footnote.weight(.bold))
                            .foregroundStyle(app.accentColor)
                            .padding(.horizontal, 14).padding(.vertical, 10)
                            .background(RoundedRectangle(cornerRadius: 14, style: .continuous).fill(app.accentColor.opacity(0.12)))
                            .buttonStyle(.plain)
                        }
                        Button("验证并生成吉职码") {
                            guard let s = session else { return }
                            Task {
                                codeState = .loading("正在校验短信验证码…")
                                codeState = await WanxiaoCardClient.shared.verifyVcardSms(code: vcardSmsCode, session: s)
                                startCodeTickerIfReady()
                            }
                        }
                        .buttonStyle(PrimaryButtonStyle(color: app.accentColor))
                        .disabled(vcardSmsCode.trimmed.isEmpty)
                    }
                }
            case .needsCardPassword(let rsaKey, let devId, let title):
                GlassCard(padding: 18, cornerRadius: 24) {
                    VStack(alignment: .leading, spacing: 12) {
                        Text("激活虚拟校园卡").font(.headline)
                        Text(title).font(.caption).foregroundStyle(.secondary)
                        SecureField("6 位校园卡消费密码", text: $vcardPassword)
                            .keyboardType(.numberPad)
                            .padding(.horizontal, 12).padding(.vertical, 10)
                            .background { GlassSurface(shape: RoundedRectangle(cornerRadius: 14, style: .continuous), clear: true) }
                        Button("激活并生成吉职码") {
                            guard let s = session else { return }
                            Task {
                                codeState = .loading("正在激活虚拟校园卡…")
                                codeState = await WanxiaoCardClient.shared.activateVcardWithPassword(vcardPassword, rsaPublicKey: rsaKey, deviceId: devId, session: s)
                                vcardPassword = ""
                                startCodeTickerIfReady()
                            }
                        }
                        .buttonStyle(PrimaryButtonStyle(color: app.accentColor))
                        .disabled(vcardPassword.trimmed.count < 6)
                    }
                }
            case .error(let msg):
                GlassCard(padding: 18, cornerRadius: 24) {
                    VStack(spacing: 12) {
                        IconBadge(icon: "exclamationmark.triangle.fill", color: Color(hex: 0xE8710A), size: 48)
                        Text(msg).font(.subheadline).multilineTextAlignment(.center)
                        Button("重新建立吉职码会话") {
                            Task { await refreshCampusCode(forceBootstrap: true) }
                        }
                        .buttonStyle(PrimaryButtonStyle(color: app.accentColor))
                    }
                    .frame(maxWidth: .infinity)
                }
            }
        }
    }

    // MARK: - 完美校园登录卡片

    private var loginCard: some View {
        GlassCard(padding: 18, cornerRadius: 24) {
            VStack(alignment: .leading, spacing: 12) {
                HStack(spacing: 10) {
                    IconBadge(icon: "creditcard.fill", color: app.accentColor, size: 42)
                    Text("绑定完美校园账号").font(.headline)
                    Spacer()
                }
                LiquidSegmentedControl(
                    options: [(value: 0, label: "短信验证码"), (value: 1, label: "账号密码")],
                    selection: $loginMode
                )
                TextField("完美校园手机号（11 位）", text: $phone)
                    .keyboardType(.phonePad)
                    .padding(.horizontal, 12).padding(.vertical, 10)
                    .background { GlassSurface(shape: RoundedRectangle(cornerRadius: 14, style: .continuous), clear: true) }

                if loginMode == 0 {
                    HStack(spacing: 8) {
                        TextField("短信验证码", text: $smsCode)
                            .keyboardType(.numberPad)
                            .padding(.horizontal, 12).padding(.vertical, 10)
                            .background { GlassSurface(shape: RoundedRectangle(cornerRadius: 14, style: .continuous), clear: true) }
                        Button {
                            Task { await sendLoginSms() }
                        } label: {
                            Text(smsCountdown > 0 ? "\(smsCountdown)s" : "获取验证码")
                                .font(.footnote.weight(.bold))
                                .foregroundStyle(smsCountdown > 0 ? Color.secondary : app.accentColor)
                                .padding(.horizontal, 14).padding(.vertical, 10)
                                .background(RoundedRectangle(cornerRadius: 14, style: .continuous).fill(app.accentColor.opacity(0.12)))
                        }
                        .buttonStyle(.plain)
                        .disabled(smsCountdown > 0 || loading)
                    }
                } else {
                    SecureField("完美校园登录密码", text: $password)
                        .padding(.horizontal, 12).padding(.vertical, 10)
                        .background { GlassSurface(shape: RoundedRectangle(cornerRadius: 14, style: .continuous), clear: true) }
                }

                Button(loading ? "登录中…" : "登录完美校园") {
                    Task { await submitWanxiaoLogin() }
                }
                .buttonStyle(PrimaryButtonStyle(color: app.accentColor))
                .disabled(loading)
            }
        }
    }

    private func errorCard(_ msg: String) -> some View {
        HStack(spacing: 8) {
            Image(systemName: "exclamationmark.triangle.fill")
            Text(msg).font(.caption).fixedSize(horizontal: false, vertical: true)
            Spacer()
            Button { error = nil } label: { Image(systemName: "xmark") }.buttonStyle(.plain)
        }
        .foregroundStyle(Color(hex: 0xD93025))
        .padding(12)
        .background(RoundedRectangle(cornerRadius: 16, style: .continuous).fill(Color(hex: 0xD93025).opacity(0.09)))
    }

    // MARK: - Actions

    private func sendLoginSms() async {
        loading = true
        error = nil
        defer { loading = false }
        do {
            try await WanxiaoCardClient.shared.sendSmsCode(phone: phone)
            app.toast("验证码已发送")
            smsCountdown = 60
            countdownTask?.cancel()
            countdownTask = Task {
                while !Task.isCancelled && smsCountdown > 0 {
                    try? await Task.sleep(nanoseconds: 1_000_000_000)
                    if smsCountdown > 0 { smsCountdown -= 1 }
                }
            }
        } catch {
            self.error = AppError.userMessage(error)
        }
    }

    private func submitWanxiaoLogin() async {
        loading = true
        error = nil
        defer { loading = false }
        do {
            let s: WanxiaoSession
            if loginMode == 0 {
                s = try await WanxiaoCardClient.shared.loginWithSms(phone: phone, smsCode: smsCode)
            } else {
                s = try await WanxiaoCardClient.shared.loginWithPassword(phone: phone, password: password)
            }
            session = s
            smsCode = ""
            password = ""
            app.toast("完美校园登录成功")
            await refreshCard()
            if tab == 1 { await refreshCampusCode(forceBootstrap: true) }
        } catch {
            self.error = AppError.userMessage(error)
        }
    }

    private func refreshCard() async {
        guard let s = session, s.isLoggedIn else { return }
        loading = true
        error = nil
        defer { loading = false }
        do {
            let snap = try await WanxiaoCardClient.shared.refreshCard(session: s)
            snapshot = snap
            app.campusCardBalanceYuan = snap.info.totalBalanceYuan
        } catch let e as AppError {
            if e.isReLogin {
                WanxiaoCardClient.shared.clearSession()
                session = nil
            }
            self.error = e.message
        } catch {
            self.error = AppError.userMessage(error)
        }
    }

    private func loadPortalFallback() async {
        if let info = try? await WanxiaoCardClient.shared.fetchPortalBalanceFallback() {
            snapshot.info = info
            app.campusCardBalanceYuan = info.totalBalanceYuan
        }
    }

    private func refreshCampusCode(forceBootstrap: Bool) async {
        guard let s = session, s.isLoggedIn, !isRefreshingCode else { return }
        isRefreshingCode = true
        defer { isRefreshingCode = false }
        codeState = .loading("正在获取动态吉职码…")
        codeState = await WanxiaoCardClient.shared.fetchCampusCode(session: s, forceBootstrap: forceBootstrap)
        if case .ready = codeState { lastCodeLoadedAt = Date().timeIntervalSince1970 }
        startCodeTickerIfReady()
    }

    private func startCodeTickerIfReady() {
        codeTickerTask?.cancel()
        guard case .ready(let res) = codeState else { return }
        remainingSec = res.refreshSeconds
        codeTickerTask = Task {
            while !Task.isCancelled {
                try? await Task.sleep(nanoseconds: 1_000_000_000)
                if Task.isCancelled { break }
                if remainingSec > 1 {
                    remainingSec -= 1
                } else {
                    await refreshCampusCode(forceBootstrap: false)
                    break
                }
            }
        }
    }

    private func openAlipayRecharge() {
        if let u = URL(string: SchoolConfig.wanxiaoAlipayMiniProgramURL), UIApplication.shared.canOpenURL(u) {
            UIApplication.shared.open(u)
        } else if let fallback = URL(string: SchoolConfig.wanxiaoAppSchemeURL), UIApplication.shared.canOpenURL(fallback) {
            UIApplication.shared.open(fallback)
        } else {
            app.toast("未检测到支付宝或完美校园 App")
        }
    }

    private func boostBrightness() {
        if savedBrightness == nil { savedBrightness = UIScreen.main.brightness }
        UIScreen.main.brightness = max(UIScreen.main.brightness, 0.85)
    }

    private func restoreBrightness() {
        if let orig = savedBrightness {
            UIScreen.main.brightness = orig
            savedBrightness = nil
        }
    }

    private static func makeQRCode(_ payload: String) -> UIImage? {
        let filter = CIFilter.qrCodeGenerator()
        filter.message = Data(payload.utf8)
        filter.correctionLevel = "M"
        guard let output = filter.outputImage else { return nil }
        let scaled = output.transformed(by: CGAffineTransform(scaleX: 10, y: 10))
        let ctx = CIContext()
        guard let cg = ctx.createCGImage(scaled, from: scaled.extent) else { return nil }
        return UIImage(cgImage: cg)
    }
}
