import Foundation
import SwiftUI
import Combine

/// 胖乖生活状态机：短信登录 / Token 导入、余额与积分、今日签到与一键签到、常用设备与订单、
/// 扫码或 SN 绑定设备、设备详情与档位费率查询（下单支付/启停流程未移植）。
@MainActor
final class QiekjModel: ObservableObject {
    @Published var token: String?
    @Published var account: QiekjAccountInfo = QiekjAccountInfo()
    @Published var devices: [QiekjDevice] = []
    @Published var orders: [QiekjOrderItem] = []
    @Published var busy: String?
    @Published var errorMessage: String?
    @Published var infoMessage: String?
    @Published var smsCountdown: Int = 0
    @Published var phone: String = ""
    @Published var smsCode: String = ""
    @Published var tokenInput: String = ""
    @Published var deviceInput: String = ""
    @Published var inspection: QiekjInspectResult?
    /// 后付设备（饮水机/淋浴）活跃会话。
    @Published var activeRun: QiekjActiveRun?
    /// 最近一次结束用水/结算结果（用于展示未支付、待核对等结论）。
    @Published var lastStopResult: QiekjWaterStopResult?
    /// 预付费设备（洗衣/洗鞋/烘干/吹风/充电）最近一次下单-支付-启动结果，未完成时持久化以便重试。
    @Published var prepayOutcome: QiekjPrepayOutcome?
    /// 启动/结算当前进度文案。
    @Published var payProgress: String?

    private let client = QiekjClient.shared
    private let keychainService = "com.japt.pocket.ios.qiekj"
    private let keychainAccount = "token.v1"
    private let tokenFallbackFile = "qiekj-token.secure.json"
    private let snapshotFile = "qiekj-dashboard.json"
    private let activeRunFile = "qiekj_active_run.json"
    private let prepayFile = "qiekj_pending_prepay.json"
    private var countdownTask: Task<Void, Never>?
    private struct WaterSyncEvidence { var observation: QiekjObservation; var identify: String }

    var isLoggedIn: Bool { !(token ?? "").isEmpty }
    var isBusy: Bool { busy != nil }
    var hasPendingFinancialState: Bool { activeRun != nil || prepayOutcome != nil }
    var canSendCode: Bool { busy == nil && smsCountdown == 0 && phone.trimmed.count == 11 && phone.trimmed.allSatisfy { $0.isNumber } }
    var canLogin: Bool { busy == nil && phone.trimmed.count == 11 && !smsCode.trimmed.isEmpty }
    var canImportToken: Bool { busy == nil && !tokenInput.trimmed.isEmpty }

    private var ownerFingerprint: String {
        guard let t = token, !t.isEmpty else { return "" }
        return QiekjSigner.sha256Hex(t)
    }

    init() {
        var saved: String? = nil
        if let data = KeychainStore.load(service: keychainService, account: keychainAccount) {
            saved = String(data: data, encoding: .utf8)
        } else if let data = DiskStore.readRaw(name: tokenFallbackFile) {
            saved = String(data: data, encoding: .utf8)
        }
        if let s = saved?.trimmed, !s.isEmpty {
            token = s
            if let snap = DiskStore.load(QiekjSnapshot.self, name: snapshotFile), snap.ownerFingerprint == ownerFingerprint {
                account = snap.account
                devices = snap.devices
                orders = snap.orders
            }
            if let run = DiskStore.load(QiekjActiveRun.self, name: activeRunFile), run.ownerFingerprint == ownerFingerprint {
                activeRun = run
            }
            if let p = DiskStore.load(QiekjPrepayOutcome.self, name: prepayFile),
               !p.orderNo.isEmpty,
               (p.ownerFingerprint.isEmpty || p.ownerFingerprint == ownerFingerprint) {
                prepayOutcome = p
            }
        }
    }

    private func saveActiveRun() {
        if let r = activeRun, !r.ownerFingerprint.isEmpty {
            DiskStore.save(r, name: activeRunFile)
        } else {
            DiskStore.delete(name: activeRunFile)
        }
    }

    private func savePrepayOutcome() {
        if let p = prepayOutcome, !p.orderNo.isEmpty {
            DiskStore.save(p, name: prepayFile)
        } else {
            DiskStore.delete(name: prepayFile)
        }
    }

    // MARK: - 本地存储

    private func saveToken(_ raw: String, phoneHint: String = "") {
        let clean = raw.trimmed
        let previous = token ?? ""
        let hintPhone = phoneHint.trimmed
        if clean.isEmpty {
            token = nil
        } else {
            let newFp = QiekjSigner.sha256Hex(clean)
            if clean != previous {
                // 同手机号重登保留未结算后付会话与待核对预付单，防止 Token 过期导致丢失订单号或重复扣款
                let existingRun = activeRun ?? DiskStore.load(QiekjActiveRun.self, name: activeRunFile)
                let existingPrepay = prepayOutcome ?? DiskStore.load(QiekjPrepayOutcome.self, name: prepayFile)
                let keepRun = existingRun.flatMap { r -> QiekjActiveRun? in
                    if !hintPhone.isEmpty && !r.accountPhone.isEmpty && r.accountPhone == hintPhone {
                        var copy = r; copy.ownerFingerprint = newFp; return copy
                    }
                    return nil
                }
                let keepPrepay = existingPrepay.flatMap { p -> QiekjPrepayOutcome? in
                    if !hintPhone.isEmpty && !p.accountPhone.isEmpty && p.accountPhone == hintPhone {
                        var copy = p; copy.ownerFingerprint = newFp; return copy
                    }
                    return nil
                }
                account = QiekjAccountInfo()
                devices = []
                orders = []
                inspection = nil
                lastStopResult = nil
                activeRun = keepRun
                prepayOutcome = keepPrepay
                DiskStore.delete(name: snapshotFile)
                if let r = keepRun { DiskStore.save(r, name: activeRunFile) } else { DiskStore.delete(name: activeRunFile) }
                if let p = keepPrepay { DiskStore.save(p, name: prepayFile) } else { DiskStore.delete(name: prepayFile) }
            }
            token = clean
        }
        if clean.isEmpty {
            KeychainStore.delete(service: keychainService, account: keychainAccount)
            DiskStore.delete(name: tokenFallbackFile)
        } else if let data = clean.data(using: .utf8) {
            if !KeychainStore.save(data, service: keychainService, account: keychainAccount) {
                DiskStore.writeRaw(data, name: tokenFallbackFile)
            } else {
                DiskStore.delete(name: tokenFallbackFile)
            }
        }
    }

