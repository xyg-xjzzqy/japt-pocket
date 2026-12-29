import SwiftUI
import UIKit

/// 4 平台快递账号交互式登录弹层（拼多多扫码/问答/网页、淘宝短信/多账号/风控、京东 JCAP 滑块/短信/手动、顺丰极验/短信/手动）。
struct ParcelLoginSheet: View {
    @EnvironmentObject private var app: AppModel
    @Environment(\.dismiss) private var dismiss
    let platform: ParcelPlatform
    let onLoggedIn: (ParcelCredential) -> Void

    var body: some View {
        NavigationStack {
            ZStack {
                AppBackdrop().ignoresSafeArea()
                ScrollView {
                    VStack(alignment: .leading, spacing: 14) {
                        switch platform {
                        case .pdd:
                            PddLoginForm(onLoggedIn: onLoggedIn)
                        case .taobao:
                            TaobaoLoginForm(onLoggedIn: onLoggedIn)
                        case .jd:
                            JdLoginForm(onLoggedIn: onLoggedIn)
                        case .sf:
                            SfLoginForm(onLoggedIn: onLoggedIn)
                        }
                    }
                    .padding(16)
                }
            }
            .navigationTitle("登录\(platform.displayName)")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .topBarLeading) { Button("关闭") { dismiss() } }
            }
        }
    }
}

// MARK: - 1. 拼多多登录（扫码 + 问答 3002 多题 + 短信 2FA + 官方网页回退）

private struct PddLoginForm: View {
    @EnvironmentObject private var app: AppModel
    let onLoggedIn: (ParcelCredential) -> Void

    @State private var qrInfo: PddParcelClient.QrInfo?
    @State private var statusText = "正在生成拼多多登录二维码…"
    @State private var isError = false
    @State private var pollTask: Task<Void, Never>?

    @State private var activeTicket = ""
    @State private var activeVat = ""
    @State private var activeSalt = ""
    @State private var needSms2FA = false
    @State private var sms2FACode = ""

    @State private var quiz: PddQuizQuestion?
    @State private var quizOrder = 1
    @State private var selectedOptions: Set<String> = []
    @State private var quizFeedback = ""
    @State private var quizFeedbackIsError = false
    @State private var submitting = false

    @State private var webVerifyUrl: URL?

    var body: some View {
        VStack(alignment: .leading, spacing: 14) {
            if let q = quiz {
                quizCard(q)
            } else if needSms2FA {
                sms2FACard
            } else {
                qrCard
            }

            if !activeVat.isEmpty {
                Button("改用拼多多官方网页完成安全验证") {
                    Task { await openWebVerify() }
                }
                .font(.caption.weight(.bold))
                .foregroundStyle(app.accentColor)
                .frame(maxWidth: .infinity)
                .buttonStyle(.plain)
            }
        }
        .fullScreenCover(item: Binding(
            get: { webVerifyUrl.map { IdentifiableURL(url: $0) } },
            set: { if $0 == nil { webVerifyUrl = nil } }
        )) { wrap in
            PddVerifyWebSheet(
                verifyUrl: wrap.url,
                onCaptured: { token, extra in
                    webVerifyUrl = nil
                    let cred = ParcelCredential(
                        platform: .pdd,
                        token: token,
                        capturedAtMs: Int64(Date().timeIntervalSince1970 * 1000),
                        extra: extra
                    )
                    onLoggedIn(cred)
                },
                onManualComplete: {
                    webVerifyUrl = nil
                    Task { await finishAfterVerify() }
                }
            )
        }
        .task { await startQrFlow() }
        .onDisappear { pollTask?.cancel() }
    }

    private var qrCard: some View {
        GlassCard(padding: 18, cornerRadius: 24) {
            VStack(spacing: 14) {
                Text("使用拼多多 App 扫描下方二维码").font(.headline)
                if let qr = qrInfo {
                    ParcelQrView(content: qr.qrData, size: 210)
                } else {
                    ProgressView().frame(width: 210, height: 210)
                }
                Text(statusText)
                    .font(.caption)
                    .foregroundStyle(isError ? Color(hex: 0xDC2626) : .secondary)
                    .multilineTextAlignment(.center)
                Button("刷新二维码") { Task { await startQrFlow() } }
                    .font(.caption.weight(.bold))
                    .foregroundStyle(app.accentColor)
                    .buttonStyle(.plain)
            }
            .frame(maxWidth: .infinity)
        }
    }

