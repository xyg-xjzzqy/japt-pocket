import SwiftUI

/// 后勤综合服务（报修 / 失物招领 / 二手市场 / 意见通），直连 `bx.japt.com.cn`。
struct LogisticsView: View {
    @EnvironmentObject private var app: AppModel
    @State var tab: Int

    @State private var profile = LogisticsProfile()
    @State private var attrTree: [LogisticsAttrNode] = []
    @State private var orders: [RepairOrder] = []
    @State private var lostItems: [LostFoundItem] = []
    @State private var lostFilter = "1" // "1"招领, "2"寻物, "__mine__"我的
    @State private var marketItems: [MarketItem] = []
    @State private var marketCat = ""
    @State private var guestPosts: [GuestbookPost] = []
    @State private var guestFilter = "" // "", 留言, 投诉, 建议, 求助, __mine__

    @State private var loading = false
    @State private var error: String?

    @State private var showCreateRepair = false
    @State private var showCreateLost = false
    @State private var showCreateMarket = false
    @State private var showCreateGuest = false
    @State private var selectedGuest: GuestbookPost?
    @State private var rateTarget: RepairOrder?
    @State private var rateStar = 5
    @State private var rateReview = ""

    init(initialTab: Int = 0) {
        _tab = State(initialValue: initialTab)
    }

    private var casVersion: Int { Int((app.session.casTgtIssuedAt * 1000).rounded()) }

    var body: some View {
        ZStack {
            AppBackdrop().ignoresSafeArea()
            if !app.session.casConnected {
                GlassCard(padding: 24, cornerRadius: 28) {
                    VStack(spacing: 12) {
                        IconBadge(icon: "wrench.and.screwdriver.fill", color: .secondary, size: 54)
                        Text("请先登录校园账号").font(.headline)
                        Text("后勤报修、失物招领、二手市场与意见通均使用统一身份认证免密接入。").font(.caption).foregroundStyle(.secondary).multilineTextAlignment(.center)
                        Button("去登录") { app.showLogin = true }
                            .buttonStyle(PrimaryButtonStyle(color: app.accentColor))
                            .frame(maxWidth: 160)
                    }
                    .frame(maxWidth: .infinity)
                }
                .padding(24)
            } else {
                VStack(spacing: 10) {
                    LiquidSegmentedControl(
                        options: [(value: 0, label: "报修"), (value: 1, label: "失物"), (value: 2, label: "二手"), (value: 3, label: "意见通")],
                        selection: $tab
                    )
                    .padding(.horizontal, 16)
                    .padding(.top, 6)

                    ScrollView {
                        VStack(alignment: .leading, spacing: 12) {
                            if let err = error { errorBanner(err) }
                            switch tab {
                            case 0: repairTab
                            case 1: lostTab
                            case 2: marketTab
                            default: guestTab
                            }
                        }
                        .padding(.horizontal, 16)
                        .padding(.bottom, 28)
                    }
                    .refreshable { await loadActiveTab() }
                }
            }
        }
        .navigationTitle(tab == 0 ? "后勤报修" : (tab == 1 ? "失物招领" : (tab == 2 ? "二手市场" : "意见通")))
        .navigationBarTitleDisplayMode(.inline)
        .toolbar(.visible, for: .navigationBar)
        .toolbar {
            if app.session.casConnected {
                ToolbarItem(placement: .topBarTrailing) {
                    Button {
                        switch tab {
                        case 0: showCreateRepair = true
                        case 1: showCreateLost = true
                        case 2: showCreateMarket = true
                        default: showCreateGuest = true
                        }
                    } label: {
                        Image(systemName: "plus.circle.fill")
                    }
                    .accessibilityLabel("发布")
                }
            }
        }
        .task(id: "\(app.session.casAccount)|\(app.session.casTgtIssuedAt)") {
            guard app.session.casConnected else { return }
            await loadActiveTab()
        }
        .onChange(of: tab) { _, _ in Task { await loadActiveTab() } }
        .onChange(of: lostFilter) { _, _ in Task { await loadLost() } }
        .onChange(of: marketCat) { _, _ in Task { await loadMarket() } }
        .onChange(of: guestFilter) { _, _ in Task { await loadGuest() } }
        .sheet(isPresented: $showCreateRepair) {
            CreateRepairSheet(attrTree: attrTree, profile: profile, casVersion: casVersion) {
                Task { await loadRepair() }
            }
            .environmentObject(app)
        }
        .sheet(isPresented: $showCreateLost) {
            CreateLostSheet(profile: profile, casVersion: casVersion) {
                Task { await loadLost() }
            }
            .environmentObject(app)
        }
        .sheet(isPresented: $showCreateMarket) {
            CreateMarketSheet(profile: profile, casVersion: casVersion) {
                Task { await loadMarket() }
            }
            .environmentObject(app)
        }
        .sheet(isPresented: $showCreateGuest) {
            CreateGuestSheet(casVersion: casVersion) {
                Task { await loadGuest() }
            }
            .environmentObject(app)
        }
        .sheet(item: $selectedGuest) { post in
            GuestDetailSheet(post: post, profile: profile, casVersion: casVersion) {
                Task { await loadGuest() }
            }
            .environmentObject(app)
        }
        .alert("评价维修服务", isPresented: Binding(get: { rateTarget != nil }, set: { if !$0 { rateTarget = nil } })) {
            TextField("评价内容（可选）", text: $rateReview)
            Button("取消", role: .cancel) { rateTarget = nil }
            Button("5星好评") {
                if let o = rateTarget {
                    rateTarget = nil
                    Task {
                        do {
                            try await LogisticsClient.shared.evaluateOrder(oid: o.id, star: 5, repaired: true, review: rateReview.isEmpty ? "维修及时" : rateReview, casVersion: casVersion) { try await app.portalServiceTicket($0) }
                            app.toast("评价成功")
                            await loadRepair()
                        } catch { app.toast(AppError.userMessage(error)) }
                    }
                }
            }
        }
    }