    private func saveSnapshot() {
        let snap = QiekjSnapshot(account: account, devices: devices, orders: orders, ownerFingerprint: ownerFingerprint)
        DiskStore.save(snap, name: snapshotFile)
    }

    /// 鉴权过期时仅清 Token，保留磁盘上的未结算后付会话与待核对预付单，同手机号重登后自动恢复。
    private func clearSessionOnly() {
        countdownTask?.cancel()
        token = nil
        payProgress = nil
        smsCountdown = 0
        KeychainStore.delete(service: keychainService, account: keychainAccount)
        DiskStore.delete(name: tokenFallbackFile)
    }

    private func clearAllLocal() {
        clearSessionOnly()
        account = QiekjAccountInfo()
        devices = []
        orders = []
        inspection = nil
        activeRun = nil
        lastStopResult = nil
        prepayOutcome = nil
        DiskStore.delete(name: snapshotFile)
        DiskStore.delete(name: activeRunFile)
        DiskStore.delete(name: prepayFile)
    }

    // MARK: - 消息

    func clearMessages() {
        errorMessage = nil
        infoMessage = nil
    }

    func clearInspection() {
        inspection = nil
    }

    private func handle(_ error: Error) {
        if let e = error as? QiekjError {
            if e.isAuthExpired {
                let hadPending = hasPendingFinancialState
                clearSessionOnly()
                errorMessage = hadPending ? "\(e.message)（未完成订单已保留，请用同一手机号重新登录）" : e.message
            } else {
                errorMessage = e.message
            }
        } else {
            errorMessage = "操作失败：\(error.localizedDescription)"
        }
    }

    // MARK: - 登录

    func sendCode() async {
        guard busy == nil else { return }
        let clean = phone.trimmed
        guard clean.count == 11, clean.allSatisfy({ $0.isNumber }) else { errorMessage = "请输入 11 位手机号"; return }
        busy = "code"
        errorMessage = nil
        infoMessage = nil
        defer { busy = nil }
        do {
            try await client.sendSmsCode(phone: clean)
            startCountdown()
            infoMessage = "验证码已发送，请留意手机短信"
        } catch {
            handle(error)
        }
    }

    func login() async {
        guard busy == nil else { return }
        let cleanPhone = phone.trimmed
        let code = smsCode.trimmed
        guard cleanPhone.count == 11 else { errorMessage = "请输入 11 位手机号"; return }
        guard !code.isEmpty else { errorMessage = "请输入短信验证码"; return }
        busy = "login"
        errorMessage = nil
        infoMessage = nil
        defer { busy = nil }
        do {
            let tk = try await client.loginWithSms(phone: cleanPhone, code: code)
            saveToken(tk, phoneHint: cleanPhone)
            smsCode = ""
            infoMessage = hasPendingFinancialState ? "登录成功，已恢复待核对订单" : "登录成功"
            await refreshAllInternal()
        } catch {
            handle(error)
        }
    }

    /// 导入登录 Token：支持纯 Token 或跨机迁移串 `qiekj-login:1|<token>`。
    func importToken() async {
        guard busy == nil else { return }
        let raw = tokenInput.trimmed
        guard !raw.isEmpty else { errorMessage = "请输入登录 Token 或迁移串"; return }
        busy = "import"
        errorMessage = nil
        infoMessage = nil
        defer { busy = nil }
        let parsed = QiekjSigner.parseScanInput(raw)
        let tk = (parsed.loginToken ?? raw).trimmed
        guard !tk.isEmpty, !tk.contains("://"), !tk.contains(" ") else {
            errorMessage = "无法识别登录 Token，请粘贴纯 Token 或 qiekj-login:1|… 迁移串"
            return
        }
        saveToken(tk)
        tokenInput = ""
        infoMessage = "已导入登录 Token，正在同步账号信息…"
        await refreshAllInternal()
    }

    func logout() {
        guard busy == nil else { return }
        clearAllLocal()
        infoMessage = "已退出胖乖账号"
    }

    private func startCountdown() {
        countdownTask?.cancel()
        smsCountdown = 60
        countdownTask = Task { [weak self] in
            while !Task.isCancelled {
                try? await Task.sleep(nanoseconds: 1_000_000_000)
                guard let self else { return }
                if self.smsCountdown <= 1 {
                    self.smsCountdown = 0
                    break
                }
                self.smsCountdown -= 1
            }
        }
    }

    // MARK: - 刷新

    func refreshAll() async {
        guard let tk = token, !tk.isEmpty, busy == nil else { return }
        busy = "refresh"
        errorMessage = nil
        defer { busy = nil }
        await refreshAllInternal()
    }

