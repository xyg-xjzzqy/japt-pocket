import SwiftUI
import UIKit

/// 应用内导航路由（每个 Tab 的 NavigationStack 共用）。
enum AppRoute: Hashable {
    case grades
    case academic
    case freeRoom
    case campusGuide
    case chat
    case trainTickets
    case qzxyWater
    case qiekjLife
    case messageCenter
    case electricity
    case countdown
    case library
    case notice
    case examSchedule
    case campusCard
    case logistics(initialTab: Int)
    case serviceHall
    case leave
    case volunteer
    case parcel
    case charging
    case bus
    case settings
    case about
    case comingSoon(title: String, icon: String, summary: String)
}

/// iOS 26+ 官方 TabView 行为：下滑时收起底部导航栏（原生 Liquid Glass 迷你胶囊），上滑恢复。
/// 低版本系统不做任何处理，保持系统默认 TabBar。
struct OfficialTabBarBehaviorModifier: ViewModifier {
    func body(content: Content) -> some View {
        if #available(iOS 26.0, *) {
            content.tabBarMinimizeBehavior(.onScrollDown)
        } else {
            content
        }
    }
}

struct RouteDestination: View {
    let route: AppRoute
    var body: some View {
        switch route {
        case .grades:
            ControlPlaneRouteGate(moduleId: ControlPlaneModuleIds.zfAcademic) { GradesView() }
        case .academic:
            ControlPlaneRouteGate(moduleId: ControlPlaneModuleIds.zfAcademic) { AcademicView() }
        case .freeRoom:
            ControlPlaneRouteGate(moduleId: ControlPlaneModuleIds.zfAcademic) { FreeRoomView() }
        case .campusGuide: CampusGuideView()
        case .chat:
            ControlPlaneRouteGate(moduleId: ControlPlaneModuleIds.chat) { ChatGateView() }
        case .trainTickets:
            ControlPlaneRouteGate(moduleId: ControlPlaneModuleIds.train) { TrainTicketsView() }
        case .qzxyWater:
            ControlPlaneRouteGate(moduleId: ControlPlaneModuleIds.qzxy) { QzxyWaterView() }
        case .qiekjLife:
            ControlPlaneRouteGate(moduleId: ControlPlaneModuleIds.qiekj) { QiekjLifeView() }
        case .messageCenter:
            ControlPlaneRouteGate(moduleId: ControlPlaneModuleIds.portal) { MessageCenterView() }
        case .electricity:
            ControlPlaneRouteGate(moduleId: ControlPlaneModuleIds.electricity) { ElectricityView() }
        case .countdown: CountdownView()
        case .library:
            ControlPlaneRouteGate(moduleId: ControlPlaneModuleIds.library) { LibraryView() }
        case .notice:
            ControlPlaneRouteGate(moduleId: ControlPlaneModuleIds.portal) { NoticeView() }
        case .examSchedule:
            ControlPlaneRouteGate(moduleId: ControlPlaneModuleIds.examSync) { ExamScheduleView() }
        case .campusCard:
            ControlPlaneRouteGate(moduleId: ControlPlaneModuleIds.wanxiaoCard) { CampusCardView() }
        case .logistics(let initialTab): LogisticsView(initialTab: initialTab)
        case .serviceHall:
            ControlPlaneRouteGate(moduleId: ControlPlaneModuleIds.bpmLeave) { ServiceHallView() }
        case .leave:
            ControlPlaneRouteGate(moduleId: ControlPlaneModuleIds.bpmLeave) { LeaveView() }
        case .volunteer: VolunteerView()
        case .parcel:
            ControlPlaneParcelRouteGate { ParcelView() }
        case .charging:
            ControlPlaneRouteGate(moduleId: ControlPlaneModuleIds.charging) { ChargingView() }
        case .bus:
            ControlPlaneRouteGate(moduleId: ControlPlaneModuleIds.bus) { BusView() }
        case .settings: SettingsView()
        case .about: AboutView()
        case .comingSoon(let title, let icon, let summary):
            ComingSoonView(title: title, icon: icon, summary: summary)
        }
    }
}

