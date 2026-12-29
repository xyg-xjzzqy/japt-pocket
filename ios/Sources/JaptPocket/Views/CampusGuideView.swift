import SwiftUI
import UIKit

/// 吉职校园指南：校内专题直达、高频锦囊、官方作息速查、常用电话与地址。
/// 内容与 Android 端 feature/guide/CampusGuideScreen.kt 对齐。
struct CampusGuideView: View {
    @EnvironmentObject private var app: AppModel
    @Environment(\.openURL) private var openURL

    @State private var expandedTip: Int? = nil
    @State private var copiedKey: String? = nil

    // MARK: - 数据

    private struct GuideShortcut: Identifiable {
        let id: String
        let title: String
        let subtitle: String
        let icon: String
        let tag: String
        let route: AppRoute
    }

    private struct GuideTip: Identifiable {
        let id: Int
        let title: String
        let summary: String
        let body: String
    }

    private struct GuideContact: Identifiable {
        let id: String
        let department: String
        let phone: String
        let detail: String
    }

    private static let shortcuts: [GuideShortcut] = [
        GuideShortcut(id: "job", title: "招聘与实习", subtitle: "校招双选会与实习公告", icon: "briefcase.fill", tag: "就业",
                      route: .comingSoon(title: "招聘与实习", icon: "briefcase.fill", summary: "学校就业信息网校招双选会与实习公告（通知公告频道 jyxxw_zpxx），iOS 端通知模块迁移中。")),
        GuideShortcut(id: "jwc", title: "教务办事指南", subtitle: "缓考、免修与学籍流程", icon: "doc.text.fill", tag: "教务",
                      route: .comingSoon(title: "教务办事指南", icon: "doc.text.fill", summary: "教务处缓考、免修、学籍异动等办事流程（通知公告频道 jwc_bslc），iOS 端通知模块迁移中。")),
        GuideShortcut(id: "aid", title: "奖贷助学", subtitle: "奖学金、助学金与资助", icon: "heart.text.square.fill", tag: "资助",
                      route: .comingSoon(title: "奖贷助学", icon: "heart.text.square.fill", summary: "奖学金、助学金、助学贷款与勤工助学政策（通知公告频道 xgc_jdzx），iOS 端通知模块迁移中。")),
        GuideShortcut(id: "jwcnotice", title: "教务公告", subtitle: "选课、考试与教学通知", icon: "megaphone.fill", tag: "教务",
                      route: .comingSoon(title: "教务公告", icon: "megaphone.fill", summary: "选课、考试安排与教学通知（通知公告频道 jwc_tzgg），iOS 端通知模块迁移中。")),
        GuideShortcut(id: "academic", title: "校历与选课", subtitle: "官方周历、选课与学籍", icon: "calendar.badge.clock", tag: "学业", route: .academic),
        GuideShortcut(id: "leave", title: "学生请假", subtitle: "在线填报与审批进度", icon: "square.and.pencil", tag: "事务",
                      route: .comingSoon(title: "学生请假", icon: "square.and.pencil", summary: "学生请假在线填报、审批进度与销假（一网通办事务中心），Android 端已上线，iOS 端正在适配。")),
    ]

