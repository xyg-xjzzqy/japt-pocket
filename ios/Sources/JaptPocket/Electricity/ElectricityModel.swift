import Foundation
import SwiftUI
import Combine

/// 宿舍电费状态机（完美校园 · 智能水电免登录模式）：
/// 学号 → getbindroom 拿绑定宿舍电表（含分表/空调表）→ 逐块 h5_getstuindexpage 取读数/近 7 天日耗/同宿舍水表
/// → 选中当前电表生成快照（余额、今日用电、单价、日均、预计可用天数），本地按电表保留最近 90 条日抄表。
@MainActor
final class ElectricityModel: ObservableObject {
    @Published var config = ElectricityConfig()
    @Published var snapshot: ElectricitySnapshot?
    @Published var accountInput: String = ""
    @Published var roomVerifyInput: String = ""
    @Published var loading = false
    @Published var progress: String?
    @Published var errorMessage: String?
    @Published var infoMessage: String?

    private let client = ElectricityClient.shared
    private let configKey = "japt.electricity.config.v1"
    private let snapshotPrefix = "electricity-snapshot-"

    init() {
        if let data = UserDefaults.standard.data(forKey: configKey),
           let c = try? JSONDecoder().decode(ElectricityConfig.self, from: data) {
            config = c
        }
        accountInput = config.studentAccount
        roomVerifyInput = config.roomVerify
        snapshot = DiskStore.load(ElectricitySnapshot.self, name: snapshotName(config.studentAccount))
    }

    private func snapshotName(_ account: String) -> String {
        let safe = account.trimmed.map { $0.isLetter || $0.isNumber ? $0 : "_" }
        return snapshotPrefix + String(safe.prefix(32)) + ".json"
    }

    private func persistConfig() {
        if let data = try? JSONEncoder().encode(config) { UserDefaults.standard.set(data, forKey: configKey) }
    }

    private func persistSnapshot() {
        if let s = snapshot { DiskStore.save(s, name: snapshotName(s.config.studentAccount)) }
    }

    /// 用 CAS 学号预填输入框（仅当尚未保存过学号）。
    func prefill(account: String) {
        let a = account.trimmed
        guard !a.isEmpty else { return }
        if accountInput.trimmed.isEmpty && config.studentAccount.isEmpty { accountInput = a }
    }

    func clearMessages() {
        errorMessage = nil
        infoMessage = nil
    }

    /// 保存学号 / 房间验证码并立即查询。
    func saveAndRefresh() async {
        guard !loading else { return }
        var cfg = config
        let newAccount = accountInput.trimmed
        let newRoom = roomVerifyInput.trimmed
        if newAccount.isEmpty && newRoom.isEmpty {
            errorMessage = "请输入学号（完美校园「智能水电」绑定的学号），或填写房间验证码"
            return
        }
        if newAccount != config.studentAccount {
            // 换学号：丢弃旧学号的内存与房间选择，避免串房间展示
            cfg.studentAccount = newAccount
            cfg.roomVerify = newRoom
            cfg.roomDisplayName = ""
            if newRoom.isEmpty { roomVerifyInput = "" }
            snapshot = nil
        } else {
            if !newAccount.isEmpty { cfg.studentAccount = newAccount }
            if !newRoom.isEmpty { cfg.roomVerify = newRoom }
        }
        config = cfg
        persistConfig()
        await refresh()
    }

    /// 切换当前查看的绑定电表并重新读取。
    func selectMeter(_ meter: BoundDormMeter) async {
        guard !loading, !meter.roomVerify.isEmpty else { return }
        config.roomVerify = meter.roomVerify
        config.roomDisplayName = meter.roomName
        persistConfig()
        await refresh()
    }

