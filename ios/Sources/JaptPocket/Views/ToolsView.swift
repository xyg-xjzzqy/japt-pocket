import SwiftUI

struct ToolItem: Identifiable, Hashable {
    let id: String
    let title: String
    let icon: String
    let summary: String
    let route: AppRoute

    var isReady: Bool {
        if case .comingSoon = route { return false }
        return true
    }
}

struct ToolSection: Identifiable {
    let id: String
    let title: String
    let items: [ToolItem]
}

/// 工具页分类清单（对齐 Android 端 ToolsScreen 的入口分类）。
enum ToolCatalog {
    private static func ready(_ id: String, _ title: String, _ icon: String, _ summary: String, _ route: AppRoute) -> ToolItem {
        ToolItem(id: id, title: title, icon: icon, summary: summary, route: route)
    }

    private static func soon(_ id: String, _ title: String, _ icon: String, _ summary: String) -> ToolItem {
        ToolItem(id: id, title: title, icon: icon, summary: summary, route: .comingSoon(title: title, icon: icon, summary: summary))
    }

    static let sections: [ToolSection] = [
        ToolSection(id: "study", title: "学业", items: [
            ready("grades", "成绩查询", "chart.bar.fill", "全部学期成绩、加权均分、平均绩点与补考重修标记。", .grades),
            ready("exams", "考试安排", "doc.text.magnifyingglass", "按班级查询期末考试时间、考场与座位，一键加入倒计时。", .examSchedule),
            ready("countdown", "倒计时", "timer", "期末考试与 DDL 倒计时，一眼看清剩余天数。", .countdown),
            ready("freeroom", "空教室", "building.columns.fill", "按周次、星期与节次查询空闲教室，找自习室更方便。", .freeRoom),
            ready("academic", "校历选课", "calendar.badge.clock", "官方校历、已选课程与学分、学籍档案、学业预警与评教状态。", .academic),
        ]),
        ToolSection(id: "life", title: "生活", items: [
            ready("parcel", "取快递", "shippingbox.fill", "拼多多 / 淘宝菜鸟 / 京东 / 顺丰取件码、身份码与物流轨迹，独立账号不混用校园会话。", .parcel),
            ready("electricity", "宿舍电费", "bolt.fill", "完美校园智能水电免登录查询：学号绑定宿舍电表（含分表/空调表）、剩余电量、今日用电、单价、近 7 天日耗电、日均与预计可用天数、本地抄表记录与同宿舍预付费水表。", .electricity),
            ready("charging", "闪开充电", "bolt.car.fill", "附近充电站、空闲插座、实时功率与计费状态，经二次确认后启停充电。", .charging),
            ready("hotwater", "趣智热水", "drop.fill", "趣智校园热水：短信登录、钱包/账单、扫描周围蓝牙水表自动识别并一键开热水（也可从设备列表蓝牙开启）、云端启停结算、关阀自动上传账单结算与写回清表。", .qzxyWater),
            ready("qiekj", "胖乖生活", "washer.fill", "胖乖生活：短信登录/Token 导入、余额与小票积分、每日签到、常用设备与订单、扫码/SN 绑定设备、档位费率查询。", .qiekjLife),
            ready("card", "校园卡", "creditcard.fill", "完美校园校园卡余额、吉职码动态付款码与一卡通消费账单。", .campusCard),
            ready("repair", "后勤报修", "wrench.and.screwdriver.fill", "宿舍水电、木工及宽带报修，实时查看处理进度与提交新报修。", .logistics(initialTab: 0)),
            ready("market", "失物二手", "archivebox.fill", "失物招领、校园二手市场与意见通，支持浏览与发帖交流。", .logistics(initialTab: 1)),
            ready("library", "图书馆", "books.vertical.fill", "馆藏检索、在借图书、续借、馆藏分布与随机漫游发现好书。", .library),
            ready("guide", "校园指南", "map.fill", "校内专题直达、高频锦囊、官方作息时间与校园常用电话地址速查。", .campusGuide),
        ]),
        ToolSection(id: "traffic", title: "交通", items: [
            ready("train", "火车票查询", "tram.fill", "12306 实时余票查询：站名/拼音检索车站、日期与学生票筛选、席别余票与历时。", .trainTickets),
            ready("bus", "公交查询", "bus.fill", "城市 / 线路 / 站点查询、附近站牌、实时车辆动态与线路收藏。", .bus),
        ]),
        ToolSection(id: "campus", title: "校园服务", items: [
            ready("hall", "办事大厅", "building.columns.fill", "学校一网通办服务目录与节假日离校登记批次、返校确认。", .serviceHall),
            ready("leave", "学生请假", "square.and.pencil", "请假申请记录、待办/已办结进度查询与审批节点时间线。", .leave),
            ready("message", "消息待办", "envelope.badge.fill", "智慧门户校内消息（详情、全部已读）、统一待办（详情、单条已读）与事务中心待办/申请/办结计数；三来源独立刷新，失败沿用缓存。", .messageCenter),
            ready("volunteer", "志愿服务", "heart.fill", "志愿服务总时长、达标等级、各学期时长分布与个人认证记录。", .volunteer),
            ready("notice", "通知公告", "megaphone.fill", "学校官网各栏目通知公告、全文检索与原文附件浏览。", .notice),
        ]),
        ToolSection(id: "social", title: "交流", items: [
            ready("chat", "聊天", "bubble.left.and.bubble.right.fill", "公共聊天室：学号申请+管理员审批开通，文字/图片/GIF/表情包、回复引用、编辑、撤回、表情回应、在线人数。", .chat),
        ]),
    ]
}