    private static let tips: [GuideTip] = [
        GuideTip(
            id: 0,
            title: "统一身份认证忘记密码怎么办？",
            summary: "无需跑行政楼，微信「智慧吉职」扫脸自助找回",
            body: "根据学校网络信息中心官方指引：\n1. 微信搜索并进入「智慧吉职」小程序；\n2. 使用人脸识别扫脸进入程序；\n3. 点击底部「我的」→「重置密码」即可自助修改统一身份认证密码。\n如仍无法登录，可致电网络信息中心 0796-8260177 或前往行政楼 117/119 咨询。"
        ),
        GuideTip(
            id: 1,
            title: "校外如何访问校内 VPN 与校园网？",
            summary: "智慧门户应用系统内置 VPN 入口",
            body: "1. 校外访问内网资源：打开「智慧门户」→ 进入「应用系统」→ 找到「VPN」入口即可使用统一身份认证账号登录；\n2. 校园网认证：完成校园网账号与宽带账号绑定后，使用统一身份认证学号和密码认证上网，可高速访问图书馆电子资源与实训平台。"
        ),
        GuideTip(
            id: 2,
            title: "双系统登录区别速查",
            summary: "统一认证可免密进教务，教务本地密码另行管理",
            body: "• 统一身份认证（CAS）：负责智慧门户、一卡通、图书借阅、学生请假等；新教务也支持用统一认证票据免密进入；\n• 本 App 登录统一认证并连接教务后，会用教务专用票据自动换取新教务（jwxt.japt.com.cn）会话，用于课表、成绩、空教室和校历；教务会话过期时会用统一认证自动续签，无需知道教务默认密码；\n• 统一认证密码与教务本地密码仍是两套凭据：单点登录不会修改教务本地密码，退出统一认证也不会清除已保存的教务登录态和课表缓存；\n• 门户或教务页右上角头像通常只有「退出登录」，没有修改教务密码的入口；如需改教务本地密码，可联系教务处 0796-8263150、网络信息中心 0796-8263726；\n• 注意：「智慧吉职」小程序扫脸后进入「我的 → 重置密码」改的是统一身份认证（智慧门户/CAS）密码，不是教务本地密码；改完可用于统一认证登录及本 App 的免密教务连接，但不能当作教务本地密码填入备用表单。"
        ),
    ]

    private static let contacts: [GuideContact] = [
        GuideContact(id: "nic", department: "网络信息中心（校园网 / 认证）", phone: "0796-8260177", detail: "行政楼 117、119 · 工作日 8:30-12:00 / 14:00-17:30 · nic@japt.com.cn"),
        GuideContact(id: "nic2", department: "网络信息中心（备用专线）", phone: "0796-8263726", detail: "数字化与网络安全办公"),
        GuideContact(id: "media", department: "教学楼多媒体 / 现场技术支持", phone: "0796-8263305", detail: "4 号教学楼 E203 教学现场办公"),
        GuideContact(id: "office", department: "学院办公室（总机 / 传真）", phone: "0796-8263529", detail: "全校行政事务咨询"),
        GuideContact(id: "admit1", department: "招生热线 1", phone: "0796-8263123", detail: "招生咨询与入学服务"),
        GuideContact(id: "admit2", department: "招生热线 2", phone: "0796-8263303", detail: "招生咨询备用线路"),
    ]

    private static let address = "江西省吉安市吉州区吉安南大道133号"

    // MARK: - Body

    var body: some View {
        ZStack {
            AppBackdrop().ignoresSafeArea()
            ScrollView {
                VStack(alignment: .leading, spacing: 18) {
                    introCard
                    shortcutSection
                    tipSection
                    timetableSection
                    contactSection
                    footer
                }
                .padding(.horizontal, 16)
                .padding(.top, 6)
                .padding(.bottom, 28)
            }
        }
        .navigationTitle("吉职校园指南")
        .navigationBarTitleDisplayMode(.inline)
        .toolbar(.visible, for: .navigationBar)
    }

    private var introCard: some View {
        GlassCard(padding: 16, cornerRadius: 24) {
            HStack(spacing: 12) {
                IconBadge(icon: "map.fill", color: app.accentColor, size: 44)
                VStack(alignment: .leading, spacing: 3) {
                    Text("吉职校园指南").font(.headline)
                    Text("校内专题、高频锦囊、作息时间与常用电话一站速查")
                        .font(.caption).foregroundStyle(.secondary)
                }
                Spacer(minLength: 0)
            }
        }
    }

    // MARK: 校内专题直达

    private var shortcutSection: some View {
        VStack(alignment: .leading, spacing: 10) {
            SectionHeader(title: "校内专题直达")
            LazyVGrid(columns: [GridItem(.flexible(), spacing: 12), GridItem(.flexible(), spacing: 12)], spacing: 12) {
                ForEach(Self.shortcuts) { s in
                    NavigationLink(value: s.route) {
                        VStack(alignment: .leading, spacing: 8) {
                            HStack {
                                IconBadge(icon: s.icon, color: app.accentColor, size: 36)
                                Spacer()
                                Text(s.tag)
                                    .font(.system(size: 10, weight: .bold))
                                    .foregroundStyle(app.accentColor)
                                    .padding(.horizontal, 7).padding(.vertical, 3)
                                    .background(Capsule().fill(app.accentColor.opacity(0.12)))
                            }
                            Text(s.title).font(.subheadline.weight(.bold)).foregroundStyle(.primary)
                            Text(s.subtitle).font(.caption2).foregroundStyle(.secondary).lineLimit(2).fixedSize(horizontal: false, vertical: true)
                        }
                        .padding(14)
                        .frame(maxWidth: .infinity, minHeight: 118, alignment: .topLeading)
                        .background { GlassSurface(shape: RoundedRectangle(cornerRadius: 22, style: .continuous)) }
                    }
                    .buttonStyle(.plain)
                }
            }
        }
    }