    private func refreshAllInternal() async {
        guard let tk = token, !tk.isEmpty else { return }
        var failures: [String] = []
        var authExpired = false
        func record(_ error: Error) {
            if let q = error as? QiekjError {
                if q.isAuthExpired { authExpired = true }
                failures.append(q.message)
            } else {
                failures.append(error.localizedDescription)
            }
        }

        var infoData: [String: Any]? = nil
        var balance: QiekjClient.BalanceInfo? = nil
        var signed: Bool? = nil
        var latestDevices: [QiekjDevice]? = nil
        var latestOrders: [QiekjOrderItem]? = nil

        do { infoData = try await client.fetchUserInfo(token: tk) } catch { record(error) }
        if !authExpired { do { balance = try await client.fetchBalance(token: tk) } catch { record(error) } }
        if !authExpired { do { signed = try await client.fetchTodaySignedIn(token: tk) } catch { record(error) } }
        if !authExpired { do { latestDevices = try await client.fetchLatestDevices(token: tk) } catch { record(error) } }
        if !authExpired { do { latestOrders = try await client.fetchOrders(token: tk) } catch { record(error) } }

        if authExpired {
            let hadPending = hasPendingFinancialState
            clearSessionOnly()
            errorMessage = hadPending
                ? "胖乖登录已失效，未完成订单已保留，请用同一手机号重新登录"
                : (failures.first ?? "胖乖登录状态已失效，请重新登录")
            return
        }
        let anySuccess = infoData != nil || balance != nil || signed != nil || latestDevices != nil || latestOrders != nil
        guard anySuccess else {
            errorMessage = failures.first ?? "刷新失败：服务端未返回可用数据"
            return
        }

        var newAccount = account
        if let info = infoData {
            newAccount.userName = info.zStr("userName") ?? info.zStr("realName") ?? account.userName
            newAccount.phone = info.zStr("phone") ?? account.phone
            newAccount.campusName = info.zStr("campusName") ?? account.campusName
            if let b = info.zStr("balance") { newAccount.balanceYuan = b }
        }
        if let bal = balance {
            if let b = bal.balance, !b.isEmpty { newAccount.balanceYuan = b }
            if let t = bal.tokenCoin, !t.isEmpty { newAccount.tokenCoin = t }
            if let i = bal.integral, !i.isEmpty { newAccount.integral = i }
        }
        if let s = signed { newAccount.signedInToday = s }
        account = newAccount

        if let nd = latestDevices {
            devices = QiekjParser.mergeDevices(primary: nd, secondary: devices)
        }
        if let no = latestOrders { orders = no }
        saveSnapshot()
        if let first = failures.first {
            errorMessage = "部分数据未更新：\(first)"
        } else {
            errorMessage = nil
        }

        // 后付活跃会话自动检测：只读同步设备状态，明确已停止才核对账单并自动结算（不发送停止指令、不重复扣款）。
        if let run = activeRun, !run.stopPendingConfirmation, !run.skuId.isEmpty,
           run.device.category == .water || run.device.category == .shower, token == tk {
            if let ev = try? await readActiveSyncEvidence(category: run.device.category, skuId: run.skuId, tk: tk), ev.observation == .stopped {
                let prevBusy = busy
                busy = "stop"
                payProgress = "设备已停止，正在核对账单…"
                do {
                    let r = try await settleStoppedBill(tk: tk, run: run, initialOrderNo: ev.identify.isEmpty ? run.orderNo : ev.identify, initialOrderId: nil, initialPayPrice: nil)
                    busy = prevBusy
                    payProgress = nil
                    finishStop(r)
                } catch {
                    busy = prevBusy
                    payProgress = nil
                    handle(error)
                }
            }
        }
    }

    // MARK: - 签到

    func doSignIn() async {
        guard let tk = token, !tk.isEmpty, busy == nil else { return }
        busy = "signin"
        errorMessage = nil
        infoMessage = nil
        defer { busy = nil }
        do {
            let msg = try await client.doDailySignIn(token: tk)
            account.signedInToday = true
            infoMessage = msg
            saveSnapshot()
            // 顺带刷新积分余额（失败不提示）
            if let bal = try? await client.fetchBalance(token: tk) {
                if let i = bal.integral, !i.isEmpty { account.integral = i }
                if let b = bal.balance, !b.isEmpty { account.balanceYuan = b }
                if let t = bal.tokenCoin, !t.isEmpty { account.tokenCoin = t }
                saveSnapshot()
            }
        } catch {
            handle(error)
        }
    }

    // MARK: - 添加设备

    func addDevice() async {
        guard token != nil, busy == nil else { return }
        let raw = deviceInput.trimmed
        guard !raw.isEmpty else { errorMessage = "请扫描/粘贴胖乖设备二维码、NQT/SN 或纯 SN 码后重试"; return }
        // 迁移串（qiekj-login:1|token）直接按导入 Token 处理
        if raw.lowercased().hasPrefix("qiekj-login:") {
            tokenInput = raw
            await importToken()
            return
        }
        busy = "scan"
        errorMessage = nil
        infoMessage = nil
        defer { busy = nil }
        guard let tk = token, !tk.isEmpty else { return }
        do {
            let dev = try await client.scanAndAddDevice(token: tk, rawInput: raw)
            devices = QiekjParser.mergeDevices(primary: [dev], secondary: devices)
            saveSnapshot()
            deviceInput = ""
            infoMessage = "已添加设备：\(dev.goodsName)"
        } catch {
            if let q = error as? QiekjError, q.isAuthExpired { handle(error) } else { handle(error) }
        }
    }

    // MARK: - 设备详情 / 档位

    func inspect(device: QiekjDevice) async {
        guard let tk = token, !tk.isEmpty, busy == nil else { return }
        busy = "inspect"
        errorMessage = nil
        inspection = nil
        defer { busy = nil }
        do {
            let result = try await client.inspectDevice(token: tk, device: device)
            inspection = result
            if case .ready(let enriched, _) = result {
                if let idx = devices.firstIndex(where: { $0.goodsId == enriched.goodsId }) {
                    devices[idx] = enriched
                    saveSnapshot()
                }
            }
        } catch {
            handle(error)
        }
    }
    // MARK: - 设备启动（后付：饮水机/淋浴解锁；预付：洗衣机/洗鞋机/烘干机/吹风机/充电桩 下单→支付→启动）

    /// 统一的“使用此档位”入口：根据设备类别分发到后付解锁或预付下单。
    func startDevice(device: QiekjDevice, sku: QiekjSkuOption) async {
        guard token != nil, busy == nil else { return }
        if device.category == .water || device.category == .shower {
            await startWaterOrShower(device: device, sku: sku)
        } else {
            await startPrepayDevice(device: device, sku: sku)
        }
    }

    // MARK: 后付（饮水机 / 淋浴）