    private var sms2FACard: some View {
        GlassCard(padding: 16, cornerRadius: 22) {
            VStack(alignment: .leading, spacing: 12) {
                Text("拼多多短信二次验证").font(.headline)
                Text("请填写拼多多发送到绑定手机的验证码。").font(.caption).foregroundStyle(.secondary)
                TextField("短信验证码", text: $sms2FACode)
                    .keyboardType(.numberPad)
                    .padding(12)
                    .background(RoundedRectangle(cornerRadius: 12, style: .continuous).fill(Color.primary.opacity(0.06)))
                if !quizFeedback.isEmpty {
                    Text(quizFeedback).font(.caption).foregroundStyle(quizFeedbackIsError ? Color(hex: 0xDC2626) : app.accentColor)
                }
                Button(submitting ? "验证中…" : "提交验证") {
                    Task { await submitSms2FA() }
                }
                .buttonStyle(PrimaryButtonStyle(color: app.accentColor))
                .disabled(submitting || sms2FACode.trimmed.isEmpty)
            }
        }
    }

    private func quizCard(_ q: PddQuizQuestion) -> some View {
        GlassCard(padding: 16, cornerRadius: 22) {
            VStack(alignment: .leading, spacing: 12) {
                HStack {
                    Text("安全身份验证 · 第 \(quizOrder) 题").font(.headline)
                    Spacer()
                    Pill(text: q.correctAnswerCnt > 1 ? "需选 \(q.correctAnswerCnt) 项" : "单选", color: app.accentColor)
                }
                Text(q.desc).font(.subheadline).fixedSize(horizontal: false, vertical: true)

                if !quizFeedback.isEmpty {
                    Text(quizFeedback)
                        .font(.caption.weight(.medium))
                        .foregroundStyle(quizFeedbackIsError ? Color(hex: 0xDC2626) : app.accentColor)
                }

                if q.isImageGrid {
                    LazyVGrid(columns: Array(repeating: GridItem(.flexible(), spacing: 8), count: 3), spacing: 8) {
                        ForEach(q.options, id: \.key) { opt in
                            let sel = selectedOptions.contains(opt.key)
                            Button { toggleOption(opt.key, maxCount: q.correctAnswerCnt) } label: {
                                ZStack(alignment: .topTrailing) {
                                    AsyncImage(url: URL(string: opt.value)) { img in
                                        img.resizable().scaledToFill()
                                    } placeholder: {
                                        Color.primary.opacity(0.06)
                                    }
                                    .frame(height: 84)
                                    .clipShape(RoundedRectangle(cornerRadius: 10, style: .continuous))
                                    .overlay(
                                        RoundedRectangle(cornerRadius: 10, style: .continuous)
                                            .strokeBorder(sel ? app.accentColor : Color.clear, lineWidth: 2.5)
                                    )
                                    if sel {
                                        Image(systemName: "checkmark.circle.fill")
                                            .foregroundStyle(app.accentColor)
                                            .background(Circle().fill(.white))
                                            .padding(4)
                                    }
                                }
                            }
                            .buttonStyle(.plain)
                        }
                    }
                } else {
                    VStack(spacing: 8) {
                        ForEach(q.options, id: \.key) { opt in
                            let sel = selectedOptions.contains(opt.key)
                            Button { toggleOption(opt.key, maxCount: q.correctAnswerCnt) } label: {
                                HStack(spacing: 10) {
                                    Image(systemName: sel ? "checkmark.circle.fill" : "circle")
                                        .foregroundStyle(sel ? app.accentColor : .secondary)
                                    Text(opt.value).font(.subheadline).foregroundStyle(.primary)
                                        .multilineTextAlignment(.leading)
                                    Spacer()
                                }
                                .padding(12)
                                .background(
                                    RoundedRectangle(cornerRadius: 12, style: .continuous)
                                        .fill(sel ? app.accentColor.opacity(0.12) : Color.primary.opacity(0.05))
                                )
                            }
                            .buttonStyle(.plain)
                        }
                    }
                }

                Button(submitting ? "提交中…" : "确认提交") {
                    Task { await submitQuiz(q) }
                }
                .buttonStyle(PrimaryButtonStyle(color: selectedOptions.count == q.correctAnswerCnt ? app.accentColor : .secondary))
                .disabled(submitting || selectedOptions.count != q.correctAnswerCnt)
            }
        }
    }