    // MARK: - 报修

    private var repairTab: some View {
        VStack(alignment: .leading, spacing: 12) {
            Button("发起新报修") { showCreateRepair = true }
                .buttonStyle(PrimaryButtonStyle(color: app.accentColor))
            if loading && orders.isEmpty {
                ProgressView("正在加载报修记录…").frame(maxWidth: .infinity).padding(.vertical, 40)
            } else if orders.isEmpty {
                emptyCard("暂无报修记录", "点击上方按钮发起宿舍水电、木工或宽带报修")
            } else {
                SectionHeader(title: "我的报修单", trailing: "\(orders.count) 条")
                ForEach(orders) { o in
                    GlassCard(padding: 14, cornerRadius: 22) {
                        VStack(alignment: .leading, spacing: 6) {
                            HStack {
                                Text(o.projectName).font(.subheadline.weight(.bold)).lineLimit(1)
                                Spacer()
                                Pill(text: o.statusLabel, color: o.status == 3 ? Color(hex: 0x16A34A) : app.accentColor)
                            }
                            if !o.address.isEmpty { Text(o.address).font(.caption).foregroundStyle(.secondary) }
                            if !o.remarks.isEmpty { Text(o.remarks).font(.caption).foregroundStyle(.secondary).lineLimit(3) }
                            HStack {
                                Text(o.createDate).font(.caption2).foregroundStyle(.tertiary)
                                Spacer()
                                if o.canCancel {
                                    Button("撤单") {
                                        Task {
                                            do {
                                                try await LogisticsClient.shared.cancelOrder(oid: o.id, casVersion: casVersion) { try await app.portalServiceTicket($0) }
                                                app.toast("已撤单")
                                                await loadRepair()
                                            } catch { app.toast(AppError.userMessage(error)) }
                                        }
                                    }
                                    .font(.caption.weight(.bold)).foregroundStyle(Color(hex: 0xD93025)).buttonStyle(.plain)
                                }
                                if o.canRate {
                                    Button("评价") { rateReview = ""; rateTarget = o }
                                        .font(.caption.weight(.bold)).foregroundStyle(app.accentColor).buttonStyle(.plain)
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    // MARK: - 失物招领

    private var lostTab: some View {
        VStack(alignment: .leading, spacing: 12) {
            filterPills(options: [("1", "招领"), ("2", "寻物"), ("__mine__", "我的")], selection: $lostFilter)
            if loading && lostItems.isEmpty {
                ProgressView().frame(maxWidth: .infinity).padding(.vertical, 40)
            } else if lostItems.isEmpty {
                emptyCard("暂无失物招领信息", "点击右上角 + 发布寻物或失物招领")
            } else {
                ForEach(lostItems) { item in
                    let canDel = lostFilter == "__mine__" || (!profile.username.isEmpty && item.linkMan.caseInsensitiveCompare(profile.username) == .orderedSame)
                    GlassCard(padding: 14, cornerRadius: 22) {
                        VStack(alignment: .leading, spacing: 7) {
                            HStack {
                                Pill(text: item.typeLabel, color: item.typeId == "1" ? Color(hex: 0x16A34A) : Color(hex: 0xE8710A))
                                Spacer()
                                Text(item.createDate).font(.caption2).foregroundStyle(.tertiary)
                            }
                            Text(item.message).font(.subheadline).fixedSize(horizontal: false, vertical: true)
                            let meta = [item.address, item.linkMan, item.tel].filter { !$0.isEmpty }.joined(separator: " · ")
                            if !meta.isEmpty { Text(meta).font(.caption).foregroundStyle(.secondary) }
                            if canDel {
                                HStack {
                                    Spacer()
                                    Button("删除") {
                                        Task {
                                            do {
                                                try await LogisticsClient.shared.deleteLostFound(id: item.id, casVersion: casVersion) { try await app.portalServiceTicket($0) }
                                                app.toast("已删除")
                                                await loadLost()
                                            } catch { app.toast(AppError.userMessage(error)) }
                                        }
                                    }
                                    .font(.caption.weight(.bold)).foregroundStyle(Color(hex: 0xD93025)).buttonStyle(.plain)
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    // MARK: - 二手市场

    private var marketTab: some View {
        VStack(alignment: .leading, spacing: 12) {
            filterPills(options: MarketItem.categories.map { ($0.code, $0.label) }, selection: $marketCat)
            if loading && marketItems.isEmpty {
                ProgressView().frame(maxWidth: .infinity).padding(.vertical, 40)
            } else if marketItems.isEmpty {
                emptyCard("暂无闲置物品", "点击右上角 + 发布校园闲置")
            } else {
                ForEach(marketItems) { item in
                    let canDel = marketCat == "__mine__" || (!profile.username.isEmpty && item.linkMan.caseInsensitiveCompare(profile.username) == .orderedSame)
                    GlassCard(padding: 14, cornerRadius: 22) {
                        VStack(alignment: .leading, spacing: 7) {
                            HStack {
                                if !item.price.isEmpty {
                                    Text("¥\(item.price)").font(.title3.weight(.heavy)).foregroundStyle(Color(hex: 0xEA580C))
                                }
                                if !item.degree.isEmpty { Pill(text: item.degree, color: app.accentColor) }
                                Spacer()
                                Text(item.createDate).font(.caption2).foregroundStyle(.tertiary)
                            }
                            Text(item.content).font(.subheadline).fixedSize(horizontal: false, vertical: true)
                            let contact = [item.linkMan, item.mobile, item.wxqq.isEmpty ? "" : "微信/QQ: \(item.wxqq)"].filter { !$0.isEmpty }.joined(separator: " · ")
                            if !contact.isEmpty { Text(contact).font(.caption).foregroundStyle(.secondary) }
                            if canDel {
                                HStack {
                                    Spacer()
                                    Button("删除") {
                                        Task {
                                            do {
                                                try await LogisticsClient.shared.deleteMarketItem(id: item.id, casVersion: casVersion) { try await app.portalServiceTicket($0) }
                                                app.toast("已删除闲置")
                                                await loadMarket()
                                            } catch { app.toast(AppError.userMessage(error)) }
                                        }
                                    }
                                    .font(.caption.weight(.bold)).foregroundStyle(Color(hex: 0xD93025)).buttonStyle(.plain)
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    // MARK: - 意见通

    private var guestTab: some View {
        VStack(alignment: .leading, spacing: 12) {
            filterPills(options: [("", "全部"), ("留言", "留言"), ("建议", "建议"), ("求助", "求助"), ("投诉", "投诉"), ("__mine__", "我的")], selection: $guestFilter)
            if loading && guestPosts.isEmpty {
                ProgressView().frame(maxWidth: .infinity).padding(.vertical, 40)
            } else if guestPosts.isEmpty {
                emptyCard("暂无意见通内容", "点击右上角 + 发布留言或建议")
            } else {
                ForEach(guestPosts) { post in
                    let canDel = guestFilter == "__mine__" || (!profile.username.isEmpty && post.username.caseInsensitiveCompare(profile.username) == .orderedSame)
                    GlassCard(padding: 14, cornerRadius: 22) {
                        VStack(alignment: .leading, spacing: 7) {
                            HStack {
                                Pill(text: post.type, color: app.accentColor)
                                if post.pinned { Pill(text: "置顶", color: Color(hex: 0xE8710A)) }
                                Spacer()
                                Text(post.time).font(.caption2).foregroundStyle(.tertiary)
                            }
                            Text(post.message).font(.subheadline).fixedSize(horizontal: false, vertical: true)
                            HStack {
                                Text("\(post.username) · \(post.replyCount) 条回复").font(.caption2).foregroundStyle(.secondary)
                                Spacer()
                                if canDel {
                                    Button("删除") {
                                        Task {
                                            do {
                                                try await LogisticsClient.shared.deleteGuestbook(id: post.id, casVersion: casVersion) { try await app.portalServiceTicket($0) }
                                                app.toast("已删除")
                                                await loadGuest()
                                            } catch { app.toast(AppError.userMessage(error)) }
                                        }
                                    }
                                    .font(.caption.weight(.bold)).foregroundStyle(Color(hex: 0xD93025)).buttonStyle(.plain)
                                    .padding(.trailing, 8)
                                }
                                Button("查看 / 回复") { selectedGuest = post }
                                    .font(.caption.weight(.bold)).foregroundStyle(app.accentColor).buttonStyle(.plain)
                            }
                        }
                    }
                }
            }
        }
    }

    private func filterPills(options: [(String, String)], selection: Binding<String>) -> some View {
        ScrollView(.horizontal, showsIndicators: false) {
            HStack(spacing: 6) {
                ForEach(options, id: \.0) { code, label in
                    let on = selection.wrappedValue == code
                    Button { selection.wrappedValue = code } label: {
                        Text(label)
                            .font(.caption.weight(on ? .bold : .medium))
                            .foregroundStyle(on ? Color.white : Color.secondary)
                            .padding(.horizontal, 12).padding(.vertical, 6)
                            .background(Capsule().fill(on ? app.accentColor : Color.primary.opacity(0.06)))
                    }
                    .buttonStyle(.plain)
                }
            }
        }
    }

    private func emptyCard(_ title: String, _ desc: String) -> some View {
        GlassCard(padding: 20, cornerRadius: 22) {
            VStack(spacing: 6) {
                Text(title).font(.subheadline.weight(.bold))
                Text(desc).font(.caption).foregroundStyle(.secondary)
            }
            .frame(maxWidth: .infinity)
        }
    }

    private func errorBanner(_ msg: String) -> some View {
        HStack(spacing: 8) {
            Image(systemName: "exclamationmark.triangle.fill")
            Text(msg).font(.caption).fixedSize(horizontal: false, vertical: true)
            Spacer()
        }
        .foregroundStyle(Color(hex: 0xD93025))
        .padding(12)
        .background(RoundedRectangle(cornerRadius: 16, style: .continuous).fill(Color(hex: 0xD93025).opacity(0.09)))
    }

    // MARK: - Loaders

    private func loadActiveTab() async {
        guard app.session.casConnected else { return }
        if profile.username.isEmpty {
            if let p = try? await LogisticsClient.shared.fetchProfile(casVersion: casVersion, ticket: { try await app.portalServiceTicket($0) }) {
                profile = p
            }
        }
        switch tab {
        case 0: await loadRepair()
        case 1: await loadLost()
        case 2: await loadMarket()
        default: await loadGuest()
        }
    }

    private func loadRepair() async {
        loading = true; error = nil; defer { loading = false }
        do {
            async let o = LogisticsClient.shared.fetchOrders(casVersion: casVersion) { try await app.portalServiceTicket($0) }
            async let t = attrTree.isEmpty ? (try? LogisticsClient.shared.fetchAttrTree(casVersion: casVersion) { try await app.portalServiceTicket($0) }) : attrTree
            orders = try await o
            if let tree = await t, !tree.isEmpty { attrTree = tree }
        } catch { self.error = AppError.userMessage(error) }
    }

    private func loadLost() async {
        loading = true; error = nil; defer { loading = false }
        do {
            lostItems = try await LogisticsClient.shared.fetchLostFound(filter: lostFilter, casVersion: casVersion) { try await app.portalServiceTicket($0) }
        } catch { self.error = AppError.userMessage(error) }
    }

    private func loadMarket() async {
        loading = true; error = nil; defer { loading = false }
        do {
            marketItems = try await LogisticsClient.shared.fetchMarket(category: marketCat, casVersion: casVersion) { try await app.portalServiceTicket($0) }
        } catch { self.error = AppError.userMessage(error) }
    }

    private func loadGuest() async {
        loading = true; error = nil; defer { loading = false }
        do {
            guestPosts = try await LogisticsClient.shared.fetchGuestbook(filter: guestFilter, casVersion: casVersion) { try await app.portalServiceTicket($0) }
        } catch { self.error = AppError.userMessage(error) }
    }
}

// MARK: - 发布与详情弹层

private struct CreateRepairSheet: View {
    @EnvironmentObject private var app: AppModel
    @Environment(\.dismiss) private var dismiss
    let attrTree: [LogisticsAttrNode]
    let profile: LogisticsProfile
    let casVersion: Int
    let onDone: () -> Void

    @State private var address = ""
    @State private var remarks = ""
    @State private var linkMan = ""
    @State private var mobile = ""
    @State private var selectedLocIdx = 0
    @State private var selectedFaultIdx = 0
    @State private var submitting = false

    private var locLeafs: [(l1: LogisticsAttrNode, l2: LogisticsAttrNode, l3: LogisticsAttrNode)] {
        guard let root = attrTree.first(where: { $0.id == "1000" }) else { return [] }
        var out: [(LogisticsAttrNode, LogisticsAttrNode, LogisticsAttrNode)] = []
        for a in root.children {
            if a.children.isEmpty { out.append((a, a, a)); continue }
            for b in a.children {
                if b.children.isEmpty { out.append((a, b, b)); continue }
                for c in b.children { out.append((a, b, c)) }
            }
        }
        return out
    }

    private var faultLeafs: [(p1: LogisticsAttrNode, p2: LogisticsAttrNode, p3: LogisticsAttrNode)] {
        guard let root = attrTree.first(where: { $0.id == "2000" }) else { return [] }
        var out: [(LogisticsAttrNode, LogisticsAttrNode, LogisticsAttrNode)] = []
        for a in root.children {
            if a.children.isEmpty { out.append((a, a, a)); continue }
            for b in a.children {
                if b.children.isEmpty { out.append((a, b, b)); continue }
                for c in b.children { out.append((a, b, c)) }
            }
        }
        return out
    }

    var body: some View {
        NavigationStack {
            Form {
                if !locLeafs.isEmpty {
                    Picker("报修区域", selection: $selectedLocIdx) {
                        ForEach(Array(locLeafs.enumerated()), id: \.offset) { idx, t in
                            Text("\(t.l1.name) / \(t.l2.name) / \(t.l3.name)").tag(idx)
                        }
                    }
                }
                if !faultLeafs.isEmpty {
                    Picker("故障项目", selection: $selectedFaultIdx) {
                        ForEach(Array(faultLeafs.enumerated()), id: \.offset) { idx, t in
                            Text("\(t.p1.name) / \(t.p2.name) / \(t.p3.name)").tag(idx)
                        }
                    }
                }
                TextField("具体位置（如 3栋405宿舍）", text: $address)
                TextField("故障描述", text: $remarks, axis: .vertical).lineLimit(3...6)
                TextField("联系人", text: $linkMan)
                TextField("联系电话", text: $mobile).keyboardType(.phonePad)
            }
            .navigationTitle("发起报修")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .topBarLeading) { Button("取消") { dismiss() } }
                ToolbarItem(placement: .topBarTrailing) {
                    Button(submitting ? "提交中" : "提交") { Task { await submit() } }
                        .disabled(submitting || address.trimmed.isEmpty || remarks.trimmed.isEmpty || mobile.trimmed.isEmpty)
                }
            }
            .onAppear {
                if linkMan.isEmpty { linkMan = profile.username.isEmpty ? app.displayName : profile.username }
                if mobile.isEmpty { mobile = profile.mobile }
            }
        }
    }

    private func submit() async {
        guard !locLeafs.isEmpty, !faultLeafs.isEmpty else {
            app.toast("未获取到报修区域字典，请刷新后重试")
            return
        }
        let loc = locLeafs[min(selectedLocIdx, locLeafs.count - 1)]
        let flt = faultLeafs[min(selectedFaultIdx, faultLeafs.count - 1)]
        submitting = true; defer { submitting = false }
        let payload: [String: Any] = [
            "bxType": "2000",
            "xiaoqu": loc.l1.id, "xiaoqu2": loc.l2.id, "xiaoqu3": loc.l3.id,
            "SchoolName": loc.l1.name, "CampusName": loc.l2.name, "SubCampusName": loc.l3.name,
            "Address": address.trimmed, "remarks": remarks.trimmed,
            "linkman": linkMan.trimmed, "mobile": mobile.trimmed,
            "PhotoID": "", "FacilityID": "",
            "RepairsProjectID": flt.p1.id, "RepairsProjectID2": flt.p2.id, "RepairsProjectID3": flt.p3.id,
            "RepairsProjectName": flt.p1.name, "RepairsProjectName2": flt.p2.name, "RepairsProjectName3": flt.p3.name,
            "repairsitem": [[
                "pid1": flt.p1.id, "pid2": flt.p2.id, "pid3": flt.p3.id,
                "pname1": flt.p1.name, "pname2": flt.p2.name, "pname3": flt.p3.name,
            ]],
        ]
        do {
            try await LogisticsClient.shared.createRepairOrder(payload: payload, casVersion: casVersion) { try await app.portalServiceTicket($0) }
            app.toast("报修提交成功")
            onDone()
            dismiss()
        } catch { app.toast(AppError.userMessage(error)) }
    }
}

private struct CreateLostSheet: View {
    @EnvironmentObject private var app: AppModel
    @Environment(\.dismiss) private var dismiss
    let profile: LogisticsProfile
    let casVersion: Int
    let onDone: () -> Void
    @State private var typeId = "1"
    @State private var msg = ""
    @State private var linkMan = ""
    @State private var tel = ""
    @State private var address = ""
    @State private var submitting = false

    var body: some View {
        NavigationStack {
            Form {
                Picker("类型", selection: $typeId) {
                    Text("拾物招领").tag("1")
                    Text("寻物启事").tag("2")
                }.pickerStyle(.segmented)
                TextField("物品描述与时间地点", text: $msg, axis: .vertical).lineLimit(3...6)
                TextField("地点", text: $address)
                TextField("联系人", text: $linkMan)
                TextField("联系电话", text: $tel).keyboardType(.phonePad)
            }
            .navigationTitle("发布失物招领")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .topBarLeading) { Button("取消") { dismiss() } }
                ToolbarItem(placement: .topBarTrailing) {
                    Button("发布") {
                        submitting = true
                        Task {
                            defer { submitting = false }
                            do {
                                try await LogisticsClient.shared.createLostFound(typeId: typeId, message: msg, linkMan: linkMan, tel: tel, address: address, casVersion: casVersion) { try await app.portalServiceTicket($0) }
                                app.toast("发布成功")
                                onDone(); dismiss()
                            } catch { app.toast(AppError.userMessage(error)) }
                        }
                    }
                    .disabled(submitting || msg.trimmed.isEmpty)
                }
            }
            .onAppear {
                if linkMan.isEmpty { linkMan = profile.username.isEmpty ? app.displayName : profile.username }
                if tel.isEmpty { tel = profile.mobile }
            }
        }
    }
}

private struct CreateMarketSheet: View {
    @EnvironmentObject private var app: AppModel
    @Environment(\.dismiss) private var dismiss
    let profile: LogisticsProfile
    let casVersion: Int
    let onDone: () -> Void
    @State private var type = "shuma"
    @State private var degree = "9成新"
    @State private var way = "当面交易"
    @State private var price = ""
    @State private var content = ""
    @State private var linkMan = ""
    @State private var mobile = ""
    @State private var wxqq = ""
    @State private var submitting = false

    var body: some View {
        NavigationStack {
            Form {
                Picker("分类", selection: $type) {
                    ForEach(MarketItem.categories.filter { !$0.code.isEmpty && $0.code != "__mine__" }, id: \.code) { c in
                        Text(c.label).tag(c.code)
                    }
                }
                Picker("成色", selection: $degree) {
                    ForEach(["全新", "95成新", "9成新", "8成新", "7成新"], id: \.self) { Text($0).tag($0) }
                }
                TextField("价格（元）", text: $price).keyboardType(.decimalPad)
                TextField("物品描述", text: $content, axis: .vertical).lineLimit(3...6)
                TextField("联系人", text: $linkMan)
                TextField("手机号", text: $mobile).keyboardType(.phonePad)
                TextField("微信/QQ（可选）", text: $wxqq)
            }
            .navigationTitle("发布闲置")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .topBarLeading) { Button("取消") { dismiss() } }
                ToolbarItem(placement: .topBarTrailing) {
                    Button("发布") {
                        submitting = true
                        Task {
                            defer { submitting = false }
                            do {
                                try await LogisticsClient.shared.createMarketItem(type: type, degree: degree, way: way, price: price, content: content, linkMan: linkMan, mobile: mobile, wxqq: wxqq, casVersion: casVersion) { try await app.portalServiceTicket($0) }
                                app.toast("闲置已发布")
                                onDone(); dismiss()
                            } catch { app.toast(AppError.userMessage(error)) }
                        }
                    }
                    .disabled(submitting || content.trimmed.isEmpty || price.trimmed.isEmpty)
                }
            }
            .onAppear {
                if linkMan.isEmpty { linkMan = profile.username.isEmpty ? app.displayName : profile.username }
                if mobile.isEmpty { mobile = profile.mobile }
            }
        }
    }
}

private struct CreateGuestSheet: View {
    @EnvironmentObject private var app: AppModel
    @Environment(\.dismiss) private var dismiss
    let casVersion: Int
    let onDone: () -> Void
    @State private var type = "留言"
    @State private var msg = ""
    @State private var submitting = false

    var body: some View {
        NavigationStack {
            Form {
                Picker("分类", selection: $type) {
                    ForEach(["留言", "建议", "求助", "投诉"], id: \.self) { Text($0).tag($0) }
                }.pickerStyle(.segmented)
                TextField("写下你的留言或建议…", text: $msg, axis: .vertical).lineLimit(4...8)
            }
            .navigationTitle("发布意见通")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .topBarLeading) { Button("取消") { dismiss() } }
                ToolbarItem(placement: .topBarTrailing) {
                    Button("发布") {
                        submitting = true
                        Task {
                            defer { submitting = false }
                            do {
                                try await LogisticsClient.shared.createGuestbook(type: type, message: msg, casVersion: casVersion) { try await app.portalServiceTicket($0) }
                                app.toast("已发布")
                                onDone(); dismiss()
                            } catch { app.toast(AppError.userMessage(error)) }
                        }
                    }
                    .disabled(submitting || msg.trimmed.isEmpty)
                }
            }
        }
    }
}

private struct GuestDetailSheet: View {
    @EnvironmentObject private var app: AppModel
    @Environment(\.dismiss) private var dismiss
    let post: GuestbookPost
    let profile: LogisticsProfile
    let casVersion: Int
    let onChanged: () -> Void

    @State private var detail: GuestbookPost
    @State private var replyText = ""
    @State private var sending = false

    init(post: GuestbookPost, profile: LogisticsProfile, casVersion: Int, onChanged: @escaping () -> Void) {
        self.post = post
        self.profile = profile
        self.casVersion = casVersion
        self.onChanged = onChanged
        _detail = State(initialValue: post)
    }

    var body: some View {
        NavigationStack {
            ZStack {
                AppBackdrop().ignoresSafeArea()
                VStack(spacing: 0) {
                    ScrollView {
                        VStack(alignment: .leading, spacing: 12) {
                            GlassCard(padding: 16, cornerRadius: 22) {
                                VStack(alignment: .leading, spacing: 8) {
                                    HStack {
                                        Pill(text: detail.type, color: app.accentColor)
                                        Spacer()
                                        Text(detail.time).font(.caption2).foregroundStyle(.tertiary)
                                    }
                                    Text(detail.message).font(.subheadline)
                                    Text("发帖人：\(detail.username)").font(.caption2).foregroundStyle(.secondary)
                                }
                                .frame(maxWidth: .infinity, alignment: .leading)
                            }
                            SectionHeader(title: "回复列表", trailing: "\(detail.replies.count) 条")
                            ForEach(detail.replies) { r in
                                GlassCard(padding: 12, cornerRadius: 18) {
                                    VStack(alignment: .leading, spacing: 5) {
                                        HStack {
                                            Text(r.username).font(.caption.weight(.bold))
                                            Spacer()
                                            Text(r.time).font(.caption2).foregroundStyle(.tertiary)
                                            if !profile.username.isEmpty && r.username.caseInsensitiveCompare(profile.username) == .orderedSame {
                                                Button("删除") {
                                                    Task {
                                                        do {
                                                            try await LogisticsClient.shared.deleteGuestbook(id: r.id, casVersion: casVersion) { try await app.portalServiceTicket($0) }
                                                            await reloadDetail()
                                                            onChanged()
                                                        } catch { app.toast(AppError.userMessage(error)) }
                                                    }
                                                }
                                                .font(.caption2.weight(.bold)).foregroundStyle(Color(hex: 0xD93025)).buttonStyle(.plain)
                                            }
                                        }
                                        Text(r.message).font(.footnote)
                                    }
                                }
                            }
                        }
                        .padding(16)
                    }
                    HStack(spacing: 8) {
                        TextField("输入回复内容…", text: $replyText)
                            .padding(.horizontal, 12).padding(.vertical, 9)
                            .background { GlassSurface(shape: RoundedRectangle(cornerRadius: 16, style: .continuous), clear: true) }
                        Button(sending ? "发送中" : "回复") {
                            Task { await sendReply() }
                        }
                        .font(.footnote.weight(.bold))
                        .foregroundStyle(.white)
                        .padding(.horizontal, 14).padding(.vertical, 10)
                        .background(Capsule().fill(replyText.trimmed.isEmpty ? Color.secondary.opacity(0.4) : app.accentColor))
                        .buttonStyle(.plain)
                        .disabled(sending || replyText.trimmed.isEmpty)
                    }
                    .padding(12)
                    .background(.ultraThinMaterial)
                }
            }
            .navigationTitle("留言详情")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar { ToolbarItem(placement: .topBarTrailing) { Button("关闭") { dismiss() } } }
            .task { await reloadDetail() }
        }
    }

    private func reloadDetail() async {
        if let d = try? await LogisticsClient.shared.fetchGuestbookDetail(gid: post.id, casVersion: casVersion, ticket: { try await app.portalServiceTicket($0) }) {
            detail = d
        }
    }

    private func sendReply() async {
        sending = true; defer { sending = false }
        do {
            try await LogisticsClient.shared.replyGuestbook(gid: post.id, message: replyText, casVersion: casVersion) { try await app.portalServiceTicket($0) }
            replyText = ""
            await reloadDetail()
            onChanged()
        } catch { app.toast(AppError.userMessage(error)) }
    }
}