    private func startWaterOrShower(device: QiekjDevice, sku: QiekjSkuOption) async {
        guard let tk = token, !tk.isEmpty else { return }
        guard activeRun == nil else {
            errorMessage = QiekjOperationLogic.activeAfterpayBlockMessage
            return
        }
        let isShower = device.category == .shower
        let catCode = device.categoryCode.isEmpty ? (isShower ? "08" : "04") : device.categoryCode
        busy = "start"
        errorMessage = nil
        infoMessage = nil
        payProgress = nil
        defer { busy = nil; payProgress = nil }
        do {
            if !isShower {
                payProgress = "正在检查后付资格与风控状态…"
                await client.checkAfterpayEligibility(token: tk, categoryCode: catCode, imei: device.imei)
            }
            payProgress = isShower ? "正在下发淋浴启动指令…" : "正在解锁饮水机…"
            let res = try await client.unlockWaterOrShower(token: tk, device: device, skuId: sku.skuId)
            try client.ensureOk(res, isShower ? "启动淋浴失败" : "解锁饮水机失败")
            let resData = res["data"] as? [String: Any]
            let orderNo = resData?.zStr("orderNo") ?? resData?.zStr("orderId") ?? ""
            let msgId = resData?.zStr("msgId") ?? ""
            if isShower && !msgId.isEmpty && orderNo.isEmpty {
                payProgress = "等待淋浴设备响应…"
                var confirmed = false
                for _ in 0..<12 {
                    try? await Task.sleep(nanoseconds: 1_000_000_000)
                    guard let sync = try? await client.msgSync(token: tk, msgId: msgId), let md = sync["data"] as? [String: Any] else { continue }
                    let st = md.zStr("state") ?? ""
                    let cd = md.zStr("code") ?? ""
                    if st.lowercased() == "ok" || cd == "05" { confirmed = true; break }
                    if !st.isEmpty || !cd.isEmpty {
                        throw QiekjError.business("淋浴设备启动失败：\(md.zStr("msg") ?? (st.isEmpty ? cd : st))")
                    }
                }
                if !confirmed {
                    // 超时前再做一次只读探测：若淋浴实际已开始出水，必须落盘活跃会话避免无法停止
                    if let ev = try? await readActiveSyncEvidence(category: .shower, skuId: sku.skuId, tk: tk), ev.observation == .running {
                        confirmed = true
                    } else {
                        throw QiekjError.network("淋浴设备未及时响应启动指令，请核对设备状态")
                    }
                }
            }
            if !isShower && orderNo.isEmpty {
                throw QiekjError.network("饮水机启动响应缺少订单号，无法确认启动结果，请核对设备状态，切勿重复操作")
            }
            if isShower && orderNo.isEmpty && msgId.isEmpty {
                throw QiekjError.network("淋浴启动响应缺少订单号或指令标识，无法确认启动结果，请核对设备状态")
            }
            let currentPhone = account.phone.isEmpty ? phone.trimmed : account.phone
            let run = QiekjActiveRun(
                device: device, skuId: sku.skuId, orderNo: orderNo,
                startedAtMillis: Int64(Date().timeIntervalSince1970 * 1000),
                stopPendingConfirmation: false, ownerFingerprint: ownerFingerprint, accountPhone: currentPhone
            )
            activeRun = run
            lastStopResult = nil
            saveActiveRun()
            infoMessage = "已开启\(device.goodsName)，正在出水计时"
        } catch {
            handle(error)
        }
    }

    /// 只读同步设备工作状态；鉴权失效上抛，其余传输/业务失败返回 nil。
    private func readActiveSyncEvidence(category: QiekjCategory, skuId: String, tk: String) async throws -> WaterSyncEvidence? {
        guard category == .water || category == .shower else { return nil }
        let syncRes: [String: Any]
        do {
            syncRes = try await client.syncWaterOrShower(token: tk, category: category, skuId: skuId)
        } catch let e as QiekjError where e.isAuthExpired {
            throw e
        } catch {
            return nil
        }
        if !client.isAccepted(syncRes) {
            let rejection = syncRes.zStr("msg") ?? syncRes.zStr("message") ?? ""
            if client.isReLoginRejection(syncRes, rejection) {
                throw QiekjError.authExpired("胖乖登录状态已失效（\(rejection)），请重新登录")
            }
            return nil
        }
        let obs = QiekjOperationLogic.classifyWaterOrShowerObservation(category, syncRes)
        if obs == .unknown { return nil }
        let identify = obs == .stopped ? ((syncRes["data"] as? [String: Any])?.zStr("identify") ?? "") : ""
        return WaterSyncEvidence(observation: obs, identify: identify)
    }

    /// 结束饮水机/淋浴出水：先只读同步（用户在设备端先结束时不再重复下发停止），再远程停止、确认停止、生成/核对账单并单次自动扣款。
    func stopActiveRun() async {
        guard let tk = token, !tk.isEmpty, let run = activeRun, busy == nil else { return }
        if run.stopPendingConfirmation {
            errorMessage = "上一次停止或结算结果仍在核对中，请勿重复停止或支付，稍后以服务端账单为准"
            return
        }
        busy = "stop"
        errorMessage = nil
        infoMessage = nil
        payProgress = nil
        defer { busy = nil; payProgress = nil }
        do {
            if run.device.category == .water && !run.skuId.isEmpty {
                if let before = try await readActiveSyncEvidence(category: .water, skuId: run.skuId, tk: tk), before.observation == .stopped {
                    payProgress = "设备已停止，正在核对账单…"
                    let r = try await settleStoppedBill(tk: tk, run: run, initialOrderNo: before.identify.isEmpty ? run.orderNo : before.identify, initialOrderId: nil, initialPayPrice: nil)
                    finishStop(r)
                    return
                }
            }
            payProgress = run.device.category == .shower ? "正在结束淋浴…" : "正在结束出水…"

            if run.device.category == .shower {
                let res: [String: Any]
                do {
                    res = try await client.remoteEndShower(token: tk, device: run.device, orderNo: run.orderNo)
                } catch let e as QiekjError where e.isAuthExpired {
                    throw e
                } catch {
                    finishStop(holdActiveRun(run: run, orderNo: run.orderNo, orderId: nil, payPrice: nil, status: .stopUncertain, message: "结束淋浴请求结果待核对，已保留活跃订单；请勿重复停止，稍后查看设备或账单状态"))
                    return
                }
                try client.ensureOk(res, "远程结束淋浴失败")
                let endData = res["data"] as? [String: Any]
                let endOrderNo = run.orderNo.isEmpty ? (endData?.zStr("orderNo") ?? endData?.zStr("tradeNo") ?? "") : run.orderNo
                let endOrderId = endData?.zStr("orderId")
                if endOrderNo.isEmpty && endOrderId == nil {
                    finishStop(holdActiveRun(run: run, orderNo: run.orderNo, orderId: nil, payPrice: endData?.zStr("payPrice"), status: .billPending, message: "已请求结束淋浴，但账单尚未生成或无法核对；已保留活跃订单，请勿重复停止或支付"))
                    return
                }
                payProgress = "已结束淋浴，正在核对账单…"
                let r = try await settleStoppedBill(tk: tk, run: run, initialOrderNo: endOrderNo, initialOrderId: endOrderId, initialPayPrice: endData?.zStr("payPrice"))
                finishStop(r)
                return
            }

            // 饮水机
            let res: [String: Any]
            do {
                res = try await client.endWater(token: tk, device: run.device)
            } catch let e as QiekjError where e.isAuthExpired {
                throw e
            } catch {
                finishStop(holdActiveRun(run: run, orderNo: run.orderNo, orderId: nil, payPrice: nil, status: .stopUncertain, message: "结束出水请求结果待核对，已保留活跃订单；请勿重复停止，稍后查看设备或账单状态"))
                return
            }
            if !client.isAccepted(res) {
                let rejection = res.zStr("msg") ?? res.zStr("message") ?? "结束饮水失败"
                if client.isReLoginRejection(res, rejection) {
                    throw QiekjError.authExpired("胖乖登录状态已失效（\(rejection)），请重新登录")
                }
                // 竞态：预检查时仍在出水，用户恰好在设备端结束，随后 endWater 被拒。只按最新只读同步结论决定是否已停止。
                var stoppedNo: String? = nil
                if !run.skuId.isEmpty {
                    for _ in 0..<3 {
                        try? await Task.sleep(nanoseconds: 500_000_000)
                        if let ev = try? await readActiveSyncEvidence(category: .water, skuId: run.skuId, tk: tk), ev.observation == .stopped {
                            stoppedNo = ev.identify.isEmpty ? run.orderNo : ev.identify
                            break
                        }
                    }
                }
                if let no = stoppedNo {
                    payProgress = "设备已停止，正在核对账单…"
                    let r = try await settleStoppedBill(tk: tk, run: run, initialOrderNo: no, initialOrderId: nil, initialPayPrice: nil)
                    finishStop(r)
                    return
                }
                throw QiekjError.business("无法远程结束出水（\(rejection)）。请前往设备端结束用水；设备停止后返回本页核对账单")
            }
            var finalOrderNo = run.orderNo
            var stopConfirmed = false
            payProgress = "已发送停水指令，正在确认停水状态…"
            if !run.skuId.isEmpty {
                for _ in 0..<6 {
                    try? await Task.sleep(nanoseconds: 800_000_000)
                    guard let ev = try? await readActiveSyncEvidence(category: .water, skuId: run.skuId, tk: tk) else { continue }
                    if !ev.identify.isEmpty { finalOrderNo = ev.identify }
                    if ev.observation == .stopped { stopConfirmed = true; break }
                }
            }
            if !stopConfirmed {
                finishStop(holdActiveRun(run: run, orderNo: finalOrderNo, orderId: nil, payPrice: nil, status: .stopUncertain, message: "停水状态尚未确认，已保留活跃订单；请勿重复停止，稍后查看设备或账单状态"))
                return
            }
            let r = try await settleStoppedBill(tk: tk, run: run, initialOrderNo: finalOrderNo, initialOrderId: nil, initialPayPrice: nil)
            finishStop(r)
        } catch {
            handle(error)
        }
    }

