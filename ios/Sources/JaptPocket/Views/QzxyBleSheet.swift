import SwiftUI

/// 蓝牙开启水表弹层：扫描附近 BLE 外设 → 选择水表 → 连接、查询状态并下发开阀指令。
/// iOS 无法获取外设的蓝牙 MAC 地址，需要按设备贴纸名称 / 信号强度选择对应的水表。
struct QzxyBleSheet: View {
    @EnvironmentObject private var app: AppModel
    @Environment(\.dismiss) private var dismiss
    @ObservedObject var model: QzxyModel
    @ObservedObject private var ble = QzxyBleCentral.shared
    let device: QzxyDevice
    @State private var unverifiedPeripheral: QzxyNearbyPeripheral?

    var body: some View {
        NavigationStack {
            ZStack {
                AppBackdrop().ignoresSafeArea()
                ScrollView {
                    VStack(alignment: .leading, spacing: 14) {
                        deviceCard
                        bluetoothCard
                        if model.busy == "ble-start" { progressCard }
                        if let err = model.errorMessage { banner(err, isError: true) }
                        if let info = model.infoMessage { banner(info, isError: false) }
                        nearbySection
                    }
                    .padding(.horizontal, 16)
                    .padding(.top, 8)
                    .padding(.bottom, 26)
                }
            }
            .navigationTitle("蓝牙开启")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar(.visible, for: .navigationBar)
            .toolbar {
                ToolbarItem(placement: .topBarLeading) {
                    Button("关闭") { dismiss() }
                }
            }
            .alert("确认连接该水表？", isPresented: Binding(
                get: { unverifiedPeripheral != nil },
                set: { if !$0 { unverifiedPeripheral = nil } }
            )) {
                Button("取消", role: .cancel) { unverifiedPeripheral = nil }
                Button("确认开启") {
                    if let p = unverifiedPeripheral {
                        unverifiedPeripheral = nil
                        Task {
                            await model.startBle(device: device, peripheralId: p.id, peripheralName: p.name)
                            if model.bleActive != nil { dismiss() }
                        }
                    }
                }
            } message: {
                if let p = unverifiedPeripheral {
                    Text("无法从广播直接核对「\(p.name)」与「\(device.deviceName)」的 MAC，请确认这就是面前的水表后再开启。")
                }
            }
            .onAppear { ble.activate() }
            .onDisappear { ble.stopScan() }
        }
    }

    private var deviceCard: some View {
        GlassCard(padding: 16, cornerRadius: 24) {
            HStack(spacing: 12) {
                IconBadge(icon: "antenna.radiowaves.left.and.right", color: Color(hex: 0xE8710A), size: 46)
                VStack(alignment: .leading, spacing: 3) {
                    Text(device.deviceName).font(.headline).lineLimit(2)
                    if !device.snCode.isEmpty {
                        Text("SN \(device.snCode)").font(.caption).foregroundStyle(.secondary).lineLimit(1)
                    }
                    Text("MAC \(device.macPlain)").font(.caption2).foregroundStyle(.tertiary).lineLimit(1)
                }
                Spacer(minLength: 0)
            }
        }
    }