    private func toggleOption(_ key: String, maxCount: Int) {
        if maxCount <= 1 {
            selectedOptions = [key]
        } else if selectedOptions.contains(key) {
            selectedOptions.remove(key)
        } else if selectedOptions.count < maxCount {
            selectedOptions.insert(key)
        }
    }

    private func startQrFlow() async {
        pollTask?.cancel()
        qrInfo = nil
        quiz = nil
        needSms2FA = false
        isError = false
        statusText = "正在生成拼多多登录二维码…"
        do {
            let info = try await PddParcelClient.shared.genQr()
            qrInfo = info
            statusText = "请打开拼多多 App 扫一扫确认登录"
            pollTask = Task { await pollLoop(secretKey: info.secretKey) }
        } catch {
            isError = true
            statusText = error.localizedDescription
        }
    }

    private func pollLoop(secretKey: String) async {
        while !Task.isCancelled {
            try? await Task.sleep(nanoseconds: 3_000_000_000)
            guard !Task.isCancelled else { return }
            do {
                let res = try await PddParcelClient.shared.checkQr(secretKey: secretKey)
                switch res {
                case .waiting:
                    continue
                case .expired:
                    await startQrFlow()
                    return
                case .ticket(let tk):
                    activeTicket = tk
                    statusText = "扫码成功，正在完成授权…"
                    await exchangeTicket(ticket: tk, secretKey: secretKey)
                    return
                }
            } catch {
                // 网络抖动继续轮询
            }
        }
    }

    private func exchangeTicket(ticket: String, secretKey: String) async {
        do {
            let auth = try await PddParcelClient.shared.authTicket(ticket: ticket, secretKey: secretKey)
            switch auth {
            case .ok(let cred):
                onLoggedIn(cred)
            case .needVerify(let vat):
                activeVat = vat
                await beginTwoFactor(vat: vat)
            }
        } catch {
            isError = true
            statusText = error.localizedDescription
        }
    }

    private func beginTwoFactor(vat: String) async {
        statusText = "触发安全确认，正在拉取验证题…"
        do {
            let salt = try await PddParcelClient.shared.vcPreCkSalt(verifyAuthToken: vat)
            activeSalt = salt
            let ctype = try await PddParcelClient.shared.obtainCaptcha(verifyAuthToken: vat, salt: salt)
            if (1...3).contains(ctype) {
                needSms2FA = true
                quizFeedback = ""
                return
            }
            if let q = try await PddParcelClient.shared.challengeCaptcha(verifyAuthToken: vat, salt: salt) {
                quiz = q
                quizOrder = q.questionOrder > 0 ? q.questionOrder : 1
                selectedOptions = []
                quizFeedback = ""
                return
            }
            await openWebVerify()
        } catch {
            isError = true
            statusText = error.localizedDescription
        }
    }

    private func submitSms2FA() async {
        submitting = true
        defer { submitting = false }
        do {
            let ok = try await PddParcelClient.shared.userVerifySms(verifyAuthToken: activeVat, salt: activeSalt, code: sms2FACode)
            if ok {
                await finishAfterVerify()
            } else {
                quizFeedbackIsError = true
                quizFeedback = "验证码错误，请重试"
            }
        } catch {
            quizFeedbackIsError = true
            quizFeedback = error.localizedDescription
        }
    }

