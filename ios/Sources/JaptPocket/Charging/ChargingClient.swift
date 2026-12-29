import Foundation
import UIKit

/// 闪开充电网络客户端与会话持久化（完全对齐 Android 端 `ChargingRepository.kt`）。
final class ChargingClient {
    static let shared = ChargingClient()

    private static let defaultBase = "https://wemp.issks.com"
    private var base: String {
        ControlPlaneRuntime.shared.endpoint(
            moduleId: ControlPlaneModuleIds.charging,
            key: "apiBase",
            defaultURL: Self.defaultBase
        )
    }
    private let wechatReferer = "https://servicewechat.com/wx9a52264f55a86ce1/273/page-frame.html"
    private let wechatUA = "Mozilla/5.0 (Linux; Android 15; wv) AppleWebKit/537.36 (KHTML, like Gecko) Version/4.0 Chrome/156.0.8078.81 Mobile Safari/537.36 XWEB/1560073 MMWEBSDK/20261102 MicroMessenger/8.0.81.3240 WeChat/arm64 Weixin NetType/WIFI Language/zh_CN ABI/arm64 MiniProgramEnv/android"
    private let keychainService = "com.japt.pocket.ios.charging"
    private let keychainAccount = "japt.charging.session.v1"
    private let fallbackFile = "charging.session.secure.json"

    private let session: URLSession
    private let lock = NSLock()
    private var sessionEpoch: Int64 = 1
    private var cachedSession: ChargingSession

    private init() {
        let cfg = URLSessionConfiguration.ephemeral
        cfg.httpShouldSetCookies = false
        cfg.httpCookieAcceptPolicy = .never
        cfg.timeoutIntervalForRequest = 20
        cfg.timeoutIntervalForResource = 25
        self.session = URLSession(configuration: cfg)
        let savedData = KeychainStore.load(service: keychainService, account: keychainAccount) ?? DiskStore.readRaw(name: fallbackFile)
        if let data = savedData,
           let s = try? JSONDecoder().decode(ChargingSession.self, from: data) {
            self.cachedSession = s
        } else {
            self.cachedSession = ChargingSession()
        }
    }

    // MARK: - Session / Epoch

    func currentSession() -> ChargingSession {
        lock.withLock { cachedSession }
    }

    func currentEpoch() -> Int64 {
        lock.withLock { sessionEpoch }
    }

    func saveLogin(token: String, mobile: String) {
        let updated = ChargingSession(token: token.trimmed, mobile: mobile.trimmed, lastRecordId: "")
        lock.withLock {
            sessionEpoch += 1
            cachedSession = updated
        }
        persist(updated)
    }

    func clearSession() {
        lock.withLock {
            sessionEpoch += 1
            cachedSession = ChargingSession()
        }
        KeychainStore.delete(service: keychainService, account: keychainAccount)
        DiskStore.delete(name: fallbackFile)
    }

    private func commitLastRecordIfEpoch(_ recordId: String, expectedEpoch: Int64, expectedToken: String) {
        var toSave: ChargingSession? = nil
        lock.withLock {
            if sessionEpoch == expectedEpoch && cachedSession.token == expectedToken {
                cachedSession.lastRecordId = recordId
                toSave = cachedSession
            }
        }
        if let s = toSave { persist(s) }
    }

    private func persist(_ s: ChargingSession) {
        if let data = try? JSONEncoder().encode(s) {
            if KeychainStore.save(data, service: keychainService, account: keychainAccount) {
                DiskStore.delete(name: fallbackFile)
            } else {
                DiskStore.writeRaw(data, name: fallbackFile)
            }
        }
    }

    // MARK: - Request Builder

    private func applyOfficialHeaders(_ req: inout URLRequest, locationWgs84: GeoPoint, token: String?) {
        let gcj = ChinaCoordinates.wgs84ToGcj02(locationWgs84)
        req.setValue("application/json", forHTTPHeaderField: "Accept")
        req.setValue(wechatReferer, forHTTPHeaderField: "Referer")
        req.setValue(wechatUA, forHTTPHeaderField: "User-Agent")
        req.setValue("iPhone", forHTTPHeaderField: "brands")
        req.setValue("iOS \(ProcessInfo.processInfo.operatingSystemVersionString)", forHTTPHeaderField: "systemPhone")
        req.setValue("utf-8", forHTTPHeaderField: "charset")
        req.setValue(String(format: "%.6f", locale: Locale(identifier: "en_US_POSIX"), gcj.latitude), forHTTPHeaderField: "latitude")
        req.setValue(String(format: "%.6f", locale: Locale(identifier: "en_US_POSIX"), gcj.longitude), forHTTPHeaderField: "longitude")
        if let tk = token, !tk.isEmpty {
            req.setValue(tk, forHTTPHeaderField: "token")
        }
    }

