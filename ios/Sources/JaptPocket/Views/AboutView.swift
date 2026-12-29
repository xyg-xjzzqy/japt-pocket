import SwiftUI

struct AboutView: View {
    @EnvironmentObject private var app: AppModel

    var body: some View {
        ZStack {
            AppBackdrop().ignoresSafeArea()
            ScrollView {
                VStack(spacing: 16) {
                    header
                    infoCard
                    techCard
                    footer
                }
                .padding(.horizontal, 18)
                .padding(.top, 10)
                .padding(.bottom, 30)
            }
        }
        .navigationTitle("关于")
        .navigationBarTitleDisplayMode(.inline)
        .toolbar(.visible, for: .navigationBar)
    }

    private var header: some View {
        VStack(spacing: 10) {
            Image(systemName: "graduationcap.fill")
                .font(.system(size: 34, weight: .semibold))
                .foregroundStyle(.white)
                .frame(width: 82, height: 82)
                .background(
                    RoundedRectangle(cornerRadius: 24, style: .continuous)
                        .fill(LinearGradient(colors: [app.accentColor, Color(hex: 0x7C67D9)], startPoint: .topLeading, endPoint: .bottomTrailing))
                )
                .overlay(RoundedRectangle(cornerRadius: 24, style: .continuous).strokeBorder(.white.opacity(0.25), lineWidth: 1))
                .shadow(color: app.accentColor.opacity(0.35), radius: 16, x: 0, y: 8)
            Text(SchoolConfig.appDisplayName).font(.system(size: 26, weight: .heavy, design: .rounded))
            Text("v\(SchoolConfig.appVersionName) (\(SchoolConfig.appVersionCode)) · 作者：\(SchoolConfig.appAuthor)")
                .font(.footnote).foregroundStyle(.secondary)
        }
        .padding(.top, 4)
    }

    private var infoCard: some View {
        GlassCard(padding: 16, cornerRadius: 24) {
            VStack(alignment: .leading, spacing: 8) {
                Text("面向吉安职业技术学院学生的校园生活客户端").font(.subheadline.weight(.semibold))
                Text("提供统一身份认证、课表与上课提醒、成绩与绩点、考试安排、空教室、图书馆、官网通知、校园卡与吉职码、宿舍水电、趣智热水、胖乖生活、后勤报修、失物二手、办事大厅、学生请假、志愿服务、12306 火车票与校园聊天室。")
                    .font(.footnote)
                    .foregroundStyle(.secondary)
                    .lineSpacing(3)
            }
        }
    }

    private var techCard: some View {
        GlassCard(padding: 16, cornerRadius: 24) {
            VStack(alignment: .leading, spacing: 10) {
                Text("技术栈").font(.subheadline.weight(.bold))
                Text("Swift · SwiftUI · URLSession · CryptoKit · CoreBluetooth · AVFoundation · Keychain · xtool")
                    .font(.footnote)
                    .foregroundStyle(.secondary)
                    .lineSpacing(3)
                Divider().opacity(0.5)
                Text("致谢与声明").font(.subheadline.weight(.bold))
                Text("本项目使用开源工具链 xtool 跨平台构建，数据直连学校及对应服务接口，凭据仅加密保存在本机系统钥匙串。")
                    .font(.footnote)
                    .foregroundStyle(.secondary)
                    .lineSpacing(3)
            }
        }
    }

    private var footer: some View {
        VStack(spacing: 4) {
            Text("\(SchoolConfig.appDisplayName) · 作者：\(SchoolConfig.appAuthor)").font(.caption2).foregroundStyle(.tertiary)
            Text("校园生活辅助工具 · 请遵守学校信息系统使用规范").font(.caption2).foregroundStyle(.tertiary)
        }
        .padding(.top, 4)
    }
}