extension View {
    func appRoutes() -> some View {
        navigationDestination(for: AppRoute.self) { RouteDestination(route: $0) }
    }
}

@main
@MainActor
struct JaptPocketApp: App {
    @StateObject private var app = AppModel()

    var body: some Scene {
        WindowGroup {
            RootView().environmentObject(app)
        }
    }
}

struct RootView: View {
    @EnvironmentObject private var app: AppModel

    var body: some View {
        // 使用 Apple 官方原生 TabView：iOS 26+ 自动呈现系统 Liquid Glass 悬浮底部导航栏
        // （原生完成图标/选中胶囊对齐、折射材质、滑动形变与滚动收起），不再自绘导航栏。
        TabView(selection: $app.selectedTab) {
            HomeView()
                .tabItem { Label("今日", systemImage: "house.fill") }
                .tag(0)
            ScheduleView()
                .tabItem { Label("课表", systemImage: "clock.fill") }
                .tag(1)
            ToolsView()
                .tabItem { Label("工具", systemImage: "square.stack.fill") }
                .tag(2)
            MeView()
                .tabItem { Label("我的", systemImage: "person.fill") }
                .tag(3)
        }
        .tint(app.accentColor)
        .preferredColorScheme(Appearance.colorScheme(for: app.prefs.darkMode))
        .modifier(OfficialTabBarBehaviorModifier())
        .sheet(isPresented: $app.showLogin) {
            LoginView().environmentObject(app)
        }
        .sheet(isPresented: Binding(
            get: { !app.prefs.disclaimerAccepted },
            set: { _ in }
        )) {
            FirstLaunchDisclaimerSheet {
                app.acceptDisclaimer()
            }
            .environmentObject(app)
            .interactiveDismissDisabled(true)
            .presentationDetents([.medium, .large])
            .presentationCornerRadius(32)
        }
        .sheet(item: $app.pendingAnnouncementPopup) { announcement in
            ServerAnnouncementModalSheet(announcement: announcement) {
                app.acknowledgeAnnouncement(announcement)
            }
            .environmentObject(app)
            .presentationDetents([.medium, .large])
            .presentationDragIndicator(.visible)
            .presentationCornerRadius(32)
        }
        .overlay(alignment: .top) {
            if let msg = app.toastMessage {
                Text(msg)
                    .font(.subheadline.weight(.medium))
                    .foregroundStyle(.primary)
                    .multilineTextAlignment(.center)
                    .padding(.horizontal, 16)
                    .padding(.vertical, 10)
                    .background(.ultraThinMaterial, in: Capsule())
                    .overlay(Capsule().strokeBorder(Color.white.opacity(0.22), lineWidth: 1))
                    .shadow(color: .black.opacity(0.18), radius: 12, x: 0, y: 4)
                    .padding(.horizontal, 24)
                    .padding(.top, 6)
                    .transition(.move(edge: .top).combined(with: .opacity))
                    .zIndex(10)
            }
        }
        .animation(.spring(response: 0.4, dampingFraction: 0.85), value: app.toastMessage)
        .task { await app.onAppear() }
    }
}

// MARK: - 首次启动免责声明弹窗

struct FirstLaunchDisclaimerSheet: View {
    @EnvironmentObject private var app: AppModel
    let onAccept: () -> Void

