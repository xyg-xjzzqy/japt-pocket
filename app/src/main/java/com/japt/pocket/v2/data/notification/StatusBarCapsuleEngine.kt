package com.japt.pocket.v2.data.notification

import android.app.Notification
import android.os.Build
import android.os.Bundle
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject

/** 主流国产厂商胶囊与 Android 16 原生实时活动适配目标。 */
enum class CapsuleVendor(
    val displayNameZh: String,
    val capsuleNameZh: String,
) {
    XIAOMI_HYPEROS("小米 / 澎湃 OS", "小米超级岛"),
    VIVO_ORIGINOS("vivo / iQOO", "vivo 原子岛"),
    OPPO_COLOROS("OPPO / 一加 / 真我", "OPPO 流体云"),
    HONOR_MAGICOS("荣耀 MagicOS", "荣耀灵动胶囊"),
    ANDROID_NATIVE("Android 系统", "Android 实时胶囊"),
}

/** 支持状态栏胶囊展示的高频校园业务场景。 */
enum class CapsuleScenario(
    val key: String,
    val labelZh: String,
    val summaryZh: String,
) {
    CLASS("class", "上课实时胶囊", "课前倒计时与上课教室信息上岛，轻点直达课表"),
    EXAM("exam", "考试倒计时胶囊", "考前提醒与考场信息上岛，轻点直达考试页"),
    PARCEL("parcel", "取快递待取胶囊", "新到站取件码与驿站位置上岛，轻点直达取快递"),
}

data class StatusBarCapsuleSpec(
    val scenario: CapsuleScenario,
    val capsuleText: String,
    val badgeText: String,
    val title: String,
    val subtitle: String,
    val targetRoute: String,
    val accentColor: Int = APPLE_BLUE_INT,
    val ongoing: Boolean = true,
    val targetEpochMs: Long = 0L,
    val useChronometer: Boolean = false,
    val countDown: Boolean = false,
    val progressPercent: Int? = null,
    val timeoutMs: Long = DEFAULT_TIMEOUT_MS,
) {
    companion object {
        const val APPLE_BLUE_INT: Int = 0xFF0071E3.toInt()
        const val APPLE_RED_INT: Int = 0xFFFF3B30.toInt()
        const val DEFAULT_TIMEOUT_MS: Long = 45 * 60_000L
    }
}

/**
 * 厂商状态栏胶囊协议纯逻辑构造器（零 Android 强依赖，支持纯 JVM 单元测试）：
 * - 小米澎湃 OS 超级岛 / 焦点通知（miui.focus.param / miui.focus.ticker）
 * - vivo OriginOS 原子岛（vivo.notification.capsule.* / origin_island_param）
 * - OPPO ColorOS 流体云（oplus.notification.capsule.* / oplus_fluid_cloud_param）
 * - 荣耀 MagicOS 灵动胶囊（honor.capsule.* / magic_live_capsule_param）
 * - Android 16+ 原生实时胶囊（Promoted Notifications / shortCriticalText）全厂商通用兜底
 */
object StatusBarCapsuleProtocol {

    fun detectVendor(
        manufacturer: String = Build.MANUFACTURER.orEmpty(),
        brand: String = Build.BRAND.orEmpty(),
    ): CapsuleVendor {
        val raw = "$manufacturer $brand".lowercase()
        return when {
            "xiaomi" in raw || "redmi" in raw || "poco" in raw -> CapsuleVendor.XIAOMI_HYPEROS
            "vivo" in raw || "iqoo" in raw -> CapsuleVendor.VIVO_ORIGINOS
            "oppo" in raw || "oneplus" in raw || "realme" in raw -> CapsuleVendor.OPPO_COLOROS
            "honor" in raw -> CapsuleVendor.HONOR_MAGICOS
            else -> CapsuleVendor.ANDROID_NATIVE
        }
    }

    /** 胶囊槽位宽度极其克制：去掉换行并压缩至短文案，避免状态栏截断。 */
    fun compactCapsuleText(raw: String, maxChars: Int = 8): String {
        val clean = raw.replace(Regex("\\s+"), " ").trim()
        if (clean.isEmpty()) return "吉通"
        if (clean.length <= maxChars) return clean
        return clean.take(maxChars)
    }

    fun formatHexColor(argb: Int): String = String.format("#%06X", argb and 0xFFFFFF)

