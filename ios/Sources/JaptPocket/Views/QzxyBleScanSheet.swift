import SwiftUI

/// 「扫描周围蓝牙开热水」：对齐 Android 端「扫描附近 BLE 水表 → 选定 → 开启」的体验。
/// iOS 不暴露外设 MAC，这里自动从广播名称 / 厂商自定义数据 / GATT System ID(0x2A23) 推导候选 MAC，
/// 再向趣智服务端 `/device/info/mac` 核对设备台账，核对成功的水表直接显示「开热水」。
struct QzxyBleScanSheet: View {
    @EnvironmentObject private var app: AppModel
    @Environment(\.dismiss) private var dismiss
    @ObservedObject var model: QzxyModel
    @ObservedObject private var ble = QzxyBleCentral.shared

    @State private var matched: [UUID: QzxyDevice] = [:]
    @State private var identifying: UUID? = nil
    @State private var tried: Set<UUID> = []
    @State private var failed: Set<UUID> = []
    @State private var queue: [UUID] = []
    @State private var workerRunning = false
    @State private var probeTask: Task<Void, Never>?

    var body: some View {
        NavigationStack {
            ZStack {
                AppBackdrop().ignoresSafeArea()
                ScrollView {
                    VStack(alignment: .leading, spacing: 14) {
                        headerCard
                        if model.busy == "ble-start" {
                            startProgressCard
                        }
                        if let err = model.errorMessage { banner(err, isError: true) }
                        if let info = model.infoMessage { banner(info, isError: false) }
                        nearbySection
                        rulesCard
                    }
                    .padding(.horizontal, 16)
                    .padding(.top, 8)
                    .padding(.bottom, 26)
                }
            }
            .navigationTitle("扫描周围蓝牙开热水")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar(.visible, for: .navigationBar)
            .toolbar {
                ToolbarItem(placement: .topBarLeading) {
                    Button("关闭") {
                        ble.stopScan()
                        dismiss()
                    }
                }
            }
            .onAppear {
                ble.activate()
                if ble.isPoweredOn { ble.startScan() }
            }
            .task {
                ble.activate()
                try? await Task.sleep(nanoseconds: 700_000_000)
                if ble.isPoweredOn && !ble.isScanning { ble.startScan() }
            }
            .onDisappear {
                stopProbingAndScan()
            }
            .onChange(of: ble.nearby.map { $0.id }) { _, _ in enqueueNew() }
            .onChange(of: ble.isScanning) { _, scanning in
                if scanning { enqueueNew() }
            }
        }
    }

    // MARK: - 顶部

    private var headerCard: some View {
        GlassCard(padding: 16, cornerRadius: 24) {
            VStack(alignment: .leading, spacing: 12) {
                HStack(spacing: 12) {
                    IconBadge(icon: "dot.radiowaves.left.and.right", color: Color(hex: 0x0891B2), size: 46)
                    VStack(alignment: .leading, spacing: 3) {
                        Text("扫描附近水表").font(.headline)
                        Text("保持手机蓝牙开启，靠近水表 1 米内；扫描到的水表会自动识别，识别成功即可一键开热水。")
                            .font(.caption).foregroundStyle(.secondary).fixedSize(horizontal: false, vertical: true)
                    }
                    Spacer(minLength: 0)
                }
                HStack(spacing: 8) {
                    Button {
                        ble.activate()
                        if ble.isPoweredOn {
                            matched.removeAll()
                            failed.removeAll()
                            tried.removeAll()
                            queue.removeAll()
                            ble.startScan()
                        }
                    } label: {
                        HStack(spacing: 6) {
                            if ble.isScanning { ProgressView().controlSize(.small) } else { Image(systemName: "arrow.clockwise") }
                            Text(ble.isScanning ? "正在扫描周围蓝牙…" : "重新扫描")
                        }
                        .font(.footnote.weight(.bold))
                        .foregroundStyle(.white)
                        .frame(maxWidth: .infinity)
                        .padding(.vertical, 11)
                        .background(RoundedRectangle(cornerRadius: 14, style: .continuous).fill(ble.bluetoothState == .poweredOn ? app.accentColor : Color.secondary.opacity(0.45)))
                    }
                    .buttonStyle(.plain)
                    .disabled(ble.bluetoothState != .poweredOn || model.isBusy)
                    if ble.isScanning {
                        Button {
                            ble.stopScan()
                        } label: {
                            Text("停止")
                                .font(.footnote.weight(.bold))
                                .foregroundStyle(app.accentColor)
                                .padding(.horizontal, 16).padding(.vertical, 11)
                                .background(RoundedRectangle(cornerRadius: 14, style: .continuous).fill(app.accentColor.opacity(0.12)))
                        }
                        .buttonStyle(.plain)
                    }
                }
                if ble.bluetoothState != .poweredOn {
                    Text(bluetoothStateText)
                        .font(.caption).foregroundStyle(Color(hex: 0xE8710A)).fixedSize(horizontal: false, vertical: true)
                }
            }
        }
    }