struct ToolsView: View {
    @EnvironmentObject private var app: AppModel

    var body: some View {
        NavigationStack {
            ScrollView {
                VStack(alignment: .leading, spacing: 18) {
                    banner
                    ForEach(ToolCatalog.sections) { section in
                        sectionView(section)
                    }
                    footer
                }
                .padding(.horizontal, 16)
                .padding(.top, 4)
                .padding(.bottom, 30)
            }
            .background(AppBackdrop().ignoresSafeArea())
            .navigationTitle("工具")
            .navigationBarTitleDisplayMode(.inline)
            .appRoutes()
        }
    }

    private var banner: some View {
        GlassCard(padding: 16, cornerRadius: 24) {
            HStack(spacing: 12) {
                IconBadge(icon: "square.grid.2x2.fill", color: app.accentColor, size: 44)
                VStack(alignment: .leading, spacing: 3) {
                    Text("校园工具箱").font(.headline)
                    Text("学业、生活、交通、校园服务与交流五大分类全部工具均已就绪，点按即可使用")
                        .font(.caption).foregroundStyle(.secondary).fixedSize(horizontal: false, vertical: true)
                }
                Spacer(minLength: 0)
            }
        }
    }

    private func sectionView(_ section: ToolSection) -> some View {
        VStack(alignment: .leading, spacing: 10) {
            SectionHeader(title: section.title)
            GlassCard(padding: 14, cornerRadius: 24) {
                LazyVGrid(columns: Array(repeating: GridItem(.flexible(), spacing: 6), count: 4), spacing: 16) {
                    ForEach(section.items) { item in
                        NavigationLink(value: item.route) {
                            ToolGridCell(item: item)
                        }
                        .buttonStyle(.plain)
                    }
                }
            }
        }
    }

    private var footer: some View {
        HStack(spacing: 6) {
            Image(systemName: "checkmark.seal.fill")
            Text("全部校园与生活工具已开放")
        }
        .font(.caption2)
        .foregroundStyle(.tertiary)
        .frame(maxWidth: .infinity)
        .padding(.top, 4)
    }
}

struct ToolGridCell: View {
    let item: ToolItem

    private var tint: Color {
        var hash: UInt64 = 5381
        for scalar in item.id.unicodeScalars { hash = (hash &* 33) &+ UInt64(scalar.value) }
        return Color(hex: Appearance.coursePalette[Int(hash % UInt64(Appearance.coursePalette.count))])
    }

    var body: some View {
        VStack(spacing: 6) {
            ZStack(alignment: .topTrailing) {
                RoundedRectangle(cornerRadius: 14, style: .continuous)
                    .fill(tint.opacity(item.isReady ? 0.16 : 0.09))
                    .frame(width: 48, height: 48)
                    .overlay(
                        Image(systemName: item.icon)
                            .font(.system(size: 19, weight: .semibold))
                            .foregroundStyle(item.isReady ? tint : tint.opacity(0.62))
                    )
                if !item.isReady {
                    Circle().fill(Color(hex: 0x9CA3AF)).frame(width: 7, height: 7).offset(x: 1, y: -1)
                }
            }
            Text(item.title)
                .font(.system(size: 11, weight: item.isReady ? .semibold : .regular))
                .foregroundStyle(item.isReady ? .primary : .secondary)
                .lineLimit(1)
                .minimumScaleFactor(0.75)
        }
        .frame(maxWidth: .infinity)
        .contentShape(Rectangle())
    }
}

/// 尚未迁移到 iOS 的工具占位页。
struct ComingSoonView: View {
    @EnvironmentObject private var app: AppModel
    let title: String
    let icon: String
    let summary: String

    var body: some View {
        ZStack {
            AppBackdrop().ignoresSafeArea()
            VStack(spacing: 16) {
                IconBadge(icon: icon, color: app.accentColor, size: 78)
                Text(title).font(.system(size: 24, weight: .heavy, design: .rounded))
                Pill(text: "即将上线 · 正在适配 iOS 端", icon: "hammer.fill", color: Color(hex: 0xE8710A))
                Text(summary)
                    .font(.subheadline)
                    .foregroundStyle(.secondary)
                    .multilineTextAlignment(.center)
                    .lineSpacing(4)
                    .padding(.horizontal, 12)
                GlassCard(padding: 14) {
                    HStack(spacing: 10) {
                        Image(systemName: "info.circle.fill").foregroundStyle(app.accentColor)
                        Text("该功能在 Android 端已经上线。iOS 端会按「学业 → 生活 → 交通 → 校园服务 → 交流」的优先级逐步接入，已实现的协议解析与账号体系可以直接复用。")
                            .font(.caption)
                            .foregroundStyle(.secondary)
                            .fixedSize(horizontal: false, vertical: true)
                    }
                }
            }
            .padding(.horizontal, 24)
        }
        .navigationTitle(title)
        .navigationBarTitleDisplayMode(.inline)
        .toolbar(.visible, for: .navigationBar)
    }
}