    func refresh() async {
        guard !loading else { return }
        let cfg = config
        guard cfg.isConfigured else {
            errorMessage = "请先填写学号（或房间验证码）后查询"
            return
        }
        loading = true
        errorMessage = nil
        infoMessage = nil
        defer {
            loading = false
            progress = nil
        }
        do {
            // 模式 1（有学号优先）：getbindroom 拉全量绑定房间 + 逐块同宿舍水表
            if !cfg.studentAccount.isEmpty {
                progress = "正在查询学号绑定的宿舍…"
                let rooms = try await client.fetchBoundRooms(schoolCode: cfg.schoolCode, account: cfg.studentAccount)
                if !rooms.isEmpty {
                    var meters: [BoundDormMeter] = []
                    var waterByMeter: [String: DormWaterMeter] = [:]
                    for (i, room) in rooms.enumerated() {
                        progress = "正在读取 \(room.roomName) 的电表（\(i + 1)/\(rooms.count)）…"
                        if room.roomVerify.isEmpty || room.roomVerify.hasPrefix("room_") {
                            meters.append(room)
                            continue
                        }
                        let idx = try await client.fetchRoomIndex(
                            schoolCode: cfg.schoolCode, roomVerify: room.roomVerify,
                            account: cfg.studentAccount, fallbackName: room.roomName
                        )
                        if let w = idx.waterMeter { waterByMeter[room.roomVerify] = w }
                        var m = room
                        if !idx.reading.roomFullName.isEmpty { m.roomName = idx.reading.roomFullName }
                        m.remainingKwh = idx.reading.remainingKwh
                        if let t = idx.reading.todayUseKwh { m.todayUseKwh = t }
                        if let p = idx.reading.unitPriceYuan { m.unitPriceYuan = p }
                        if !idx.reading.lineStatusLabel.isEmpty { m.statusLabel = idx.reading.lineStatusLabel }
                        m.weeklyDailyUses = idx.weekly
                        meters.append(m)
                    }
                    guard let active = meters.first(where: { $0.roomVerify == cfg.roomVerify }) ?? meters.first else {
                        throw AppError.parse("已找到绑定宿舍，但暂未读到电表信息")
                    }
                    guard let kwh = active.remainingKwh, kwh.isFinite else {
                        throw AppError.parse("已找到绑定宿舍「\(active.roomName)」，但暂未读到电表剩余度数")
                    }
                    let now = Date()
                    let reading = ElectricityReading(
                        timestampMillis: Int64(now.timeIntervalSince1970 * 1000),
                        dateKey: ElectricityParse.todayKey(now),
                        remainingKwh: kwh,
                        roomFullName: active.roomName,
                        todayUseKwh: active.todayUseKwh,
                        unitPriceYuan: active.unitPriceYuan,
                        lineStatusLabel: active.statusLabel,
                        sourceLabel: "智能水电免登录"
                    )
                    var nextCfg = cfg
                    nextCfg.roomVerify = active.roomVerify
                    nextCfg.roomDisplayName = active.roomName
                    let sameMeter = !cfg.roomVerify.isEmpty && active.roomVerify == cfg.roomVerify
                    let prev = sameMeter ? snapshot : nil
                    let next = ElectricitySnapshot(
                        config: nextCfg,
                        latest: reading,
                        history: sameMeter ? ElectricityParse.mergeHistory(prev?.history ?? [], reading) : [reading],
                        weeklyDailyUses: active.weeklyDailyUses,
                        boundMeters: meters,
                        waterMeter: waterByMeter[active.roomVerify],
                        updatedAtMillis: now.timeIntervalSince1970
                    )
                    config = nextCfg
                    persistConfig()
                    snapshot = next
                    persistSnapshot()
                    infoMessage = String(format: "已更新：%@ 剩余 %.2f 度", active.roomName, kwh)
                    return
                }
            }

            // 模式 2：无绑定房间（或未填学号）时，按房间验证码直接查单房间
            if !cfg.roomVerify.isEmpty {
                progress = cfg.roomDisplayName.isEmpty ? "正在查询房间电表…" : "正在查询 \(cfg.roomDisplayName) 的电表…"
                let idx = try await client.fetchRoomIndex(
                    schoolCode: cfg.schoolCode, roomVerify: cfg.roomVerify,
                    account: cfg.studentAccount, fallbackName: cfg.roomDisplayName
                )
                var nextCfg = cfg
                if cfg.roomDisplayName.isEmpty && !idx.reading.roomFullName.isEmpty { nextCfg.roomDisplayName = idx.reading.roomFullName }
                let prev = snapshot
                var history: [ElectricityReading] = [idx.reading]
                if let prev = prev, prev.config.roomVerify == cfg.roomVerify || prev.config.roomVerify.isEmpty {
                    history = ElectricityParse.mergeHistory(prev.history, idx.reading)
                }
                let now = Date()
                let next = ElectricitySnapshot(
                    config: nextCfg, latest: idx.reading, history: history,
                    weeklyDailyUses: idx.weekly, boundMeters: prev?.boundMeters ?? [],
                    waterMeter: idx.waterMeter, updatedAtMillis: now.timeIntervalSince1970
                )
                config = nextCfg
                persistConfig()
                snapshot = next
                persistSnapshot()
                let name = idx.reading.roomFullName.isEmpty ? (nextCfg.roomDisplayName.isEmpty ? "当前房间" : nextCfg.roomDisplayName) : idx.reading.roomFullName
                infoMessage = String(format: "已更新：%@ 剩余 %.2f 度", name, idx.reading.remainingKwh)
                return
            }
            throw AppError.business("学校编码 \(cfg.schoolCode) 下未找到学号 \(cfg.studentAccount) 绑定的宿舍，请先在完美校园「智能水电」中绑定宿舍，或填写房间验证码后重试")
        } catch {
            errorMessage = AppError.userMessage(error)
        }
    }
}