    private var bluetoothStateText: String {
        switch ble.bluetoothState {
        case .poweredOff: return "系统蓝牙未开启，请先在控制中心或系统设置中打开蓝牙"
        case .unauthorized: return "未授权使用蓝牙，请到 设置 → 隐私与安全性 → 蓝牙 中允许「吉通」"
        case .unsupported: return "此设备不支持蓝牙低功耗"
        case .resetting: return "蓝牙正在重置，请稍候…"
        case .unknown: return "正在初始化蓝牙…"
        default: return "蓝牙不可用"
        }
    }

    private var startProgressCard: some View {
        GlassCard(padding: 16, cornerRadius: 24) {
            HStack(spacing: 12) {
                ProgressView()
                Text(model.bleProgress ?? "正在通过蓝牙开启水表…").font(.subheadline).foregroundStyle(.secondary)
                Spacer(minLength: 0)
            }
        }
    }

    // MARK: - 附近设备

    @ViewBuilder private var nearbySection: some View {
        VStack(alignment: .leading, spacing: 10) {
            SectionHeader(title: "附近的蓝牙水表", trailing: ble.nearby.isEmpty ? nil : "\(ble.nearby.count) 个设备")
            if ble.nearby.isEmpty {
                GlassCard(padding: 16, cornerRadius: 22) {
                    HStack(spacing: 12) {
                        IconBadge(icon: "dot.radiowaves.left.and.right", color: .secondary, size: 40)
                        VStack(alignment: .leading, spacing: 2) {
                            Text(ble.isScanning ? "正在搜索附近的水表…" : "还没有发现设备").font(.subheadline.weight(.semibold))
                            Text("请靠近水表 1 米内并保持手机蓝牙开启，然后点「重新扫描」。")
                                .font(.caption).foregroundStyle(.secondary).fixedSize(horizontal: false, vertical: true)
                        }
                        Spacer(minLength: 0)
                    }
                }
            } else {
                ForEach(ble.nearby) { p in
                    nearbyRow(p)
                }
            }
        }
    }

    @ViewBuilder
    private func nearbyRow(_ p: QzxyNearbyPeripheral) -> some View {
        let dev = matched[p.id]
        GlassCard(padding: 14, cornerRadius: 22) {
            HStack(alignment: .center, spacing: 10) {
                IconBadge(icon: dev != nil ? "drop.fill" : "antenna.radiowaves.left.and.right",
                          color: dev != nil ? Color(hex: 0x0891B2) : (p.hasQzxyService ? Color(hex: 0x0891B2).opacity(0.65) : .secondary),
                          size: 40)
                VStack(alignment: .leading, spacing: 3) {
                    Text(dev?.deviceName ?? p.name).font(.subheadline.weight(.semibold)).lineLimit(1)
                    if let d = dev {
                        Text("\(d.kindLabel) · MAC \(d.macPlain) · 信号 \(p.rssi) dBm")
                            .font(.caption2).foregroundStyle(.secondary).lineLimit(1)
                    } else {
                        HStack(spacing: 6) {
                            Text("信号 \(p.rssi) dBm").font(.caption2).foregroundStyle(.secondary)
                            if p.hasQzxyService { Pill(text: "水表服务 FF00", color: app.accentColor) }
                        }
                    }
                }
                Spacer(minLength: 4)
                if let d = dev {
                    Button {
                        stopProbingAndScan()
                        Task {
                            await model.startBle(device: d, peripheralId: p.id, peripheralName: p.name)
                            if model.bleActive != nil { dismiss() }
                        }
                    } label: {
                        HStack(spacing: 5) {
                            if model.busy == "ble-start" { ProgressView().tint(.white).scaleEffect(0.7) } else { Image(systemName: "play.fill") }
                            Text(model.busy == "ble-start" ? "开启中…" : "开热水")
                        }
                        .font(.footnote.weight(.bold))
                        .foregroundStyle(.white)
                        .padding(.horizontal, 14).padding(.vertical, 9)
                        .background(Capsule().fill(model.isBusy ? Color.secondary.opacity(0.45) : app.accentColor))
                    }
                    .buttonStyle(.plain)
                    .disabled(model.isBusy)
                } else if identifying == p.id {
                    HStack(spacing: 5) {
                        ProgressView().controlSize(.small)
                        Text("识别中").font(.caption2).foregroundStyle(.secondary)
                    }
                } else if failed.contains(p.id) {
                    Button {
                        retry(p)
                    } label: {
                        Text("重试识别")
                            .font(.caption.weight(.bold))
                            .foregroundStyle(app.accentColor)
                            .padding(.horizontal, 10).padding(.vertical, 7)
                            .background(Capsule().fill(app.accentColor.opacity(0.12)))
                    }
                    .buttonStyle(.plain)
                    .disabled(model.isBusy || identifying != nil)
                } else {
                    Text("等待识别…").font(.caption2).foregroundStyle(.tertiary)
                }
            }
        }
    }