    /** 小米澎湃 OS 超级岛 / 焦点通知标准 JSON 载荷。 */
    fun buildXiaomiHyperOsFocusJson(spec: StatusBarCapsuleSpec): String {
        val pill = compactCapsuleText(spec.capsuleText, 7)
        val digit = compactCapsuleText(spec.badgeText.ifBlank { pill }, 6)
        val accentHex = formatHexColor(spec.accentColor)
        return buildJsonObject {
            put("protocol", 1)
            put("scene", "campus_${spec.scenario.key}")
            put("ticker", pill)
            put("enableFloat", true)
            put("updatable", true)
            put("islandFirstFloat", true)
            put("timeout", (spec.timeoutMs / 1_000L).coerceIn(60L, 6 * 3600L))
            putJsonObject("baseInfo") {
                put("type", 1)
                put("title", spec.title)
                put("content", spec.subtitle)
                put("subContent", spec.badgeText)
                put("colorTitle", accentHex)
            }
            putJsonObject("hintInfo") {
                put("type", 1)
                put("title", pill)
                put("content", spec.badgeText.ifBlank { spec.scenario.labelZh })
            }
            putJsonObject("island") {
                put("islandProperty", 1)
                put("highlightColor", accentHex)
                putJsonObject("bigIslandArea") {
                    putJsonObject("imageTextInfoLeft") {
                        put("type", 1)
                        putJsonObject("textInfo") {
                            put("title", pill)
                            put("showHighlightColor", true)
                        }
                    }
                    putJsonObject("sameWidthDigitInfo") {
                        put("digit", digit)
                        put("content", spec.title.take(12))
                        put("showHighlightColor", true)
                    }
                }
                putJsonObject("smallIslandArea") {
                    putJsonObject("combinePicInfo") {
                        put("title", pill)
                    }
                }
            }
        }.toString()
    }

    /** vivo OriginOS 原子岛 JSON 载荷。 */
    fun buildVivoOriginIslandJson(spec: StatusBarCapsuleSpec): String {
        val pill = compactCapsuleText(spec.capsuleText, 8)
        return buildJsonObject {
            put("version", 1)
            put("scene", spec.scenario.key)
            put("capsuleTitle", pill)
            put("capsuleSubTitle", compactCapsuleText(spec.badgeText, 8))
            put("cardTitle", spec.title)
            put("cardContent", spec.subtitle)
            put("bgColor", formatHexColor(spec.accentColor))
            put("contentColor", "#FFFFFF")
            put("ongoing", spec.ongoing)
            if (spec.targetEpochMs > 0L) put("targetTimeMs", spec.targetEpochMs)
            spec.progressPercent?.let { put("progress", it.coerceIn(0, 100)) }
        }.toString()
    }

    /** OPPO / 一加 / 真我 ColorOS 流体云 JSON 载荷。 */
    fun buildOppoFluidCloudJson(spec: StatusBarCapsuleSpec): String {
        val pill = compactCapsuleText(spec.capsuleText, 8)
        return buildJsonObject {
            put("protocol", 1)
            put("scene", "japt_${spec.scenario.key}")
            put("capsuleTitle", pill)
            put("capsuleContent", compactCapsuleText(spec.badgeText, 8))
            put("title", spec.title)
            put("content", spec.subtitle)
            put("bgColor", formatHexColor(spec.accentColor))
            put("textColor", "#FFFFFF")
            put("priority", 1)
            spec.progressPercent?.let { put("progress", it.coerceIn(0, 100)) }
        }.toString()
    }

    /** 荣耀 MagicOS 灵动胶囊 JSON 载荷。 */
    fun buildHonorMagicCapsuleJson(spec: StatusBarCapsuleSpec): String {
        val pill = compactCapsuleText(spec.capsuleText, 8)
        return buildJsonObject {
            put("protocol", 1)
            put("scene", spec.scenario.key)
            put("capsuleText", pill)
            put("capsuleSubText", compactCapsuleText(spec.badgeText, 8))
            put("title", spec.title)
            put("content", spec.subtitle)
            put("capsuleBgColor", formatHexColor(spec.accentColor))
            put("capsuleTextColor", "#FFFFFF")
            if (spec.targetEpochMs > 0L) put("targetTimeMs", spec.targetEpochMs)
            spec.progressPercent?.let { put("progress", it.coerceIn(0, 100)) }
        }.toString()
    }