    /// 对处于“待核对”的后付会话进行只读核对（绝不重复发停水/扣款）：
    /// - 账单已付/关闭 → 清除活跃卡片
    /// - 设备仍在运行且无账单 → 解除待核对锁，允许用户再次停止
    func reconcilePendingStop() async {
        guard let tk = token, !tk.isEmpty, let run = activeRun, run.stopPendingConfirmation, busy == nil else { return }
        busy = "reconcile"
        errorMessage = nil
        infoMessage = nil
        payProgress = "正在只读核对设备与账单状态…"
        defer { busy = nil; payProgress = nil }
        do {
            var orderNo = run.orderNo
            var obs: QiekjObservation = .unknown
            if !run.skuId.isEmpty {
                if let ev = try await readActiveSyncEvidence(category: run.device.category, skuId: run.skuId, tk: tk) {
                    obs = ev.observation
                    if orderNo.isEmpty && !ev.identify.isEmpty { orderNo = ev.identify }
                }
            }
            if !orderNo.isEmpty, let afterRes = try? await client.afterPayCreating(token: tk, orderNo: orderNo), client.isAccepted(afterRes) {
                let ad = afterRes["data"] as? [String: Any]
                if let oid = ad?.zStr("orderId") ?? ad?.zStr("id"),
                   let detail = try? await fetchOrderDetail(tk: tk, orderId: oid) {
                    let st = QiekjOperationLogic.classifyOrderStatus(detail.zInt("orderStatus"))
                    let pp = detail.zStr("payPrice") ?? ad?.zStr("payPrice")
                    switch st {
                    case .paid:
                        finishStop(QiekjWaterStopResult(orderNo: orderNo, orderId: oid, autoPaid: true, payPriceYuan: pp, status: .settled))
                        return
                    case .terminalFailure:
                        finishStop(QiekjWaterStopResult(orderNo: orderNo, orderId: oid, autoPaid: false, payPriceYuan: pp, status: .orderClosed, message: "账单已关闭或退款，已结束当前卡片"))
                        return
                    case .pendingPayment:
                        finishStop(QiekjWaterStopResult(orderNo: orderNo, orderId: oid, autoPaid: false, payPriceYuan: pp, status: .unpaid, message: "账单待支付（订单号 \(orderNo)）"))
                        return
                    case .unknown:
                        break
                    }
                }
            }
            if obs == .running {
                var resumed = run
                resumed.stopPendingConfirmation = false
                activeRun = resumed
                saveActiveRun()
                infoMessage = "检测到设备仍在出水，已解锁「结束用水」按钮"
                return
            }
            if let list = try? await client.fetchOrders(token: tk) {
                orders = list
                saveSnapshot()
                if !orderNo.isEmpty, let matched = list.first(where: { $0.orderNo == orderNo }) {
                    let st = QiekjOperationLogic.classifyOrderStatus(matched.orderStatus)
                    if st == .paid {
                        finishStop(QiekjWaterStopResult(orderNo: orderNo, orderId: matched.id, autoPaid: true, payPriceYuan: matched.payPrice, status: .settled))
                        return
                    }
                    if st == .terminalFailure {
                        finishStop(QiekjWaterStopResult(orderNo: orderNo, orderId: matched.id, autoPaid: false, payPriceYuan: matched.payPrice, status: .orderClosed, message: "订单已关闭"))
                        return
                    }
                    if st == .pendingPayment && obs == .stopped {
                        finishStop(QiekjWaterStopResult(orderNo: orderNo, orderId: matched.id, autoPaid: false, payPriceYuan: matched.payPrice, status: .unpaid, message: "账单待支付，请在下方订单中支付"))
                        return
                    }
                }
            }
            errorMessage = "服务端状态仍未明确，请检查下方订单列表；如已结清可点击「已核对并清除」"
        } catch {
            handle(error)
        }
    }