    private var bluetoothCard: some View {
        GlassCard(padding: 16, cornerRadius: 24) {
            VStack(alignment: .leading, spacing: 10) {
                HStack(spacing: 10) {
                    Image(systemName: bluetoothIcon)
                        .font(.system(size: 18, weight: .semibold))
                        .foregroundStyle(ble.bluetoothState == .poweredOn ? Color(hex: 0x2563EB) : Color(hex: 0xE8710A))
                    VStack(alignment: .leading, spacing: 2) {
                        Text("系统蓝牙").font(.subheadline.weight(.semibold))
                        Text(bluetoothStateText).font(.caption).foregroundStyle(.secondary).fixedSize(horizontal: false, vertical: true)
                    }
                    Spacer(minLength: 0)
                }
                HStack(spacing: 10) {
                    Button {
                        ble.activate()
                        ble.bluetoothState == .poweredOn ? ble.startScan() : ble.activate()
                    } label: {
                        HStack(spacing: 6) {
                            if ble.isScanning { ProgressView().controlSize(.small) } else { Image(systemName: "dot.radiowaves.left.and.right") }
                            Text(ble.isScanning ? "正在扫描…" : "扫描附近水表")
                        }
                        .font(.footnote.weight(.bold))
                        .foregroundStyle(.white)
                        .frame(maxWidth: .infinity)
                        .padding(.vertical, 11)
                        .background(RoundedRectangle(cornerRadius: 14, style: .continuous).fill(ble.bluetoothState == .poweredOn ? app.accentColor : Color.secondary.opacity(0.45)))
                    }
                    .buttonStyle(.plain)
                    .disabled(ble.bluetoothState != .poweredOn || ble.isScanning || model.isBusy)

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
            }
        }
    }

    private var bluetoothIcon: String {
        switch ble.bluetoothState {
        case .poweredOn: return "antenna.radiowaves.left.and.right"
        case .poweredOff: return "antenna.radiowaves.left.and.right.slash"
        default: return "exclamationmark.triangle"
        }
    }

    private var bluetoothStateText: String {
        switch ble.bluetoothState {
        case .poweredOn: return "已开启"
        case .poweredOff: return "系统蓝牙未开启"
        case .unauthorized: return "未授权蓝牙权限"
        case .unsupported: return "不支持蓝牙"
        case .resetting: return "蓝牙重置中…"
        case .unknown: return "初始化中…"
        @unknown default: return "状态未知"
        }
    }

    private var progressCard: some View {
        GlassCard(padding: 16, cornerRadius: 24) {
            HStack(spacing: 12) {
                ProgressView()
                Text(model.bleProgress ?? "正在通过蓝牙开启水表…").font(.subheadline).foregroundStyle(.secondary)
                Spacer(minLength: 0)
            }
        }
    }

    @ViewBuilder private var nearbySection: some View {
        VStack(alignment: .leading, spacing: 10) {
            SectionHeader(title: "附近蓝牙设备", trailing: ble.nearby.isEmpty ? nil : "\(ble.nearby.count) 个")
            if ble.nearby.isEmpty {
                GlassCard(padding: 16, cornerRadius: 22) {
                    HStack(spacing: 12) {
                        IconBadge(icon: "dot.radiowaves.left.and.right", color: .secondary, size: 40)
                        Text(ble.isScanning ? "搜索中…" : "未发现设备").font(.subheadline.weight(.semibold))
                        Spacer(minLength: 0)
                    }
                }
            } else {
                ForEach(ble.nearby) { p in
                    GlassCard(padding: 14, cornerRadius: 22) {
                        HStack(alignment: .center, spacing: 10) {
                            IconBadge(icon: p.hasQzxyService ? "drop.fill" : "antenna.radiowaves.left.and.right", color: p.hasQzxyService ? Color(hex: 0x0891B2) : .secondary, size: 40)
                            VStack(alignment: .leading, spacing: 3) {
                                Text(p.name).font(.subheadline.weight(.semibold)).lineLimit(1)
                                HStack(spacing: 6) {
                                    Text("信号 \(p.rssi) dBm").font(.caption2).foregroundStyle(.secondary)
                                    if p.hasQzxyService { Pill(text: "水表服务 FF00", color: app.accentColor) }
                                }
                            }
                            Spacer(minLength: 4)
                            Button {
                                let cands = QzxyBleCentral.macCandidates(name: p.name, manufacturerHex: p.manufacturerHex)
                                let expected = Set([device.macPlain, device.connectMac].compactMap { QzxyCrypto.normalizeMacPlain($0) })
                                if !expected.isEmpty && !cands.isEmpty && cands.contains(where: { expected.contains($0) }) {
                                    Task {
                                        await model.startBle(device: device, peripheralId: p.id, peripheralName: p.name)
                                        if model.bleActive != nil { dismiss() }
                                    }
                                } else {
                                    unverifiedPeripheral = p
                                }
                            } label: {
                                Text(model.busy == "ble-start" ? "开启中…" : "连接并开启")
                                    .font(.footnote.weight(.bold))
                                    .foregroundStyle(.white)
                                    .padding(.horizontal, 14).padding(.vertical, 9)
                                    .background(Capsule().fill(model.isBusy ? Color.secondary.opacity(0.45) : app.accentColor))
                            }
                            .buttonStyle(.plain)
                            .disabled(model.isBusy)
                        }
                    }
                }
            }
        }
    }

    private var rulesCard: some View {
        GlassCard(padding: 16, cornerRadius: 24) {
            VStack(alignment: .leading, spacing: 10) {
                Text("蓝牙开启须知").font(.subheadline.weight(.bold))
                rule("1.circle.fill", "iOS 无法读取蓝牙外设的 MAC 地址，请按水表贴纸上的名称 / 出水口位置 / 信号强度选择对应水表；名称含 QZXY 或广播「水表服务 FF00」的更可能是趣智水表")
                rule("2.circle.fill", "开启前会读取水表状态：若正在出水或存在未结算的蓝牙账单会被拦截，不会盲目开阀")
                rule("3.circle.fill", "开阀成功后手机会开始出水计时并显示「关阀停止」；若未收到水表明确应答，会进入「待确认」并提示刷新状态，切勿重复开启")
                rule("4.circle.fill", "「关阀停止」会自动完成关阀 → 重连采集 → 上传账单 → 写回清表 → 确认空闲；若中途超时或失败会保留订单并按提示刷新水表状态继续，请确保手机有电并留在水表旁直到页面提示已完成结算")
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
}
