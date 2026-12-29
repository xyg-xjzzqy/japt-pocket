import Foundation
import SwiftUI
import Combine

/// 趣智热水状态机：短信登录、钱包/账单、设备查询绑定、云端启停与结算（蓝牙 BLE 直连暂未移植）。
@MainActor
final class QzxyModel: ObservableObject {
    @Published var session: QzxySession?
    @Published var wallet: QzxyWalletSnapshot?
    @Published var devices: [QzxyDevice] = []
    @Published var activeOrder: QzxyActiveOrder?
    /// 蓝牙直连开启后的本机活跃订单（计时/待确认状态）。
    @Published var bleActive: QzxyBleActiveOrder?
    /// 扫描/开启发现水表正在出水但本机无记录时，提示用户是否强制关阀结算。
    @Published var occupiedBlePrompt: QzxyOccupiedBlePrompt?
    @Published var bleProgress: String?
    @Published var errorMessage: String?
    @Published var infoMessage: String?
    @Published var busy: String?
    @Published var smsCountdown: Int = 0

    // 登录表单
    @Published var phone: String = ""
    @Published var smsCode: String = ""

    private let client = QzxyClient.shared
    private let keychainService = "com.japt.pocket.ios.qzxy"
    private let keychainAccount = "session.v1"
    private let secureFallbackFile = "qzxy-session.secure.json"
    private let devicesFile = "qzxy_devices.json"
    private let walletFile = "qzxy_wallet.json"
    private let activeFile = "qzxy_active.json"
    private let bleActiveFile = "qzxy_ble_active.json"
    private var countdownTask: Task<Void, Never>?

    var isLoggedIn: Bool { session?.isLoggedIn == true }
    var isBusy: Bool { busy != nil }
    var hasActiveOrders: Bool { activeOrder != nil || bleActive != nil }
    var canSendCode: Bool { busy == nil && smsCountdown == 0 && QzxyCrypto.isValidPhone(phone) }
    var canLogin: Bool { busy == nil && QzxyCrypto.isValidPhone(phone) && !smsCode.trimmed.isEmpty }
    var activeDeviceMac: String? { activeOrder?.device.macPlain }

    init() {
        if let data = KeychainStore.load(service: keychainService, account: keychainAccount) ?? DiskStore.readRaw(name: secureFallbackFile),
           let s = try? JSONDecoder().decode(QzxySession.self, from: data), s.isLoggedIn {
            session = s
            loadCaches()
        }
    }

    // MARK: - 持久化

    private func loadCaches() {
        devices = DiskStore.load([QzxyDevice].self, name: devicesFile) ?? []
        wallet = DiskStore.load(QzxyWalletSnapshot.self, name: walletFile)
        activeOrder = DiskStore.load(QzxyActiveOrder.self, name: activeFile)
        bleActive = DiskStore.load(QzxyBleActiveOrder.self, name: bleActiveFile)
    }

    private func saveBleActive() {
        if let b = bleActive { DiskStore.save(b, name: bleActiveFile) } else { DiskStore.delete(name: bleActiveFile) }
    }

    private func saveSession() {
        guard let s = session, let data = try? JSONEncoder().encode(s) else { return }
        if KeychainStore.save(data, service: keychainService, account: keychainAccount) {
            DiskStore.delete(name: secureFallbackFile)
        } else {
            DiskStore.writeRaw(data, name: secureFallbackFile)
        }
    }

    private func saveDevices() { DiskStore.save(devices, name: devicesFile) }
    private func saveWallet() { if let w = wallet { DiskStore.save(w, name: walletFile) } }
    private func saveActive() { if let a = activeOrder { DiskStore.save(a, name: activeFile) } }

    /// 仅清除登录态（会话过期时调用）：保留未结算活跃订单与设备缓存，同账号重登后可继续结算/作废退款。
    private func clearSessionOnly() {
        countdownTask?.cancel()
        QzxyBleCentral.shared.disconnect()
        session = nil
        bleProgress = nil
        smsCountdown = 0
        KeychainStore.delete(service: keychainService, account: keychainAccount)
        DiskStore.delete(name: secureFallbackFile)
    }

    private func clearAllLocal() {
        clearSessionOnly()
        wallet = nil
        devices = []
        activeOrder = nil
        bleActive = nil
        occupiedBlePrompt = nil
        DiskStore.delete(name: devicesFile)
        DiskStore.delete(name: walletFile)
        DiskStore.delete(name: activeFile)
        DiskStore.delete(name: bleActiveFile)
    }

    // MARK: - 消息

    func clearMessages() {
        errorMessage = nil
        infoMessage = nil
    }

