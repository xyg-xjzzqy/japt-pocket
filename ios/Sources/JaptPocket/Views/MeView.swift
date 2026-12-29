import SwiftUI

struct MeView: View {
    @EnvironmentObject private var app: AppModel
    @State private var showLogoutConfirm = false

    var body: some View {
        NavigationStack {
            ScrollView {
                VStack(spacing: 16) {
                    profileCard
                    if app.session.casConnected {
                        accountCard
                    }
                    menuCard
                    footer
                }
                .padding(.horizontal, 16)
                .padding(.top, 6)
                .padding(.bottom, 30)
            }
            .background(AppBackdrop().ignoresSafeArea())
            .navigationTitle("我的")
            .navigationBarTitleDisplayMode(.inline)
            .appRoutes()
            .alert("退出登录", isPresented: $showLogoutConfirm) {
                Button("取消", role: .cancel) {}
                Button("退出", role: .destructive) { app.logout() }
            } message: {
                Text("将清除本机登录状态以及课表、成绩等离线缓存，倒计时会保留。")
            }
        }
    }

    // MARK: - 个人卡片

    private var profileCard: some View {
        GlassCard(padding: 20, cornerRadius: 28) {
            VStack(alignment: .leading, spacing: 14) {
                HStack(spacing: 14) {
                    avatar
                    VStack(alignment: .leading, spacing: 4) {
                        Text(app.displayName)
                            .font(.system(size: 22, weight: .heavy, design: .rounded))
                            .lineLimit(1)
                        if app.profile.hasAcademicInfo {
                            Text([app.profile.college, app.profile.major, app.profile.className].filter { !$0.isEmpty }.joined(separator: " · "))
                                .font(.caption)
                                .foregroundStyle(.secondary)
                                .lineLimit(2)
                        } else {
                            Text(app.isLoggedIn ? "学籍信息同步中…" : "登录后同步学籍信息")
                                .font(.caption)
                                .foregroundStyle(.secondary)
                        }
                        if app.isLoggedIn && !app.session.zfAccount.isEmpty {
                            Text("学号 \(app.session.zfAccount)")
                                .font(.caption2)
                                .foregroundStyle(.tertiary)
                        }
                    }
                    Spacer(minLength: 0)
                }
                if app.isLoggedIn {
                    weekBar
                } else {
                    Button("登录校园账号") { app.showLogin = true }
                        .buttonStyle(PrimaryButtonStyle(color: app.accentColor))
                }
            }
        }
    }

    private var avatar: some View {
        let initial = String(app.displayName.prefix(1))
        return Text(initial)
            .font(.system(size: 28, weight: .heavy, design: .rounded))
            .foregroundStyle(.white)
            .frame(width: 64, height: 64)
            .background(
                Circle().fill(
                    LinearGradient(colors: [app.accentColor, Color(hex: 0x7C67D9)], startPoint: .topLeading, endPoint: .bottomTrailing)
                )
            )
            .overlay(Circle().strokeBorder(.white.opacity(0.35), lineWidth: 1.5))
            .shadow(color: app.accentColor.opacity(0.30), radius: 10, x: 0, y: 5)
    }

    private var weekBar: some View {
        let sem = app.activeSemester
        let week = app.currentWeek
        let total = max(sem.totalWeeks, 1)
        return VStack(alignment: .leading, spacing: 6) {
            HStack {
                Text("第 \(week)/\(total) 周").font(.footnote.weight(.semibold))
                Spacer()
                Text(sem.label).font(.caption).foregroundStyle(.secondary)
            }
            GeometryReader { geo in
                ZStack(alignment: .leading) {
                    Capsule().fill(Color.primary.opacity(0.08))
                    Capsule()
                        .fill(LinearGradient(colors: [app.accentColor, app.accentColor.opacity(0.6)], startPoint: .leading, endPoint: .trailing))
                        .frame(width: max(8, geo.size.width * CGFloat(min(max(week, 0), total)) / CGFloat(total)))
                }
            }
            .frame(height: 7)
        }
    }

    // MARK: - 账号状态

