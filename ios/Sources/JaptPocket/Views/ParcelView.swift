import SwiftUI
import UIKit

/// 取快递主界面（拼多多 / 淘宝菜鸟 / 京东 / 顺丰 4 平台统一面板、身份码、取件码条形码与物流轨迹）。
struct ParcelView: View {
    @EnvironmentObject private var app: AppModel
    @Environment(\.scenePhase) private var scenePhase

    @State private var credentials: [ParcelPlatform: ParcelCredential] = ParcelCredentialStore.shared.allCredentials()
    @State private var itemsByPlatform: [ParcelPlatform: [ParcelItem]] = [:]
    @State private var platformErrors: [ParcelPlatform: (kind: ParcelErrorKind, message: String)] = [:]
    @State private var needReloginPlatforms: Set<ParcelPlatform> = []

    @State private var filter: ParcelFilter = .waitPickup
    @State private var loading = false
    @State private var lastUpdatedAt: Double = 0
    @State private var rateLimitCooldownUntil: Double = 0

    @State private var showPlatformPicker = false
    @State private var loginPlatform: ParcelPlatform?
    @State private var logoutPlatform: ParcelPlatform?

    @State private var activeIdentityPlatform: ParcelPlatform?
    @State private var activePickupItem: ParcelItem?
    @State private var activeDetailItem: ParcelItem?

    private let cacheFile = "parcel_items_v1.json"

    private var allItems: [ParcelItem] {
        let merged = itemsByPlatform.values.flatMap { $0 }
        return ParcelMergePolicy.dedupeAndSort(merged)
    }

    private var filteredItems: [ParcelItem] {
        allItems.filter { filter.matches($0.status) }
    }

    private var hasListCapableAccount: Bool {
        credentials.keys.contains { $0.supportsExpressList }
    }

    var body: some View {
        ZStack {
            AppBackdrop().ignoresSafeArea()
            ScrollView {
                VStack(alignment: .leading, spacing: 14) {
                    heroSummaryCard
                    accountCardsRow
                    errorBanners
                    if credentials[.jd] != nil { jdNoticeCard }
                    filterBar
                    parcelListSection
                }
                .padding(.horizontal, 16)
                .padding(.top, 8)
                .padding(.bottom, 32)
            }
            .refreshable {
                await refreshAll(force: true)
            }
        }
        .navigationTitle("取快递")
        .navigationBarTitleDisplayMode(.inline)
        .toolbar(.visible, for: .navigationBar)
        .toolbar {
            ToolbarItemGroup(placement: .topBarTrailing) {
                Button { showPlatformPicker = true } label: { Image(systemName: "plus") }
                Button { Task { await refreshAll(force: true) } } label: {
                    if loading { ProgressView().controlSize(.small) }
                    else { Image(systemName: "arrow.clockwise") }
                }
                .disabled(loading || !hasListCapableAccount)
            }
        }
        .confirmationDialog("添加快递平台账号", isPresented: $showPlatformPicker, titleVisibility: .visible) {
            ForEach(ParcelPlatform.allCases) { p in
                Button(credentials[p] != nil ? "\(p.displayName)（重新登录）" : p.displayName) {
                    loginPlatform = p
                }
            }
            Button("取消", role: .cancel) {}
        }
        .sheet(item: $loginPlatform) { p in
            ParcelLoginSheet(platform: p) { cred in
                loginPlatform = nil
                adoptCredential(cred)
            }
            .environmentObject(app)
        }
        .sheet(item: $activeIdentityPlatform) { p in
            if let cred = credentials[p] {
                ParcelIdentitySheet(platform: p, credential: cred) {
                    activeIdentityPlatform = nil
                    loginPlatform = p
                }
                .environmentObject(app)
            }
        }
        .sheet(item: $activePickupItem) { item in
            ParcelPickupSheet(item: item, credential: credentials[item.platform])
                .environmentObject(app)
        }
        .sheet(item: $activeDetailItem) { item in
            ParcelDetailSheet(item: item, credential: credentials[item.platform])
                .environmentObject(app)
        }
        .alert("退出\(logoutPlatform?.displayName ?? "")账号？", isPresented: Binding(
            get: { logoutPlatform != nil },
            set: { if !$0 { logoutPlatform = nil } }
        )) {
            Button("退出", role: .destructive) {
                if let p = logoutPlatform { logout(p) }
                logoutPlatform = nil
            }
            Button("取消", role: .cancel) { logoutPlatform = nil }
        } message: {
            Text("清除本机该平台登录与缓存。")
        }
        .task {
            credentials = ParcelCredentialStore.shared.allCredentials()
            loadCachedItems()
            if hasListCapableAccount {
                await refreshIfStale()
            }
        }
        .onChange(of: scenePhase) { _, phase in
            if phase == .active && hasListCapableAccount {
                Task { await refreshIfStale() }
            }
        }
    }

