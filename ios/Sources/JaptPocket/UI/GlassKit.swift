import SwiftUI

// MARK: - 液态玻璃表面（四态：iOS 26 原生 Glass / 旧系统材质 / 降低透明度实色 / 简约 Miuix 实色）

/// 统一玻璃背景组件。
/// - iOS 26+（液态玻璃风格且未开启「降低透明度」）：原生 `glassEffect`（SwiftUICore Glass）
/// - iOS 17–25：`ultraThinMaterial / thinMaterial` + 高光描边回退
/// - 降低透明度：实色底
/// - 简约 Miuix 风格：纯色圆角卡片
struct GlassSurface<S: InsettableShape>: View {
    @EnvironmentObject private var app: AppModel
    @Environment(\.colorScheme) private var scheme
    @Environment(\.accessibilityReduceTransparency) private var reduceTransparency

    let shape: S
    var tint: Color? = nil
    var interactive: Bool = false
    var clear: Bool = false

    var body: some View {
        Group {
            if app.visualStyleIsGlass {
                if reduceTransparency {
                    reducedBackground
                } else if #available(iOS 26.0, *) {
                    nativeGlass
                } else {
                    legacyGlass
                }
            } else {
                shape.fill(Color(uiColor: .secondarySystemGroupedBackground))
            }
        }
    }

    @available(iOS 26.0, *)
    private var nativeGlass: some View {
        var glass: Glass = clear ? .clear : .regular
        if let tint { glass = glass.tint(tint) }
        if interactive { glass = glass.interactive() }
        return Color.clear.glassEffect(glass, in: shape)
    }

    /// 旧系统（iOS 17–25）回退：材质 + 顶部高光 + 底部暗边。
    private var legacyGlass: some View {
        ZStack {
            if clear {
                shape.fill(.ultraThinMaterial)
            } else {
                shape.fill(.thinMaterial)
            }
            shape.fill(Color.white.opacity(scheme == .dark ? 0.045 : 0.20))
            if let tint {
                shape.fill(tint.opacity(scheme == .dark ? 0.24 : 0.13))
            }
            shape.strokeBorder(
                LinearGradient(
                    colors: [
                        Color.white.opacity(scheme == .dark ? 0.38 : 0.80),
                        Color.white.opacity(0.05),
                        Color.white.opacity(scheme == .dark ? 0.16 : 0.30),
                    ],
                    startPoint: .topLeading,
                    endPoint: .bottomTrailing
                ),
                lineWidth: 1
            )
            shape.strokeBorder(Color.black.opacity(scheme == .dark ? 0.35 : 0.06), lineWidth: 0.5)
        }
        .shadow(color: Color.black.opacity(scheme == .dark ? 0.38 : 0.09), radius: 16, x: 0, y: 8)
    }

    private var reducedBackground: some View {
        ZStack {
            shape.fill(scheme == .dark ? Color(uiColor: .secondarySystemGroupedBackground) : Color.white.opacity(0.96))
            if let tint { shape.fill(tint.opacity(scheme == .dark ? 0.18 : 0.10)) }
            shape.strokeBorder(Color.primary.opacity(0.12), lineWidth: 0.5)
        }
    }
}

// MARK: - 液态分段控件

/// 玻璃轨道 + 强调色滑动胶囊的 segmented control（替换系统灰底分段控件）。
struct LiquidSegmentedControl<Option: Hashable>: View {
    @EnvironmentObject private var app: AppModel
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @Namespace private var ns

    let options: [(value: Option, label: String)]
    @Binding var selection: Option

    var body: some View {
        HStack(spacing: 2) {
            ForEach(Array(options.enumerated()), id: \.offset) { _, option in
                let isOn = option.value == selection
                Button {
                    guard !isOn else { return }
                    UIImpactFeedbackGenerator(style: .light).impactOccurred()
                    withAnimation(reduceMotion ? nil : .spring(response: 0.32, dampingFraction: 0.78)) {
                        selection = option.value
                    }
                } label: {
                    Text(option.label)
                        .font(.system(size: 13, weight: isOn ? .bold : .medium))
                        .foregroundStyle(isOn ? Color.white : Color.secondary)
                        .lineLimit(1)
                        .minimumScaleFactor(0.8)
                        .frame(maxWidth: .infinity)
                        .frame(height: 32)
                        .background {
                            if isOn {
                                Capsule(style: .continuous)
                                    .fill(
                                        LinearGradient(
                                            colors: [app.accentColor, app.accentColor.opacity(0.78)],
                                            startPoint: .top, endPoint: .bottom
                                        )
                                    )
                                    .overlay(Capsule(style: .continuous).strokeBorder(Color.white.opacity(0.38), lineWidth: 0.7))
                                    .shadow(color: app.accentColor.opacity(0.35), radius: 6, x: 0, y: 3)
                                    .matchedGeometryEffect(id: "liquidSegmentedSelection", in: ns)
                            }
                        }
                        .contentShape(Capsule())
                }
                .buttonStyle(.plain)
                .accessibilityAddTraits(isOn ? [.isSelected, .isButton] : .isButton)
            }
        }
        .padding(3)
        .background {
            GlassSurface(shape: Capsule(style: .continuous), clear: true)
        }
    }
}

// MARK: - 通用小组件

/// 带图标的小标签（状态胶囊）。
struct GlassTag: View {
    let text: String
    var icon: String? = nil
    var color: Color = .accentColor

    var body: some View {
        HStack(spacing: 4) {
            if let icon { Image(systemName: icon).font(.system(size: 10, weight: .semibold)) }
            Text(text).font(.system(size: 12, weight: .semibold)).lineLimit(1)
        }
        .foregroundStyle(color)
        .padding(.horizontal, 9)
        .padding(.vertical, 4)
        .background(Capsule(style: .continuous).fill(color.opacity(0.14)))
        .overlay(Capsule(style: .continuous).strokeBorder(color.opacity(0.22), lineWidth: 0.6))
    }
}

/// 圆形描边减号/加号按钮（液态玻璃步进器使用）。
struct GlassStepButton: View {
    let systemName: String
    var enabled: Bool = true
    let action: () -> Void

    var body: some View {
        Button(action: action) {
            Image(systemName: systemName)
                .font(.system(size: 13, weight: .bold))
                .frame(width: 30, height: 30)
                .contentShape(Circle())
        }
        .buttonStyle(.plain)
        .background { GlassSurface(shape: Circle(), interactive: true, clear: true) }
        .opacity(enabled ? 1 : 0.35)
        .disabled(!enabled)
    }
}
