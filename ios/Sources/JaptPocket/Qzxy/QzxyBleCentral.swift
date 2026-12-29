import Foundation
import CoreBluetooth
import Combine

struct QzxyNearbyPeripheral: Identifiable, Equatable {
    let id: UUID
    var name: String
    var rssi: Int
    var hasQzxyService: Bool
    /// 广播中的厂商自定义数据（HEX），用于尝试提取水表 MAC（iOS 无法直接读取外设 MAC）。
    var manufacturerHex: String = ""
}

enum QzxyBleConnectOutcome {
    case ready
    case noService
    case failed(String)
}

extension CBUUID {
    static let qzxyService = CBUUID(string: "FF00")
    static let qzxyNotify = CBUUID(string: "FF01")
    static let qzxyWrite = CBUUID(string: "FF02")
}

/// iOS CoreBluetooth 实现的趣智蓝牙水表中央设备（@MainActor 全主线程串行，杜绝异步/代理并发数据竞争）：
/// - 扫描附近 BLE 外设（按 RSSI 排序，广播 FF00 服务的优先）
/// - 连接 → 发现 FF00 服务与 FF01(Notify)/FF02(Write) 特征 → 开启通知（支持 App 重启后 retrievePeripherals 找回）
/// - 线上帧 `#<HEX>\n` 分片写入（20 字节/片、20ms 间隔、带响应写），通知分片按 `\n` 重组校验
/// - 0x23 查询状态 / 0x21 开阀 / 0x22 关阀 / 0x85 采集 / 0x86 写回
@MainActor
final class QzxyBleCentral: NSObject, ObservableObject {
    static let shared = QzxyBleCentral()

    @Published var bluetoothState: CBManagerState = .unknown
    @Published var nearby: [QzxyNearbyPeripheral] = []
    @Published var isScanning = false
    @Published var connectedName: String? = nil

    private var central: CBCentralManager?
    private var peripherals: [UUID: CBPeripheral] = [:]
    private var current: CBPeripheral?
    private var targetId: UUID?
    private var notifyChar: CBCharacteristic?
    private var writeChar: CBCharacteristic?
    private var ready = false

    private var connectContinuation: CheckedContinuation<QzxyBleConnectOutcome, Never>?
    private var connectTimeout: DispatchWorkItem?
    private var connectGeneration: UInt64 = 0
    private var writeContinuation: CheckedContinuation<Bool, Never>?
    private var writeTimeout: DispatchWorkItem?
    private var writeGeneration: UInt64 = 0
    private var isProbing = false
    private var probePeripheral: CBPeripheral?
    private var probeContinuation: CheckedContinuation<[String], Never>?
    private var probeTimeout: DispatchWorkItem?
    private var probeGeneration: UInt64 = 0
    private var powerWaiters: [CheckedContinuation<CBManagerState, Never>] = []

    private static let systemServiceUUID = CBUUID(string: "180A")
    private static let systemIdUUID = CBUUID(string: "2A23")

    private let replyGate = QzxyBleReplyGate()
    private var rxBuf: [UInt8] = []
    private let chunkSize = 20
    private let chunkGapNanos: UInt64 = 20_000_000

    private override init() {
        super.init()
    }

    // MARK: - 生命周期与扫描

    /// 仅在用户进入蓝牙开启流程时调用，避免提前触发系统蓝牙权限弹窗。
    func activate() {
        if central == nil {
            central = CBCentralManager(delegate: self, queue: .main)
        }
    }

    var isPoweredOn: Bool { central?.state == .poweredOn }

    func startScan() {
        activate()
        guard let c = central, c.state == .poweredOn else { return }
        nearby.removeAll()
        peripherals.removeAll()
        rxBuf.removeAll()
        c.scanForPeripherals(withServices: nil, options: [CBCentralManagerScanOptionAllowDuplicatesKey: true])
        isScanning = true
    }

    func stopScan() {
        if isScanning {
            central?.stopScan()
            isScanning = false
        }
    }

    // MARK: - 连接