    private func submitQuiz(_ q: PddQuizQuestion) async {
        submitting = true
        defer { submitting = false }
        do {
            let res = try await PddParcelClient.shared.challengeVerify(
                verifyAuthToken: activeVat,
                salt: activeSalt,
                questionId: q.questionId,
                userOptions: Array(selectedOptions),
                orderNumber: quizOrder
            )
            if res.code == 0 {
                await finishAfterVerify()
                return
            }
            if res.code == 3002 {
                // 多题验证正常进入下一题，不能一概按答错处理
                let next: PddQuizQuestion?
                if let inline = res.nextQuestion {
                    next = inline
                } else {
                    next = try? await PddParcelClient.shared.challengeCaptcha(verifyAuthToken: activeVat, salt: activeSalt)
                }
                guard let nextQ = next else {
                    await openWebVerify()
                    return
                }
                let msgLow = res.message.lowercased()
                let wrongWords = ["错误", "不正确", "有误", "答错", "失败", "wrong", "incorrect", "invalid"]
                let serverSaidWrong = wrongWords.contains { msgLow.contains($0) }
                let stayedSameStep = q.questionOrder > 0 && nextQ.questionOrder > 0 && nextQ.questionOrder <= q.questionOrder
                let isWrong = serverSaidWrong || stayedSameStep
                let nextOrder = nextQ.questionOrder > 0 ? nextQ.questionOrder : (quizOrder + 1)

                quiz = nextQ
                quizOrder = nextOrder
                selectedOptions = []
                quizFeedbackIsError = isWrong
                if isWrong {
                    quizFeedback = res.message.isEmpty ? "答案不正确，请重新作答" : res.message
                } else if nextQ.questionOrder > 1 {
                    quizFeedback = "第 \(nextQ.questionOrder - 1) 题已提交，请继续回答第 \(nextQ.questionOrder) 题"
                } else {
                    quizFeedback = "上一题已提交，请继续完成下一题验证"
                }
                return
            }
            quizFeedbackIsError = true
            quizFeedback = res.message.isEmpty ? "提交失败（code=\(res.code)），请重试" : res.message
        } catch {
            quizFeedbackIsError = true
            quizFeedback = error.localizedDescription
        }
    }

    private func finishAfterVerify() async {
        guard let sk = qrInfo?.secretKey else { return }
        do {
            let auth = try await PddParcelClient.shared.authTicket(ticket: activeTicket, secretKey: sk, verifyAuthToken: activeVat, status: 1)
            switch auth {
            case .ok(let cred):
                onLoggedIn(cred)
            case .needVerify(let vat):
                activeVat = vat
                await openWebVerify()
            }
        } catch {
            isError = true
            statusText = error.localizedDescription
        }
    }

    private func openWebVerify() async {
        guard let sk = qrInfo?.secretKey else { return }
        if let auth = try? await PddParcelClient.shared.authTicket(ticket: activeTicket, secretKey: sk) {
            switch auth {
            case .ok(let cred):
                onLoggedIn(cred); return
            case .needVerify(let vat):
                activeVat = vat
            }
        }
        webVerifyUrl = PddParcelClient.shared.verifyWebUrl(verifyAuthToken: activeVat, secretKey: sk, ticket: activeTicket)
    }
}

// MARK: - 2. 淘宝 / 菜鸟登录（H5 短信 + 多账号选择 + 风控/网页安全验证）

private struct TaobaoLoginForm: View {
    @EnvironmentObject private var app: AppModel
    let onLoggedIn: (ParcelCredential) -> Void

    @State private var phone = ""
    @State private var smsCode = ""
    @State private var cooldown = 0
    @State private var cooldownTask: Task<Void, Never>?
    @State private var sending = false
    @State private var loggingIn = false
    @State private var error: String?
    @State private var info: String?

    @State private var accounts: [TbAccountOption] = []
    @State private var accountReturnUrl: URL?
    @State private var riskRequest: (url: URL, cookies: String)?

