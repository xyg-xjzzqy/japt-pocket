import SwiftUI

extension Color {
    init(hex: UInt32, alpha: Double = 1.0) {
        let r = Double((hex >> 16) & 0xFF) / 255.0
        let g = Double((hex >> 8) & 0xFF) / 255.0
        let b = Double(hex & 0xFF) / 255.0
        self.init(.sRGB, red: r, green: g, blue: b, opacity: alpha)
    }
}

enum Appearance {
    static func colorScheme(for darkMode: String) -> ColorScheme? {
        switch darkMode {
        case "light": return .light
        case "dark": return .dark
        default: return nil
        }
    }

    /// 课程色环（12 种高区分度明快色，与 Android 端 CoursePalette 相同色值）。
    static let coursePalette: [UInt32] = [
        0x2563EB, 0xEA580C, 0x059669, 0x7C3AED, 0xE11D48, 0x0891B2,
        0xD97706, 0x4F46E5, 0xC026D3, 0x16A34A, 0x0284C7, 0xB45309,
    ]

    static func courseColor(_ course: Course) -> Color {
        var hash: UInt64 = 5381
        for scalar in course.name.unicodeScalars {
            hash = (hash &* 33) &+ UInt64(scalar.value)
        }
        let idx = Int(hash % UInt64(coursePalette.count))
        return Color(hex: coursePalette[idx])
    }
}

/// 全局背景：Apple 灰（浅色 #F5F5F7 / 深色纯黑）+ 低饱和极光氛围层。
/// 上面的玻璃控件透过折射/材质读取这些色彩，避免玻璃退化成灰色块。
struct AppBackdrop: View {
    @EnvironmentObject private var app: AppModel
    @Environment(\.colorScheme) private var scheme

    var body: some View {
        ZStack {
            (scheme == .dark ? Color.black : Color(hex: 0xF5F5F7))
            GeometryReader { geo in
                let w = geo.size.width
                let h = geo.size.height
                // 主色光晕（右上）
                Circle()
                    .fill(app.accentColor.opacity(scheme == .dark ? 0.42 : 0.26))
                    .frame(width: w * 1.05, height: w * 1.05)
                    .blur(radius: 110)
                    .position(x: w * 0.92, y: h * 0.06)
                // 紫调光晕（左中）
                Circle()
                    .fill(Color(hex: 0x7C67D9).opacity(scheme == .dark ? 0.30 : 0.16))
                    .frame(width: w * 0.95, height: w * 0.95)
                    .blur(radius: 120)
                    .position(x: w * 0.05, y: h * 0.42)
                // 青调光晕（右下）
                Circle()
                    .fill(Color(hex: 0x00A896).opacity(scheme == .dark ? 0.22 : 0.12))
                    .frame(width: w * 0.85, height: w * 0.85)
                    .blur(radius: 120)
                    .position(x: w * 0.86, y: h * 0.88)
                // 顶部环境高光
                RadialGradient(
                    colors: [Color.white.opacity(scheme == .dark ? 0.07 : 0.55), Color.white.opacity(0)],
                    center: .top, startRadius: 10, endRadius: h * 0.45
                )
            }
        }
        .ignoresSafeArea()
    }
}

/// 卡片容器：液态玻璃（iOS 26 原生 Glass / 旧系统材质回退）或简约 Miuix 纯色圆角卡片。
struct GlassCard<Content: View>: View {
    var padding: CGFloat = 18
    var cornerRadius: CGFloat = 24
    @ViewBuilder var content: () -> Content

    var body: some View {
        content()
            .padding(padding)
            .frame(maxWidth: .infinity, alignment: .leading)
            .background {
                GlassSurface(shape: RoundedRectangle(cornerRadius: cornerRadius, style: .continuous))
            }
    }
}

/// 小胶囊标签。
struct Pill: View {
    let text: String
    var icon: String? = nil
    var color: Color = .accentColor
    var filled: Bool = false

    var body: some View {
        HStack(spacing: 4) {
            if let icon { Image(systemName: icon).font(.system(size: 10, weight: .semibold)) }
            Text(text).font(.system(size: 12, weight: .semibold)).lineLimit(1)
        }
        .foregroundStyle(filled ? Color.white : color)
        .padding(.horizontal, 9)
        .padding(.vertical, 4)
        .background {
            if filled {
                Capsule(style: .continuous)
                    .fill(LinearGradient(colors: [color, color.opacity(0.80)], startPoint: .top, endPoint: .bottom))
                    .overlay(Capsule(style: .continuous).strokeBorder(Color.white.opacity(0.30), lineWidth: 0.6))
            } else {
                Capsule(style: .continuous)
                    .fill(color.opacity(0.14))
                    .overlay(Capsule(style: .continuous).strokeBorder(color.opacity(0.22), lineWidth: 0.6))
            }
        }
    }
}

/// 分组标题。
struct SectionHeader: View {
    let title: String
    var trailing: String? = nil
    var body: some View {
        HStack(alignment: .firstTextBaseline) {
            Text(title).font(.system(size: 19, weight: .bold, design: .rounded))
            Spacer()
            if let trailing {
                Text(trailing).font(.footnote).foregroundStyle(.secondary)
            }
        }
    }
}

/// 圆形图标底座：强调色渐变 + 顶部高光描边。
struct IconBadge: View {
    let icon: String
    var color: Color = .accentColor
    var size: CGFloat = 44
    var body: some View {
        Image(systemName: icon)
            .font(.system(size: size * 0.42, weight: .semibold))
            .foregroundStyle(color)
            .frame(width: size, height: size)
            .background {
                Circle()
                    .fill(
                        LinearGradient(
                            colors: [color.opacity(0.26), color.opacity(0.09)],
                            startPoint: .topLeading, endPoint: .bottomTrailing
                        )
                    )
                    .overlay(
                        Circle().strokeBorder(
                            LinearGradient(
                                colors: [Color.white.opacity(0.55), Color.white.opacity(0.02)],
                                startPoint: .topLeading, endPoint: .bottomTrailing
                            ),
                            lineWidth: 0.8
                        )
                    )
            }
    }
}

/// 主按钮：强调色渐变玻璃胶囊（顶部高光 + 底部投影）。
struct PrimaryButtonStyle: ButtonStyle {
    var color: Color = .accentColor
    func makeBody(configuration: Configuration) -> some View {
        configuration.label
            .font(.system(size: 16, weight: .semibold))
            .foregroundStyle(.white)
            .frame(maxWidth: .infinity)
            .padding(.vertical, 14)
            .background {
                RoundedRectangle(cornerRadius: 18, style: .continuous)
                    .fill(
                        LinearGradient(
                            colors: [color.opacity(configuration.isPressed ? 0.75 : 1.0), color.opacity(configuration.isPressed ? 0.60 : 0.80)],
                            startPoint: .top, endPoint: .bottom
                        )
                    )
                    .overlay(
                        RoundedRectangle(cornerRadius: 18, style: .continuous)
                            .strokeBorder(
                                LinearGradient(
                                    colors: [Color.white.opacity(0.50), Color.white.opacity(0.06)],
                                    startPoint: .top, endPoint: .bottom
                                ),
                                lineWidth: 0.9
                            )
                    )
                    .shadow(color: color.opacity(configuration.isPressed ? 0.15 : 0.35), radius: 12, x: 0, y: 6)
            }
            .scaleEffect(configuration.isPressed ? 0.975 : 1.0)
            .animation(.easeOut(duration: 0.15), value: configuration.isPressed)
    }
}