    /// App 重启后首次创建 CBCentralManager 时状态会短暂处于 .unknown/.resetting，最多等待 3 秒就绪。
    private func waitForPoweredOn(timeoutSeconds: Double = 3.0) async -> CBManagerState {
        activate()
        guard let c = central else { return .unknown }
        if c.state != .unknown && c.state != .resetting { return c.state }
        return await withCheckedContinuation { cont in
            powerWaiters.append(cont)
            DispatchQueue.main.asyncAfter(deadline: .now() + timeoutSeconds) { [weak self] in
                MainActor.assumeIsolated {
                    guard let self else { return }
                    let state = self.central?.state ?? .unknown
                    let pending = self.powerWaiters
                    self.powerWaiters.removeAll()
                    for w in pending { w.resume(returning: state) }
                }
            }
        }
    }

    /// 若当前已与同一水表保持就绪连接则直接复用，避免关阀前无谓断连重连。
    func ensureConnected(peripheralId: UUID, timeoutSeconds: Double = 15) async -> QzxyBleConnectOutcome {
        if ready, let cur = current, cur.identifier == peripheralId, cur.state == .connected, writeChar != nil {
            return .ready
        }
        return await connect(peripheralId: peripheralId, timeoutSeconds: timeoutSeconds)
    }

    func connect(peripheralId: UUID, timeoutSeconds: Double = 15) async -> QzxyBleConnectOutcome {
        let state = await waitForPoweredOn()
        guard let c = central, state == .poweredOn else {
            return .failed("蓝牙未开启，请打开系统蓝牙并允许「吉通」使用蓝牙")
        }
        let found = peripherals[peripheralId] ?? c.retrievePeripherals(withIdentifiers: [peripheralId]).first
        guard let p = found else {
            return .failed("找不到该蓝牙设备，请重新扫描")
        }
        peripherals[peripheralId] = p
        disconnect()
        stopScan()
        targetId = peripheralId
        ready = false
        connectGeneration &+= 1
        let gen = connectGeneration
        return await withCheckedContinuation { (cont: CheckedContinuation<QzxyBleConnectOutcome, Never>) in
            connectContinuation = cont
            current = p
            p.delegate = self
            c.connect(p, options: nil)
            let work = DispatchWorkItem { [weak self] in
                MainActor.assumeIsolated {
                    guard let self, self.connectGeneration == gen else { return }
                    if let pending = self.connectContinuation {
                        self.connectContinuation = nil
                        pending.resume(returning: .failed("蓝牙连接超时，请靠近水表后重试"))
                        self.central?.cancelPeripheralConnection(p)
                    }
                }
            }
            connectTimeout = work
            DispatchQueue.main.asyncAfter(deadline: .now() + timeoutSeconds, execute: work)
        }
    }

    private func finishConnect(_ outcome: QzxyBleConnectOutcome) {
        connectGeneration &+= 1
        connectTimeout?.cancel()
        connectTimeout = nil
        if let cont = connectContinuation {
            connectContinuation = nil
            cont.resume(returning: outcome)
        }
    }

    private func finishWrite(_ ok: Bool) {
        writeGeneration &+= 1
        writeTimeout?.cancel()
        writeTimeout = nil
        if let cont = writeContinuation {
            writeContinuation = nil
            cont.resume(returning: ok)
        }
    }

    func disconnect() {
        stopScan()
        finishProbe([])
        finishWrite(false)
        finishConnect(.failed("蓝牙连接已取消"))
        if let p = current {
            p.delegate = nil
            central?.cancelPeripheralConnection(p)
        }
        current = nil
        targetId = nil
        ready = false
        notifyChar = nil
        writeChar = nil
        rxBuf.removeAll()
        replyGate.reset()
        connectedName = nil
    }

    // MARK: - 发送