    var body: some View {
        VStack(alignment: .leading, spacing: 14) {
            if !accounts.isEmpty, let retUrl = accountReturnUrl {
                GlassCard(padding: 16, cornerRadius: 22) {
                    VStack(alignment: .leading, spacing: 10) {
                        Text("选择要登录的淘宝账号").font(.headline)
                        ForEach(accounts) { acc in
                            Button {
                                Task { await pickAccount(returnUrl: retUrl, uniqId: acc.uniqId) }
                            } label: {
                                HStack {
                                    VStack(alignment: .leading, spacing: 2) {
                                        Text(acc.taobaoNick).font(.subheadline.weight(.bold)).foregroundStyle(.primary)
                                        if !acc.lastActiveTime.isEmpty {
                                            Text("最近活跃：\(acc.lastActiveTime)").font(.caption2).foregroundStyle(.secondary)
                                        }
                                    }
                                    Spacer()
                                    if acc.isMostFrequently { Pill(text: "常用", color: app.accentColor) }
                                    Image(systemName: "chevron.right").font(.caption2).foregroundStyle(.tertiary)
                                }
                                .padding(12)
                                .background(RoundedRectangle(cornerRadius: 12, style: .continuous).fill(Color.primary.opacity(0.05)))
                            }
                            .buttonStyle(.plain)
                        }
                    }
                }
            } else {
                GlassCard(padding: 16, cornerRadius: 22) {
                    VStack(alignment: .leading, spacing: 12) {
                        Text("淘宝 / 菜鸟短信登录").font(.headline)
                        TextField("11 位手机号", text: $phone)
                            .keyboardType(.phonePad)
                            .padding(12)
                            .background(RoundedRectangle(cornerRadius: 12, style: .continuous).fill(Color.primary.opacity(0.06)))

                        HStack(spacing: 10) {
                            TextField("短信验证码", text: $smsCode)
                                .keyboardType(.numberPad)
                                .padding(12)
                                .background(RoundedRectangle(cornerRadius: 12, style: .continuous).fill(Color.primary.opacity(0.06)))
                            Button {
                                Task { await sendSms() }
                            } label: {
                                Text(cooldown > 0 ? "\(cooldown)s" : (sending ? "发送中…" : "发验证码"))
                                    .font(.caption.weight(.bold))
                                    .foregroundStyle(.white)
                                    .padding(.horizontal, 14).padding(.vertical, 12)
                                    .background(RoundedRectangle(cornerRadius: 12, style: .continuous).fill(cooldown > 0 || sending ? Color.secondary : Color(hex: 0xFF6200)))
                            }
                            .buttonStyle(.plain)
                            .disabled(cooldown > 0 || sending)
                        }

                        if let msg = info { Text(msg).font(.caption).foregroundStyle(Color(hex: 0x059669)) }
                        if let err = error { Text(err).font(.caption).foregroundStyle(Color(hex: 0xDC2626)) }

                        Button(loggingIn ? "登录中…" : "登录淘宝") {
                            Task { await doSmsLogin() }
                        }
                        .buttonStyle(PrimaryButtonStyle(color: Color(hex: 0xFF6200)))
                        .disabled(loggingIn || smsCode.trimmed.isEmpty)

                        Divider()

                        Button {
                            riskRequest = (TaobaoParcelClient.fallbackWebLoginUrl, "")
                        } label: {
                            Label("直接使用淘宝官方网页登录", systemImage: "safari")
                                .font(.caption.weight(.bold))
                                .foregroundStyle(app.accentColor)
                                .frame(maxWidth: .infinity)
                        }
                        .buttonStyle(.plain)
                    }
                }
            }
        }
        .fullScreenCover(item: Binding(
            get: { riskRequest.map { IdentifiableURL(url: $0.url) } },
            set: { if $0 == nil { riskRequest = nil } }
        )) { wrap in
            TaobaoRiskWebSheet(
                entryUrl: wrap.url,
                presetCookies: riskRequest?.cookies ?? ""
            ) { captured in
                riskRequest = nil
                Task { await finishRisk(captured) }
            }
        }
        .onDisappear { cooldownTask?.cancel() }
    }