    private func execute(_ req: URLRequest, allowRetry: Bool) async throws -> String {
        let attempts = allowRetry ? 2 : 1
        var lastErr: Error?
        for attempt in 0..<attempts {
            var current = req
            if attempt > 0 { current.setValue("close", forHTTPHeaderField: "Connection") }
            do {
                let (data, resp) = try await session.data(for: current)
                if let http = resp as? HTTPURLResponse {
                    switch http.statusCode {
                    case 200...299:
                        break
                    case 401:
                        throw ChargingError("闪开登录已过期，请重新登录", authExpired: true)
                    case 429:
                        throw ChargingError("充电服务请求太频繁，请稍后再试")
                    case 500...599:
                        throw ChargingError("闪开充电服务暂时不可用，请稍后重试")
                    default:
                        throw ChargingError("闪开充电服务返回异常（HTTP \(http.statusCode)）")
                    }
                }
                let text = HTTP.text(data)
                if text.trimmed.isEmpty {
                    throw ChargingError("闪开充电服务返回了空内容")
                }
                return text
            } catch let e as ChargingError {
                throw e
            } catch {
                lastErr = error
                if attempt + 1 < attempts {
                    try? await Task.sleep(nanoseconds: UInt64(160 * (attempt + 1)) * 1_000_000)
                }
            }
        }
        throw ChargingError("闪开充电网络异常：\(lastErr?.localizedDescription ?? "请稍后重试")")
    }

    private func requireValidMobile(_ raw: String) throws -> String {
        let m = raw.trimmed
        guard m.count == 11, m.first == "1", m.allSatisfy(\.isNumber) else {
            throw ChargingError("请输入正确的 11 位手机号")
        }
        return m
    }

    // MARK: - Public Endpoints

    func nearby(locationWgs84: GeoPoint, page: Int = 1, pageSize: Int = 30) async throws -> ChargingNearbyResult {
        let gcj = ChinaCoordinates.wgs84ToGcj02(locationWgs84)
        var req = URLRequest(url: URL(string: base + "/device/v1/near/station")!)
        req.httpMethod = "POST"
        req.setValue("application/json", forHTTPHeaderField: "Accept")
        req.setValue("okhttp/3.12.1", forHTTPHeaderField: "User-Agent")
        req.setValue("application/json; charset=utf-8", forHTTPHeaderField: "Content-Type")
        let body: [String: Any] = [
            "page": max(1, page),
            "pageSize": min(max(1, pageSize), 50),
            "scale": 1,
            "latitude": gcj.latitude,
            "longitude": gcj.longitude,
            "userLatitude": gcj.latitude,
            "userLongitude": gcj.longitude,
        ]
        req.httpBody = try JSONSerialization.data(withJSONObject: body)
        let raw = try await execute(req, allowRetry: false)
        return try ChargingParser.parseNearbyStations(raw)
    }