    // MARK: 高频实用锦囊

    private var tipSection: some View {
        VStack(alignment: .leading, spacing: 10) {
            SectionHeader(title: "高频实用锦囊", trailing: "点击展开全文")
            GlassCard(padding: 4, cornerRadius: 24) {
                VStack(spacing: 0) {
                    ForEach(Array(Self.tips.enumerated()), id: \.element.id) { idx, tip in
                        let expanded = expandedTip == tip.id
                        VStack(alignment: .leading, spacing: 6) {
                            Button {
                                withAnimation(.spring(response: 0.32, dampingFraction: 0.82)) {
                                    expandedTip = expanded ? nil : tip.id
                                }
                            } label: {
                                HStack(alignment: .top, spacing: 12) {
                                    IconBadge(icon: expanded ? "lightbulb.fill" : "lightbulb", color: Color(hex: 0xE8710A), size: 34)
                                    VStack(alignment: .leading, spacing: 2) {
                                        Text(tip.title).font(.subheadline.weight(.semibold)).foregroundStyle(.primary).multilineTextAlignment(.leading)
                                        Text(tip.summary).font(.caption).foregroundStyle(.secondary).multilineTextAlignment(.leading)
                                    }
                                    Spacer(minLength: 4)
                                    Image(systemName: "chevron.down")
                                        .font(.caption.weight(.bold)).foregroundStyle(.tertiary)
                                        .rotationEffect(.degrees(expanded ? 180 : 0))
                                }
                                .contentShape(Rectangle())
                            }
                            .buttonStyle(.plain)
                            if expanded {
                                Text(tip.body)
                                    .font(.footnote)
                                    .foregroundStyle(.primary.opacity(0.86))
                                    .lineSpacing(4)
                                    .fixedSize(horizontal: false, vertical: true)
                                    .padding(.top, 4)
                                    .transition(.opacity.combined(with: .move(edge: .top)))
                            }
                        }
                        .padding(.horizontal, 14)
                        .padding(.vertical, 12)
                        if idx != Self.tips.count - 1 {
                            Divider().opacity(0.5).padding(.leading, 16)
                        }
                    }
                }
            }
        }
    }

    // MARK: 官方作息时间速查

    private var timetableSection: some View {
        let summer = app.prefs.timetablePreset == "summer"
        let slots = app.slots
        return VStack(alignment: .leading, spacing: 10) {
            SectionHeader(title: "官方作息时间速查", trailing: summer ? "夏季作息" : "秋冬季作息")
            GlassCard(padding: 16, cornerRadius: 24) {
                VStack(alignment: .leading, spacing: 12) {
                    HStack(spacing: 12) {
                        IconBadge(icon: "clock.fill", color: Color(hex: 0x7C3AED), size: 38)
                        VStack(alignment: .leading, spacing: 2) {
                            Text(summer ? "夏季作息（下午 14:30 起）" : "秋冬季作息（下午 14:00 起）").font(.subheadline.weight(.semibold))
                            Text("与课表、上课提醒共用同一份作息模板").font(.caption2).foregroundStyle(.secondary)
                        }
                        Spacer(minLength: 0)
                    }
                    ForEach(slots) { slot in
                        HStack(spacing: 10) {
                            Text("第 \(slot.index) 节")
                                .font(.system(size: 13, weight: .bold, design: .rounded))
                                .frame(width: 58, alignment: .leading)
                            Text(slot.rangeText)
                                .font(.system(size: 13, weight: .semibold, design: .monospaced))
                                .foregroundStyle(.primary)
                            Spacer(minLength: 4)
                            if !slot.label.isEmpty {
                                Text(slot.label).font(.caption2).foregroundStyle(.secondary).lineLimit(1)
                            }
                        }
                        if slot.index != slots.last?.index {
                            Divider().opacity(0.35)
                        }
                    }
                    Button {
                        app.updatePrefs { $0.timetablePreset = summer ? "winter" : "summer" }
                        app.toast(summer ? "已切换到秋冬季作息" : "已切换到夏季作息")
                    } label: {
                        HStack(spacing: 6) {
                            Image(systemName: "arrow.left.arrow.right")
                            Text(summer ? "切换到秋冬季作息" : "切换到夏季作息")
                        }
                        .font(.footnote.weight(.bold))
                        .foregroundStyle(app.accentColor)
                        .frame(maxWidth: .infinity)
                        .padding(.vertical, 10)
                        .background(Capsule().fill(app.accentColor.opacity(0.12)))
                    }
                    .buttonStyle(.plain)
                }
            }
        }
    }

