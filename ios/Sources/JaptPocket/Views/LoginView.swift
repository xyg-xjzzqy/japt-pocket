import SwiftUI
import UIKit

/// 统一身份认证登录页：一次输入学号密码，先连接 CAS，再用票据免密连接正方教务。
struct LoginView: View {
    @EnvironmentObject private var app: AppModel
    @Environment(\.dismiss) private var dismiss

    @State private var account = ""
    @State private var password = ""
    @State private var captchaCode = ""
    @State private var otpCode = ""
    @State private var showOTP = false
    @State private var showPassword = false
    @State private var captcha: CasCaptcha?
    @State private var captchaImage: UIImage?
    @State private var loadingCaptcha = false
    @State private var submitting = false
    @State private var errorMessage: String?

    var body: some View {
        NavigationStack {
            ZStack {
                AppBackdrop().ignoresSafeArea()
                ScrollView {
                    VStack(alignment: .leading, spacing: 18) {
                        header
                        GlassCard { fields }
                        if let errorMessage {
                            HStack(alignment: .top, spacing: 8) {
                                Image(systemName: "exclamationmark.triangle.fill")
                                Text(errorMessage).fixedSize(horizontal: false, vertical: true)
                            }
                            .font(.footnote.weight(.medium))
                            .foregroundStyle(Color(hex: 0xD93025))
                            .padding(.horizontal, 14).padding(.vertical, 10)
                            .frame(maxWidth: .infinity, alignment: .leading)
                            .background(RoundedRectangle(cornerRadius: 14, style: .continuous).fill(Color(hex: 0xD93025).opacity(0.10)))
                        }
                        submitButton
                        footerNote
                    }
                    .padding(.horizontal, 18)
                    .padding(.top, 8)
                    .padding(.bottom, 30)
                }
            }
            .navigationTitle("连接校园账号")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .topBarLeading) {
                    Button("关闭") { dismiss() }.foregroundStyle(app.accentColor)
                }
            }
            .toolbarBackground(.hidden, for: .navigationBar)
        }
        .task {
            if account.isEmpty { account = app.session.casAccount }
            await loadCaptcha()
        }
    }

    private var header: some View {
        HStack(spacing: 14) {
            Image(systemName: "graduationcap.fill")
                .font(.system(size: 28, weight: .semibold))
                .foregroundStyle(.white)
                .frame(width: 62, height: 62)
                .background(RoundedRectangle(cornerRadius: 18, style: .continuous).fill(LinearGradient(colors: [app.accentColor, app.accentColor.opacity(0.62)], startPoint: .topLeading, endPoint: .bottomTrailing)))
                .shadow(color: app.accentColor.opacity(0.35), radius: 12, x: 0, y: 6)
            VStack(alignment: .leading, spacing: 4) {
                Text("吉职口袋").font(.system(size: 24, weight: .heavy, design: .rounded))
                Text("统一身份认证 · 登录后自动免密连接教务").font(.footnote).foregroundStyle(.secondary)
            }
        }
    }

    private var fields: some View {
        VStack(spacing: 14) {
            HStack(spacing: 10) {
                Image(systemName: "person.text.rectangle").foregroundStyle(app.accentColor).frame(width: 22)
                TextField("学号 / 工号", text: $account)
                    .textInputAutocapitalization(.never)
                    .autocorrectionDisabled()
                    .keyboardType(.asciiCapable)
                    .textContentType(.username)
            }
            Divider().opacity(0.5)
            HStack(spacing: 10) {
                Image(systemName: "lock").foregroundStyle(app.accentColor).frame(width: 22)
                Group {
                    if showPassword {
                        TextField("统一身份认证密码", text: $password)
                    } else {
                        SecureField("统一身份认证密码", text: $password)
                    }
                }
                .textInputAutocapitalization(.never)
                .autocorrectionDisabled()
                .textContentType(.password)
                Button {
                    showPassword.toggle()
                } label: {
                    Image(systemName: showPassword ? "eye.slash" : "eye").foregroundStyle(.secondary)
                }
                .buttonStyle(.plain)
            }
            Divider().opacity(0.5)
            HStack(spacing: 10) {
                Image(systemName: "checkmark.shield").foregroundStyle(app.accentColor).frame(width: 22)
                TextField("图形验证码", text: $captchaCode)
                    .textInputAutocapitalization(.never)
                    .autocorrectionDisabled()
                    .keyboardType(.asciiCapable)
                Button {
                    Task { await loadCaptcha() }
                } label: {
                    captchaThumb
                }
                .buttonStyle(.plain)
            }
            Divider().opacity(0.5)
            Button {
                withAnimation(.easeInOut(duration: 0.2)) { showOTP.toggle() }
            } label: {
                HStack {
                    Image(systemName: "key.horizontal").foregroundStyle(app.accentColor).frame(width: 22)
                    Text(showOTP ? "已开启二次验证（收起）" : "已开启二次验证？点此输入动态口令")
                        .font(.footnote).foregroundStyle(.secondary)
                    Spacer()
                    Image(systemName: showOTP ? "chevron.up" : "chevron.down").font(.caption).foregroundStyle(.secondary)
                }
                .contentShape(Rectangle())
            }
            .buttonStyle(.plain)
            if showOTP {
                HStack(spacing: 10) {
                    Image(systemName: "number").foregroundStyle(app.accentColor).frame(width: 22)
                    TextField("动态口令（6 位）", text: $otpCode)
                        .keyboardType(.numberPad)
                        .textContentType(.oneTimeCode)
                    if !otpCode.isEmpty {
                        Button { otpCode = "" } label: { Image(systemName: "xmark.circle.fill").foregroundStyle(.secondary) }.buttonStyle(.plain)
                    }
                }
            }
        }
    }

    @ViewBuilder private var captchaThumb: some View {
        if let img = captchaImage {
            Image(uiImage: img)
                .resizable()
                .interpolation(.none)
                .scaledToFit()
                .frame(width: 104, height: 34)
                .clipShape(RoundedRectangle(cornerRadius: 8, style: .continuous))
                .overlay(RoundedRectangle(cornerRadius: 8, style: .continuous).strokeBorder(Color.secondary.opacity(0.25), lineWidth: 0.6))
                .overlay(alignment: .bottomTrailing) {
                    Image(systemName: "arrow.clockwise.circle.fill")
                        .font(.system(size: 14))
                        .foregroundStyle(app.accentColor)
                        .background(Circle().fill(Color(uiColor: .systemBackground)).frame(width: 13, height: 13))
                        .offset(x: 4, y: 4)
                }
        } else {
            HStack(spacing: 4) {
                if loadingCaptcha {
                    ProgressView().controlSize(.small)
                } else {
                    Image(systemName: "arrow.clockwise")
                }
                Text(loadingCaptcha ? "加载中" : "刷新验证码").font(.footnote.weight(.medium))
            }
            .foregroundStyle(app.accentColor)
            .padding(.horizontal, 12).padding(.vertical, 8)
            .background(RoundedRectangle(cornerRadius: 10, style: .continuous).fill(app.accentColor.opacity(0.12)))
        }
    }

    private var submitButton: some View {
        Button {
            submit()
        } label: {
            HStack(spacing: 8) {
                if submitting { ProgressView().tint(.white) }
                Text(submitting ? (app.loginStage.isEmpty ? "正在登录…" : app.loginStage) : "登录并同步")
            }
        }
        .buttonStyle(PrimaryButtonStyle(color: app.accentColor))
        .disabled(submitting)
        .opacity(submitting ? 0.85 : 1)
    }

    private var footerNote: some View {
        VStack(alignment: .leading, spacing: 6) {
            Label("账号与密码仅在本机使用，会话凭据加密保存在系统钥匙串", systemImage: "lock.shield")
            Label("直连学校统一认证与正方教务官方接口，不经过任何中转服务器", systemImage: "network")
            Label("登录即表示同意遵守学校信息系统使用规范", systemImage: "checkmark.seal")
        }
        .font(.caption)
        .foregroundStyle(.secondary)
        .padding(.horizontal, 4)
    }

    private func loadCaptcha() async {
        loadingCaptcha = true
        defer { loadingCaptcha = false }
        let c = await CasClient().fetchKaptcha()
        captcha = c
        captchaImage = c.flatMap { Self.decodeDataURL($0.content) }
        captchaCode = ""
    }

    private func submit() {
        errorMessage = nil
        let acc = account.trimmed
        guard !acc.isEmpty else { errorMessage = "请输入学号或工号"; return }
        guard !password.isEmpty else { errorMessage = "请输入统一身份认证密码"; return }
        if captcha != nil && captchaCode.trimmed.isEmpty { errorMessage = "请输入图形验证码"; return }
        submitting = true
        let prevCasIssuedAt = app.session.casTgtIssuedAt
        Task {
            do {
                try await app.login(account: acc, password: password, captcha: captcha, captchaCode: captchaCode.trimmed, otpCode: otpCode.trimmed)
                submitting = false
                if app.session.zfConnected {
                    dismiss()
                } else {
                    errorMessage = app.lastSyncError ?? "教务免密连接未完成，请重新登录重试"
                    await loadCaptcha()
                }
            } catch {
                submitting = false
                let msg = AppError.userMessage(error)
                if app.session.casConnected && !app.session.zfConnected && app.session.casTgtIssuedAt != prevCasIssuedAt {
                    // 本次提交 CAS 已通过，仅教务未连通：关闭登录页，由首页提供“重试连接教务”
                    app.toast(msg)
                    dismiss()
                    return
                }
                errorMessage = msg
                if let e = error as? AppError, (e.isCaptcha || e.isReLogin || captcha != nil) {
                    await loadCaptcha()
                }
            }
        }
    }

    static func decodeDataURL(_ content: String) -> UIImage? {
        let raw: String
        if let r = content.range(of: "base64,") {
            raw = String(content[r.upperBound...])
        } else {
            raw = content
        }
        guard let data = Data(base64Encoded: raw, options: [.ignoreUnknownCharacters]) else { return nil }
        return UIImage(data: data)
    }
}