    /// 用户在订单列表确认结清后，手动解除“待核对”死锁卡片。
    func dismissPendingStopAfterManualCheck() {
        guard let run = activeRun, run.stopPendingConfirmation else { return }
        activeRun = nil
        saveActiveRun()
        infoMessage = "已清除待核对卡片"
    }

    /// 结清设备检测返回的未支付订单（code=2128）：先查订单状态，仅明确待支付时单次扣款。
    func settleUnpaidOrder(orderNo: String, orderId: String?) async {
        guard let tk = token, !tk.isEmpty, busy == nil else { return }
        let cleanNo = orderNo.trimmed
        guard !cleanNo.isEmpty else { return }
        busy = "pay"
        errorMessage = nil
        infoMessage = nil
        payProgress = "正在核对未支付订单状态…"
        defer { busy = nil; payProgress = nil }
        if let oid = orderId, !oid.isEmpty, let detail = try? await fetchOrderDetail(tk: tk, orderId: oid) {
            let st = QiekjOperationLogic.classifyOrderStatus(detail.zInt("orderStatus"))
            if st == .paid {
                infoMessage = "该订单已支付完成"
                await refreshAfterDeviceAction()
                return
            }
            if st == .terminalFailure {
                infoMessage = "该订单已关闭，无需支付"
                await refreshAfterDeviceAction()
                return
            }
        }
        payProgress = "正在结清未支付订单…"
        let res = await attemptAutomaticPayment(tk: tk, orderNo: cleanNo)
        switch res.status {
        case .confirmed:
            infoMessage = "未支付订单已结清，请重新查看设备档位"
            inspection = nil
            await refreshAfterDeviceAction()
        case .rejected:
            errorMessage = res.message.isEmpty ? "余额不足或扣款失败，请复制订单号到官方小程序支付" : res.message
        case .uncertain:
            errorMessage = res.message
        }
    }

    private func holdActiveRun(run: QiekjActiveRun, orderNo: String, orderId: String?, payPrice: String?, status: QiekjStopStatus, message: String) -> QiekjWaterStopResult {
        var held = run
        held.orderNo = orderNo.isEmpty ? run.orderNo : orderNo
        held.stopPendingConfirmation = true
        held.ownerFingerprint = ownerFingerprint
        if held.accountPhone.isEmpty { held.accountPhone = account.phone.isEmpty ? phone.trimmed : account.phone }
        activeRun = held
        saveActiveRun()
        return QiekjWaterStopResult(orderNo: held.orderNo, orderId: orderId, autoPaid: false, payPriceYuan: payPrice, status: status, message: message)
    }

    private func finishStop(_ result: QiekjWaterStopResult) {
        lastStopResult = result
        if result.activeCleared {
            activeRun = nil
            saveActiveRun()
        }
        let price = result.payPriceYuan.map { "（¥\($0)）" } ?? ""
        switch result.status {
        case .settled:
            errorMessage = nil
            infoMessage = "已停止设备并完成结算\(price)" + (result.autoPaid ? "，已自动扣款" : "")
        case .unpaid:
            infoMessage = nil
            errorMessage = result.message.isEmpty ? "设备已停止；自动扣款未成功，订单待支付，请在订单列表核对" : "\(result.message)（订单号 \(result.orderNo)）"
        case .orderClosed:
            infoMessage = result.message
        case .paymentUncertain, .stopUncertain, .billPending:
            infoMessage = nil
            errorMessage = result.message
        }
        Task { await refreshAfterDeviceAction() }
    }

    /// 已停水/停止设备后，按“账单存在 → 服务端状态 → 单次扣款”顺序得出明确结论；任何不确定都保留活跃会话待核对。
    private func settleStoppedBill(tk: String, run: QiekjActiveRun, initialOrderNo: String, initialOrderId: String?, initialPayPrice: String?) async throws -> QiekjWaterStopResult {
        var orderNo = initialOrderNo
        var orderId: String? = (initialOrderId?.isEmpty == false) ? initialOrderId : nil
        var payPrice: String? = (initialPayPrice?.isEmpty == false) ? initialPayPrice : nil
        if orderNo.isEmpty && orderId == nil {
            return holdActiveRun(run: run, orderNo: orderNo, orderId: orderId, payPrice: payPrice, status: .billPending, message: "设备已停止，但账单尚未生成或无法核对；已保留活跃订单，请勿重复停止或支付")
        }
        if orderId == nil {
            payProgress = "正在生成并核对后付账单…"
            let afterRes: [String: Any]
            do {
                afterRes = try await client.afterPayCreating(token: tk, orderNo: orderNo)
            } catch let e as QiekjError where e.isAuthExpired {
                throw e
            } catch {
                return holdActiveRun(run: run, orderNo: orderNo, orderId: nil, payPrice: payPrice, status: .billPending, message: "设备已停止，但账单生成结果待核对；已保留活跃订单，请勿重复停止或支付")
            }
            if !client.isAccepted(afterRes) {
                return holdActiveRun(run: run, orderNo: orderNo, orderId: nil, payPrice: payPrice, status: .billPending, message: "设备已停止，但账单仍在生成或状态待核对；已保留活跃订单，请勿重复停止或支付")
            }
            let afterData = afterRes["data"] as? [String: Any]
            orderId = afterData?.zStr("orderId") ?? afterData?.zStr("id")
            if let pp = afterData?.zStr("payPrice"), !pp.isEmpty { payPrice = pp }
        }
        guard let oid = orderId else {
            return holdActiveRun(run: run, orderNo: orderNo, orderId: nil, payPrice: payPrice, status: .billPending, message: "设备已停止，但账单编号尚未返回；已保留活跃订单，请勿重复停止或支付")
        }

        var detailState: QiekjOrderState = .unknown
        for attempt in 0..<3 {
            if let detail = try? await fetchOrderDetail(tk: tk, orderId: oid) {
                if let pp = detail.zStr("payPrice"), !pp.isEmpty { payPrice = pp }
                if orderNo.isEmpty { orderNo = detail.zStr("orderNo") ?? "" }
                detailState = QiekjOperationLogic.classifyOrderStatus(detail.zInt("orderStatus"))
                if detailState != .unknown { break }
            }
            if attempt < 2 { try? await Task.sleep(nanoseconds: 400_000_000) }
        }
        if detailState == .unknown {
            return holdActiveRun(run: run, orderNo: orderNo, orderId: oid, payPrice: payPrice, status: .billPending, message: "设备已停止，但账单或支付状态待核对；已保留活跃订单，请勿重复停止或支付")
        }
        switch detailState {
        case .paid:
            return QiekjWaterStopResult(orderNo: orderNo, orderId: oid, autoPaid: true, payPriceYuan: payPrice, status: .settled)
        case .terminalFailure:
            return QiekjWaterStopResult(orderNo: orderNo, orderId: oid, autoPaid: false, payPriceYuan: payPrice, status: .orderClosed, message: "设备已停止；账单已取消、关闭、退款或支付失败，未扣款，无需重复支付")
        case .pendingPayment:
            if orderNo.isEmpty {
                return holdActiveRun(run: run, orderNo: orderNo, orderId: oid, payPrice: payPrice, status: .billPending, message: "设备已停止且账单待支付，但缺少支付订单号；已保留活跃订单用于核对，请勿重复停止或支付")
            }
            payProgress = "已停水，正在尝试结清账单…"
            let payResult = await attemptAutomaticPayment(tk: tk, orderNo: orderNo)
            switch payResult.status {
            case .confirmed:
                return QiekjWaterStopResult(orderNo: orderNo, orderId: oid, autoPaid: true, payPriceYuan: payPrice, status: .settled)
            case .rejected:
                return QiekjWaterStopResult(orderNo: orderNo, orderId: oid, autoPaid: false, payPriceYuan: payPrice, status: .unpaid, message: "设备已停止；自动扣款未成功：\(payResult.message.isEmpty ? "订单待支付" : payResult.message)")
            case .uncertain:
                return holdActiveRun(run: run, orderNo: orderNo, orderId: oid, payPrice: payPrice, status: .paymentUncertain, message: "设备已停止，账单已生成\(payPrice.map { "（待付 ¥\($0)）" } ?? "")，但扣款结果待核对；已保留活跃订单，请勿重复停止或支付")
            }
        case .unknown:
            return holdActiveRun(run: run, orderNo: orderNo, orderId: oid, payPrice: payPrice, status: .billPending, message: "设备已停止，但账单或支付状态待核对；已保留活跃订单，请勿重复停止或支付")
        }
    }