    /// 写入一条命令并等待对应应答载荷。返回 nil 表示发送失败/超时/断连（结果未知）。
    private func sendAndAwait(cmd: UInt8, data: [UInt8], timeoutMs: UInt64) async -> [UInt8]? {
        guard ready, let p = current, let wc = writeChar else { return nil }
        let generation = replyGate.beginOperation()
        defer { replyGate.endOperation(generation) }
        let wire = QzxyBleFrame.cmdToWire(cmd: cmd, data: data)

        var offset = 0
        while offset < wire.count {
            let end = min(offset + chunkSize, wire.count)
            let isLastChunk = end >= wire.count
            // 写最后一片前开启应答门，防止水表极速回包在 await 恢复前到达被误丢弃
            if isLastChunk {
                guard replyGate.markWriteComplete(generation) else { return nil }
            }
            let chunk = Data(wire[offset..<end])
            let ok = await writeChunk(chunk, to: wc, on: p)
            if !ok { return nil }
            offset = end
            if offset < wire.count { try? await Task.sleep(nanoseconds: chunkGapNanos) }
        }

        let deadline = DispatchTime.now().uptimeNanoseconds + timeoutMs * 1_000_000
        while DispatchTime.now().uptimeNanoseconds < deadline {
            if let payload = replyGate.poll(generation: generation, replyCmd: cmd) { return payload }
            if !replyGate.isActive(generation) { return nil }
            try? await Task.sleep(nanoseconds: 5_000_000)
        }
        return nil
    }

    private func writeChunk(_ chunk: Data, to ch: CBCharacteristic, on p: CBPeripheral) async -> Bool {
        writeGeneration &+= 1
        let gen = writeGeneration
        return await withCheckedContinuation { (cont: CheckedContinuation<Bool, Never>) in
            writeContinuation = cont
            p.writeValue(chunk, for: ch, type: .withResponse)
            let work = DispatchWorkItem { [weak self] in
                MainActor.assumeIsolated {
                    guard let self, self.writeGeneration == gen else { return }
                    self.finishWrite(false)
                }
            }
            writeTimeout = work
            DispatchQueue.main.asyncAfter(deadline: .now() + 3.0, execute: work)
        }
    }

    // MARK: - 业务命令

    func queryState(timeoutMs: UInt64 = 8000) async -> QzxyBleQueryState? {
        guard let payload = await sendAndAwait(cmd: 0x23, data: QzxyBleQueryParser.requestData(), timeoutMs: timeoutMs) else { return nil }
        return QzxyBleQueryParser.parse(payload)
    }

    func writeRate(downData: [UInt8], timeoutMs: UInt64 = 8000) async -> QzxyBleAckOutcome {
        guard !downData.isEmpty else { return .unknown }
        let payload = await sendAndAwait(cmd: 0x21, data: downData, timeoutMs: timeoutMs)
        return QzxyBleAck.classifyRate(payload)
    }

    func closeValve(timeoutMs: UInt64 = 8000) async -> QzxyBleAckOutcome {
        let payload = await sendAndAwait(cmd: 0x22, data: [0], timeoutMs: timeoutMs)
        return QzxyBleAck.classifyClose(payload)
    }

    func collectConsumeData(timeoutMs: UInt64 = 8000) async -> [UInt8]? {
        await sendAndAwait(cmd: 0x85, data: [0], timeoutMs: timeoutMs)
    }

    func writeBack(_ data: [UInt8], timeoutMs: UInt64 = 8000) async -> Bool {
        guard !data.isEmpty else { return false }
        guard let payload = await sendAndAwait(cmd: 0x86, data: data, timeoutMs: timeoutMs), let first = payload.first else { return false }
        return first == 0x80
    }

    // MARK: - 识别附近水表（iOS 不暴露外设 MAC：名称 / 广播厂商数据 / GATT System ID 推导候选 MAC）