    private var rulesCard: some View {
        GlassCard(padding: 16, cornerRadius: 24) {
            VStack(alignment: .leading, spacing: 10) {
                Text("识别说明").font(.subheadline.weight(.bold))
                rule("1.circle.fill", "iOS 不提供蓝牙外设的 MAC 地址：这里自动从广播名称、厂商自定义数据以及水表的 GATT System ID(0x2A23) 推导 MAC，再向趣智服务端核对设备台账；核对成功才显示「开热水」")
                rule("2.circle.fill", "显示「重试识别」：该设备暂未匹配到你的学校/账号下的趣智水表，可能是距离变远、未绑定项目，或该水表不支持暴露识别信息；可靠近后重试，或回到设备列表用贴纸 MAC 手动绑定后再点「蓝牙开启」")
                rule("3.circle.fill", "开热水前会读取水表状态，正在出水或存在未结算记录会被拦截；开启后自动计时，关阀停止会自动完成采集、上传结算、写回清表并显示本次消费")
                rule("4.circle.fill", "请确保手机有电并留在水表旁，直到页面提示开阀成功或结算完成")
            }
        }
    }

    private func rule(_ icon: String, _ text: String) -> some View {
        HStack(alignment: .top, spacing: 9) {
            Image(systemName: icon).font(.footnote).foregroundStyle(app.accentColor).frame(width: 18)
            Text(text).font(.caption).foregroundStyle(.secondary).fixedSize(horizontal: false, vertical: true)
            Spacer(minLength: 0)
        }
    }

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

    // MARK: - 自动识别队列（串行，避免同时连接多个水表）

    private func enqueueNew() {
        for p in ble.nearby where !tried.contains(p.id) && !queue.contains(p.id) {
            queue.append(p.id)
        }
        pump()
    }

    private func retry(_ p: QzxyNearbyPeripheral) {
        failed.remove(p.id)
        tried.remove(p.id)
        if !queue.contains(p.id) { queue.append(p.id) }
        pump()
    }

    private func stopProbingAndScan() {
        probeTask?.cancel()
        probeTask = nil
        queue.removeAll()
        workerRunning = false
        identifying = nil
        ble.cancelProbing()
        ble.stopScan()
    }

    private func pump() {
        guard !workerRunning, identifying == nil else { return }
        guard let nextId = queue.first else { return }
        queue.removeFirst()
        guard let item = ble.nearby.first(where: { $0.id == nextId }) else {
            pump()
            return
        }
        tried.insert(nextId)
        identifying = nextId
        workerRunning = true
        probeTask = Task { @MainActor in
            let dev = await model.identifyNearby(item)
            guard !Task.isCancelled else { return }
            if let d = dev {
                matched[nextId] = d
            } else {
                failed.insert(nextId)
            }
            identifying = nil
            workerRunning = false
            pump()
        }
    }
}
