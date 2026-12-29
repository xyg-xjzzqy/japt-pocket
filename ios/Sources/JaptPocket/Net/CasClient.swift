import Foundation

struct CasCaptcha: Equatable {
    var uid: String
    var content: String // data:image/png;base64,...
}

struct CasLoginResult: Equatable {
    var tgt: String
    var ticket: String?
}

/// 统一身份认证（联奕 CAS）客户端，与 Android 端 CasClient.kt 行为一致。
struct CasClient {
    private let ua = SchoolConfig.mobileUserAgent

    /// 获取图形验证码（学校 CAS 目前每次登录都需要）。
    func fetchKaptcha() async -> CasCaptcha? {
        guard let url = URL(string: SchoolConfig.casKaptchaURL) else { return nil }
        let req = HTTP.request(url, headers: ["User-Agent": ua, "Accept": "application/json, text/plain, */*"])
        guard let (code, data, _) = try? await HTTP.send(req), (200..<300).contains(code) else { return nil }
        guard let obj = JSONUtil.parse(data) as? [String: Any] else { return nil }
        guard let uid = JSONUtil.stringValue(obj["uid"]), let content = JSONUtil.stringValue(obj["content"]) else { return nil }
        return CasCaptcha(uid: uid, content: content)
    }

    /// 账号密码登录：密码用学校 CAS 前端同款「无填充教科书式 RSA」加密。
    func login(
        account: String,
        password: String,
        service: String? = SchoolConfig.casDefaultService,
        captcha: CasCaptcha?,
        captchaCode: String?,
        otpCode: String? = nil
    ) async throws -> CasLoginResult {
        let secret = RSA.encryptRawHex(
            plain: password,
            modulusHex: SchoolConfig.casRSAModulusHex,
            exponentHex: SchoolConfig.casRSAExponentHex
        )
        var fields: [(String, String)] = [
            ("username", account),
            ("password", secret),
            ("loginType", ""),
        ]
        if let service, !service.isEmpty { fields.append(("service", service)) }
        if let captcha {
            fields.append(("id", captcha.uid))
            fields.append(("code", (captchaCode ?? "").trimmed))
        }
        if let otp = otpCode?.trimmed, !otp.isEmpty { fields.append(("otpcode", otp)) }

        guard let url = URL(string: SchoolConfig.casTicketsURL) else { throw AppError.parse("统一认证地址无效") }
        let req = HTTP.request(
            url,
            method: "POST",
            headers: [
                "User-Agent": ua,
                "Content-Type": "application/x-www-form-urlencoded; charset=UTF-8",
                "Accept": "application/json, text/plain, */*",
            ],
            body: HTTP.formBody(fields)
        )
        let (code, data, _) = try await HTTP.send(req)
        let bodyText = HTTP.text(data)
        if !(200..<300).contains(code) {
            let serverMsg = firstGroup("\"message\"\\s*:\\s*\"([^\"]*)\"", bodyText)
            var detail = "HTTP \(code)"
            if let m = serverMsg, !m.isEmpty {
                detail += "：\(m)"
            } else if !bodyText.trimmed.isEmpty {
                detail += "：" + String(bodyText.replacingOccurrences(of: "\\s+", with: " ", options: .regularExpression).prefix(120))
            }
            throw AppError.server(code, detail)
        }
        guard let env = JSONUtil.parse(data) as? [String: Any] else {
            throw AppError.parse("统一认证返回无法解析的内容")
        }
        let dataObj = env["data"] as? [String: Any]
        let tgt = JSONUtil.stringValue(env["tgt"]) ?? JSONUtil.stringValue(dataObj?["tgt"])
        if let tgt, !tgt.isEmpty {
            let ticket = JSONUtil.stringValue(env["ticket"]) ?? JSONUtil.stringValue(dataObj?["ticket"])
            return CasLoginResult(tgt: tgt, ticket: ticket)
        }
        let codeStr = JSONUtil.stringValue(dataObj?["code"]) ?? ""
        let upper = codeStr.uppercased()
        let meta = env["meta"] as? [String: Any]
        let status = JSONUtil.stringValue(meta?["statusCode"]).flatMap { Int($0) } ?? 0

        if upper.contains("PASS") || upper.contains("CREDENTIAL") {
            throw AppError.badCredentials("学号或密码错误（code=\(codeStr)）")
        }
        if ["KAPTCHA", "CAPTCHA", "VALID", "VERIFY", "CODEFALSE"].contains(where: { upper.contains($0) }) {
            throw AppError.captchaRequired("图形验证码错误或已失效，请刷新后重试")
        }
        if upper.contains("OTP") {
            throw AppError.otpRequired("账号已开启二次验证，请输入动态口令")
        }
        if codeStr.isEmpty {
            throw AppError.parse("统一认证未返回票据（status=\(status)）")
        }
        throw AppError.server(status, "登录失败（code=\(codeStr)）")
    }

    /// 用 CAS TGT 签发目标业务系统的 ST。新教务（Jwxt 单点入口）额外要求 loginToken=loginToken。
    func serviceTicket(tgt: String, service: String, loginToken: String? = nil) async throws -> String {
        var fields: [(String, String)] = [("service", service)]
        if let loginToken, !loginToken.isEmpty { fields.append(("loginToken", loginToken)) }
        let escaped = tgt.addingPercentEncoding(withAllowedCharacters: .urlPathAllowed) ?? tgt
        guard let url = URL(string: "\(SchoolConfig.casTicketsURL)/\(escaped)") else { throw AppError.parse("统一认证地址无效") }
        let req = HTTP.request(
            url,
            method: "POST",
            headers: [
                "User-Agent": ua,
                "Content-Type": "application/x-www-form-urlencoded; charset=UTF-8",
                "Accept": "text/plain, */*",
            ],
            body: HTTP.formBody(fields)
        )
        let (code, data, _) = try await HTTP.send(req)
        let ticket = HTTP.text(data).trimmed
        if !(200..<300).contains(code) {
            throw AppError.reLogin("统一认证会话已失效，请重新登录")
        }
        if ticket.uppercased().hasPrefix("ST-") { return ticket }
        throw AppError.reLogin("统一认证会话已失效，请重新登录")
    }

    private func firstGroup(_ pattern: String, _ input: String) -> String? {
        guard let re = try? NSRegularExpression(pattern: pattern, options: []),
              let m = re.firstMatch(in: input, options: [], range: NSRange(input.startIndex..., in: input)),
              let r = Range(m.range(at: 1), in: input) else { return nil }
        return String(input[r])
    }
}