    /// 连接外设并读取 Device Information Service(180A) 的 System ID(2A23)，解析全部候选 MAC（12 位大写 HEX），随后断开。
    /// 注意：不再主动停止扫描，避免打断附近水表持续发现。
    func probeSystemId(peripheralId: UUID, timeoutSeconds: Double = 8) async -> [String] {
        activate()
        guard let c = central, c.state == .poweredOn, let p = peripherals[peripheralId] else { return [] }
        if connectContinuation != nil { return [] }
        finishProbe([])
        if let cur = current, cur !== p, !ready {
            cur.delegate = nil
            c.cancelPeripheralConnection(cur)
        }
        isProbing = true
        probePeripheral = p
        p.delegate = self
        probeGeneration &+= 1
        let gen = probeGeneration
        let candidates: [String] = await withCheckedContinuation { (cont: CheckedContinuation<[String], Never>) in
            probeContinuation = cont
            c.connect(p, options: nil)
            let work = DispatchWorkItem { [weak self] in
                MainActor.assumeIsolated {
                    guard let self, self.probeGeneration == gen else { return }
                    self.finishProbe([])
                }
            }
            probeTimeout = work
            DispatchQueue.main.asyncAfter(deadline: .now() + timeoutSeconds, execute: work)
        }
        if probePeripheral === p { probePeripheral = nil }
        if current !== p {
            p.delegate = nil
            c.cancelPeripheralConnection(p)
        }
        return candidates
    }

    func cancelProbing() {
        if let p = probePeripheral {
            p.delegate = nil
            central?.cancelPeripheralConnection(p)
        }
        finishProbe([])
    }

    private func finishProbe(_ candidates: [String]) {
        probeGeneration &+= 1
        probeTimeout?.cancel()
        probeTimeout = nil
        isProbing = false
        probePeripheral = nil
        if let cont = probeContinuation {
            probeContinuation = nil
            cont.resume(returning: candidates)
        }
    }

    /// 由名称与广播厂商自定义数据推导可能的 12 位 MAC（大写无分隔、已去重）。
    nonisolated static func macCandidates(name: String, manufacturerHex: String) -> [String] {
        var out: [String] = []
        func add(_ raw: String) {
            if let norm = QzxyCrypto.normalizeMacPlain(raw), norm != "000000000000", !out.contains(norm) { out.append(norm) }
        }
        let nameUpper = name.uppercased()
        if let re = try? NSRegularExpression(pattern: "[0-9A-F]{2}(?:[:-][0-9A-F]{2}){5}") {
            let ns = nameUpper as NSString
            if let m = re.firstMatch(in: nameUpper, range: NSRange(location: 0, length: ns.length)) {
                add(ns.substring(with: m.range))
            }
        }
        let hexName = String(nameUpper.filter { $0.isHexDigit })
        if hexName.count == 12 { add(hexName) }
        if let bytes = QzxyBleFrame.fromHex(manufacturerHex), bytes.count >= 6 {
            let tail = Array(bytes.suffix(6))
            add(QzxyBleFrame.toHex(tail))
            add(QzxyBleFrame.toHex(Array(tail.reversed())))
            if bytes.count > 6 {
                let head = Array(bytes.prefix(6))
                add(QzxyBleFrame.toHex(head))
                add(QzxyBleFrame.toHex(Array(head.reversed())))
            }
        }
        return out
    }

    /// System ID(0x2A23) 通常为 8 字节（支持 EUI-64 剥离 FF FE，以及末 6 / 前 6 字节正倒序）。
    nonisolated static func macCandidatesFromSystemId(_ data: Data) -> [String] {
        let b = [UInt8](data)
        guard b.count >= 6 else { return [] }
        var out: [String] = []
        func addBytes(_ slice: [UInt8]) {
            let hex = QzxyBleFrame.toHex(slice)
            if let norm = QzxyCrypto.normalizeMacPlain(hex), norm != "000000000000", !out.contains(norm) {
                out.append(norm)
            }
        }
        if b.count >= 8 {
            // 标准 Bluetooth SIG EUI-64：bytes[3..4] == FF FE 或 FE FF
            if (b[3] == 0xFF && b[4] == 0xFE) || (b[3] == 0xFE && b[4] == 0xFF) {
                let eui = [b[0], b[1], b[2], b[5], b[6], b[7]]
                addBytes(eui)
                addBytes(Array(eui.reversed()))
            }
            let tail = Array(b[(b.count - 6)..<b.count])
            addBytes(tail)
            addBytes(Array(tail.reversed()))
            let head = Array(b[0..<6])
            addBytes(head)
            addBytes(Array(head.reversed()))
        } else {
            addBytes(b)
            addBytes(Array(b.reversed()))
        }
        return out
    }