    // MARK: - Hero Summary

    private var heroSummaryCard: some View {
        let waitCnt = allItems.filter { ParcelFilter.waitPickup.matches($0.status) }.count
        let transitCnt = allItems.filter { ParcelFilter.inTransit.matches($0.status) }.count
        let pickedCnt = allItems.filter { ParcelFilter.picked.matches($0.status) }.count
        return GlassCard(padding: 16, cornerRadius: 24) {
            VStack(alignment: .leading, spacing: 12) {
                HStack {
                    IconBadge(icon: "shippingbox.fill", color: app.accentColor, size: 42)
                    VStack(alignment: .leading, spacing: 2) {
                        Text("我的快递").font(.headline)
                        if lastUpdatedAt > 0 {
                            Text("更新于 \(ParcelDateUtil.relativeTimeText(epochMs: Int64(lastUpdatedAt * 1000)))")
                                .font(.caption).foregroundStyle(.secondary)
                        }
                    }
                    Spacer()
                    if Date().timeIntervalSince1970 < rateLimitCooldownUntil {
                        Pill(text: "限频冷却中", color: Color(hex: 0xE8710A))
                    }
                }

                HStack(spacing: 0) {
                    OverviewMetric(label: "待取件", value: "\(waitCnt)", tint: Color(hex: 0xEA580C))
                    Divider().frame(height: 30)
                    OverviewMetric(label: "运输中", value: "\(transitCnt)", tint: app.accentColor)
                    Divider().frame(height: 30)
                    OverviewMetric(label: "已签收", value: "\(pickedCnt)", tint: Color(hex: 0x059669))
                    Divider().frame(height: 30)
                    OverviewMetric(label: "全部", value: "\(allItems.count)", tint: .primary)
                }
            }
        }
    }

    // MARK: - 4 Platform Account Cards

    private var accountCardsRow: some View {
        ScrollView(.horizontal, showsIndicators: false) {
            HStack(spacing: 10) {
                ForEach(ParcelPlatform.allCases) { p in
                    accountCard(for: p)
                }
            }
        }
    }