    private func sendSms() async {
        sending = true; error = nil; info = nil
        defer { sending = false }
        do {
            try await TaobaoParcelClient.shared.sendSms(phone: phone)
            info = "验证码已发送，请留意短信"
            startCooldown()
        } catch {
            self.error = error.localizedDescription
        }
    }

    private func doSmsLogin() async {
        loggingIn = true; error = nil
        defer { loggingIn = false }
        do {
            handleResult(try await TaobaoParcelClient.shared.smsLogin(smsCode: smsCode))
        } catch {
            self.error = error.localizedDescription
        }
    }

    private func pickAccount(returnUrl: URL, uniqId: String) async {
        loggingIn = true; error = nil
        defer { loggingIn = false }
        do {
            handleResult(try await TaobaoParcelClient.shared.selectAccount(returnUrl: returnUrl, uniqId: uniqId))
        } catch {
            self.error = error.localizedDescription
        }
    }

    private func handleResult(_ res: TaobaoParcelClient.SmsLoginResult) {
        switch res {
        case .done(let cred):
            onLoggedIn(cred)
        case .needSelect(let list, let ret):
            accounts = list
            accountReturnUrl = ret
        case .riskCheck(let url, let preset):
            riskRequest = (url, preset)
        }
    }

    private func finishRisk(_ cookies: String) async {
        loggingIn = true; error = nil
        defer { loggingIn = false }
        do {
            let cred = try await TaobaoParcelClient.shared.completeRiskCheck(capturedCookies: cookies)
            onLoggedIn(cred)
        } catch {
            self.error = error.localizedDescription
        }
    }

    private func startCooldown() {
        cooldownTask?.cancel()
        cooldown = 60
        cooldownTask = Task {
            while cooldown > 0 && !Task.isCancelled {
                try? await Task.sleep(nanoseconds: 1_000_000_000)
                if !Task.isCancelled { cooldown -= 1 }
            }
        }
    }
}

// MARK: - 3. 京东登录（3 步 JCAP 滑块 + 短信 + 手动 Cookie 回退）

private struct JdLoginForm: View {
    @EnvironmentObject private var app: AppModel
    let onLoggedIn: (ParcelCredential) -> Void

    @State private var phone = ""
    @State private var smsCode = ""
    @State private var cooldown = 0
    @State private var cooldownTask: Task<Void, Never>?
    @State private var busy = false
    @State private var error: String?
    @State private var info: String?

    @State private var captchaUrl: URL?
    @State private var showManual = false
    @State private var manualPtKey = ""
    @State private var manualPtPin = ""