    // MARK: - 主线程内部代理处理

    private func handleDidUpdateState(_ central: CBCentralManager) {
        bluetoothState = central.state
        if central.state != .unknown && central.state != .resetting && !powerWaiters.isEmpty {
            let pending = powerWaiters
            powerWaiters.removeAll()
            for w in pending { w.resume(returning: central.state) }
        }
        if central.state != .poweredOn {
            stopScan()
            finishProbe([])
            finishWrite(false)
            if connectContinuation != nil {
                finishConnect(.failed("蓝牙不可用，请打开系统蓝牙并允许「吉通」使用蓝牙"))
            }
        }
    }

    private func handleDidDiscover(_ peripheral: CBPeripheral, advertisementData: [String: Any], rssi RSSI: NSNumber) {
        let advName = advertisementData[CBAdvertisementDataLocalNameKey] as? String
        let name = (peripheral.name ?? advName ?? "").trimmed
        peripherals[peripheral.identifier] = peripheral
        let services = (advertisementData[CBAdvertisementDataServiceUUIDsKey] as? [CBUUID]) ?? []
        let hasQzxy = services.contains(.qzxyService)
        let rssiVal = RSSI.intValue
        if rssiVal == 127 { return }
        if name.isEmpty && !hasQzxy { return }
        let mfg = advertisementData[CBAdvertisementDataManufacturerDataKey] as? Data
        let item = QzxyNearbyPeripheral(
            id: peripheral.identifier,
            name: name.isEmpty ? "未命名蓝牙设备" : name,
            rssi: rssiVal,
            hasQzxyService: hasQzxy,
            manufacturerHex: mfg.map { $0.map { String(format: "%02X", $0) }.joined() } ?? ""
        )
        if let idx = nearby.firstIndex(where: { $0.id == item.id }) {
            nearby[idx] = item
        } else {
            nearby.append(item)
        }
        nearby.sort { a, b in
            if a.hasQzxyService != b.hasQzxyService { return a.hasQzxyService && !b.hasQzxyService }
            return a.rssi > b.rssi
        }
    }

    private func handleDidConnect(_ peripheral: CBPeripheral) {
        if isProbing && probePeripheral?.identifier == peripheral.identifier {
            peripheral.discoverServices([Self.systemServiceUUID])
            return
        }
        guard peripheral.identifier == targetId else { return }
        peripheral.discoverServices([.qzxyService])
    }

    private func handleDidFailToConnect(_ peripheral: CBPeripheral) {
        if isProbing && probePeripheral?.identifier == peripheral.identifier {
            finishProbe([])
            return
        }
        guard peripheral.identifier == targetId else { return }
        finishConnect(.failed("蓝牙连接失败，请靠近水表后重试"))
    }

    private func handleDidDisconnect(_ peripheral: CBPeripheral) {
        if isProbing && probePeripheral?.identifier == peripheral.identifier {
            finishProbe([])
            return
        }
        guard peripheral.identifier == targetId else { return }
        ready = false
        notifyChar = nil
        writeChar = nil
        rxBuf.removeAll()
        replyGate.reset()
        connectedName = nil
        finishWrite(false)
        if connectContinuation != nil {
            finishConnect(.failed("蓝牙连接中断，请靠近水表后重试"))
        }
    }