    private func accountCard(for p: ParcelPlatform) -> some View {
        let cred = credentials[p]
        let needRelogin = needReloginPlatforms.contains(p)
        let brand = Color(hex: p.brandHex)
        let sfHasOffline = p == .sf && (cred?.extra["staticSeg"]?.count == 10)
        return GlassCard(padding: 12, cornerRadius: 20) {
            VStack(alignment: .leading, spacing: 8) {
                HStack(spacing: 6) {
                    Circle().fill(brand).frame(width: 9, height: 9)
                    Text(p.displayName).font(.subheadline.weight(.bold))
                    Spacer(minLength: 4)
                    if cred == nil {
                        Text("未登录").font(.caption2).foregroundStyle(.tertiary)
                    } else if needRelogin {
                        Text("需重登").font(.caption2.weight(.bold)).foregroundStyle(Color(hex: 0xDC2626))
                    } else {
                        Text("在线").font(.caption2.weight(.bold)).foregroundStyle(Color(hex: 0x059669))
                    }
                }

                HStack(spacing: 6) {
                    if cred == nil {
                        Button("登录") { loginPlatform = p }
                            .font(.caption.weight(.bold))
                            .foregroundStyle(.white)
                            .padding(.horizontal, 14).padding(.vertical, 6)
                            .background(Capsule().fill(brand))
                            .buttonStyle(.plain)
                    } else {
                        if !needRelogin || sfHasOffline {
                            Button("身份码") { activeIdentityPlatform = p }
                                .font(.caption2.weight(.bold))
                                .foregroundStyle(.white)
                                .padding(.horizontal, 10).padding(.vertical, 6)
                                .background(Capsule().fill(brand))
                                .buttonStyle(.plain)
                        }
                        if needRelogin {
                            Button("重登") { loginPlatform = p }
                                .font(.caption2.weight(.bold))
                                .foregroundStyle(.white)
                                .padding(.horizontal, 10).padding(.vertical, 6)
                                .background(Capsule().fill(Color(hex: 0xE8710A)))
                                .buttonStyle(.plain)
                        }
                        Button("退出") { logoutPlatform = p }
                            .font(.caption2.weight(.semibold))
                            .foregroundStyle(.secondary)
                            .padding(.horizontal, 8).padding(.vertical, 6)
                            .background(Capsule().fill(Color.primary.opacity(0.07)))
                            .buttonStyle(.plain)
                    }
                }
            }
            .frame(minWidth: 138, alignment: .leading)
        }
    }

    // MARK: - Error Banners & JD Notice

    @ViewBuilder private var errorBanners: some View {
        ForEach(ParcelPlatform.allCases) { p in
            if let err = platformErrors[p] {
                GlassCard(padding: 12, cornerRadius: 16) {
                    HStack(spacing: 8) {
                        Image(systemName: "exclamationmark.triangle.fill").foregroundStyle(Color(hex: 0xE8710A))
                        VStack(alignment: .leading, spacing: 2) {
                            Text("\(p.displayName)异常").font(.caption.weight(.bold))
                            Text(err.message).font(.caption2).foregroundStyle(.secondary)
                        }
                        Spacer()
                        if err.kind == .needRelogin {
                            Button("重登") { loginPlatform = p }
                                .font(.caption.weight(.bold)).foregroundStyle(app.accentColor)
                                .buttonStyle(.plain)
                        } else {
                            Button("重试") { Task { await refreshPlatform(p) } }
                                .font(.caption.weight(.bold)).foregroundStyle(app.accentColor)
                                .buttonStyle(.plain)
                        }
                    }
                }
            }
        }
    }

    private var jdNoticeCard: some View {
        GlassCard(padding: 12, cornerRadius: 16) {
            HStack(spacing: 8) {
                Image(systemName: "info.circle.fill").foregroundStyle(Color(hex: 0xC81623))
                Text("京东仅支持取件身份码")
                    .font(.caption).foregroundStyle(.secondary)
                Spacer()
            }
        }
    }

    // MARK: - Filter Bar & Parcel List

    private var filterBar: some View {
        ScrollView(.horizontal, showsIndicators: false) {
            HStack(spacing: 8) {
                ForEach(ParcelFilter.allCases) { f in
                    let count = allItems.filter { f.matches($0.status) }.count
                    let active = (filter == f)
                    Button { filter = f } label: {
                        Text("\(f.rawValue) \(count)")
                            .font(.caption.weight(.bold))
                            .foregroundStyle(active ? .white : .primary)
                            .padding(.horizontal, 13).padding(.vertical, 7)
                            .background(Capsule().fill(active ? app.accentColor : Color.primary.opacity(0.07)))
                    }
                    .buttonStyle(.plain)
                }
            }
        }
    }