    var body: some View {
        VStack(alignment: .leading, spacing: 14) {
            GlassCard(padding: 16, cornerRadius: 22) {
                VStack(alignment: .leading, spacing: 12) {
                    Text("京东短信登录（仅用于取件身份码）").font(.headline)
                    TextField("11 位手机号", text: $phone)
                        .keyboardType(.phonePad)
                        .padding(12)
                        .background(RoundedRectangle(cornerRadius: 12, style: .continuous).fill(Color.primary.opacity(0.06)))

                    HStack(spacing: 10) {
                        TextField("短信验证码", text: $smsCode)
                            .keyboardType(.numberPad)
                            .padding(12)
                            .background(RoundedRectangle(cornerRadius: 12, style: .continuous).fill(Color.primary.opacity(0.06)))
                        Button {
                            Task { await startJcap() }
                        } label: {
                            Text(cooldown > 0 ? "\(cooldown)s" : "滑块发码")
                                .font(.caption.weight(.bold))
                                .foregroundStyle(.white)
                                .padding(.horizontal, 14).padding(.vertical, 12)
                                .background(RoundedRectangle(cornerRadius: 12, style: .continuous).fill(cooldown > 0 || busy ? Color.secondary : Color(hex: 0xC81623)))
                        }
                        .buttonStyle(.plain)
                        .disabled(cooldown > 0 || busy)
                    }

                    if let msg = info { Text(msg).font(.caption).foregroundStyle(Color(hex: 0x059669)) }
                    if let err = error { Text(err).font(.caption).foregroundStyle(Color(hex: 0xDC2626)) }

                    Button(busy ? "登录中…" : "确认登录") {
                        Task { await verifySms() }
                    }
                    .buttonStyle(PrimaryButtonStyle(color: Color(hex: 0xC81623)))
                    .disabled(busy || smsCode.trimmed.isEmpty)
                }
            }

            GlassCard(padding: 14, cornerRadius: 20) {
                DisclosureGroup("手动输入 pt_key / pt_pin（备用）", isExpanded: $showManual) {
                    VStack(spacing: 10) {
                        TextField("pt_key", text: $manualPtKey)
                            .textInputAutocapitalization(.never).autocorrectionDisabled()
                            .padding(10)
                            .background(RoundedRectangle(cornerRadius: 10, style: .continuous).fill(Color.primary.opacity(0.06)))
                        TextField("pt_pin", text: $manualPtPin)
                            .textInputAutocapitalization(.never).autocorrectionDisabled()
                            .padding(10)
                            .background(RoundedRectangle(cornerRadius: 10, style: .continuous).fill(Color.primary.opacity(0.06)))
                        Button("保存京东凭据") {
                            let cred = JdParcelClient.shared.makeManualCredential(ptKey: manualPtKey, ptPin: manualPtPin)
                            onLoggedIn(cred)
                        }
                        .buttonStyle(PrimaryButtonStyle(color: app.accentColor))
                        .disabled(manualPtKey.trimmed.isEmpty || manualPtPin.trimmed.isEmpty)
                    }
                    .padding(.top, 10)
                }
                .font(.caption.weight(.semibold))
            }
        }
        .sheet(item: Binding(
            get: { captchaUrl.map { IdentifiableURL(url: $0) } },
            set: { if $0 == nil { captchaUrl = nil } }
        )) { wrap in
            JdCaptchaWebSheet(captchaUrl: wrap.url) { vt in
                captchaUrl = nil
                Task { await sendSms(vt: vt) }
            }
            .presentationDetents([.medium])
        }
        .onDisappear { cooldownTask?.cancel() }
    }

    private func startJcap() async {
        busy = true; error = nil; info = nil
        defer { busy = false }
        do {
            captchaUrl = try await JdParcelClient.shared.prepareSmsLogin(phone: phone)
        } catch {
            self.error = error.localizedDescription
        }
    }

    private func sendSms(vt: String) async {
        busy = true; error = nil
        defer { busy = false }
        do {
            try await JdParcelClient.shared.sendSmsWithVt(vt)
            info = "验证码已发送，请留意短信"
            startCooldown()
        } catch {
            self.error = error.localizedDescription
        }
    }

    private func verifySms() async {
        busy = true; error = nil
        defer { busy = false }
        do {
            let cred = try await JdParcelClient.shared.verifySmsCode(smsCode)
            onLoggedIn(cred)
        } catch {
            self.error = error.localizedDescription
        }
    }

    private func startCooldown() {
        cooldownTask?.cancel()
        cooldown = 60
        cooldownTask = Task {
            while cooldown > 0 && !Task.isCancelled {
                try? await Task.sleep(nanoseconds: 1_000_000_000)
                if !Task.isCancelled { cooldown -= 1 }
            }
        }
    }
}

// MARK: - 4. 顺丰登录（极验 v4 + MIMP 短信 + 手动 YJY-Auth JWT 回退）

private struct SfLoginForm: View {
    @EnvironmentObject private var app: AppModel
    let onLoggedIn: (ParcelCredential) -> Void

    @State private var phone = ""
    @State private var smsCode = ""
    @State private var cooldown = 0
    @State private var cooldownTask: Task<Void, Never>?
    @State private var busy = false
    @State private var error: String?
    @State private var info: String?

    @State private var showGeetest = false
    @State private var showManual = false
    @State private var manualJwt = ""