    private func handleDidDiscoverServices(_ peripheral: CBPeripheral, error: Error?) {
        if isProbing && probePeripheral?.identifier == peripheral.identifier {
            guard error == nil, let svc = peripheral.services?.first(where: { $0.uuid == Self.systemServiceUUID }) else {
                finishProbe([])
                return
            }
            peripheral.discoverCharacteristics([Self.systemIdUUID], for: svc)
            return
        }
        guard peripheral.identifier == targetId else { return }
        if error != nil {
            finishConnect(.failed("读取水表蓝牙服务失败，请重试"))
            return
        }
        guard let service = peripheral.services?.first(where: { $0.uuid == .qzxyService }) else {
            finishConnect(.noService)
            central?.cancelPeripheralConnection(peripheral)
            return
        }
        peripheral.discoverCharacteristics([.qzxyNotify, .qzxyWrite], for: service)
    }

    private func handleDidDiscoverCharacteristics(_ peripheral: CBPeripheral, service: CBService, error: Error?) {
        if isProbing && probePeripheral?.identifier == peripheral.identifier {
            guard error == nil, let ch = service.characteristics?.first(where: { $0.uuid == Self.systemIdUUID }) else {
                finishProbe([])
                return
            }
            peripheral.readValue(for: ch)
            return
        }
        guard peripheral.identifier == targetId else { return }
        if error != nil {
            finishConnect(.failed("读取水表蓝牙特征失败，请重试"))
            return
        }
        for ch in service.characteristics ?? [] {
            if ch.uuid == .qzxyNotify { notifyChar = ch }
            if ch.uuid == .qzxyWrite { writeChar = ch }
        }
        guard let notify = notifyChar, writeChar != nil else {
            finishConnect(.failed("水表蓝牙特征不完整，可能不是趣智蓝牙水控表"))
            return
        }
        peripheral.setNotifyValue(true, for: notify)
    }

    private func handleDidUpdateNotificationState(_ peripheral: CBPeripheral, characteristic: CBCharacteristic, error: Error?) {
        guard peripheral.identifier == targetId, characteristic.uuid == .qzxyNotify else { return }
        if let error = error {
            finishConnect(.failed("开启水表数据通知失败：\(error.localizedDescription)"))
            return
        }
        if characteristic.isNotifying {
            ready = true
            connectedName = peripheral.name
            finishConnect(.ready)
        }
    }

    private func handleDidUpdateValue(_ peripheral: CBPeripheral, characteristic: CBCharacteristic, error: Error?) {
        if isProbing && probePeripheral?.identifier == peripheral.identifier {
            if error != nil || characteristic.uuid != Self.systemIdUUID { finishProbe([]); return }
            finishProbe(Self.macCandidatesFromSystemId(characteristic.value ?? Data()))
            return
        }
        guard peripheral.identifier == targetId, error == nil else { return }
        guard characteristic.uuid == .qzxyNotify, let value = characteristic.value, !value.isEmpty else { return }
        rxBuf.append(contentsOf: [UInt8](value))
        while let endIdx = rxBuf.firstIndex(of: QzxyBleFrame.wireEnd) {
            let chunk = Array(rxBuf[0...endIdx])
            rxBuf.removeSubrange(0...endIdx)
            guard let frame = QzxyBleFrame.parseWire(chunk), let payload = QzxyBleFrame.payloadOf(frame) else { continue }
            replyGate.offer(cmd: QzxyBleFrame.cmdOf(frame), payload: payload)
        }
        if rxBuf.count > 512 { rxBuf.removeAll() }
    }

    private func handleDidWriteValue(_ error: Error?) {
        finishWrite(error == nil)
    }
}

extension QzxyBleCentral: CBCentralManagerDelegate, CBPeripheralDelegate {
    nonisolated func centralManagerDidUpdateState(_ central: CBCentralManager) {
        MainActor.assumeIsolated { self.handleDidUpdateState(central) }
    }

    nonisolated func centralManager(_ central: CBCentralManager, didDiscover peripheral: CBPeripheral,
                                    advertisementData: [String: Any], rssi RSSI: NSNumber) {
        MainActor.assumeIsolated { self.handleDidDiscover(peripheral, advertisementData: advertisementData, rssi: RSSI) }
    }