    private var parcelListSection: some View {
        VStack(alignment: .leading, spacing: 10) {
            if credentials.isEmpty {
                GlassCard(padding: 24, cornerRadius: 24) {
                    VStack(spacing: 10) {
                        IconBadge(icon: "shippingbox", color: app.accentColor, size: 52)
                        Text("未登录快递账号").font(.headline)
                    }
                    .frame(maxWidth: .infinity)
                }
            } else if loading && allItems.isEmpty {
                GlassCard(padding: 24) {
                    HStack(spacing: 10) {
                        ProgressView()
                        Text("正在同步各平台快递包裹…").font(.caption).foregroundStyle(.secondary)
                    }
                    .frame(maxWidth: .infinity)
                }
            } else if filteredItems.isEmpty {
                GlassCard(padding: 22) {
                    Text("当前「\(filter.rawValue)」分类下暂无包裹")
                        .font(.caption).foregroundStyle(.secondary)
                        .frame(maxWidth: .infinity)
                }
            } else {
                ForEach(filteredItems) { item in
                    parcelCard(item)
                }
            }
        }
    }

    private func parcelCard(_ item: ParcelItem) -> some View {
        let brand = Color(hex: item.platform.brandHex)
        let pc = ParcelPickupPolicy.usableCode(item.pickupCode)
        return GlassCard(padding: 14, cornerRadius: 22) {
            VStack(alignment: .leading, spacing: 8) {
                HStack(spacing: 8) {
                    Text(item.platform.displayName)
                        .font(.caption2.weight(.bold))
                        .foregroundStyle(.white)
                        .padding(.horizontal, 8).padding(.vertical, 3)
                        .background(Capsule().fill(brand))
                    Text(item.station.isEmpty ? "\(item.platform.displayName)驿站" : item.station)
                        .font(.subheadline.weight(.bold))
                        .lineLimit(1)
                    Spacer(minLength: 4)
                    Pill(
                        text: item.status.label,
                        color: item.status == .waitPickup ? Color(hex: 0xEA580C) : (item.status == .picked ? Color(hex: 0x059669) : app.accentColor)
                    )
                }

                if let code = pc {
                    HStack(spacing: 8) {
                        Button {
                            activePickupItem = item
                        } label: {
                            HStack(spacing: 6) {
                                Image(systemName: "barcode")
                                Text(code).font(.system(size: 16, weight: .heavy, design: .monospaced))
                            }
                            .foregroundStyle(app.accentColor)
                            .padding(.horizontal, 12).padding(.vertical, 6)
                            .background(RoundedRectangle(cornerRadius: 12, style: .continuous).fill(app.accentColor.opacity(0.12)))
                        }
                        .buttonStyle(.plain)

                        Button {
                            UIPasteboard.general.string = code
                            app.toast("已复制取件码 \(code)")
                        } label: {
                            Image(systemName: "doc.on.doc")
                                .font(.caption.weight(.semibold))
                                .foregroundStyle(.secondary)
                                .padding(7)
                                .background(Circle().fill(Color.primary.opacity(0.06)))
                        }
                        .buttonStyle(.plain)
                        Spacer()
                    }
                } else if item.status == .waitPickup && item.platform.supportsPickupCode {
                    Button {
                        activePickupItem = item
                    } label: {
                        Label("查看 / 刷新取件码", systemImage: "barcode.viewfinder")
                            .font(.caption.weight(.bold))
                            .foregroundStyle(app.accentColor)
                    }
                    .buttonStyle(.plain)
                }

                if !item.summary.isEmpty {
                    Text(item.summary).font(.caption).foregroundStyle(.secondary).lineLimit(2)
                }

                HStack(spacing: 10) {
                    Text("尾号 \(item.trackingTail)")
                    if let ts = item.arrivedAtMs {
                        Text("到达 \(ParcelDateUtil.relativeTimeText(epochMs: ts))")
                    }
                    Spacer()
                    Button("轨迹详情") { activeDetailItem = item }
                        .font(.caption.weight(.bold))
                        .foregroundStyle(app.accentColor)
                        .buttonStyle(.plain)
                }
                .font(.caption2)
                .foregroundStyle(.tertiary)
            }
        }
        .contentShape(Rectangle())
        .onTapGesture { activeDetailItem = item }
    }

    // MARK: - State & Sync