    /** 生成待写入 Notification.extras 的厂商键值映射，便于单测验证每个厂商通道字段齐全。 */
    fun buildVendorExtrasMap(
        vendor: CapsuleVendor,
        spec: StatusBarCapsuleSpec,
    ): Map<String, Any> {
        val pill = compactCapsuleText(spec.capsuleText, 8)
        val sub = compactCapsuleText(spec.badgeText, 8)
        val hexBg = formatHexColor(spec.accentColor)
        val map = linkedMapOf<String, Any>(
            "android.requestPromotedOngoing" to true,
            "japt.capsule.vendor" to vendor.name,
            "japt.capsule.scenario" to spec.scenario.key,
        )
        when (vendor) {
            CapsuleVendor.XIAOMI_HYPEROS -> {
                map["miui.focus.enable"] = true
                map["miui.focus.ticker"] = pill
                map["miui.focus.param"] = buildXiaomiHyperOsFocusJson(spec)
            }
            CapsuleVendor.VIVO_ORIGINOS -> {
                map["notification.live.capsule"] = true
                map["origin_island_enabled"] = true
                map["vivo.notification.capsule.type"] = 1
                map["vivo.notification.capsule.title"] = pill
                map["vivo.notification.capsule.subTitle"] = sub
                map["vivo.notification.capsule.bgColor"] = hexBg
                map["vivo.notification.capsule.contentColor"] = "#FFFFFF"
                map["origin_island_param"] = buildVivoOriginIslandJson(spec)
            }
            CapsuleVendor.OPPO_COLOROS -> {
                map["oplus.notification.capsule.enable"] = true
                map["oplus.notification.capsule.title"] = pill
                map["oplus.notification.capsule.content"] = sub
                map["oplus.notification.capsule.bgColor"] = hexBg
                map["oplus.notification.capsule.textColor"] = "#FFFFFF"
                map["oplus_fluid_cloud_param"] = buildOppoFluidCloudJson(spec)
            }
            CapsuleVendor.HONOR_MAGICOS -> {
                map["honor.capsule.enable"] = true
                map["honor.capsule.title"] = pill
                map["honor.capsule.subTitle"] = sub
                map["honor.capsule.bgColor"] = hexBg
                map["honor.capsule.textColor"] = "#FFFFFF"
                map["magic_live_capsule_param"] = buildHonorMagicCapsuleJson(spec)
            }
            CapsuleVendor.ANDROID_NATIVE -> Unit
        }
        return map
    }

    /** 把实时胶囊协议与 Android 16 原生 Promoted Live Updates 属性注入 Notification.Builder。 */
    fun applyToBuilder(
        builder: Notification.Builder,
        spec: StatusBarCapsuleSpec,
        vendor: CapsuleVendor = detectVendor(),
        sdkInt: Int = Build.VERSION.SDK_INT,
    ) {
        val extras = Bundle()
        buildVendorExtrasMap(vendor, spec).forEach { (k, v) ->
            when (v) {
                is Boolean -> extras.putBoolean(k, v)
                is Int -> extras.putInt(k, v)
                is Long -> extras.putLong(k, v)
                is String -> extras.putString(k, v)
            }
        }
        builder
            .setColor(spec.accentColor)
            .setColorized(true)
            .setOngoing(spec.ongoing)
            .setOnlyAlertOnce(true)
            .addExtras(extras)

        if (spec.timeoutMs > 0L) {
            builder.setTimeoutAfter(spec.timeoutMs)
        }
        if (spec.targetEpochMs > 0L) {
            builder.setWhen(spec.targetEpochMs)
            builder.setShowWhen(true)
            if (spec.useChronometer) {
                builder.setUsesChronometer(true)
                builder.setChronometerCountDown(spec.countDown)
            }
        }
        spec.progressPercent?.let { pct ->
            builder.setProgress(100, pct.coerceIn(0, 100), false)
        }

        // Android 16 (API 36+) 原生状态栏实时胶囊（Promoted Notifications / Live Updates）。
        if (sdkInt >= 36) {
            val pill = compactCapsuleText(spec.capsuleText, 7)
            runCatching {
                builder.javaClass.getMethod("setShortCriticalText", String::class.java)
                    .invoke(builder, pill)
            }
            runCatching {
                builder.javaClass.getMethod("setRequestPromotedOngoing", Boolean::class.javaPrimitiveType)
                    .invoke(builder, true)
            }
        }
    }
}