    private func fetchOrderDetail(tk: String, orderId: String) async throws -> [String: Any]? {
        let res = try await client.orderDetail(token: tk, orderId: orderId)
        return client.isAccepted(res) ? (res["data"] as? [String: Any]) : nil
    }

    /// 同一订单每轮只尝试一个通道一次：prePay 明确成功后才调用统一的确认支付接口；任一阶段结果不明立即停止，不重试、不换通道。
    private func attemptAutomaticPayment(tk: String, orderNo: String) async -> QiekjPaymentResult {
        let pre: QiekjPaymentResult
        do {
            let obj = try await client.prePay(token: tk, orderNo: orderNo)
            pre = QiekjOperationLogic.classifyPaymentEnvelope(obj)
        } catch let e as QiekjError where e.isAuthExpired {
            return QiekjPaymentResult(status: .uncertain, message: e.message)
        } catch {
            pre = QiekjPaymentResult(status: .uncertain, message: "预支付请求结果未确认，请核对订单，切勿重复支付")
        }
        guard pre.status == .confirmed else { return pre }
        do {
            let obj = try await client.pay(token: tk, orderNo: orderNo)
            return QiekjOperationLogic.classifyPaymentEnvelope(obj)
        } catch let e as QiekjError where e.isAuthExpired {
            return QiekjPaymentResult(status: .uncertain, message: e.message)
        } catch {
            return QiekjPaymentResult(status: .uncertain, message: "支付请求已发出但结果未确认，请核对订单，切勿重复支付")
        }
    }

    // MARK: 预付（洗衣机 / 洗鞋机 / 烘干机 / 吹风机 / 充电桩）

    private func startPrepayDevice(device: QiekjDevice, sku: QiekjSkuOption) async {
        guard let tk = token, !tk.isEmpty else { return }
        busy = "start"
        errorMessage = nil
        infoMessage = nil
        payProgress = "正在创建设备订单…"
        defer { busy = nil; payProgress = nil }
        do {
            let createRes = try await client.createTrade(token: tk, device: device, skuId: sku.skuId)
            try client.ensureOk(createRes, "创建设备订单失败")
            let cData = createRes["data"] as? [String: Any]
            let orderNo = cData?.zStr("tradeNo") ?? cData?.zStr("orderId") ?? ""
            if orderNo.isEmpty { throw QiekjError.parse("下单成功但未返回订单号") }

            let currentPhone = account.phone.isEmpty ? phone.trimmed : account.phone
            // 预写持久化（WAL）：支付前先落地 orderNo，防止支付中或启动轮询中闪退丢失凭证引发重复扣款
            prepayOutcome = QiekjPrepayOutcome(
                orderNo: orderNo, paidAndStarted: false, paymentStatusRaw: "uncertain",
                message: "订单已创建，支付状态待核对，请勿重复支付",
                deviceName: device.goodsName, createdAt: Date().timeIntervalSince1970,
                ownerFingerprint: ownerFingerprint, accountPhone: currentPhone
            )
            savePrepayOutcome()

            payProgress = "正在支付订单…"
            let payment = await attemptAutomaticPayment(tk: tk, orderNo: orderNo)
            if payment.status == .confirmed {
                // 扣款一经确认立即落盘，避免轮询启动期间崩溃丢失“已扣款”事实
                prepayOutcome = QiekjPrepayOutcome(
                    orderNo: orderNo, paidAndStarted: false, paymentStatusRaw: "confirmed",
                    message: "已扣款，正在确认设备启动",
                    deviceName: device.goodsName, createdAt: Date().timeIntervalSince1970,
                    ownerFingerprint: ownerFingerprint, accountPhone: currentPhone
                )
                savePrepayOutcome()
            }
            let outcome = try await finishPrepayOutcome(tk: tk, orderNo: orderNo, payment: payment, deviceName: device.goodsName)
            finishPrepay(outcome)
        } catch {
            handle(error)
        }
    }