    private func adoptCredential(_ cred: ParcelCredential) {
        let old = credentials[cred.platform]
        let same = old.map { ParcelAccountPolicy.sameAccount($0, cred) } ?? false
        ParcelCredentialStore.shared.save(cred)
        credentials = ParcelCredentialStore.shared.allCredentials()
        needReloginPlatforms.remove(cred.platform)
        platformErrors.removeValue(forKey: cred.platform)
        if !same {
            itemsByPlatform.removeValue(forKey: cred.platform)
            saveCachedItems()
        }
        app.toast("\(cred.platform.displayName)登录成功")
        if cred.platform.supportsExpressList {
            Task { await refreshPlatform(cred.platform) }
        }
    }

    private func logout(_ p: ParcelPlatform) {
        ParcelCredentialStore.shared.remove(for: p)
        credentials = ParcelCredentialStore.shared.allCredentials()
        itemsByPlatform.removeValue(forKey: p)
        platformErrors.removeValue(forKey: p)
        needReloginPlatforms.remove(p)
        saveCachedItems()
        app.toast("已退出\(p.displayName)")
    }

    private func refreshIfStale() async {
        let now = Date().timeIntervalSince1970
        if now < rateLimitCooldownUntil { return }
        if now - lastUpdatedAt < 30 && !allItems.isEmpty { return }
        await refreshAll(force: false)
    }

    private func refreshAll(force: Bool) async {
        guard !loading else { return }
        if force { rateLimitCooldownUntil = 0 }
        let targets = ParcelPlatform.allCases.filter { $0.supportsExpressList && credentials[$0] != nil }
        guard !targets.isEmpty else { return }
        loading = true
        defer { loading = false }

        for p in targets {
            await refreshPlatform(p)
        }
        lastUpdatedAt = Date().timeIntervalSince1970
    }

    private func controlPlaneModuleId(for p: ParcelPlatform) -> String {
        switch p {
        case .pdd: return ControlPlaneModuleIds.parcelPdd
        case .taobao: return ControlPlaneModuleIds.parcelTaobao
        case .jd: return ControlPlaneModuleIds.parcelJd
        case .sf: return ControlPlaneModuleIds.parcelSf
        }
    }

    private func refreshPlatform(_ p: ParcelPlatform) async {
        let policy = ControlPlaneRuntime.shared.policy(for: controlPlaneModuleId(for: p))
        if policy.isRouteBlocked {
            platformErrors[p] = (.unsupported, policy.blockedDisplayMessage)
            return
        }
        guard let cred = ParcelCredentialStore.shared.credential(for: p) else { return }
        do {
            let batch: ParcelListBatch
            switch p {
            case .pdd:
                batch = try await PddParcelClient.shared.fetchExpressListBatch(cred: cred)
            case .taobao:
                batch = try await TaobaoParcelClient.shared.fetchExpressListBatch(cred: cred)
            case .sf:
                batch = try await SfParcelClient.shared.fetchExpressListBatch(cred: cred)
            case .jd:
                return
            }
            itemsByPlatform[p] = batch.items
            platformErrors.removeValue(forKey: p)
            needReloginPlatforms.remove(p)
            // 同步静默更新后的凭据（例如顺丰滑动 Cookie）
            credentials = ParcelCredentialStore.shared.allCredentials()
            saveCachedItems()
        } catch {
            let kind = ParcelErrorPolicy.classify(error)
            platformErrors[p] = (kind, error.localizedDescription)
            if kind == .needRelogin {
                needReloginPlatforms.insert(p)
            } else if kind == .rateLimited {
                rateLimitCooldownUntil = Date().timeIntervalSince1970 + 60
            }
        }
    }

    private func loadCachedItems() {
        guard let saved = DiskStore.load([ParcelItem].self, name: cacheFile) else { return }
        var grouped: [ParcelPlatform: [ParcelItem]] = [:]
        for it in saved where credentials[it.platform] != nil {
            grouped[it.platform, default: []].append(it)
        }
        itemsByPlatform = grouped
    }

    private func saveCachedItems() {
        DiskStore.save(allItems, name: cacheFile)
    }
}

// MARK: - 身份码弹层（CODE_128 + 1 秒精准倒计时 + 自动提亮）

