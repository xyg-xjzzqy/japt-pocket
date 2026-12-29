import SwiftUI
import UIKit

/// 闪开充电（附近站点、GPS 定位、滑块+短信登录、插座实时状态、二次确认启停与操作安全锁）。
struct ChargingView: View {
    @EnvironmentObject private var app: AppModel
    @Environment(\.scenePhase) private var scenePhase

    @State private var session: ChargingSession = ChargingClient.shared.currentSession()
    @State private var account: ChargingAccount?
    @State private var queryLocation: GeoPoint = ChinaCoordinates.chargingCampusWgs84
    @State private var usingUserLocation = false
    @State private var locating = false

    @State private var stations: [ChargingStation] = []
    @State private var searchText = ""
    @State private var onlyFree = false
    @State private var loading = false
    @State private var error: String?
    @State private var lastRefreshAt: Double = 0
    @State private var rechargeReturnPending = false

    @State private var showLoginSheet = false
    @State private var showRechargeAlert = false
    @State private var showLogoutConfirm = false
    @State private var showQrScanner = false

    @State private var selectedStation: ChargingStation?
    @State private var outlets: [ChargingOutletStatus] = []
    @State private var outletsEpoch: Int64 = ChargingClient.shared.currentEpoch()
    @State private var loadingOutlets = false
    @State private var outletError: String?

    @State private var pendingStartOutlet: ChargingOutletStatus?
    @State private var pendingStopOutlet: ChargingOutletStatus?
    @State private var actingOutletNo: String?
    @State private var pendingAction: PendingAction?

    struct PendingAction: Equatable {
        enum Kind { case start, stop }
        var kind: Kind
        var stationId: Int64
        var outletNo: String
        var recordId: Int64?
        var accepted: Bool
        var message: String
        var createdAt: Date = Date()
        var unchangedChecks: Int = 0

        var canUnlockManually: Bool {
            Date().timeIntervalSince(createdAt) >= 30 || unchangedChecks >= 2
        }
    }

    private var filteredStations: [ChargingStation] {
        let q = searchText.trimmed
        return stations.filter { st in
            let freeOk = !onlyFree || st.freeCount > 0
            let qOk = q.isEmpty || st.name.localizedCaseInsensitiveContains(q)
                || st.address.localizedCaseInsensitiveContains(q)
                || st.code.localizedCaseInsensitiveContains(q)
            return freeOk && qOk
        }
    }

    var body: some View {
        ZStack {
            AppBackdrop().ignoresSafeArea()
            ScrollView {
                VStack(alignment: .leading, spacing: 14) {
                    accountCard
                    if let pending = pendingAction, selectedStation == nil {
                        pendingBanner(pending)
                    }
                    toolbarCard
                    if let err = error { errorBanner(err) }
                    stationsSection
                }
                .padding(.horizontal, 16)
                .padding(.top, 8)
                .padding(.bottom, 32)
            }
            .refreshable {
                await refreshAll(force: true)
            }
        }
        .navigationTitle("闪开充电")
        .navigationBarTitleDisplayMode(.inline)
        .toolbar(.visible, for: .navigationBar)
        .toolbar {
            ToolbarItem(placement: .topBarTrailing) {
                Button { showQrScanner = true } label: {
                    Image(systemName: "qrcode.viewfinder")
                }
            }
        }
        .sheet(isPresented: $showLoginSheet) {
            ChargingLoginSheet {
                session = ChargingClient.shared.currentSession()
                outlets = []
                pendingStartOutlet = nil
                pendingStopOutlet = nil
                outletsEpoch = ChargingClient.shared.currentEpoch()
                showLoginSheet = false
                app.toast("闪开账号已登录")
                Task {
                    await refreshAccountOnly()
                    if let st = selectedStation { await loadOutlets(for: st) }
                }
            }
            .environmentObject(app)
        }
        .sheet(item: $selectedStation) { st in
            outletSheet(for: st)
        }
        .sheet(isPresented: $showQrScanner) {
            QrScannerSheet(title: "扫描充电站二维码") { raw in
                showQrScanner = false
                handleScannedCode(raw)
            }
            .environmentObject(app)
        }
        .alert("前往微信充值", isPresented: $showRechargeAlert) {
            Button("复制「闪开来电」并打开微信") {
                UIPasteboard.general.string = "闪开来电"
                rechargeReturnPending = true
                if let u = URL(string: "weixin://"), UIApplication.shared.canOpenURL(u) {
                    UIApplication.shared.open(u)
                } else {
                    app.toast("已复制「闪开来电」，请打开微信搜索小程序充值")
                }
            }
            Button("取消", role: .cancel) {}
        } message: {
            Text("前往微信小程序「闪开来电」充值")
        }
        .alert("退出闪开账号？", isPresented: $showLogoutConfirm) {
            Button("退出", role: .destructive) {
                ChargingClient.shared.clearSession()
                session = ChargingClient.shared.currentSession()
                account = nil
                outlets = []
                pendingStartOutlet = nil
                pendingStopOutlet = nil
                pendingAction = nil
                outletsEpoch = ChargingClient.shared.currentEpoch()
                app.toast("已退出闪开账号")
            }
            Button("取消", role: .cancel) {}
        }
        .task {
            session = ChargingClient.shared.currentSession()
            await refreshAll(force: true)
        }
        .onChange(of: scenePhase) { _, phase in
            if phase == .active {
                let stale = Date().timeIntervalSince1970 - lastRefreshAt >= 30
                if rechargeReturnPending || stale {
                    rechargeReturnPending = false
                    Task { await refreshAll(force: true) }
                }
            }
        }
    }