    /// 手动重试“上一轮明确未扣款”的待支付订单：只做一次统一的 prePay→pay，不换通道、不循环。
    func retryPendingPayment() async {
        guard let tk = token, !tk.isEmpty, let pending = prepayOutcome, busy == nil else { return }
        guard !pending.orderNo.isEmpty else { errorMessage = "缺少订单号，无法手动重试支付"; return }
        guard pending.canRetryPaymentManually else {
            errorMessage = "当前订单不允许重试支付，请核对订单状态，切勿重复扣款"
            return
        }
        busy = "pay"
        errorMessage = nil
        infoMessage = nil
        payProgress = "正在重试余额支付…"
        defer { busy = nil; payProgress = nil }
        let payment = await attemptAutomaticPayment(tk: tk, orderNo: pending.orderNo)
        do {
            let o = try await finishPrepayOutcome(tk: tk, orderNo: pending.orderNo, payment: payment, deviceName: pending.deviceName)
            finishPrepay(o)
        } catch {
            handle(error)
        }
    }

    /// 手动“重试启动”：只查设备状态并按需补发一次启动指令，绝不再次调用支付。
    func retryPrepayStart() async {
        guard let tk = token, !tk.isEmpty, let pending = prepayOutcome, busy == nil else { return }
        guard !pending.orderNo.isEmpty else { errorMessage = "缺少订单号，无法核对设备启动状态"; return }
        guard pending.paymentStatus == .confirmed else {
            errorMessage = "该订单尚未确认扣款，不能重试启动；请先完成支付"
            return
        }
        busy = "pay"
        errorMessage = nil
        infoMessage = nil
        payProgress = "正在核对设备启动状态…"
        defer { busy = nil; payProgress = nil }
        do {
            let o = try await finishPrepayOutcome(tk: tk, orderNo: pending.orderNo, payment: QiekjPaymentResult(status: .confirmed, message: "订单已支付"), deviceName: pending.deviceName)
            finishPrepay(o)
        } catch {
            handle(error)
        }
    }

    func dismissPrepayOutcome() {
        prepayOutcome = nil
        savePrepayOutcome()
    }

    private func finishPrepayOutcome(tk: String, orderNo: String, payment: QiekjPaymentResult, deviceName: String) async throws -> QiekjPrepayOutcome {
        let now = Date().timeIntervalSince1970
        if payment.status != .confirmed {
            let raw = payment.status == .rejected ? "rejected" : "uncertain"
            let msg: String
            if payment.status == .rejected {
                msg = "自动支付未成功：\(payment.message.isEmpty ? "订单待支付" : payment.message)。订单尚未扣款，可手动重试余额支付，或在胖乖官方小程序用支付宝直付该订单"
            } else {
                msg = "支付结果待核对：\(payment.message.isEmpty ? "请勿重复支付" : payment.message)"
            }
            return QiekjPrepayOutcome(orderNo: orderNo, paidAndStarted: false, paymentStatusRaw: raw, message: msg, deviceName: deviceName, createdAt: now)
        }

        try? await Task.sleep(nanoseconds: 600_000_000)
        var startAccepted = false
        for attempt in 0..<4 {
            var stObj: [String: Any]? = nil
            do {
                stObj = try await client.deviceIsStart(token: tk, orderNo: orderNo)
            } catch let e as QiekjError where e.isAuthExpired {
                throw e
            } catch {
                stObj = nil
            }
            if let st = stObj, client.isAccepted(st) {
                let sd = st["data"] as? [String: Any]
                let started = sd?.zBool("isStart") == true || sd?.zBool("start") == true || (sd?.zInt("status") ?? 0) == 1
                if started {
                    return QiekjPrepayOutcome(orderNo: orderNo, paidAndStarted: true, paymentStatusRaw: "confirmed", message: "已支付并启动", deviceName: deviceName, createdAt: now)
                }
                if !startAccepted {
                    let startRes: [String: Any]
                    do {
                        startRes = try await client.tradeOrderStart(token: tk, orderNo: orderNo)
                    } catch let e as QiekjError where e.isAuthExpired {
                        throw e
                    } catch {
                        return QiekjPrepayOutcome(orderNo: orderNo, paidAndStarted: false, paymentStatusRaw: "confirmed", message: "已扣款，但启动请求结果待核对；请勿重复支付，请核对设备状态后再手动重试启动", deviceName: deviceName, createdAt: now)
                    }
                    if !client.isAccepted(startRes) {
                        let rej = startRes.zStr("msg") ?? startRes.zStr("message") ?? "服务端拒绝启动"
                        return QiekjPrepayOutcome(orderNo: orderNo, paidAndStarted: false, paymentStatusRaw: "confirmed", message: "已扣款，但设备启动未成功：\(rej)。请勿重复支付，可核对设备状态后手动重试启动", deviceName: deviceName, createdAt: now)
                    }
                    startAccepted = true
                }
            }
            if attempt < 3 { try? await Task.sleep(nanoseconds: 500_000_000) }
        }
        let tail = startAccepted ? "启动指令已受理，但设备尚未确认启动" : "暂无法确认设备启动状态"
        return QiekjPrepayOutcome(orderNo: orderNo, paidAndStarted: false, paymentStatusRaw: "confirmed", message: "已扣款，\(tail)；请勿重复支付，可核对设备状态后手动重试启动", deviceName: deviceName, createdAt: now)
    }

    private func finishPrepay(_ outcome: QiekjPrepayOutcome) {
        var tagged = outcome
        tagged.ownerFingerprint = ownerFingerprint
        if tagged.accountPhone.isEmpty { tagged.accountPhone = account.phone.isEmpty ? phone.trimmed : account.phone }
        if tagged.paidAndStarted {
            prepayOutcome = nil
            savePrepayOutcome()
            infoMessage = "已支付并启动：\(tagged.deviceName)（订单 \(tagged.orderNo)）"
        } else {
            prepayOutcome = tagged
            savePrepayOutcome()
            errorMessage = tagged.message
        }
        Task { await refreshAfterDeviceAction() }
    }

    /// 设备动作后仅静默刷新订单与余额，不改写当前提示消息。
    private func refreshAfterDeviceAction() async {
        guard let tk = token, !tk.isEmpty else { return }
        if let od = try? await client.fetchOrders(token: tk) {
            orders = od
            saveSnapshot()
        }
        if let bal = try? await client.fetchBalance(token: tk) {
            if let b = bal.balance, !b.isEmpty { account.balanceYuan = b }
            if let t = bal.tokenCoin, !t.isEmpty { account.tokenCoin = t }
            if let i = bal.integral, !i.isEmpty { account.integral = i }
            saveSnapshot()
        }
    }
}