private struct ParcelIdentitySheet: View {
    @EnvironmentObject private var app: AppModel
    @Environment(\.dismiss) private var dismiss
    let platform: ParcelPlatform
    let credential: ParcelCredential
    let onNeedRelogin: () -> Void

    @State private var code: ParcelIdentityCode?
    @State private var loading = true
    @State private var error: String?
    @State private var needRelogin = false
    @State private var remainSec: Int? = nil
    @State private var savedBrightness: CGFloat?
    @State private var timerTask: Task<Void, Never>?

    var body: some View {
        NavigationStack {
            ZStack {
                AppBackdrop().ignoresSafeArea()
                VStack(spacing: 18) {
                    GlassCard(padding: 20, cornerRadius: 26) {
                        VStack(spacing: 14) {
                            HStack {
                                Pill(text: "\(platform.displayName)取件身份码", icon: "barcode", color: Color(hex: platform.brandHex))
                                Spacer()
                                if let sec = remainSec {
                                    Text(String(format: "有效剩余 %02d:%02d", sec / 60, sec % 60))
                                        .font(.caption.weight(.bold).monospacedDigit())
                                        .foregroundStyle(sec <= 20 ? Color(hex: 0xDC2626) : app.accentColor)
                                }
                            }

                            if loading {
                                ProgressView().controlSize(.large).frame(height: 110)
                            } else if let c = code {
                                ParcelCode128View(content: c.content, height: 100)
                                Text(c.content)
                                    .font(.system(size: 16, weight: .bold, design: .monospaced))
                                    .textSelection(.enabled)
                                if c.isOfflinePseudoDynamic {
                                    Text("离线动态码")
                                        .font(.caption2).foregroundStyle(Color(hex: 0x059669))
                                }
                                HStack(spacing: 10) {
                                    Button("复制码值") {
                                        UIPasteboard.general.string = c.content
                                        app.toast("已复制身份码")
                                    }
                                    .font(.caption.weight(.bold))
                                    .foregroundStyle(app.accentColor)
                                    .padding(.horizontal, 16).padding(.vertical, 8)
                                    .background(Capsule().fill(app.accentColor.opacity(0.12)))
                                    .buttonStyle(.plain)

                                    Button("刷新") { Task { await fetchCode() } }
                                        .font(.caption.weight(.bold))
                                        .foregroundStyle(.secondary)
                                        .padding(.horizontal, 16).padding(.vertical, 8)
                                        .background(Capsule().fill(Color.primary.opacity(0.07)))
                                        .buttonStyle(.plain)
                                }
                            } else {
                                Text(error ?? "身份码已过期，请重新获取")
                                    .font(.subheadline)
                                    .foregroundStyle(Color(hex: 0xDC2626))
                                    .multilineTextAlignment(.center)
                                    .padding(.vertical, 16)
                                if needRelogin {
                                    Button("重新登录\(platform.displayName)") { onNeedRelogin() }
                                        .buttonStyle(PrimaryButtonStyle(color: Color(hex: platform.brandHex)))
                                } else {
                                    Button("重新获取") { Task { await fetchCode() } }
                                        .buttonStyle(PrimaryButtonStyle(color: app.accentColor))
                                }
                            }
                        }
                    }
                    Spacer()
                }
                .padding(18)
            }
            .navigationTitle("取件身份码")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .topBarLeading) { Button("关闭") { dismiss() } }
            }
            .onAppear {
                if savedBrightness == nil { savedBrightness = UIScreen.main.brightness }
                UIScreen.main.brightness = max(UIScreen.main.brightness, 0.85)
            }
            .onDisappear {
                timerTask?.cancel()
                if let b = savedBrightness { UIScreen.main.brightness = b; savedBrightness = nil }
            }
            .task { await fetchCode() }
        }
    }

    private func fetchCode() async {
        timerTask?.cancel()
        loading = true; error = nil; needRelogin = false; remainSec = nil
        do {
            let res: ParcelIdentityCode
            switch platform {
            case .pdd: res = try await PddParcelClient.shared.fetchIdentityCode(cred: credential)
            case .taobao: res = try await TaobaoParcelClient.shared.fetchIdentityCode(cred: credential)
            case .jd: res = try await JdParcelClient.shared.fetchIdentityCode(cred: credential)
            case .sf: res = try await SfParcelClient.shared.fetchIdentityCode(cred: credential)
            }
            code = res
            loading = false
            startCountdown(expireAtMs: res.expireAtMs)
        } catch {
            loading = false
            code = nil
            self.error = error.localizedDescription
            needRelogin = (ParcelErrorPolicy.classify(error) == .needRelogin)
        }
    }

    private func startCountdown(expireAtMs: Int64?) {
        guard let exp = expireAtMs else { return }
        timerTask = Task {
            while !Task.isCancelled {
                let nowMs = Int64(Date().timeIntervalSince1970 * 1000)
                let remMs = exp - nowMs
                if remMs <= 0 {
                    code = nil
                    remainSec = nil
                    error = "身份码已过期，请重新获取"
                    return
                }
                remainSec = Int((remMs + 999) / 1000)
                let nextTickMs = max(100, (remMs % 1000) == 0 ? 1000 : (remMs % 1000))
                try? await Task.sleep(nanoseconds: UInt64(nextTickMs) * 1_000_000)
            }
        }
    }
}