    func loadOutletStatuses(stationId: Int64) async throws -> [ChargingOutletStatus] {
        var listReq = URLRequest(url: URL(string: "\(base)/charge/v1/outlet/station/outlets/\(stationId)")!)
        listReq.httpMethod = "GET"
        listReq.setValue("application/json", forHTTPHeaderField: "Accept")
        listReq.setValue("okhttp/3.12.1", forHTTPHeaderField: "User-Agent")
        let listRaw = try await execute(listReq, allowRetry: true)
        let outlets = try ChargingParser.parseOutlets(listRaw)
        guard !outlets.isEmpty else { return [] }

        let token = currentSession().token
        return try await withThrowingTaskGroup(of: ChargingOutletStatus.self) { group in
            for outlet in outlets {
                group.addTask { [weak self] in
                    guard let self else {
                        return ChargingOutletStatus(outletNo: outlet.outletNo, serialNo: outlet.serialNo, name: outlet.name)
                    }
                    let encoded = outlet.outletNo.addingPercentEncoding(withAllowedCharacters: .urlPathAllowed) ?? outlet.outletNo
                    var req = URLRequest(url: URL(string: "\(self.base)/charge/v1/charging/outlet/\(encoded)")!)
                    req.httpMethod = "GET"
                    if !token.isEmpty {
                        self.applyOfficialHeaders(&req, locationWgs84: ChinaCoordinates.chargingCampusWgs84, token: token)
                    } else {
                        req.setValue("application/json", forHTTPHeaderField: "Accept")
                        req.setValue("okhttp/3.12.1", forHTTPHeaderField: "User-Agent")
                    }
                    do {
                        let raw = try await self.execute(req, allowRetry: true)
                        return try ChargingParser.parseOutletStatus(raw, fallback: outlet)
                    } catch let e as ChargingError where e.authExpired {
                        throw e
                    } catch {
                        return ChargingOutletStatus(outletNo: outlet.outletNo, serialNo: outlet.serialNo, name: outlet.name, availability: .unknown)
                    }
                }
            }
            var out: [ChargingOutletStatus] = []
            for try await st in group { out.append(st) }
            out.sort { $0.serialNo < $1.serialNo }
            return out
        }
    }

    // MARK: - Auth Endpoints

    func loadCaptcha() async throws -> ChargingCaptcha {
        var req = URLRequest(url: URL(string: base + "/user/v1/genCaptcha?type=SLIDER")!)
        req.httpMethod = "POST"
        applyOfficialHeaders(&req, locationWgs84: ChinaCoordinates.chargingCampusWgs84, token: nil)
        req.setValue("application/json; charset=utf-8", forHTTPHeaderField: "Content-Type")
        req.httpBody = Data()
        let raw = try await execute(req, allowRetry: false)
        return try ChargingParser.parseCaptcha(raw)
    }

    func verifySlider(
        captcha: ChargingCaptcha,
        points: [ChargingSliderPoint],
        renderedBgWidth: Int,
        renderedBgHeight: Int,
        renderedTplWidth: Int,
        renderedTplHeight: Int
    ) async throws -> String {
        var req = URLRequest(url: URL(string: base + "/user/v1/check?type=SLIDER")!)
        req.httpMethod = "POST"
        applyOfficialHeaders(&req, locationWgs84: ChinaCoordinates.chargingCampusWgs84, token: nil)
        req.setValue("application/json; charset=utf-8", forHTTPHeaderField: "Content-Type")
        req.httpBody = try ChargingParser.buildSliderPayload(
            captcha: captcha,
            points: points,
            renderedBgWidth: renderedBgWidth,
            renderedBgHeight: renderedBgHeight,
            renderedTplWidth: renderedTplWidth,
            renderedTplHeight: renderedTplHeight
        )
        let raw = try await execute(req, allowRetry: false)
        return try ChargingParser.parseSliderVerifyToken(raw)
    }

    func sendSmsCode(mobile: String, sliderToken: String) async throws -> String {
        let m = try requireValidMobile(mobile)
        let tk = sliderToken.trimmed
        guard !tk.isEmpty else { throw ChargingError("请先完成滑块验证") }
        var comps = URLComponents(string: base + "/user/v2/wx/auth/issks/sms-send")!
        comps.queryItems = [
            URLQueryItem(name: "mobile", value: m),
            URLQueryItem(name: "token", value: tk),
        ]
        var req = URLRequest(url: comps.url!)
        req.httpMethod = "GET"
        applyOfficialHeaders(&req, locationWgs84: ChinaCoordinates.chargingCampusWgs84, token: nil)
        let raw = try await execute(req, allowRetry: false)
        return try ChargingParser.parseSmsSendResult(raw)
    }

    func loginWithSms(mobile: String, code: String) async throws -> ChargingLoginResult {
        let m = try requireValidMobile(mobile)
        let c = code.trimmed
        guard !c.isEmpty else { throw ChargingError("请输入短信验证码") }
        var req = URLRequest(url: URL(string: base + "/user/v1/common/auth/issks/register")!)
        req.httpMethod = "POST"
        applyOfficialHeaders(&req, locationWgs84: ChinaCoordinates.chargingCampusWgs84, token: nil)
        req.setValue("application/json; charset=utf-8", forHTTPHeaderField: "Content-Type")
        req.httpBody = try JSONSerialization.data(withJSONObject: ["code": c, "mobile": m])
        let raw = try await execute(req, allowRetry: false)
        let res = try ChargingParser.parseLoginResult(raw, inputMobile: m)
        saveLogin(token: res.token, mobile: res.mobile)
        return res
    }