    nonisolated func centralManager(_ central: CBCentralManager, didConnect peripheral: CBPeripheral) {
        MainActor.assumeIsolated { self.handleDidConnect(peripheral) }
    }

    nonisolated func centralManager(_ central: CBCentralManager, didFailToConnect peripheral: CBPeripheral, error: Error?) {
        MainActor.assumeIsolated { self.handleDidFailToConnect(peripheral) }
    }

    nonisolated func centralManager(_ central: CBCentralManager, didDisconnectPeripheral peripheral: CBPeripheral, error: Error?) {
        MainActor.assumeIsolated { self.handleDidDisconnect(peripheral) }
    }

    nonisolated func peripheral(_ peripheral: CBPeripheral, didDiscoverServices error: Error?) {
        MainActor.assumeIsolated { self.handleDidDiscoverServices(peripheral, error: error) }
    }

    nonisolated func peripheral(_ peripheral: CBPeripheral, didDiscoverCharacteristicsFor service: CBService, error: Error?) {
        MainActor.assumeIsolated { self.handleDidDiscoverCharacteristics(peripheral, service: service, error: error) }
    }

    nonisolated func peripheral(_ peripheral: CBPeripheral, didUpdateNotificationStateFor characteristic: CBCharacteristic, error: Error?) {
        MainActor.assumeIsolated { self.handleDidUpdateNotificationState(peripheral, characteristic: characteristic, error: error) }
    }

    nonisolated func peripheral(_ peripheral: CBPeripheral, didUpdateValueFor characteristic: CBCharacteristic, error: Error?) {
        MainActor.assumeIsolated { self.handleDidUpdateValue(peripheral, characteristic: characteristic, error: error) }
    }

    nonisolated func peripheral(_ peripheral: CBPeripheral, didWriteValueFor characteristic: CBCharacteristic, error: Error?) {
        MainActor.assumeIsolated { self.handleDidWriteValue(error) }
    }
}

/// 蓝牙应答门（线程安全）：一次操作内只接受本次写入完成之后到达的匹配命令帧。
final class QzxyBleReplyGate: @unchecked Sendable {
    private let lock = NSLock()
    private struct Frame {
        let generation: Int
        let cmd: UInt8
        let payload: [UInt8]
    }
    private var pending: [Frame] = []
    private var activeGeneration = 0
    private var lastGeneration = 0
    private var accepting = false

    func beginOperation() -> Int {
        lock.lock(); defer { lock.unlock() }
        accepting = false
        pending.removeAll()
        lastGeneration += 1
        activeGeneration = lastGeneration
        return activeGeneration
    }

    func markWriteComplete(_ generation: Int) -> Bool {
        lock.lock(); defer { lock.unlock() }
        if generation == activeGeneration && generation == lastGeneration {
            accepting = true
            return true
        }
        return false
    }

    @discardableResult
    func offer(cmd: UInt8, payload: [UInt8]) -> Bool {
        lock.lock(); defer { lock.unlock() }
        if !accepting || activeGeneration == 0 { return false }
        pending.append(Frame(generation: activeGeneration, cmd: cmd, payload: payload))
        return true
    }

    func poll(generation: Int, replyCmd: UInt8) -> [UInt8]? {
        lock.lock(); defer { lock.unlock() }
        if generation != activeGeneration { return nil }
        if let idx = pending.firstIndex(where: { $0.generation == generation && $0.cmd == replyCmd }) {
            let frame = pending.remove(at: idx)
            return frame.payload
        }
        return nil
    }

    func isActive(_ generation: Int) -> Bool {
        lock.lock(); defer { lock.unlock() }
        return generation == activeGeneration && generation == lastGeneration
    }

    func endOperation(_ generation: Int) {
        lock.lock(); defer { lock.unlock() }
        if generation == activeGeneration {
            accepting = false
            pending.removeAll()
        }
    }

    func reset() {
        lock.lock(); defer { lock.unlock() }
        accepting = false
        pending.removeAll()
        lastGeneration += 1
        activeGeneration = 0
    }
}