// MARK: - 取件码弹层（CODE_128 + 大号等宽字体 + 复制）

private struct ParcelPickupSheet: View {
    @EnvironmentObject private var app: AppModel
    @Environment(\.dismiss) private var dismiss
    let item: ParcelItem
    let credential: ParcelCredential?

    @State private var code: String?
    @State private var notice: String?
    @State private var refreshing = false

    var body: some View {
        NavigationStack {
            ZStack {
                AppBackdrop().ignoresSafeArea()
                VStack(spacing: 18) {
                    GlassCard(padding: 20, cornerRadius: 26) {
                        VStack(spacing: 14) {
                            Text(item.station.isEmpty ? "\(item.platform.displayName)驿站" : item.station)
                                .font(.headline)
                            if let c = code {
                                ParcelCode128View(content: c, height: 92)
                                Text(c)
                                    .font(.system(size: 30, weight: .heavy, design: .monospaced))
                                    .foregroundStyle(app.accentColor)
                                Button("复制取件码") {
                                    UIPasteboard.general.string = c
                                    app.toast("已复制取件码 \(c)")
                                }
                                .buttonStyle(PrimaryButtonStyle(color: app.accentColor))
                            } else if refreshing {
                                ProgressView().padding(.vertical, 24)
                            } else {
                                Text(notice ?? "暂未获取到有效取件码")
                                    .font(.subheadline).foregroundStyle(.secondary)
                                    .multilineTextAlignment(.center)
                                    .padding(.vertical, 20)
                            }
                        }
                        .frame(maxWidth: .infinity)
                    }
                    Spacer()
                }
                .padding(18)
            }
            .navigationTitle("取件码")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .topBarLeading) { Button("关闭") { dismiss() } }
            }
            .task {
                code = ParcelPickupPolicy.usableCode(item.pickupCode)
                if item.platform == .sf && credential?.extra["mimp"] == "1" { return }
                guard let cred = credential, let no = item.trackingNo, !no.isEmpty else { return }
                refreshing = true
                defer { refreshing = false }
                let fetched: String?
                switch item.platform {
                case .pdd: fetched = try? await PddParcelClient.shared.fetchPickupCode(cred: cred, trackingNo: no)
                case .taobao: fetched = try? await TaobaoParcelClient.shared.fetchPickupCode(cred: cred, trackingNo: no)
                default: fetched = nil
                }
                if let valid = ParcelPickupPolicy.usableCode(fetched) {
                    code = valid
                    notice = nil
                } else if let n = ParcelPickupPolicy.unavailableNotice(fetched) {
                    notice = n
                }
            }
        }
    }
}

// MARK: - 包裹轨迹详情弹层

