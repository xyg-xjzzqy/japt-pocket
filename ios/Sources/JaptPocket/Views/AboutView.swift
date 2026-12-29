import SwiftUI

struct AboutView: View {
    @EnvironmentObject private var app: AppModel

    var body: some View {
        ZStack {
            AppBackdrop().ignoresSafeArea()
            ScrollView {
                VStack(spacing: 16) {
                    header
                    techCard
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

    private var techCard: some View {
        GlassCard(padding: 16, cornerRadius: 24) {
            VStack(alignment: .leading, spacing: 8) {
                Text("技术栈").font(.subheadline.weight(.bold))
                Text("Swift · SwiftUI · URLSession · CryptoKit · CoreBluetooth · AVFoundation · WebKit · xtool")
                    .font(.footnote)
                    .foregroundStyle(.secondary)
                    .lineSpacing(3)
            }
            .frame(maxWidth: .infinity, alignment: .leading)
        }
    }
}
