import SwiftUI
import UIKit

/// 官方入口降级跳转器（与 Android 端保持一致体验）：
/// - 微信/支付宝小程序：一键复制名称 + 拉起 `weixin://` / `alipays://` + 顶部胶囊 Toast 提示；
/// - 网页 URL：校验严格 HTTPS 后直接用系统 Safari 打开。
@MainActor
enum ControlPlaneFallbackLauncher {
    static func launch(_ action: ControlPlaneFallbackAction, toast: (String) -> Void) {
        let target = action.target.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !target.isEmpty else { return }
        switch action.type {
        case .wechatMiniprogram:
            UIPasteboard.general.string = target
            openScheme("weixin://", target: target, appName: "微信", toast: toast)
        case .alipayMiniprogram:
            UIPasteboard.general.string = target
            openScheme("alipays://", target: target, appName: "支付宝", toast: toast)
        case .url:
            guard ControlPlaneEvaluator.isValidHttpsUrl(target), let url = URL(string: target) else {
                toast("官方链接格式无效")
                return
            }
            UIApplication.shared.open(url)
        case .none:
            break
        }
    }

    private static func openScheme(_ scheme: String, target: String, appName: String, toast: (String) -> Void) {
        guard let url = URL(string: scheme) else {
            toast("已复制「\(target)」，请手动打开\(appName)搜索")
            return
        }
        if UIApplication.shared.canOpenURL(url) {
            toast("已复制「\(target)」，正在打开\(appName)，粘贴搜索即可使用")
            UIApplication.shared.open(url)
        } else {
            toast("已复制「\(target)」，未检测到\(appName)，请手动打开搜索")
        }
    }
}

/// 单模块路由熔断护栏视图：
/// - `fallback_only` / `disabled` / 版本过旧：展示 Apple 风格护栏页与一键跳官方入口；
/// - `degraded`：在页面顶部叠加非阻塞提醒横幅；
/// - `enabled`：直接渲染业务视图，零额外层级。
struct ControlPlaneRouteGate<Content: View>: View {
    @EnvironmentObject private var app: AppModel
    @Environment(\.dismiss) private var dismiss
    let moduleId: String
    @ViewBuilder let content: () -> Content

    var body: some View {
        let policy = app.controlPlanePolicy(for: moduleId)
        if policy.isRouteBlocked {
            ControlPlaneGuardScreen(
                policy: policy,
                onFallback: policy.effectiveStatus == .disabled || !policy.fallbackAction.isAvailable ? nil : {
                    ControlPlaneFallbackLauncher.launch(policy.fallbackAction) { msg in app.toast(msg) }
                },
                onRetry: {
                    app.toast("正在重新同步服务状态…")
                    Task { await app.refreshControlPlane(force: true) }
                },
                onBack: { dismiss() }
            )
        } else if policy.isDegraded {
            VStack(spacing: 0) {
                ControlPlaneDegradedBanner(
                    badge: "\(policy.moduleName) · 降级提示",
                    message: policy.notice.isEmpty ? "当前第三方接口波动，如操作异常可切换官方入口" : policy.notice,
                    actionLabel: policy.fallbackAction.isAvailable ? "官方入口" : nil,
                    onAction: policy.fallbackAction.isAvailable ? {
                        ControlPlaneFallbackLauncher.launch(policy.fallbackAction) { msg in app.toast(msg) }
                    } : nil
                )
                .padding(.horizontal, 16)
                .padding(.top, 8)
                .padding(.bottom, 4)
                content()
            }
        } else {
            content()
        }
    }
}

/// 快递四平台聚合路由护栏：
/// - 四大平台全部被熔断时展示整页护栏；
/// - 仅部分平台异常时展示顶部非阻塞提示条，正常平台仍可照常刷新与取件。
struct ControlPlaneParcelRouteGate<Content: View>: View {
    @EnvironmentObject private var app: AppModel
    @Environment(\.dismiss) private var dismiss
    @ViewBuilder let content: () -> Content

    var body: some View {
        let policies = ControlPlaneModuleIds.allParcelIds.map { app.controlPlanePolicy(for: $0) }
        let allBlocked = policies.allSatisfy(\.isRouteBlocked)
        let affected = policies.filter { $0.isRouteBlocked || $0.isDegraded }

        if allBlocked {
            let allDisabled = policies.allSatisfy { $0.effectiveStatus == .disabled }
            let notice = policies.first(where: { !$0.notice.isEmpty })?.notice
                ?? "快递平台接口维护中，请暂用对应官方小程序或 App 查看取件码"
            let synthetic = EffectiveModulePolicy(
                moduleId: "parcel",
                moduleName: "取快递",
                tier: .express,
                effectiveStatus: allDisabled ? .disabled : .fallbackOnly,
                allowNativeWrite: false,
                notice: notice,
                minIosBuild: 1,
                fallbackAction: ControlPlaneFallbackAction(),
                allowedHosts: [],
                endpoints: [:],
                versionBlocked: false
            )
            ControlPlaneGuardScreen(
                policy: synthetic,
                onFallback: nil,
                onRetry: {
                    app.toast("正在重新同步服务状态…")
                    Task { await app.refreshControlPlane(force: true) }
                },
                onBack: { dismiss() }
            )
        } else if !affected.isEmpty {
            let summary = affected.map { p -> String in
                let shortName = p.moduleName.replacingOccurrences(of: "快递 · ", with: "")
                let tag = p.isRouteBlocked ? "已暂停" : "波动"
                let detail = p.notice.isEmpty ? "" : "（\(p.notice)）"
                return "\(shortName)\(tag)\(detail)"
            }.joined(separator: "；")
            VStack(spacing: 0) {
                ControlPlaneDegradedBanner(
                    badge: "部分快递通道状态提示",
                    message: summary,
                    actionLabel: nil,
                    onAction: nil
                )
                .padding(.horizontal, 16)
                .padding(.top, 8)
                .padding(.bottom, 4)
                content()
            }
        } else {
            content()
        }
    }
}