private struct ParcelDetailSheet: View {
    @EnvironmentObject private var app: AppModel
    @Environment(\.dismiss) private var dismiss
    let item: ParcelItem
    let credential: ParcelCredential?

    @State private var detail: ParcelDetail?
    @State private var loading = false
    @State private var error: String?

    var body: some View {
        NavigationStack {
            ZStack {
                AppBackdrop().ignoresSafeArea()
                ScrollView {
                    VStack(alignment: .leading, spacing: 14) {
                        GlassCard(padding: 16, cornerRadius: 22) {
                            VStack(alignment: .leading, spacing: 6) {
                                HStack {
                                    Pill(text: item.platform.displayName, color: Color(hex: item.platform.brandHex))
                                    Pill(text: detail?.statusText.isEmpty == false ? detail!.statusText : item.status.label, color: app.accentColor)
                                    Spacer()
                                }
                                Text(item.station.isEmpty ? "驿站包裹" : item.station).font(.headline)
                                if !item.stationAddress.isEmpty {
                                    Text(item.stationAddress).font(.caption).foregroundStyle(.secondary)
                                }
                                if let no = item.trackingNo, !no.isEmpty {
                                    HStack {
                                        Text("运单号：\(no)").font(.caption.monospaced()).foregroundStyle(.secondary)
                                        Spacer()
                                        Button("复制") {
                                            UIPasteboard.general.string = no
                                            app.toast("已复制运单号")
                                        }
                                        .font(.caption.weight(.bold)).foregroundStyle(app.accentColor)
                                        .buttonStyle(.plain)
                                    }
                                }
                                if !item.summary.isEmpty {
                                    Text(item.summary).font(.caption).foregroundStyle(.secondary)
                                }
                            }
                        }

                        if loading {
                            GlassCard(padding: 20) {
                                HStack(spacing: 10) {
                                    ProgressView()
                                    Text("正在查询物流轨迹…").font(.caption).foregroundStyle(.secondary)
                                }
                                .frame(maxWidth: .infinity)
                            }
                        } else if let tracks = detail?.tracks, !tracks.isEmpty {
                            SectionHeader(title: "物流轨迹", trailing: "\(tracks.count) 条")
                            GlassCard(padding: 14, cornerRadius: 22) {
                                VStack(alignment: .leading, spacing: 12) {
                                    ForEach(Array(tracks.enumerated()), id: \.element.id) { idx, t in
                                        HStack(alignment: .top, spacing: 10) {
                                            Circle()
                                                .fill(idx == 0 ? app.accentColor : Color.secondary.opacity(0.35))
                                                .frame(width: 9, height: 9)
                                                .padding(.top, 5)
                                            VStack(alignment: .leading, spacing: 3) {
                                                if !t.opName.isEmpty {
                                                    Text(t.opName).font(.caption.weight(.bold)).foregroundStyle(idx == 0 ? app.accentColor : .primary)
                                                }
                                                Text(t.description).font(.caption).foregroundStyle(.primary)
                                                if !t.opTime.isEmpty {
                                                    Text(t.opTime).font(.caption2).foregroundStyle(.tertiary)
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        } else {
                            GlassCard(padding: 16) {
                                Text(error ?? (item.platform.supportsDetail ? "暂未查询到更多物流轨迹。" : "该平台暂仅展示包裹摘要与取件码。"))
                                    .font(.caption).foregroundStyle(.secondary)
                                    .frame(maxWidth: .infinity, alignment: .leading)
                            }
                        }
                    }
                    .padding(16)
                }
            }
            .navigationTitle("包裹详情")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .topBarLeading) { Button("关闭") { dismiss() } }
            }
            .task {
                guard item.platform.supportsDetail, let cred = credential else { return }
                loading = true
                defer { loading = false }
                do {
                    switch item.platform {
                    case .pdd: detail = try await PddParcelClient.shared.fetchDetail(cred: cred, item: item)
                    case .taobao: detail = try await TaobaoParcelClient.shared.fetchDetail(cred: cred, item: item)
                    default: break
                    }
                } catch {
                    self.error = error.localizedDescription
                }
            }
        }
    }
}