    func refreshAccount() async throws -> ChargingAccount {
        let s = currentSession()
        guard s.isLoggedIn else { throw ChargingError("请先登录闪开账号", authExpired: true) }
        var req = URLRequest(url: URL(string: base + "/user/v1/userInfo")!)
        req.httpMethod = "POST"
        applyOfficialHeaders(&req, locationWgs84: ChinaCoordinates.chargingCampusWgs84, token: s.token)
        req.setValue("application/json; charset=utf-8", forHTTPHeaderField: "Content-Type")
        req.httpBody = Data("{}".utf8)
        let raw = try await execute(req, allowRetry: false)
        return try ChargingParser.parseAccount(raw, fallbackMobile: s.mobile)
    }

    // MARK: - Start / Stop Charging

    private func requireTokenForWrite(expectedEpoch: Int64) throws -> ChargingSession {
        try lock.withLock {
            guard sessionEpoch == expectedEpoch else {
                throw ChargingError("闪开账号会话已变化，已中止操作，请刷新后重试", authExpired: true)
            }
            guard cachedSession.isLoggedIn else {
                throw ChargingError("请先登录闪开账号", authExpired: true)
            }
            return cachedSession
        }
    }

    func startCharging(outlet: ChargingOutletStatus, locationWgs84: GeoPoint?, expectedEpoch: Int64, safeOpenFlag: Int = 0) async throws -> ChargingOpenResult {
        try ControlPlaneRuntime.shared.requireNativeWriteAllowed(ControlPlaneModuleIds.charging)
        let s = try requireTokenForWrite(expectedEpoch: expectedEpoch)
        guard outlet.availability == .available, outlet.hardwareOnline == true, outlet.recordId == nil else {
            throw ChargingError("当前插座不可启动，请刷新后再试")
        }
        guard let bType = outlet.billingType, let bTypeId = outlet.stationBillingTypeId else {
            throw ChargingError("该插座缺少计费方案参数，暂不支持启动")
        }
        let useSafe = (safeOpenFlag != 0 && (outlet.safeOpenFlag ?? 0) > 0) ? 1 : 0
        var req = URLRequest(url: URL(string: base + "/charge/v1/charging/open")!)
        req.httpMethod = "POST"
        applyOfficialHeaders(&req, locationWgs84: locationWgs84 ?? ChinaCoordinates.chargingCampusWgs84, token: s.token)
        req.setValue("application/json; charset=utf-8", forHTTPHeaderField: "Content-Type")
        let body: [String: Any] = [
            "billingType": bType,
            "outletNo": outlet.outletNo,
            "safeOpenFlag": useSafe,
            "couponId": 0,
            "chargingLength": 0,
            "chargingAmount": 0,
            "stationBillingTypeId": bTypeId,
        ]
        req.httpBody = try JSONSerialization.data(withJSONObject: body)
        let raw = try await execute(req, allowRetry: false)
        let res = try ChargingParser.parseOpenResult(raw)
        if let rid = res.recordId {
            commitLastRecordIfEpoch(String(rid), expectedEpoch: expectedEpoch, expectedToken: s.token)
        }
        return res
    }

    func stopCharging(recordId: Int64, expectedEpoch: Int64) async throws -> String {
        let s = try requireTokenForWrite(expectedEpoch: expectedEpoch)
        guard recordId > 0 else { throw ChargingError("充电记录 ID 无效") }
        var req = URLRequest(url: URL(string: base + "/charge/v1/end-charge/with-id")!)
        req.httpMethod = "POST"
        applyOfficialHeaders(&req, locationWgs84: ChinaCoordinates.chargingCampusWgs84, token: s.token)
        req.setValue("application/json; charset=utf-8", forHTTPHeaderField: "Content-Type")
        req.httpBody = try JSONSerialization.data(withJSONObject: [
            "chargingEndStatus": 4,
            "recordId": recordId,
        ])
        let raw = try await execute(req, allowRetry: false)
        let msg = try ChargingParser.parseStopResult(raw)
        commitLastRecordIfEpoch("", expectedEpoch: expectedEpoch, expectedToken: s.token)
        return msg
    }
}