    // MARK: 校园常用电话与地点

    private var contactSection: some View {
        VStack(alignment: .leading, spacing: 10) {
            SectionHeader(title: "校园常用电话与地点", trailing: "点击号码拨打 · 长按复制")
            GlassCard(padding: 16, cornerRadius: 24) {
                VStack(alignment: .leading, spacing: 10) {
                    HStack(spacing: 12) {
                        IconBadge(icon: "mappin.and.ellipse", color: Color(hex: 0xE11D48), size: 40)
                        VStack(alignment: .leading, spacing: 2) {
                            Text("吉安职业技术学院地址").font(.subheadline.weight(.bold))
                            Text(Self.address).font(.footnote).foregroundStyle(.secondary)
                        }
                        Spacer(minLength: 0)
                        Button {
                            UIPasteboard.general.string = Self.address
                            app.toast("已复制地址")
                        } label: {
                            Image(systemName: "doc.on.doc").font(.footnote.weight(.semibold)).foregroundStyle(app.accentColor)
                                .frame(width: 34, height: 34).background(Circle().fill(app.accentColor.opacity(0.12)))
                        }
                        .buttonStyle(.plain)
                        .accessibilityLabel("复制地址")
                    }
                }
            }
            GlassCard(padding: 4, cornerRadius: 24) {
                VStack(spacing: 0) {
                    ForEach(Array(Self.contacts.enumerated()), id: \.element.id) { idx, c in
                        contactRow(c)
                        if idx != Self.contacts.count - 1 { Divider().opacity(0.5).padding(.leading, 16) }
                    }
                }
            }
        }
    }

    private func contactRow(_ c: GuideContact) -> some View {
        VStack(alignment: .leading, spacing: 5) {
            HStack(alignment: .center, spacing: 8) {
                Text(c.department).font(.subheadline.weight(.semibold)).lineLimit(2)
                Spacer(minLength: 4)
                Button {
                    if let url = URL(string: "tel://\(c.phone.replacingOccurrences(of: "-", with: ""))") {
                        openURL(url)
                    }
                } label: {
                    HStack(spacing: 4) {
                        Image(systemName: "phone.fill").font(.system(size: 11, weight: .bold))
                        Text(c.phone).font(.system(size: 13, weight: .bold, design: .rounded)).monospacedDigit()
                    }
                    .foregroundStyle(app.accentColor)
                    .padding(.horizontal, 9).padding(.vertical, 5)
                    .background(Capsule().fill(app.accentColor.opacity(0.12)))
                }
                .buttonStyle(.plain)
                .accessibilityLabel("拨打 \(c.department) \(c.phone)")
            }
            Text(c.detail).font(.caption2).foregroundStyle(.secondary).fixedSize(horizontal: false, vertical: true)
        }
        .padding(.horizontal, 14)
        .padding(.vertical, 11)
        .contextMenu {
            Button {
                UIPasteboard.general.string = c.phone
                app.toast("已复制号码 \(c.phone)")
            } label: { Label("复制号码", systemImage: "doc.on.doc") }
            Button {
                UIPasteboard.general.string = "\(c.department) \(c.phone)"
                app.toast("已复制联系方式")
            } label: { Label("复制部门与号码", systemImage: "number") }
        }
    }

    private var footer: some View {
        HStack(spacing: 6) {
            Image(systemName: "info.circle")
            Text("信息来自学校官方公开指引，如有变更以学校最新通知为准")
        }
        .font(.caption2)
        .foregroundStyle(.tertiary)
        .frame(maxWidth: .infinity)
        .padding(.top, 2)
    }
}