    // MARK: - Account Card

    private var accountCard: some View {
        GlassCard(padding: 16, cornerRadius: 24) {
            VStack(alignment: .leading, spacing: 12) {
                HStack(spacing: 12) {
                    IconBadge(icon: "bolt.car.fill", color: Color(hex: 0x059669), size: 44)
                    VStack(alignment: .leading, spacing: 2) {
                        Text(session.isLoggedIn ? "闪开账号 · \(ChargingFormat.maskedMobile(account?.mobile.isEmpty == false ? account!.mobile : session.mobile))" : "未登录闪开账号")
                            .font(.subheadline.weight(.bold))
                        if !session.isLoggedIn {
                            Text("登录后可启停充电").font(.caption).foregroundStyle(.secondary)
                        }
                    }
                    Spacer(minLength: 4)
                }

                if session.isLoggedIn {
                    HStack(spacing: 0) {
                        OverviewMetric(label: "账户余额", value: ChargingFormat.yuan(account?.balanceYuan), tint: Color(hex: 0x059669))
                        Divider().frame(height: 30)
                        OverviewMetric(label: "优惠券余额", value: ChargingFormat.yuan(account?.couponBalanceYuan), tint: app.accentColor)
                    }
                    HStack(spacing: 10) {
                        Button { showRechargeAlert = true } label: {
                            Label("微信充值", systemImage: "yensign.circle")
                                .font(.caption.weight(.bold))
                                .foregroundStyle(Color(hex: 0x059669))
                                .frame(maxWidth: .infinity)
                                .padding(.vertical, 9)
                                .background(RoundedRectangle(cornerRadius: 14, style: .continuous).fill(Color(hex: 0x059669).opacity(0.12)))
                        }
                        .buttonStyle(.plain)
                        Button { showLogoutConfirm = true } label: {
                            Text("退出登录")
                                .font(.caption.weight(.semibold))
                                .foregroundStyle(.secondary)
                                .padding(.horizontal, 16).padding(.vertical, 9)
                                .background(RoundedRectangle(cornerRadius: 14, style: .continuous).fill(Color.primary.opacity(0.06)))
                        }
                        .buttonStyle(.plain)
                    }
                } else {
                    Button("短信登录闪开账号") { showLoginSheet = true }
                        .buttonStyle(PrimaryButtonStyle(color: app.accentColor))
                }
            }
        }
    }

    private func pendingBanner(_ pending: PendingAction) -> some View {
        GlassCard(padding: 12, cornerRadius: 18) {
            HStack(spacing: 10) {
                Image(systemName: "clock.badge.exclamationmark").foregroundStyle(Color(hex: 0xE8710A))
                VStack(alignment: .leading, spacing: 2) {
                    Text(pending.kind == .start ? "启动指令确认中" : "结束指令确认中").font(.caption.weight(.bold))
                    Text(pending.message).font(.caption2).foregroundStyle(.secondary)
                }
                Spacer()
                Button("查询结果") {
                    if let st = stations.first(where: { $0.id == pending.stationId }) {
                        openStation(st)
                    } else {
                        Task { await refreshAll(force: true) }
                    }
                }
                .font(.caption.weight(.bold))
                .foregroundStyle(app.accentColor)
                .buttonStyle(.plain)
            }
        }
    }

    // MARK: - Toolbar & Filter

