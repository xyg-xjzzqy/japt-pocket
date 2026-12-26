package com.japt.pocket.v2.core.designsystem

/**
 * 界面选项的纯展示契约。放在 core.designsystem，供外观层和偏好持久化层共同使用；
 * 数据层可以依赖它，它不能反向依赖 DataStore 或任何 data 包。
 */
interface LabeledEnum {
    val labelZh: String
}

enum class DarkMode(override val labelZh: String) : LabeledEnum {
    SYSTEM("跟随系统"),
    LIGHT("浅色"),
    DARK("深色"),
}

enum class VisualStyle(override val labelZh: String) : LabeledEnum {
    MIUIX("简约 Miuix"),
    LIQUID_GLASS("液态玻璃"),
}

enum class GlassMaterialMode(override val labelZh: String) : LabeledEnum {
    REGULAR("标准 Regular"),
    CLEAR("清透 Clear"),
}

enum class ThemePreset(val seedArgb: Int?, override val labelZh: String) : LabeledEnum {
    DYNAMIC(null, "跟随壁纸"),
    BLUE(0xFF1A73E8.toInt(), "晴空蓝"),
    TEAL(0xFF00838F.toInt(), "青瓷"),
    GREEN(0xFF2E7D32.toInt(), "森绿"),
    PURPLE(0xFF6750A4.toInt(), "鸢尾紫"),
    AMBER(0xFFE8710A.toInt(), "暖杏橙"),
    PINK(0xFFD81B60.toInt(), "山茶粉"),
    GRAPHITE(0xFF546E7A.toInt(), "石墨灰"),
    MINT(0xFF00A896.toInt(), "薄荷海盐"),
    LAVENDER(0xFF7C67D9.toInt(), "雾霭薰衣草"),
    CORAL(0xFFEC6A5E.toInt(), "珊瑚晚霞"),
    MATCHA(0xFF7A9A4E.toInt(), "抹茶拿铁"),
}