    private func handle(_ error: Error) {
        if let e = error as? QzxyError {
            if e.isAuthExpired {
                let hadPending = hasActiveOrders
                clearSessionOnly()
                errorMessage = hadPending ? "\(e.message)（未结算订单已保留，请用同一手机号重新登录后继续结算）" : e.message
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
        guard QzxyCrypto.isValidPhone(clean) else { errorMessage = "请输入 11 位手机号"; return }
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
        guard QzxyCrypto.isValidPhone(cleanPhone) else { errorMessage = "请输入 11 位手机号"; return }
        guard !code.isEmpty else { errorMessage = "请输入短信验证码"; return }
        busy = "login"
        errorMessage = nil
        infoMessage = nil
        defer { busy = nil }
        do {
            let s = try await client.loginWithSms(phone: cleanPhone, smsCode: code)
            QzxyBleCentral.shared.disconnect()
            bleProgress = nil
            // 同账号重登保留未结算活跃订单与设备列表，防止会话过期后丢失预扣 5 元结算/作废记录；切换不同账号才清缓存
            let existingCloud = activeOrder ?? DiskStore.load(QzxyActiveOrder.self, name: activeFile)
            let existingBle = bleActive ?? DiskStore.load(QzxyBleActiveOrder.self, name: bleActiveFile)
            let sameCloud = existingCloud.flatMap { ($0.ownerKey.isEmpty || $0.ownerKey == s.ownerKey) ? $0 : nil }
            let sameBle = existingBle.flatMap { ($0.ownerKey.isEmpty || $0.ownerKey == s.ownerKey) ? $0 : nil }
            let isSameOwner = (sameCloud != nil || sameBle != nil)

            if isSameOwner {
                if var c = sameCloud { c.ownerKey = s.ownerKey; activeOrder = c; saveActive() } else { activeOrder = nil; DiskStore.delete(name: activeFile) }
                if var b = sameBle { b.ownerKey = s.ownerKey; bleActive = b; saveBleActive() } else { bleActive = nil; DiskStore.delete(name: bleActiveFile) }
                if devices.isEmpty { devices = DiskStore.load([QzxyDevice].self, name: devicesFile) ?? [] }
            } else {
                wallet = nil
                devices = []
                activeOrder = nil
                bleActive = nil
                DiskStore.delete(name: devicesFile)
                DiskStore.delete(name: walletFile)
                DiskStore.delete(name: activeFile)
                DiskStore.delete(name: bleActiveFile)
            }
            session = s
            saveSession()
            smsCode = ""
            infoMessage = (bleActive != nil || activeOrder != nil) ? "登录成功，已恢复未结算订单" : "登录成功"
            await refreshAllInternal(session: s)
        } catch {
            handle(error)
        }
    }

    func logout() {
        guard busy == nil else { return }
        clearAllLocal()
        infoMessage = "已退出趣智账号"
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
        guard let s = session, s.isLoggedIn, busy == nil else { return }
        busy = "refresh"
        errorMessage = nil
        defer { busy = nil }
        await refreshAllInternal(session: s)
    }

    private func refreshAllInternal(session s: QzxySession) async {
        do {
            let res = try await client.fetchWalletAndBills(session: s)
            var snap = wallet ?? QzxyWalletSnapshot()
            snap.walletYuan = res.walletYuan
            snap.campusSigned = res.campusSigned
            snap.campusCardYuan = res.campusYuan
            snap.bills = res.bills
            snap.updatedAt = Date().timeIntervalSince1970
            wallet = snap
            saveWallet()
        } catch {
            handle(error)
            if session == nil { return }
        }
        // 只读探测：活跃订单是否仍在工作；明确已停止才清除（无法确认时保留）
        if let active = activeOrder, let s = session {
            if let running = await client.probeCloudRunning(session: s, device: active.device, orderNo: active.orderNo) {
                if running == false {
                    activeOrder = nil
                    DiskStore.delete(name: activeFile)
                    infoMessage = "检测到设备已停止，已结束本地计时"
                }
            }
        }
    }

    // MARK: - 设备

    func lookupDevice(rawInput: String) async {
        guard let s = session, s.isLoggedIn, busy == nil else { return }
        let input = rawInput.trimmed
        guard !input.isEmpty else { errorMessage = "请扫描设备二维码或输入 12 位 MAC 地址"; return }
        busy = "lookup"
        errorMessage = nil
        infoMessage = nil
        defer { busy = nil }
        do {
            let device = try await client.lookupDevice(session: s, rawInput: input)
            if let idx = devices.firstIndex(where: { $0.macPlain == device.macPlain }) {
                devices[idx] = device
            } else {
                devices.append(device)
            }
            saveDevices()
            infoMessage = "已添加设备：\(device.deviceName)"
        } catch {
            handle(error)
        }
    }

    func removeDevice(_ device: QzxyDevice) {
        guard activeOrder?.device.macPlain != device.macPlain,
              bleActive?.device.macPlain != device.macPlain else {
            errorMessage = "该设备有进行中的订单，请先停止设备再移除"
            return
        }
        devices.removeAll { $0.macPlain == device.macPlain }
        saveDevices()
    }

    // MARK: - 云端启停

    func start(device: QzxyDevice) async {
        guard let s = session, s.isLoggedIn, busy == nil else { return }
        guard activeOrder == nil && bleActive == nil else { errorMessage = "已有进行中的设备订单，请先停止它"; return }
        guard !device.isBle else {
            errorMessage = "该设备需蓝牙直连：请点击设备上的「蓝牙开启」，靠近水表后通过蓝牙连接开启与结算"
            return
        }
        busy = "start"
        errorMessage = nil
        infoMessage = nil
        defer { busy = nil }
        do {
            let orderNo = try await client.startCloudDevice(session: s, device: device)
            // 即使轮询未及时返回订单号，服务端已受理开阀预扣，必须先落地活跃订单以便后续停止/结算
            activeOrder = QzxyActiveOrder(
                device: device,
                orderNo: orderNo,
                startedAtMillis: Int64(Date().timeIntervalSince1970 * 1000),
                viaBle: false,
                ownerKey: s.ownerKey
            )
            saveActive()
            if orderNo.isEmpty {
                errorMessage = "启动指令已发出但未确认订单号，已保留活跃订单，请核对设备状态后再停止，切勿重复启动"
            } else {
                infoMessage = "设备已开启，正在计时"
            }
        } catch {
            handle(error)
        }
    }

    func stop() async {
        guard let s = session, s.isLoggedIn, let active = activeOrder, busy == nil else { return }
        busy = "stop"
        errorMessage = nil
        infoMessage = nil
        defer { busy = nil }
        do {
            let cost = try await client.stopCloudDevice(session: s, device: active.device, orderNo: active.orderNo)
            activeOrder = nil
            DiskStore.delete(name: activeFile)
            if let cost = cost {
                infoMessage = String(format: "已停止设备 · 本次消费约 ¥%.2f（以账单为准）", cost)
            } else {
                infoMessage = "已停止设备（费用以账单为准）"
            }
            // 顺带刷新余额与账单
            if let res = try? await client.fetchWalletAndBills(session: s) {
                var snap = wallet ?? QzxyWalletSnapshot()
                snap.walletYuan = res.walletYuan
                snap.campusSigned = res.campusSigned
                snap.campusCardYuan = res.campusYuan
                snap.bills = res.bills
                snap.updatedAt = Date().timeIntervalSince1970
                wallet = snap
                saveWallet()
            }
        } catch {
            handle(error)
        }
    }

    // MARK: - 蓝牙水表（CoreBluetooth 直连：开启 / 状态刷新 / 关阀 / 采集上传结算 / 写回清表）

    static let blePendingNone = "NONE"
    static let blePendingStartUnconfirmed = "START_UNCONFIRMED"
    static let blePendingStopUnconfirmed = "STOP_UNCONFIRMED"
    static let blePendingStartAndStopUnconfirmed = "START_AND_STOP_UNCONFIRMED"
    private static let bleConsumptionMinBytes = 42

    /// 绝不覆盖开阀待确认标记，否则水表空闲(state=0)时会跳过 bleFail 作废导致预扣 5 元无法退回。
    private func markBleStopPending(_ active: QzxyBleActiveOrder) {
        var updated = active
        updated.pending = active.needsStartVoidIfIdle ? Self.blePendingStartAndStopUnconfirmed : Self.blePendingStopUnconfirmed
        bleActive = updated
        saveBleActive()
    }

    /// 采集 0x85 → 上传 `/order/upload/bluetooth/data`（ios/6.5.34）→ 解密 clData 写回 0x86 并查询确认空闲。
    private func settleBleRecord(s: QzxySession, device: QzxyDevice, qs: QzxyBleQueryState) async throws -> (cleared: Bool, costYuan: Double?) {
        let ble = QzxyBleCentral.shared
        bleProgress = "正在采集水表消费数据…"
        guard let collected = await ble.collectConsumeData() else {
            throw QzxyError.network("未能从蓝牙水表采集到消费数据，请靠近重试")
        }
        if collected.count < Self.bleConsumptionMinBytes || collected[0] != 0x80 {
            throw QzxyError.network("设备返回的消费数据无效（\(collected.count)B），请靠近水表重试")
        }
        // 签名与表单均使用小写 HEX（防止 170 签名错误）
        let xfDataLower = QzxyBleFrame.toHex(collected).lowercased()
        let randomLower = qs.randomNumber.lowercased()
        guard let sig = QzxyCrypto.signBleUpload(loginCode: s.loginCode, telephone: s.telephone, xfDataLower: xfDataLower) else {
            throw QzxyError.business("蓝牙结算签名失败，请重新登录")
        }
        bleProgress = "正在上传消费账单…"
        let upObj = try await client.bleUpload(
            session: s, device: device, protocolType: qs.protocolType,
            randomNumberLower: randomLower, xfDataLower: xfDataLower, signature: sig
        )
        let decision = QzxyBleUploadClassifier.classify(upObj)
        switch decision.status {
        case .accepted:
            break
        case .signatureRejected, .rejected:
            throw QzxyError.business(decision.message)
        case .uncertain:
            throw QzxyError.network(decision.message)
        }

        // 服务端已记账：解密 clData 并执行 0x86 写回清掉水表离线记录，避免卡在 state=3
        let d = upObj["data"] as? [String: Any]
        var writeBackHex: String? = nil
        if let cl = d?.zStr("clData"), let hex = QzxyCrypto.decryptBleWriteBackHex(cl) {
            writeBackHex = hex
        } else if let wb = d?.zStr("writeBackData") {
            writeBackHex = wb
        } else if let dd = d?.zStr("downData") {
            writeBackHex = dd
        }
        let backBytes = writeBackHex.flatMap { QzxyBleFrame.fromHex($0) }

        bleProgress = "正在清理水表本地记录…"
        var cleared = false
        if let back = backBytes, !back.isEmpty {
            for attempt in 0..<2 {
                let accepted = await ble.writeBack(back)
                if accepted, let state = await ble.queryState(timeoutMs: 4000), state.state == 0 {
                    cleared = true
                    break
                }
                if attempt == 0 { try? await Task.sleep(nanoseconds: 400_000_000) }
            }
        }
        let rawMoney = d?.zDbl("upMoney") ?? d?.zDbl("consumeMoney")
        return (cleared, rawMoney.map { $0 / 1000.0 })
    }

    /// 关阀后必须断开重连再查询/采集（同一连接立刻采集会被服务端判 226 加密校验失败）。
    private func reconnectPeripheral(_ peripheralId: UUID) async -> Bool {
        let ble = QzxyBleCentral.shared
        ble.disconnect()
        try? await Task.sleep(nanoseconds: 600_000_000)
        for attempt in 0..<3 {
            if case .ready = await ble.connect(peripheralId: peripheralId) { return true }
            if attempt < 2 { try? await Task.sleep(nanoseconds: 500_000_000) }
        }
        return false
    }

    private func queryBleStateWithRetry() async -> QzxyBleQueryState? {
        let ble = QzxyBleCentral.shared
        for attempt in 0..<3 {
            if let st = await ble.queryState(timeoutMs: 4000) { return st }
            if attempt < 2 { try? await Task.sleep(nanoseconds: 600_000_000) }
        }
        return nil
    }

    private func refreshWalletAfterSettle(_ s: QzxySession) async {
        guard let res = try? await client.fetchWalletAndBills(session: s) else { return }
        var snap = wallet ?? QzxyWalletSnapshot()
        snap.walletYuan = res.walletYuan
        snap.campusSigned = res.campusSigned
        snap.campusCardYuan = res.campusYuan
        snap.bills = res.bills
        snap.updatedAt = Date().timeIntervalSince1970
        wallet = snap
        saveWallet()
    }

    /// 仅在可信状态确认「水表空闲、开阀从未确认」后调用：上报作废未生效订单。失败抛错并保留待确认状态。
    private func reportVoidForNotStarted(s: QzxySession, projectId: String, consumeDate: String) async throws {
        let date = consumeDate.trimmed
        if date.isEmpty { return }
        guard let sig = QzxyCrypto.signBleFail(loginCode: s.loginCode, telephone: s.telephone, consumeDate: date) else {
            throw QzxyError.network("已确认水表未启动，但作废上报签名失败；待确认状态已保留，请重新登录后再刷新重试")
        }
        let posted = await client.bleFail(session: s, projectId: projectId, consumeDate: date, signature: sig)
        if !posted {
            throw QzxyError.network("已确认水表未启动，但作废上报未被受理或网络异常；待确认状态已保留，请靠近水表稍后刷新重试")
        }
    }

    /// 蓝牙一键开启：连接 → 查询水表状态 →（遗留未结算则自动结清）→ 向服务端请求费率包 → 写入 0x21 开阀 → 按应答确认/待确认。
    func startBle(device: QzxyDevice, peripheralId: UUID, peripheralName: String) async {
        guard let s = session, s.isLoggedIn, busy == nil else { return }
        guard activeOrder == nil, bleActive == nil else {
            errorMessage = "已有进行中的设备订单，请先停止它"
            return
        }
        busy = "ble-start"
        errorMessage = nil
        infoMessage = nil
        bleProgress = "正在连接蓝牙水表…"
        let ble = QzxyBleCentral.shared
        var keepConnected = false
        defer {
            busy = nil
            bleProgress = nil
            if !keepConnected { ble.disconnect() }
        }
        do {
            let conn = await ble.connect(peripheralId: peripheralId)
            switch conn {
            case .ready:
                break
            case .noService:
                throw QzxyError.business("该设备未提供趣智水表服务（FF00），可能不是蓝牙水控表，或已被其他设备连接，请确认后重试")
            case .failed(let reason):
                throw QzxyError.network(reason)
            }

            bleProgress = "正在读取水表状态…"
            guard let qs = await queryBleStateWithRetry() else {
                throw QzxyError.network("未收到蓝牙水表状态应答，请靠近设备后重试")
            }

            // ① 设备存在遗留未结算记录（state=3 或 6）：先自动采集上传并 0x86 写回清表，再让用户重新点击开启
            if qs.state == 3 || qs.state == 6 {
                bleProgress = "发现遗留未结算记录，正在自动结清…"
                let settle = try await settleBleRecord(s: s, device: device, qs: qs)
                guard settle.cleared else {
                    throw QzxyError.business("上一笔遗留账单已上传，但水表清理未确认；请靠近水表再次点击蓝牙开启（会自动重新核对），切勿重复结算")
                }
                await refreshWalletAfterSettle(s)
                ble.disconnect()
                if let cost = settle.costYuan {
                    infoMessage = String(format: "已自动结清上一笔遗留蓝牙账单（¥%.2f），请再次点击蓝牙开启", cost)
                } else {
                    infoMessage = "已自动结清上一笔遗留蓝牙账单，请再次点击蓝牙开启"
                }
                return
            }
            // ② 水表正在出水（state=1）但本机无活跃记录：提供强制关阀结算恢复入口，避免预扣 5 元持续计费
            if qs.state == 1 {
                occupiedBlePrompt = QzxyOccupiedBlePrompt(device: device, peripheralId: peripheralId, peripheralName: peripheralName)
                throw QzxyError.business("水表正在出水（状态码 1），可选择强制关阀并结算以防止继续扣费")
            }
            if qs.state != 0 {
                throw QzxyError.business("水表当前非空闲（状态码 \(qs.state)），请先核对现场状态")
            }

            let randomLower = qs.randomNumber.lowercased()
            guard let signature = QzxyCrypto.signBleRateOrder(
                loginCode: s.loginCode, telephone: s.telephone, deviceId: device.deviceId,
                xfModel: "0", randomNumber: randomLower
            ) else {
                throw QzxyError.business("蓝牙签名生成失败，请重新登录后再试")
            }
            bleProgress = "正在获取开阀费率包…"
            let payload = try await client.bleRateOrder(
                session: s, device: device, protocolType: qs.protocolType, randomNumberLower: randomLower,
                macType: QzxyCrypto.macType(devType: qs.devType, a1: qs.a1), signature: signature
            )
            let nowMs = Int64(Date().timeIntervalSince1970 * 1000)
            func makeOrder(pending: String) -> QzxyBleActiveOrder {
                QzxyBleActiveOrder(
                    device: device,
                    orderNo: payload.orderNo.isEmpty
                        ? (payload.consumeDate.isEmpty ? "BLE_\(nowMs)" : payload.consumeDate)
                        : payload.orderNo,
                    consumeDate: payload.consumeDate,
                    protocolType: qs.protocolType,
                    randomNumber: randomLower,
                    startedAtMillis: nowMs,
                    pending: pending,
                    peripheralId: peripheralId.uuidString,
                    peripheralName: peripheralName,
                    ownerKey: s.ownerKey
                )
            }

            // 预写持久化（WAL）：服务端 bleRateOrder 已预扣 5 元，必须在写 0x21 之前落地 consumeDate！
            bleActive = makeOrder(pending: Self.blePendingStartUnconfirmed)
            saveBleActive()

            guard let downBytes = QzxyBleFrame.fromHex(payload.downHex), !downBytes.isEmpty else {
                var voided = false
                if !payload.consumeDate.isEmpty,
                   let sigFail = QzxyCrypto.signBleFail(loginCode: s.loginCode, telephone: s.telephone, consumeDate: payload.consumeDate) {
                    voided = await client.bleFail(session: s, projectId: device.projectId, consumeDate: payload.consumeDate, signature: sigFail)
                }
                if voided {
                    bleActive = nil
                    saveBleActive()
                    throw QzxyError.parse("服务端费率包格式异常，已自动作废本次预扣订单")
                } else {
                    throw QzxyError.parse("服务端费率包格式异常且作废上报失败，已保留待确认订单，请点「刷新水表状态」完成退款")
                }
            }

            bleProgress = "正在向水表下发开阀指令…"
            let ack = await ble.writeRate(downData: downBytes)

            switch ack {
            case .confirmed:
                bleActive = makeOrder(pending: Self.blePendingNone)
                saveBleActive()
                keepConnected = true
                infoMessage = "蓝牙水表已开阀，正在出水计时"
            case .rejected:
                // 设备明确拒绝 = 明确未启动：仅在 bleFail 明确受理时才清卡，否则保留待确认订单以防 5 元无法退回！
                var voided = payload.consumeDate.isEmpty
                if !payload.consumeDate.isEmpty,
                   let sigFail = QzxyCrypto.signBleFail(loginCode: s.loginCode, telephone: s.telephone, consumeDate: payload.consumeDate) {
                    voided = await client.bleFail(session: s, projectId: device.projectId, consumeDate: payload.consumeDate, signature: sigFail)
                }
                if voided {
                    bleActive = nil
                    saveBleActive()
                    throw QzxyError.network("水表拒绝开阀（未启动），已作废本次预扣订单，请核对后重试")
                } else {
                    throw QzxyError.network("水表拒绝开阀，但作废上报暂未受理；已保留待确认订单，请网络恢复后点「刷新水表状态」退回预扣")
                }
            case .unknown:
                // ACK 超时/断连/取消：已提前持久化为 START_UNCONFIRMED，绝不上报作废。
                keepConnected = true
                infoMessage = "开阀结果待确认，已保留订单，请靠近水表点「刷新水表状态」确认"
            }
        } catch {
            handle(error)
        }
    }

    /// 靠近水表后刷新状态：依据 0x23 可信状态推进待确认订单——state=1 恢复进行中；state=3/6 自动结算并清表；state=0 时未确认开阀则作废，否则清卡。
    func refreshBleState() async {
        guard let s = session, s.isLoggedIn, let active = bleActive, busy == nil else { return }
        busy = "ble-refresh"
        errorMessage = nil
        infoMessage = nil
        bleProgress = "正在连接蓝牙水表…"
        let ble = QzxyBleCentral.shared
        defer { busy = nil; bleProgress = nil; ble.disconnect() }
        do {
            guard let pid = UUID(uuidString: active.peripheralId) else {
                throw QzxyError.business("本机缺少该水表的蓝牙标识，请重新扫描并开启")
            }
            let conn = await ble.connect(peripheralId: pid)
            switch conn {
            case .ready: break
            case .noService: throw QzxyError.business("该设备未提供趣智水表服务（FF00），待确认状态已保留")
            case .failed(let reason): throw QzxyError.network("无法连接蓝牙水表（\(reason)），待确认状态已保留；请靠近水表保持蓝牙开启后重试")
            }
            bleProgress = "正在读取水表状态…"
            guard let qs = await queryBleStateWithRetry() else {
                throw QzxyError.network("未收到水表状态应答，待确认状态已保留；请靠近水表后重试")
            }

            if qs.state == 1 {
                var updated = active
                updated.pending = Self.blePendingNone
                updated.protocolType = qs.protocolType
                updated.randomNumber = qs.randomNumber.lowercased()
                bleActive = updated
                saveBleActive()
                if active.pending == Self.blePendingStopUnconfirmed {
                    infoMessage = "水表仍在出水：上次关阀未生效，已保留进行中订单，请再次停止用水并结算"
                } else if active.pending == Self.blePendingStartUnconfirmed {
                    infoMessage = "已确认水表正在出水（开阀已生效），已转为正常进行中订单，可停止用水并结算"
                } else {
                    infoMessage = "水表确认正在出水，计时继续"
                }
            } else if qs.state == 0 {
                if active.needsStartVoidIfIdle {
                    try await reportVoidForNotStarted(s: s, projectId: active.device.projectId, consumeDate: active.consumeDate)
                    bleActive = nil
                    saveBleActive()
                    infoMessage = "已确认水表未启动，预扣订单已作废退回"
                } else if active.pending == Self.blePendingStopUnconfirmed {
                    bleActive = nil
                    saveBleActive()
                    infoMessage = "已确认水表已停止且无待结算记录"
                } else {
                    bleActive = nil
                    saveBleActive()
                    infoMessage = "水表已停止出水（空闲），请稍后核对账单"
                }
            } else if qs.state == 3 || qs.state == 6 {
                bleProgress = "检测到待结算记录，正在采集账单…"
                let settle = try await settleBleRecord(s: s, device: active.device, qs: qs)
                guard settle.cleared else {
                    throw QzxyError.business("账单已上传，但水表本地记录清理未确认；已保留待确认订单，请靠近水表重试并核对账单，切勿重复结算")
                }
                bleActive = nil
                saveBleActive()
                await refreshWalletAfterSettle(s)
                if let cost = settle.costYuan {
                    infoMessage = String(format: "已确认水表结算完成，本次消费 ¥%.2f（以账单为准）", cost)
                } else {
                    infoMessage = "已确认水表结算完成，消费金额将在账单中同步"
                }
            } else {
                errorMessage = "水表当前状态（\(qs.state)）仍无法确认上次操作结果，待确认状态已保留；请靠近水表稍后刷新，切勿重复开水"
            }
        } catch {
            handle(error)
        }
    }

    /// 强制关阀并结算本机无记录但现场正在出水（state=1）的水表，防止持续计费/丢失预扣。
    func forceStopOccupiedBleMeter(_ prompt: QzxyOccupiedBlePrompt) async {
        occupiedBlePrompt = nil
        guard let s = session, s.isLoggedIn, busy == nil else { return }
        let nowMs = Int64(Date().timeIntervalSince1970 * 1000)
        bleActive = QzxyBleActiveOrder(
            device: prompt.device,
            orderNo: "RECOVER_\(nowMs)",
            consumeDate: "",
            startedAtMillis: nowMs,
            pending: Self.blePendingStopUnconfirmed,
            peripheralId: prompt.peripheralId.uuidString,
            peripheralName: prompt.peripheralName,
            ownerKey: s.ownerKey
        )
        saveBleActive()
        await stopBleValve()
    }

    /// 蓝牙关阀并结算：复用连接 → 先查 0x23（已为 3/6 直接结算，已为 0 按需作废）→ 0x22 关阀 → 断开重连 → 0x85 采集上传 → 0x86 清表。
    func stopBleValve() async {
        guard let s = session, s.isLoggedIn, let active = bleActive, busy == nil else { return }
        busy = "ble-stop"
        errorMessage = nil
        infoMessage = nil
        bleProgress = "正在连接蓝牙水表…"
        let ble = QzxyBleCentral.shared
        defer { busy = nil; bleProgress = nil; ble.disconnect() }
        do {
            guard let pid = UUID(uuidString: active.peripheralId) else {
                throw QzxyError.network("缺少该水表的蓝牙标识，请重新扫描并处理")
            }
            let conn = await ble.ensureConnected(peripheralId: pid)
            switch conn {
            case .ready: break
            case .noService: throw QzxyError.network("该设备未提供蓝牙水控服务，请靠近水表后重试")
            case .failed(let reason): throw QzxyError.network(reason)
            }

            // ⓪ 先查当前水表状态：若已关阀且存在待结算记录(3/6)，直接采集上传清表，绝不重复发 0x22 或误调 bleFail！
            bleProgress = "正在读取水表状态…"
            if let preState = await ble.queryState(timeoutMs: 4000) {
                if preState.state == 3 || preState.state == 6 {
                    let settle = try await settleBleRecord(s: s, device: active.device, qs: preState)
                    guard settle.cleared else {
                        markBleStopPending(active)
                        throw QzxyError.business("账单已上传，但水表本地记录清理未确认；已保留订单，请靠近重试")
                    }
                    bleActive = nil
                    saveBleActive()
                    await refreshWalletAfterSettle(s)
                    infoMessage = settle.costYuan.map { String(format: "已完成结算 · 本次消费 ¥%.2f", $0) } ?? "已完成结算"
                    return
                }
                if preState.state == 0 {
                    if active.needsStartVoidIfIdle {
                        bleProgress = "确认水表未启动，正在作废预扣订单…"
                        try await reportVoidForNotStarted(s: s, projectId: active.device.projectId, consumeDate: active.consumeDate)
                    }
                    bleActive = nil
                    saveBleActive()
                    infoMessage = active.needsStartVoidIfIdle ? "已确认未启动，预扣订单已作废退回" : "水表已停止且无待结算记录"
                    return
                }
            }

            // ① 0x22 关阀
            bleProgress = "正在关闭阀门…"
            let ack = await ble.closeValve()
            switch ack {
            case .confirmed:
                break
            case .rejected:
                // 绝不盲目调用 bleFail（可能已有真实消费）：改为查 0x23 判断真实状态
                bleProgress = "关阀被拒绝，正在核对水表状态…"
                if let afterRej = await queryBleStateWithRetry() {
                    if afterRej.state == 3 || afterRej.state == 6 {
                        let settle = try await settleBleRecord(s: s, device: active.device, qs: afterRej)
                        guard settle.cleared else {
                            markBleStopPending(active)
                            throw QzxyError.business("账单已上传，但清表未确认；已保留订单，请靠近重试")
                        }
                        bleActive = nil
                        saveBleActive()
                        await refreshWalletAfterSettle(s)
                        infoMessage = settle.costYuan.map { String(format: "已完成结算 · 本次消费 ¥%.2f", $0) } ?? "已完成结算"
                        return
                    }
                    if afterRej.state == 0 {
                        if active.needsStartVoidIfIdle {
                            try await reportVoidForNotStarted(s: s, projectId: active.device.projectId, consumeDate: active.consumeDate)
                        }
                        bleActive = nil
                        saveBleActive()
                        infoMessage = active.needsStartVoidIfIdle ? "已确认水表未启动，预扣订单已作废" : "水表已停止且无待结算记录"
                        return
                    }
                }
                markBleStopPending(active)
                throw QzxyError.network("水表拒绝关阀，已保留订单，请靠近水表点「刷新水表状态」核对")
            case .unknown:
                markBleStopPending(active)
                throw QzxyError.network("关阀未收到应答，已保留订单，请靠近水表点「刷新水表状态」确认")
            }

            // ② 必须断开重连后再查状态并采集（同一连接立刻采集会被服务端判 226 加密校验失败）
            bleProgress = "已关阀，正在重连读取消费数据…"
            guard await reconnectPeripheral(pid) else {
                markBleStopPending(active)
                throw QzxyError.network("已关阀但重连失败，已保留订单，请靠近水表再点一次「关阀停止」或「刷新水表状态」完成结算")
            }
            bleProgress = "正在读取水表状态…"
            var st = await queryBleStateWithRetry()
            if let first = st, first.state == 1 {
                for _ in 0..<4 {
                    try? await Task.sleep(nanoseconds: 600_000_000)
                    if let again = await ble.queryState(timeoutMs: 4000) {
                        st = again
                        if again.state != 1 { break }
                    }
                }
            }
            guard let state = st else {
                markBleStopPending(active)
                throw QzxyError.network("已关阀但未收到状态应答，已保留订单，请靠近水表点「刷新水表状态」完成结算")
            }

            switch state.state {
            case 0:
                if active.needsStartVoidIfIdle {
                    bleProgress = "确认水表未启动，正在作废未生效订单…"
                    try await reportVoidForNotStarted(s: s, projectId: active.device.projectId, consumeDate: active.consumeDate)
                }
                bleActive = nil
                saveBleActive()
                infoMessage = active.needsStartVoidIfIdle ? "已确认未启动，预扣订单已作废退回" : "水表已停止且无消费记录，已结束订单"
            case 1:
                markBleStopPending(active)
                throw QzxyError.network("水表仍报告正在出水，已保留订单，请靠近水表刷新状态或重新停止")
            case 3, 6:
                let settle = try await settleBleRecord(s: s, device: active.device, qs: state)
                guard settle.cleared else {
                    markBleStopPending(active)
                    throw QzxyError.business("账单已上传，但水表清表未确认；已保留订单，请靠近重试")
                }
                bleActive = nil
                saveBleActive()
                await refreshWalletAfterSettle(s)
                if let cost = settle.costYuan {
                    infoMessage = String(format: "已停止并完成结算 · 本次消费 ¥%.2f", cost)
                } else {
                    infoMessage = "已停止并完成结算"
                }
            default:
                markBleStopPending(active)
                throw QzxyError.network("水表状态异常（\(state.state)），已保留订单，请靠近水表稍后刷新")
            }
        } catch {
            handle(error)
        }
    }
    // MARK: - 扫描周围蓝牙水表：自动识别为当前账号的趣智设备（对齐 Android 端 scan → lookupAndSaveDevice → startBleMeter）

    /// 尝试把一个扫描到的 BLE 外设匹配为趣智水表：先从名称 / 广播厂商数据推导候选 MAC 查询 `/device/info/mac`；
    /// 未命中再连接读取 GATT System ID(0x2A23) 推导 MAC 再查。命中后写入常用设备列表。
    func identifyNearby(_ item: QzxyNearbyPeripheral) async -> QzxyDevice? {
        guard let s = session, s.isLoggedIn else { return nil }
        let direct = QzxyBleCentral.macCandidates(name: item.name, manufacturerHex: item.manufacturerHex)
        for cand in direct {
            if let dev = try? await client.lookupDevice(session: s, rawInput: cand) {
                registerMatchedDevice(dev)
                return dev
            }
        }
        let probedCandidates = await QzxyBleCentral.shared.probeSystemId(peripheralId: item.id)
        for cand in probedCandidates where !direct.contains(cand) {
            if let dev = try? await client.lookupDevice(session: s, rawInput: cand) {
                registerMatchedDevice(dev)
                return dev
            }
        }
        return nil
    }

    private func registerMatchedDevice(_ device: QzxyDevice) {
        if let idx = devices.firstIndex(where: { $0.macPlain == device.macPlain }) {
            devices[idx] = device
        } else {
            devices.append(device)
        }
        saveDevices()
    }
}