    private var toolbarCard: some View {
        VStack(spacing: 10) {
            GlassCard(padding: 10, cornerRadius: 18) {
                HStack(spacing: 8) {
                    Image(systemName: "magnifyingglass").foregroundStyle(.secondary)
                    TextField("搜索充电站名 / 地址 / 编号", text: $searchText)
                        .font(.subheadline)
                        .textInputAutocapitalization(.never)
                        .autocorrectionDisabled()
                    if !searchText.isEmpty {
                        Button { searchText = "" } label: {
                            Image(systemName: "xmark.circle.fill").foregroundStyle(.secondary)
                        }
                        .buttonStyle(.plain)
                    }
                }
            }

            HStack(spacing: 8) {
                Button {
                    if usingUserLocation {
                        usingUserLocation = false
                        queryLocation = ChinaCoordinates.chargingCampusWgs84
                        Task { await refreshNearbyOnly() }
                    } else {
                        Task { await locateUser() }
                    }
                } label: {
                    HStack(spacing: 5) {
                        if locating { ProgressView().controlSize(.mini) }
                        else { Image(systemName: usingUserLocation ? "building.2.fill" : "location.fill") }
                        Text(usingUserLocation ? "回到校园附近" : "使用我的定位")
                    }
                    .font(.caption.weight(.bold))
                    .foregroundStyle(app.accentColor)
                    .padding(.horizontal, 12).padding(.vertical, 8)
                    .background(Capsule().fill(app.accentColor.opacity(0.12)))
                }
                .buttonStyle(.plain)
                .disabled(locating)

                Button {
                    onlyFree.toggle()
                } label: {
                    HStack(spacing: 5) {
                        Image(systemName: onlyFree ? "checkmark.circle.fill" : "circle")
                        Text("仅看有空闲插座")
                    }
                    .font(.caption.weight(.bold))
                    .foregroundStyle(onlyFree ? .white : .primary)
                    .padding(.horizontal, 12).padding(.vertical, 8)
                    .background(Capsule().fill(onlyFree ? Color(hex: 0x059669) : Color.primary.opacity(0.07)))
                }
                .buttonStyle(.plain)

                Spacer()
            }
        }
    }

    private func errorBanner(_ msg: String) -> some View {
        GlassCard(padding: 12, cornerRadius: 16) {
            HStack(spacing: 8) {
                Image(systemName: "exclamationmark.triangle.fill").foregroundStyle(Color(hex: 0xE8710A))
                Text(msg).font(.caption).foregroundStyle(.secondary)
                Spacer()
            }
        }
    }

    // MARK: - Stations List

    private var stationsSection: some View {
        VStack(alignment: .leading, spacing: 10) {
            SectionHeader(
                title: usingUserLocation ? "当前位置附近充电站" : "校园附近充电站",
                trailing: filteredStations.isEmpty ? nil : "\(filteredStations.count) 个站点"
            )
            if loading && stations.isEmpty {
                GlassCard(padding: 24) {
                    HStack(spacing: 10) {
                        ProgressView()
                        Text("正在加载附近充电站…").font(.caption).foregroundStyle(.secondary)
                    }
                    .frame(maxWidth: .infinity)
                }
            } else if filteredStations.isEmpty {
                GlassCard(padding: 22) {
                    Text(onlyFree ? "暂无空闲站点" : "附近暂无充电站")
                        .font(.caption).foregroundStyle(.secondary)
                        .frame(maxWidth: .infinity)
                }
            } else {
                ForEach(filteredStations) { st in
                    Button { openStation(st) } label: {
                        GlassCard(padding: 14, cornerRadius: 22) {
                            HStack(spacing: 12) {
                                VStack(alignment: .leading, spacing: 4) {
                                    HStack(spacing: 6) {
                                        Text(st.name).font(.subheadline.weight(.bold)).foregroundStyle(.primary).lineLimit(1)
                                        if !st.code.isEmpty {
                                            Text("#\(st.code)").font(.caption2).foregroundStyle(.tertiary)
                                        }
                                    }
                                    if !st.address.isEmpty {
                                        Text(st.address).font(.caption).foregroundStyle(.secondary).lineLimit(2)
                                    }
                                    HStack(spacing: 10) {
                                        Pill(
                                            text: st.freeCount > 0 ? "空闲 \(st.freeCount) 口" : "暂无空闲",
                                            color: st.freeCount > 0 ? Color(hex: 0x059669) : .secondary
                                        )
                                        let dist = ChargingFormat.distance(st.distanceMeters)
                                        if !dist.isEmpty {
                                            Text(dist).font(.caption2).foregroundStyle(.secondary)
                                        }
                                    }
                                }
                                Spacer(minLength: 4)
                                Image(systemName: "chevron.right").font(.caption).foregroundStyle(.tertiary)
                            }
                        }
                    }
                    .buttonStyle(.plain)
                }
            }
        }
    }

    // MARK: - Outlet Detail Sheet