    var body: some View {
        VStack(alignment: .leading, spacing: 14) {
            GlassCard(padding: 16, cornerRadius: 22) {
                VStack(alignment: .leading, spacing: 12) {
                    Text("顺丰校园驿站短信登录").font(.headline)
                    TextField("11 位手机号", text: $phone)
                        .keyboardType(.phonePad)
                        .padding(12)
                        .background(RoundedRectangle(cornerRadius: 12, style: .continuous).fill(Color.primary.opacity(0.06)))

                    HStack(spacing: 10) {
                        TextField("短信验证码", text: $smsCode)
                            .keyboardType(.numberPad)
                            .padding(12)
                            .background(RoundedRectangle(cornerRadius: 12, style: .continuous).fill(Color.primary.opacity(0.06)))
                        Button {
                            error = nil; info = nil
                            guard phone.trimmed.count == 11 else {
                                error = "请先输入正确的 11 位手机号"
                                return
                            }
                            showGeetest = true
                        } label: {
                            Text(cooldown > 0 ? "\(cooldown)s" : "验证发码")
                                .font(.caption.weight(.bold))
                                .foregroundStyle(.white)
                                .padding(.horizontal, 14).padding(.vertical, 12)
                                .background(RoundedRectangle(cornerRadius: 12, style: .continuous).fill(cooldown > 0 || busy ? Color.secondary : Color(hex: 0x30343B)))
                        }
                        .buttonStyle(.plain)
                        .disabled(cooldown > 0 || busy)
                    }

                    if let msg = info { Text(msg).font(.caption).foregroundStyle(Color(hex: 0x059669)) }
                    if let err = error { Text(err).font(.caption).foregroundStyle(Color(hex: 0xDC2626)) }

                    Button(busy ? "登录中…" : "确认登录") {
                        Task { await doLogin() }
                    }
                    .buttonStyle(PrimaryButtonStyle(color: Color(hex: 0x30343B)))
                    .disabled(busy || smsCode.trimmed.isEmpty)
                }
            }

            GlassCard(padding: 14, cornerRadius: 20) {
                DisclosureGroup("手动粘贴 YJY-Auth JWT（备用）", isExpanded: $showManual) {
                    VStack(spacing: 10) {
                        TextField("YJY-Auth JWT", text: $manualJwt)
                            .textInputAutocapitalization(.never).autocorrectionDisabled()
                            .padding(10)
                            .background(RoundedRectangle(cornerRadius: 10, style: .continuous).fill(Color.primary.opacity(0.06)))
                        Button("保存顺丰凭据") {
                            let cred = SfParcelClient.shared.makeLegacyCredential(yjyJwt: manualJwt)
                            onLoggedIn(cred)
                        }
                        .buttonStyle(PrimaryButtonStyle(color: app.accentColor))
                        .disabled(manualJwt.trimmed.isEmpty)
                    }
                    .padding(.top, 10)
                }
                .font(.caption.weight(.semibold))
            }
        }
        .sheet(isPresented: $showGeetest) {
            SfGeetestWebSheet { res in
                showGeetest = false
                switch res {
                case .success(let args):
                    Task { await sendSms(args: args) }
                case .failure(let err):
                    error = err.localizedDescription
                }
            }
            .presentationDetents([.medium])
        }
        .onDisappear { cooldownTask?.cancel() }
    }

    private func sendSms(args: SfGeetestArgs) async {
        busy = true; error = nil
        defer { busy = false }
        do {
            try await SfParcelClient.shared.sendSms(phone: phone, geetest: args)
            info = "验证码已发送，请留意短信"
            startCooldown()
        } catch {
            self.error = error.localizedDescription
        }
    }

    private func doLogin() async {
        busy = true; error = nil
        defer { busy = false }
        do {
            let cred = try await SfParcelClient.shared.loginWithSms(phone: phone, smsCode: smsCode)
            onLoggedIn(cred)
        } catch {
            self.error = error.localizedDescription
        }
    }

    private func startCooldown() {
        cooldownTask?.cancel()
        cooldown = 60
        cooldownTask = Task {
            while cooldown > 0 && !Task.isCancelled {
                try? await Task.sleep(nanoseconds: 1_000_000_000)
                if !Task.isCancelled { cooldown -= 1 }
            }
        }
    }
}

private struct IdentifiableURL: Identifiable {
    let id = UUID()
    let url: URL
}