    var body: some View {
        ZStack {
            AppBackdrop().ignoresSafeArea()
            VStack(spacing: 18) {
                IconBadge(icon: "checkmark.shield.fill", color: app.accentColor, size: 58)
                    .padding(.top, 16)
                Text("欢迎使用吉通")
                    .font(.system(size: 24, weight: .heavy, design: .rounded))
                ScrollView {
                    VStack(alignment: .leading, spacing: 12) {
                        disclaimerItem("非官方工具", "在校同学独立开发（作者：笑一个），仅供校内日常学习生活使用。")
                        disclaimerItem("隐私说明", "直连对应服务接口，凭据仅加密存于本机钥匙串。")
                        disclaimerItem("数据免责", "重要教务与资金操作请以学校及对应官方平台为准。")
                    }
                    .padding(.horizontal, 4)
                }
                Button("同意并继续") {
                    UIImpactFeedbackGenerator(style: .medium).impactOccurred()
                    onAccept()
                }
                .buttonStyle(PrimaryButtonStyle(color: app.accentColor))
                .padding(.bottom, 8)
            }
            .padding(.horizontal, 22)
        }
    }

    private func disclaimerItem(_ title: String, _ desc: String) -> some View {
        GlassCard(padding: 14, cornerRadius: 20) {
            VStack(alignment: .leading, spacing: 4) {
                Text(title).font(.subheadline.weight(.bold))
                Text(desc).font(.caption).foregroundStyle(.secondary).lineSpacing(3).fixedSize(horizontal: false, vertical: true)
            }
            .frame(maxWidth: .infinity, alignment: .leading)
        }
    }
}

// MARK: - 服务端公告弹窗（iOS 大圆角玻璃风格）

struct ServerAnnouncementModalSheet: View {
    @EnvironmentObject private var app: AppModel
    let announcement: ServerAnnouncement
    let onConfirm: () -> Void

    var body: some View {
        ZStack {
            AppBackdrop().ignoresSafeArea()
            VStack(spacing: 16) {
                HStack(spacing: 10) {
                    IconBadge(
                        icon: announcement.isImportant ? "exclamationmark.bubble.fill" : "megaphone.fill",
                        color: announcement.isImportant ? Color(hex: 0xE8710A) : app.accentColor,
                        size: 46
                    )
                    VStack(alignment: .leading, spacing: 2) {
                        Text(announcement.isImportant ? "重要公告" : "吉通公告")
                            .font(.caption.weight(.bold))
                            .foregroundStyle(announcement.isImportant ? Color(hex: 0xE8710A) : app.accentColor)
                        Text(announcement.title)
                            .font(.title3.weight(.heavy))
                            .fixedSize(horizontal: false, vertical: true)
                    }
                    Spacer(minLength: 0)
                }
                .padding(.top, 14)

                ScrollView {
                    GlassCard(padding: 16, cornerRadius: 22) {
                        Text(announcement.content)
                            .font(.subheadline)
                            .foregroundStyle(.primary)
                            .lineSpacing(5)
                            .frame(maxWidth: .infinity, alignment: .leading)
                            .fixedSize(horizontal: false, vertical: true)
                    }
                }

                VStack(spacing: 10) {
                    if !announcement.actionUrl.trimmed.isEmpty,
                       let url = URL(string: announcement.actionUrl.trimmed),
                       let scheme = url.scheme?.lowercased(), (scheme == "http" || scheme == "https") {
                        Button {
                            UIApplication.shared.open(url)
                        } label: {
                            HStack(spacing: 6) {
                                Text(announcement.actionLabel.trimmed.isEmpty ? "查看详情" : announcement.actionLabel.trimmed)
                                Image(systemName: "arrow.up.right")
                            }
                            .font(.subheadline.weight(.bold))
                            .foregroundStyle(app.accentColor)
                            .frame(maxWidth: .infinity)
                            .padding(.vertical, 12)
                            .background(RoundedRectangle(cornerRadius: 16, style: .continuous).fill(app.accentColor.opacity(0.12)))
                        }
                        .buttonStyle(.plain)
                    }
                    Button("我知道了") {
                        onConfirm()
                    }
                    .buttonStyle(PrimaryButtonStyle(color: app.accentColor))
                }
                .padding(.bottom, 8)
            }
            .padding(.horizontal, 20)
        }
    }
}