/// Apple 风格模块熔断护栏页。
struct ControlPlaneGuardScreen: View {
    @EnvironmentObject private var app: AppModel
    let policy: EffectiveModulePolicy
    let onFallback: (() -> Void)?
    let onRetry: () -> Void
    let onBack: () -> Void

    private var isDisabled: Bool { policy.effectiveStatus == .disabled }
    private var tint: Color { isDisabled ? Color(hex: 0xFF3B30) : app.accentColor }

    private var statusBadge: String {
        if policy.versionBlocked { return "需更新版本" }
        return isDisabled ? "服务暂停" : "官方兜底"
    }

    private var fallbackButtonLabel: String {
        let custom = policy.fallbackAction.label.trimmingCharacters(in: .whitespacesAndNewlines)
        if !custom.isEmpty { return custom }
        switch policy.fallbackAction.type {
        case .wechatMiniprogram: return "打开微信「\(policy.fallbackAction.target)」小程序"
        case .alipayMiniprogram: return "打开支付宝「\(policy.fallbackAction.target)」小程序"
        case .url: return "前往官方页面"
        case .none: return ""
        }
    }

    var body: some View {
        ZStack {
            AppBackdrop().ignoresSafeArea()
            VStack(spacing: 20) {
                Spacer(minLength: 16)
                GlassCard(padding: 24, cornerRadius: 26) {
                    VStack(spacing: 14) {
                        IconBadge(
                            icon: isDisabled ? "nosign" : "arrow.up.right.square.fill",
                            color: tint,
                            size: 56
                        )
                        Pill(text: statusBadge, color: tint)
                        Text(isDisabled ? "\(policy.moduleName)暂停服务" : "请使用官方入口")
                            .font(.title3.weight(.bold))
                            .multilineTextAlignment(.center)
                        Text(policy.blockedDisplayMessage)
                            .font(.subheadline)
                            .foregroundStyle(.secondary)
                            .multilineTextAlignment(.center)
                            .lineSpacing(4)
                            .fixedSize(horizontal: false, vertical: true)

                        if let onFallback, !fallbackButtonLabel.isEmpty {
                            Button(fallbackButtonLabel) {
                                UIImpactFeedbackGenerator(style: .medium).impactOccurred()
                                onFallback()
                            }
                            .buttonStyle(PrimaryButtonStyle(color: app.accentColor))
                            .padding(.top, 8)
                        }

                        HStack(spacing: 10) {
                            Button {
                                onRetry()
                            } label: {
                                Text("重新检查")
                                    .font(.subheadline.weight(.semibold))
                                    .frame(maxWidth: .infinity)
                                    .padding(.vertical, 12)
                                    .background(Color.primary.opacity(0.06), in: Capsule())
                            }
                            .buttonStyle(.plain)

                            Button {
                                onBack()
                            } label: {
                                Text("返回")
                                    .font(.subheadline.weight(.semibold))
                                    .frame(maxWidth: .infinity)
                                    .padding(.vertical, 12)
                                    .background(Color.primary.opacity(0.06), in: Capsule())
                            }
                            .buttonStyle(.plain)
                        }
                        .padding(.top, 4)
                    }
                    .frame(maxWidth: .infinity)
                }
                .padding(.horizontal, 20)
                Spacer(minLength: 24)
            }
        }
        .navigationTitle(policy.moduleName)
        .navigationBarTitleDisplayMode(.inline)
    }
}

/// Apple 风格非阻塞状态横幅（用于模块 `degraded` 与首页 `globalNotice`）。
struct ControlPlaneDegradedBanner: View {
    @EnvironmentObject private var app: AppModel
    let badge: String
    let message: String
    let actionLabel: String?
    let onAction: (() -> Void)?

    private let amber = Color(hex: 0xE8710A)

    var body: some View {
        let trimmed = message.trimmingCharacters(in: .whitespacesAndNewlines)
        if !trimmed.isEmpty {
            GlassCard(padding: 12, cornerRadius: 20) {
                HStack(spacing: 10) {
                    IconBadge(icon: "exclamationmark.triangle.fill", color: amber, size: 32)
                    VStack(alignment: .leading, spacing: 2) {
                        Text(badge)
                            .font(.caption2.weight(.bold))
                            .foregroundStyle(amber)
                        Text(trimmed)
                            .font(.caption)
                            .foregroundStyle(.primary)
                            .lineLimit(3)
                            .fixedSize(horizontal: false, vertical: true)
                    }
                    Spacer(minLength: 4)
                    if let actionLabel, !actionLabel.isEmpty, let onAction {
                        Button(actionLabel) {
                            onAction()
                        }
                        .font(.caption.weight(.semibold))
                        .foregroundStyle(app.accentColor)
                        .buttonStyle(.plain)
                    }
                }
            }
        }
    }
}