    private var accountCard: some View {
        GlassCard(padding: 16, cornerRadius: 24) {
            VStack(alignment: .leading, spacing: 12) {
                Text("账号与身份").font(.subheadline.weight(.bold))
                HStack(spacing: 12) {
                    IconBadge(icon: "checkmark.seal.fill", color: Color(hex: 0x16A34A), size: 38)
                    VStack(alignment: .leading, spacing: 2) {
                        Text("统一身份认证").font(.subheadline.weight(.semibold))
                        Text("已连接 · \(Self.maskAccount(app.session.casAccount))").font(.caption).foregroundStyle(.secondary)
                    }
                    Spacer()
                    Pill(text: "正常", color: Color(hex: 0x16A34A))
                }
                Divider().opacity(0.5)
                HStack(spacing: 12) {
                    IconBadge(icon: app.session.zfConnected ? "checkmark.circle.fill" : "exclamationmark.circle.fill",
                              color: app.session.zfConnected ? app.accentColor : Color(hex: 0xE8710A), size: 38)
                    VStack(alignment: .leading, spacing: 2) {
                        Text("正方教务").font(.subheadline.weight(.semibold))
                        Text(app.session.zfConnected ? "已连接 · 课表与成绩可以同步" : "未连接，无法同步课表与成绩")
                            .font(.caption).foregroundStyle(.secondary)
                    }
                    Spacer()
                    if app.session.zfConnected {
                        Pill(text: "正常", color: app.accentColor)
                    } else {
                        Button("重试") {
                            Task { await app.retryZfConnection() }
                        }
                        .font(.footnote.weight(.bold))
                        .foregroundStyle(app.accentColor)
                        .buttonStyle(.plain)
                    }
                }
                if let err = app.lastSyncError, !err.isEmpty {
                    Divider().opacity(0.5)
                    Text(err).font(.caption).foregroundStyle(Color(hex: 0xD93025)).fixedSize(horizontal: false, vertical: true)
                }
                Divider().opacity(0.5)
                Button(role: .destructive) {
                    showLogoutConfirm = true
                } label: {
                    HStack {
                        Image(systemName: "rectangle.portrait.and.arrow.right")
                        Text("退出登录")
                        Spacer()
                    }
                    .font(.subheadline.weight(.semibold))
                    .foregroundStyle(Color(hex: 0xD93025))
                    .contentShape(Rectangle())
                }
                .buttonStyle(.plain)
            }
        }
    }

    // MARK: - 菜单

    private var menuCard: some View {
        GlassCard(padding: 4, cornerRadius: 24) {
            VStack(spacing: 0) {
                menuLink(route: .grades, icon: "chart.bar.fill", tint: Color(hex: 0xEA580C), title: "成绩查询", subtitle: app.grades.isEmpty ? "全部学期成绩与绩点统计" : "已同步 \(app.grades.count) 条成绩记录")
                Divider().padding(.leading, 62)
                menuLink(route: .countdown, icon: "timer", tint: Color(hex: 0xE11D48), title: "倒计时", subtitle: app.countdowns.isEmpty ? "考试与 DDL 倒计时" : "\(app.countdowns.count) 个倒计时进行中")
                Divider().padding(.leading, 62)
                menuLink(route: .settings, icon: "gearshape.fill", tint: app.accentColor, title: "设置", subtitle: "外观、课表作息、缓存与关于")
                Divider().padding(.leading, 62)
                menuLink(route: .about, icon: "info.circle.fill", tint: Color(hex: 0x7C3AED), title: "关于吉通", subtitle: "v\(SchoolConfig.appVersionName) (\(SchoolConfig.appVersionCode)) · 作者：\(SchoolConfig.appAuthor)")
            }
        }
    }

    private func menuLink(route: AppRoute, icon: String, tint: Color, title: String, subtitle: String) -> some View {
        NavigationLink(value: route) {
            HStack(spacing: 12) {
                IconBadge(icon: icon, color: tint, size: 38)
                VStack(alignment: .leading, spacing: 2) {
                    Text(title).font(.subheadline.weight(.semibold)).foregroundStyle(.primary)
                    Text(subtitle).font(.caption).foregroundStyle(.secondary).lineLimit(1)
                }
                Spacer(minLength: 4)
                Image(systemName: "chevron.right").font(.caption.weight(.semibold)).foregroundStyle(.tertiary)
            }
            .padding(.horizontal, 12)
            .padding(.vertical, 11)
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
    }

    private var footer: some View {
        VStack(spacing: 4) {
            Text("吉通 · 吉安职业技术学院校园客户端").font(.caption2).foregroundStyle(.tertiary)
            Text("凭据加密保存在系统钥匙串 · 直连学校官方接口").font(.caption2).foregroundStyle(.tertiary)
        }
        .padding(.top, 6)
    }

    static func maskAccount(_ acc: String) -> String {
        if acc.count <= 4 { return acc }
        if acc.count <= 7 { return String(acc.prefix(2)) + "•••" }
        return String(acc.prefix(4)) + "••••" + String(acc.suffix(2))
    }
}