    private func outletSheet(for station: ChargingStation) -> some View {
        let locked = actingOutletNo != nil || pendingAction != nil
        return NavigationStack {
            ZStack {
                AppBackdrop().ignoresSafeArea()
                ScrollView {
                    VStack(alignment: .leading, spacing: 14) {
                        GlassCard(padding: 14, cornerRadius: 20) {
                            VStack(alignment: .leading, spacing: 6) {
                                Text(station.name).font(.headline)
                                if !station.address.isEmpty {
                                    Text(station.address).font(.caption).foregroundStyle(.secondary)
                                }
                                HStack(spacing: 10) {
                                    Pill(text: "空闲 \(station.freeCount) 口", color: station.freeCount > 0 ? Color(hex: 0x059669) : .secondary)
                                    if let pt = station.locationWgs84 {
                                        Button { openMaps(pt: pt, name: station.name) } label: {
                                            Label("导航前往", systemImage: "map.fill")
                                                .font(.caption.weight(.bold))
                                                .foregroundStyle(app.accentColor)
                                        }
                                        .buttonStyle(.plain)
                                    }
                                    Spacer()
                                }
                            }
                        }

                        if let pending = pendingAction, pending.stationId == station.id {
                            GlassCard(padding: 12, cornerRadius: 16) {
                                HStack(spacing: 8) {
                                    ProgressView().controlSize(.small)
                                    Text(pending.message).font(.caption).foregroundStyle(.secondary)
                                    Spacer()
                                    if pending.canUnlockManually {
                                        Button("解除锁定") { pendingAction = nil }
                                            .font(.caption.weight(.bold)).foregroundStyle(Color(hex: 0xE8710A))
                                            .buttonStyle(.plain)
                                    }
                                    Button("刷新") { Task { await loadOutlets(for: station) } }
                                        .font(.caption.weight(.bold)).foregroundStyle(app.accentColor)
                                        .buttonStyle(.plain)
                                }
                            }
                        }

                        if let err = outletError { errorBanner(err) }

                        if loadingOutlets && outlets.isEmpty {
                            GlassCard(padding: 24) {
                                HStack(spacing: 10) {
                                    ProgressView()
                                    Text("加载中…").font(.caption).foregroundStyle(.secondary)
                                }
                                .frame(maxWidth: .infinity)
                            }
                        } else if outlets.isEmpty {
                            GlassCard(padding: 20) {
                                Text("暂无插座").font(.caption).foregroundStyle(.secondary).frame(maxWidth: .infinity)
                            }
                        } else {
                            ForEach(outlets) { outlet in
                                outletCard(outlet, station: station, locked: locked)
                            }
                        }
                    }
                    .padding(16)
                }
            }
            .navigationTitle("插座状态")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .topBarLeading) { Button("关闭") { selectedStation = nil } }
                ToolbarItem(placement: .topBarTrailing) {
                    Button { Task { await loadOutlets(for: station) } } label: {
                        Image(systemName: "arrow.clockwise")
                    }
                    .disabled(loadingOutlets)
                }
            }
            .alert("确认启动充电？", isPresented: Binding(
                get: { pendingStartOutlet != nil },
                set: { if !$0 { pendingStartOutlet = nil } }
            )) {
                Button("确认启动") {
                    if let o = pendingStartOutlet {
                        pendingStartOutlet = nil
                        Task { await executeStart(outlet: o, station: station) }
                    }
                }
                Button("取消", role: .cancel) { pendingStartOutlet = nil }
            } message: {
                if let o = pendingStartOutlet {
                    Text("确认启动「\(o.name)」充电？\(o.billingFeeText.isEmpty ? "" : "\n\(o.billingFeeText)")")
                }
            }
            .alert("确认结束充电？", isPresented: Binding(
                get: { pendingStopOutlet != nil },
                set: { if !$0 { pendingStopOutlet = nil } }
            )) {
                Button("结束充电", role: .destructive) {
                    if let o = pendingStopOutlet {
                        pendingStopOutlet = nil
                        Task { await executeStop(outlet: o, station: station) }
                    }
                }
                Button("取消", role: .cancel) { pendingStopOutlet = nil }
            } message: {
                if let o = pendingStopOutlet {
                    Text("确认停止「\(o.name)」充电？")
                }
            }
            .task(id: station.id) {
                await loadOutlets(for: station)
                // 弹层打开期间每 15 秒自动刷新状态
                while !Task.isCancelled && selectedStation?.id == station.id {
                    try? await Task.sleep(nanoseconds: 15_000_000_000)
                    guard !Task.isCancelled, selectedStation?.id == station.id, scenePhase == .active else { continue }
                    await loadOutlets(for: station)
                }
            }
        }
    }

    private func outletCard(_ outlet: ChargingOutletStatus, station: ChargingStation, locked: Bool) -> some View {
        let color: Color
        switch outlet.availability {
        case .available: color = Color(hex: 0x059669)
        case .occupied: color = outlet.isCurrentUserCharging ? app.accentColor : Color(hex: 0xE8710A)
        case .unknown: color = .secondary
        }
        return GlassCard(padding: 14, cornerRadius: 20) {
            VStack(alignment: .leading, spacing: 8) {
                HStack {
                    Text(outlet.name).font(.subheadline.weight(.bold))
                    Text("#\(outlet.serialNo)").font(.caption2).foregroundStyle(.tertiary)
                    Spacer()
                    Pill(
                        text: outlet.isCurrentUserCharging ? "我正在充" : outlet.availability.label,
                        color: color
                    )
                }
                if !outlet.powerText.isEmpty || !outlet.billingFeeText.isEmpty {
                    Text([outlet.powerText, outlet.billingFeeText].filter { !$0.isEmpty }.joined(separator: " · "))
                        .font(.caption).foregroundStyle(.secondary)
                }
                if outlet.availability == .occupied {
                    HStack(spacing: 12) {
                        if let mins = outlet.usedMinutes { Text("已充 \(mins) 分钟") }
                        if let fee = outlet.usedFeeYuan { Text(String(format: "已消费 ¥%.2f", fee)) }
                        if !outlet.chargingBeginTime.isEmpty { Text("开始 \(outlet.chargingBeginTime)") }
                    }
                    .font(.caption2).foregroundStyle(.secondary)
                }
                if outlet.hardwareOnline == false {
                    Text("设备离线").font(.caption2).foregroundStyle(Color(hex: 0xDC2626))
                }

                if outlet.availability == .available && outlet.hardwareOnline == true && outlet.billingType != nil && outlet.stationBillingTypeId != nil {
                    Button {
                        if !session.isLoggedIn {
                            showLoginSheet = true
                        } else {
                            pendingStartOutlet = outlet
                        }
                    } label: {
                        HStack {
                            if actingOutletNo == outlet.outletNo { ProgressView().controlSize(.small) }
                            Text(session.isLoggedIn ? "启动充电" : "登录后启动充电")
                        }
                        .font(.caption.weight(.bold))
                        .foregroundStyle(.white)
                        .frame(maxWidth: .infinity)
                        .padding(.vertical, 9)
                        .background(RoundedRectangle(cornerRadius: 14, style: .continuous).fill(locked ? Color.secondary : Color(hex: 0x059669)))
                    }
                    .buttonStyle(.plain)
                    .disabled(locked)
                } else if outlet.availability == .occupied && outlet.isCurrentUserCharging && (outlet.recordId ?? 0) > 0 {
                    Button {
                        pendingStopOutlet = outlet
                    } label: {
                        HStack {
                            if actingOutletNo == outlet.outletNo { ProgressView().controlSize(.small) }
                            Text("结束充电")
                        }
                        .font(.caption.weight(.bold))
                        .foregroundStyle(.white)
                        .frame(maxWidth: .infinity)
                        .padding(.vertical, 9)
                        .background(RoundedRectangle(cornerRadius: 14, style: .continuous).fill(locked ? Color.secondary : Color(hex: 0xDC2626)))
                    }
                    .buttonStyle(.plain)
                    .disabled(locked)
                }
            }
        }
    }

    // MARK: - Actions

    private func openStation(_ st: ChargingStation) {
        if actingOutletNo != nil { return }
        outlets = []
        outletError = nil
        selectedStation = st
    }

    private func handleScannedCode(_ raw: String) {
        let trimmed = raw.trimmed
        if let matched = stations.first(where: {
            (!($0.code.isEmpty) && trimmed.contains($0.code)) || trimmed.contains(String($0.id))
        }) {
            openStation(matched)
        } else {
            // 提取可能的数字编号填入搜索框帮助用户快速定位
            let digits = trimmed.components(separatedBy: CharacterSet.decimalDigits.inverted).filter { $0.count >= 4 }.last ?? trimmed
            searchText = String(digits.prefix(20))
            app.toast("已将扫码编号填入搜索栏")
        }
    }

    private func locateUser() async {
        locating = true
        let res = await CampusLocationService.shared.requestSingleFix()
        locating = false
        switch res {
        case .located(let pt):
            queryLocation = pt
            usingUserLocation = true
            await refreshNearbyOnly()
        case .denied(let msg), .unavailable(let msg):
            app.toast(msg)
            queryLocation = ChinaCoordinates.chargingCampusWgs84
            usingUserLocation = false
            await refreshNearbyOnly()
        }
    }

    private func refreshAll(force: Bool) async {
        if !force && Date().timeIntervalSince1970 - lastRefreshAt < 30 { return }
        loading = true
        error = nil
        await refreshNearbyOnly()
        if session.isLoggedIn { await refreshAccountOnly() }
        if let st = selectedStation { await loadOutlets(for: st) }
        lastRefreshAt = Date().timeIntervalSince1970
        loading = false
    }

    private func refreshNearbyOnly() async {
        do {
            let res = try await ChargingClient.shared.nearby(locationWgs84: queryLocation)
            stations = res.stations
            error = nil
        } catch {
            self.error = AppError.userMessage(error)
        }
    }

    private func refreshAccountOnly() async {
        do {
            account = try await ChargingClient.shared.refreshAccount()
        } catch let e as ChargingError where e.authExpired {
            handleAuthExpired(e.message)
        } catch {
            // 保留旧余额
        }
    }

    private func loadOutlets(for station: ChargingStation) async {
        loadingOutlets = true
        outletError = nil
        let epochBefore = ChargingClient.shared.currentEpoch()
        do {
            let list = try await ChargingClient.shared.loadOutletStatuses(stationId: station.id)
            outlets = list
            outletsEpoch = epochBefore
            resolvePending(with: list, stationId: station.id)
        } catch let e as ChargingError where e.authExpired {
            handleAuthExpired(e.message)
        } catch {
            outletError = AppError.userMessage(error)
        }
        loadingOutlets = false
    }

    private func resolvePending(with list: [ChargingOutletStatus], stationId: Int64) {
        guard var p = pendingAction, p.stationId == stationId,
              let cur = list.first(where: { $0.outletNo == p.outletNo }),
              cur.hardwareOnline == true,
              cur.availability == .available || cur.availability == .occupied else { return }
        if !p.accepted {
            pendingAction = nil
            return
        }
        switch p.kind {
        case .start:
            if cur.availability == .occupied { pendingAction = nil; return }
        case .stop:
            if (cur.availability == .available && cur.recordId == nil)
                || (cur.availability == .occupied && cur.recordId != p.recordId) {
                pendingAction = nil; return
            }
        }
        p.unchangedChecks += 1
        pendingAction = p
    }

    private func executeStart(outlet: ChargingOutletStatus, station: ChargingStation) async {
        guard actingOutletNo == nil, pendingAction == nil else { return }
        let live = outlets.first(where: { $0.outletNo == outlet.outletNo }) ?? outlet
        let expectedEpoch = outletsEpoch
        actingOutletNo = live.outletNo
        defer { actingOutletNo = nil }
        do {
            let res = try await ChargingClient.shared.startCharging(
                outlet: live,
                locationWgs84: station.locationWgs84 ?? queryLocation,
                expectedEpoch: expectedEpoch
            )
            pendingAction = PendingAction(kind: .start, stationId: station.id, outletNo: live.outletNo, recordId: res.recordId, accepted: true, message: res.message)
            app.toast(res.message)
        } catch let e as ChargingError where e.authExpired {
            handleAuthExpired(e.message)
            return
        } catch {
            let msg = AppError.userMessage(error)
            pendingAction = PendingAction(kind: .start, stationId: station.id, outletNo: live.outletNo, recordId: nil, accepted: false, message: msg)
            outletError = msg
        }
        await loadOutlets(for: station)
        await refreshAccountOnly()
    }

    private func executeStop(outlet: ChargingOutletStatus, station: ChargingStation) async {
        guard actingOutletNo == nil, pendingAction == nil else { return }
        guard let live = outlets.first(where: { $0.outletNo == outlet.outletNo }),
              live.isCurrentUserCharging,
              let rid = live.recordId, rid > 0, rid == outlet.recordId else {
            outletError = "插座状态已变化，请刷新后再核对"
            return
        }
        let expectedEpoch = outletsEpoch
        actingOutletNo = live.outletNo
        defer { actingOutletNo = nil }
        do {
            let msg = try await ChargingClient.shared.stopCharging(recordId: rid, expectedEpoch: expectedEpoch)
            pendingAction = PendingAction(kind: .stop, stationId: station.id, outletNo: live.outletNo, recordId: rid, accepted: true, message: msg)
            app.toast(msg)
        } catch let e as ChargingError where e.authExpired {
            handleAuthExpired(e.message)
            return
        } catch {
            let msg = AppError.userMessage(error)
            pendingAction = PendingAction(kind: .stop, stationId: station.id, outletNo: live.outletNo, recordId: rid, accepted: false, message: msg)
            outletError = msg
        }
        await loadOutlets(for: station)
        await refreshAccountOnly()
    }

    private func handleAuthExpired(_ msg: String) {
        ChargingClient.shared.clearSession()
        session = ChargingClient.shared.currentSession()
        account = nil
        outlets = []
        pendingStartOutlet = nil
        pendingStopOutlet = nil
        pendingAction = nil
        outletsEpoch = ChargingClient.shared.currentEpoch()
        app.toast(msg)
        showLoginSheet = true
    }

    private func openMaps(pt: GeoPoint, name: String) {
        let q = name.addingPercentEncoding(withAllowedCharacters: .urlQueryAllowed) ?? name
        if let u = URL(string: "http://maps.apple.com/?ll=\(pt.latitude),\(pt.longitude)&q=\(q)") {
            UIApplication.shared.open(u)
        }
    }
}

