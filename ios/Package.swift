// swift-tools-version: 6.0
import PackageDescription

let package = Package(
    name: "JaptPocket",
    platforms: [
        .iOS(.v17),
    ],
    products: [
        // xtool 要求：恰好一个 library product 作为主 App
        .library(
            name: "JaptPocket",
            targets: ["JaptPocket"]
        ),
    ],
    targets: [
        .target(
            name: "JaptPocket",
            path: "Sources/JaptPocket",
            linkerSettings: [
                // 让 LC_BUILD_VERSION.sdk 记录为 27.1（而 minos 仍为 17.0），
                // iOS 26+ 才会把 App 当作新 SDK 构建并启用系统 Liquid Glass 外观（悬浮底部导航栏等）。
                .unsafeFlags(["-Xlinker", "-platform_version", "-Xlinker", "ios", "-Xlinker", "17.0", "-Xlinker", "27.1.0"]),
            ]
        ),
    ],
    swiftLanguageModes: [.v5]
)