// MARK: - 闪开短信+手动滑块验证登录弹层

private struct ChargingLoginSheet: View {
    @EnvironmentObject private var app: AppModel
    @Environment(\.dismiss) private var dismiss
    let onSuccess: () -> Void

    @State private var mobile = ""
    @State private var smsCode = ""
    @State private var smsRequestedMobile = ""
    @State private var cooldown = 0
    @State private var cooldownTask: Task<Void, Never>?

    @State private var captcha: ChargingCaptcha?
    @State private var loadingCaptcha = false
    @State private var verifyingSlider = false
    @State private var sliderToken: String?
    @State private var sliderVerified = false
    @State private var sliderError: String?

    @State private var sliderOffset: CGFloat = 0
    @State private var dragStartPos: CGPoint?
    @State private var trackPoints: [ChargingSliderPoint] = []
    @State private var renderedWidth: CGFloat = 0
    @State private var renderedHeight: CGFloat = 0

    @State private var sendingSms = false
    @State private var loggingIn = false
    @State private var error: String?
    @State private var info: String?

    private var canLogin: Bool {
        mobile.trimmed.count == 11 && mobile.trimmed == smsRequestedMobile && !smsCode.trimmed.isEmpty && !loggingIn
    }

    var body: some View {
        NavigationStack {
            ZStack {
                AppBackdrop().ignoresSafeArea()
                ScrollView {
                    VStack(alignment: .leading, spacing: 14) {
                        GlassCard(padding: 16, cornerRadius: 22) {
                            VStack(alignment: .leading, spacing: 12) {
                                Text("手机号登录").font(.headline)
                                TextField("11 位手机号", text: $mobile)
                                    .keyboardType(.phonePad)
                                    .padding(12)
                                    .background(RoundedRectangle(cornerRadius: 12, style: .continuous).fill(Color.primary.opacity(0.06)))

                                if let cap = captcha {
                                    sliderCard(cap)
                                } else if sliderVerified {
                                    HStack(spacing: 6) {
                                        Image(systemName: "checkmark.seal.fill").foregroundStyle(Color(hex: 0x059669))
                                        Text(cooldown > 0 ? "验证通过，\(cooldown)s 后可重新发送" : "验证已通过")
                                            .font(.caption.weight(.semibold))
                                            .foregroundStyle(Color(hex: 0x059669))
                                    }
                                }

                                if let se = sliderError {
                                    Text(se).font(.caption).foregroundStyle(Color(hex: 0xDC2626))
                                }

                                HStack(spacing: 10) {
                                    TextField("6 位短信验证码", text: $smsCode)
                                        .keyboardType(.numberPad)
                                        .onChange(of: smsCode) { _, v in
                                            if v.count > 6 { smsCode = String(v.prefix(6)) }
                                        }
                                        .padding(12)
                                        .background(RoundedRectangle(cornerRadius: 12, style: .continuous).fill(Color.primary.opacity(0.06)))

                                    Button {
                                        Task { await handleSmsButton() }
                                    } label: {
                                        Text(cooldown > 0 ? "\(cooldown)s" : (sliderToken != nil ? "发送验证码" : "获取滑块"))
                                            .font(.caption.weight(.bold))
                                            .foregroundStyle(.white)
                                            .padding(.horizontal, 14).padding(.vertical, 12)
                                            .background(RoundedRectangle(cornerRadius: 12, style: .continuous).fill(cooldown > 0 || sendingSms || loadingCaptcha ? Color.secondary : app.accentColor))
                                    }
                                    .buttonStyle(.plain)
                                    .disabled(cooldown > 0 || sendingSms || loadingCaptcha)
                                }

                                if let msg = info {
                                    Text(msg).font(.caption).foregroundStyle(Color(hex: 0x059669))
                                }
                                if let err = error {
                                    Text(err).font(.caption).foregroundStyle(Color(hex: 0xDC2626))
                                }

                                Button(loggingIn ? "登录中…" : "确认登录") {
                                    Task { await doLogin() }
                                }
                                .buttonStyle(PrimaryButtonStyle(color: canLogin ? app.accentColor : .secondary))
                                .disabled(!canLogin)
                            }
                        }
                    }
                    .padding(16)
                }
            }
            .navigationTitle("登录闪开充电")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .topBarLeading) { Button("取消") { dismiss() } }
            }
            .onDisappear { cooldownTask?.cancel() }
        }
    }

    private func sliderCard(_ cap: ChargingCaptcha) -> some View {
        let ratio = CGFloat(cap.backgroundWidth) / CGFloat(max(cap.backgroundHeight, 1))
        let maxOffset = CGFloat(max(0, cap.backgroundWidth - cap.templateWidth))
        return VStack(alignment: .leading, spacing: 8) {
            HStack {
                Text("请向右拖动滑块完成拼图验证").font(.caption.weight(.semibold))
                Spacer()
                Button("换一张") { Task { await fetchCaptcha() } }
                    .font(.caption2.weight(.bold)).foregroundStyle(app.accentColor)
                    .buttonStyle(.plain)
            }
            GeometryReader { geo in
                let w = geo.size.width
                let h = w / max(ratio, 0.5)
                let scale = w / CGFloat(max(cap.backgroundWidth, 1))
                ZStack(alignment: .topLeading) {
                    if let bgData = Data(base64Encoded: cap.backgroundImageBase64),
                       let bgImg = UIImage(data: bgData) {
                        Image(uiImage: bgImg)
                            .resizable()
                            .frame(width: w, height: h)
                    }
                    if let tplData = Data(base64Encoded: cap.templateImageBase64),
                       let tplImg = UIImage(data: tplData) {
                        Image(uiImage: tplImg)
                            .resizable()
                            .frame(width: CGFloat(cap.templateWidth) * scale, height: CGFloat(cap.templateHeight) * scale)
                            .offset(x: sliderOffset * scale, y: 0)
                    }
                    if verifyingSlider {
                        Color.black.opacity(0.25)
                        ProgressView().tint(.white).frame(maxWidth: .infinity, maxHeight: .infinity)
                    }
                }
                .clipShape(RoundedRectangle(cornerRadius: 12, style: .continuous))
                .onAppear { renderedWidth = w; renderedHeight = h }
                .onChange(of: w) { _, nw in renderedWidth = nw; renderedHeight = nw / max(ratio, 0.5) }
            }
            .aspectRatio(ratio, contentMode: .fit)

            // 滑块轨道
            GeometryReader { geo in
                let thumbW: CGFloat = 46
                let trackW = max(1, geo.size.width - thumbW)
                let progress = maxOffset > 0 ? (sliderOffset / maxOffset) : 0
                ZStack(alignment: .leading) {
                    Capsule().fill(Color.primary.opacity(0.08))
                    Capsule().fill(app.accentColor.opacity(0.25))
                        .frame(width: thumbW + trackW * progress)
                    Text("按住向右滑动")
                        .font(.caption2).foregroundStyle(.secondary)
                        .frame(maxWidth: .infinity)
                    Circle()
                        .fill(app.accentColor)
                        .frame(width: thumbW, height: 38)
                        .overlay(Image(systemName: "arrow.right").font(.caption.weight(.bold)).foregroundStyle(.white))
                        .offset(x: trackW * progress)
                        .gesture(
                            DragGesture(minimumDistance: 0)
                                .onChanged { val in
                                    guard !verifyingSlider else { return }
                                    let now = Int64(Date().timeIntervalSince1970 * 1000)
                                    if dragStartPos == nil {
                                        dragStartPos = val.startLocation
                                        trackPoints = [ChargingSliderPoint(x: 0, y: 0, type: "down", timestampMillis: now)]
                                    }
                                    let relX = val.location.x - (dragStartPos?.x ?? val.startLocation.x)
                                    let relY = val.location.y - (dragStartPos?.y ?? val.startLocation.y)
                                    let clamped = min(max(0, relX), trackW)
                                    sliderOffset = trackW > 0 ? (clamped / trackW) * maxOffset : 0
                                    let lastTs = trackPoints.last?.timestampMillis ?? now
                                    let scaleX = renderedWidth > 0 ? (renderedWidth / CGFloat(max(cap.backgroundWidth, 1))) : 1
                                    let mappedX = Int((sliderOffset * scaleX).rounded())
                                    trackPoints.append(ChargingSliderPoint(x: mappedX, y: Int(relY.rounded()), type: "move", timestampMillis: max(now, lastTs)))
                                }
                                .onEnded { _ in
                                    guard !verifyingSlider else { return }
                                    defer { dragStartPos = nil }
                                    if sliderOffset >= 4, let last = trackPoints.last {
                                        let now = max(Int64(Date().timeIntervalSince1970 * 1000), last.timestampMillis)
                                        trackPoints.append(ChargingSliderPoint(x: last.x, y: last.y, type: "up", timestampMillis: now))
                                        Task { await submitSlider(cap) }
                                    } else {
                                        sliderOffset = 0
                                        trackPoints = []
                                    }
                                }
                        )
                }
            }
            .frame(height: 40)
        }
    }

    private func handleSmsButton() async {
        error = nil
        info = nil
        sliderError = nil
        if let tk = sliderToken, !tk.isEmpty {
            await sendSms(token: tk)
        } else {
            await fetchCaptcha()
        }
    }

    private func fetchCaptcha() async {
        loadingCaptcha = true
        sliderOffset = 0
        trackPoints = []
        sliderToken = nil
        do {
            captcha = try await ChargingClient.shared.loadCaptcha()
        } catch {
            sliderError = AppError.userMessage(error)
        }
        loadingCaptcha = false
    }

    private func submitSlider(_ cap: ChargingCaptcha) async {
        verifyingSlider = true
        sliderError = nil
        let scale = renderedWidth > 0 ? (renderedWidth / CGFloat(max(cap.backgroundWidth, 1))) : 1
        do {
            let tk = try await ChargingClient.shared.verifySlider(
                captcha: cap,
                points: trackPoints,
                renderedBgWidth: Int(renderedWidth.rounded()),
                renderedBgHeight: Int(renderedHeight.rounded()),
                renderedTplWidth: Int((CGFloat(cap.templateWidth) * scale).rounded()),
                renderedTplHeight: Int((CGFloat(cap.templateHeight) * scale).rounded())
            )
            sliderToken = tk
            sliderVerified = true
            captcha = nil
            await sendSms(token: tk)
        } catch {
            sliderError = AppError.userMessage(error)
            await fetchCaptcha()
        }
        verifyingSlider = false
    }

    private func sendSms(token: String) async {
        sendingSms = true
        error = nil
        do {
            let msg = try await ChargingClient.shared.sendSmsCode(mobile: mobile, sliderToken: token)
            info = msg
            smsRequestedMobile = mobile.trimmed
            sliderToken = nil
            captcha = nil
            startCooldown()
        } catch {
            self.error = AppError.userMessage(error)
        }
        sendingSms = false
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

    private func doLogin() async {
        loggingIn = true
        error = nil
        do {
            _ = try await ChargingClient.shared.loginWithSms(mobile: mobile, code: smsCode)
            onSuccess()
        } catch {
            self.error = AppError.userMessage(error)
        }
        loggingIn = false
    }
}
