package com.japt.pocket.v2.domain.parcel

import com.aggapp.core.model.Credential
import com.aggapp.core.model.ExpressItem
import com.aggapp.core.model.ExpressStatus
import com.aggapp.core.model.Platform

/**
 * 取件码清洗：空白、脱敏占位（***）以及平台返回的中文提示文案都不是可用取件码。
 * 真正的取件/出库码是可由 CODE_128 承载的可见 ASCII 字符串，例如 `5-1-203`、`A12-3456`。
 */
object ParcelPickupPolicy {
    private const val MASKED = "***"

    /** 任何包含 *** 的占位、控制字符或非 ASCII 文案都不能当取件码展示或绘制条码。 */
    fun usableCode(raw: String?): String? =
        raw?.trim()?.takeIf { code ->
            code.isNotEmpty() &&
                MASKED !in code &&
                code.all { ch -> ch.code in 0x20..0x7E }
        }

    /**
     * 平台有时把“取件码已过期，请重新获取”“取件出示单号后五位…”直接放在取件码字段。
     * 这类文案不能伪装成条码，但应原样作为提示展示，方便用户判断需要重新获取或人工取件。
     */
    fun unavailableNotice(raw: String?): String? {
        val text = raw?.trim()?.takeIf { it.isNotEmpty() && it.any { ch -> ch.code > 0x7E } } ?: return null
        return "平台提示：${text.take(80)}"
    }
}

/** 列表去重、合并、状态分组、选中过滤的纯函数。 */
object ParcelMergePolicy {

    /**
     * 去重键：同平台 + 运单号（缺失时退回平台内 id）。
     * 运单号为空的校园件用 id 作为稳定键；两者皆空的条目无法定位，返回 null 由调用方丢弃。
     */
    fun keyOf(item: ExpressItem): String? {
        val identity = item.trackingNo?.trim()?.takeIf { it.isNotEmpty() }
            ?: item.id.trim().takeIf { it.isNotEmpty() }
            ?: return null
        return "${item.platform.name}:$identity"
    }

    /** 合并同一条目的两个副本：先到者优先，后者只补空字段；取件码优先取可用值。 */
    fun merge(first: ExpressItem, second: ExpressItem): ExpressItem = first.copy(
        id = first.id.takeIf { it.isNotBlank() } ?: second.id,
        station = first.station.takeIf { it.isNotBlank() } ?: second.station,
        stationAddress = first.stationAddress?.takeIf { it.isNotBlank() } ?: second.stationAddress,
        trackingNo = first.trackingNo?.takeIf { it.isNotBlank() } ?: second.trackingNo,
        pickupCode = ParcelPickupPolicy.usableCode(first.pickupCode) ?: ParcelPickupPolicy.usableCode(second.pickupCode),
        pickupCodeSource = first.pickupCodeSource ?: second.pickupCodeSource,
        summary = first.summary?.takeIf { it.isNotBlank() } ?: second.summary,
        imageUrl = first.imageUrl?.takeIf { it.isNotBlank() } ?: second.imageUrl,
        status = mergeStatus(first.status, second.status),
        arrivedAt = first.arrivedAt ?: second.arrivedAt,
        fetchDeadline = first.fetchDeadline ?: second.fetchDeadline,
        raw = first.raw?.takeIf { it.isNotBlank() } ?: second.raw,
    )

    /**
     * 状态合并：任一来源已签收即签收；任一来源已在站待取即待取（在站实况优先于运输中）；
     * 其次运输中 > 超时 > 未知。
     */
    fun mergeStatus(a: ExpressStatus, b: ExpressStatus): ExpressStatus = when {
        a == b -> a
        a == ExpressStatus.PICKED || b == ExpressStatus.PICKED -> ExpressStatus.PICKED
        a == ExpressStatus.WAIT_PICKUP || b == ExpressStatus.WAIT_PICKUP -> ExpressStatus.WAIT_PICKUP
        a == ExpressStatus.IN_TRANSIT || b == ExpressStatus.IN_TRANSIT -> ExpressStatus.IN_TRANSIT
        a == ExpressStatus.TIMEOUT || b == ExpressStatus.TIMEOUT -> ExpressStatus.TIMEOUT
        else -> ExpressStatus.UNKNOWN
    }

    /** 稳定去重：保留首次出现顺序；跨平台同运单不合并。 */
    fun dedupe(items: List<ExpressItem>): List<ExpressItem> {
        val out = LinkedHashMap<String, ExpressItem>()
        for (item in items) {
            val key = keyOf(item) ?: continue
            // 单条也要清洗：脱敏占位（***）绝不能作为可用取件码留在状态里。
            val clean = item.copy(pickupCode = ParcelPickupPolicy.usableCode(item.pickupCode))
            val existing = out[key]
            out[key] = if (existing == null) clean else merge(existing, clean)
        }
        return out.values.toList()
    }

    /** 三分区过滤：待取件=WAIT_PICKUP；运输中=IN_TRANSIT+UNKNOWN；已签收=PICKED+TIMEOUT；全部=不过滤。 */
    fun matches(item: ExpressItem, filter: ParcelFilter): Boolean = when (filter) {
        ParcelFilter.ALL -> true
        ParcelFilter.WAIT_PICKUP -> item.status == ExpressStatus.WAIT_PICKUP
        ParcelFilter.IN_TRANSIT ->
            item.status == ExpressStatus.IN_TRANSIT || item.status == ExpressStatus.UNKNOWN
        ParcelFilter.PICKED ->
            item.status == ExpressStatus.PICKED || item.status == ExpressStatus.TIMEOUT
    }

    fun filter(items: List<ExpressItem>, filter: ParcelFilter): List<ExpressItem> =
        if (filter == ParcelFilter.ALL) items else items.filter { matches(it, filter) }
}

/**
 * 判断同一平台的两次凭据是否为同一账号：优先账号稳定标识（用户 id / unb / pin / mobile / userId），
 * 缺失时退回 token 本身（仅内存比较，绝不记录或输出）。
 */
object ParcelAccountPolicy {

    fun sameAccount(platform: Platform, old: Credential, new: Credential): Boolean {
        if (old.platform != platform || new.platform != platform) return false
        return accountKey(platform, old) == accountKey(platform, new)
    }

    private fun accountKey(platform: Platform, cred: Credential): String {
        val extra = cred.extra
        fun pick(vararg keys: String): String? =
            keys.firstNotNullOfOrNull { key -> extra[key]?.trim()?.takeIf { it.isNotEmpty() } }

        return when (platform) {
            Platform.PDD -> pick("pdd_user_id", "pdd_uin")?.let { "pdd:$it" }
            Platform.TAOBAO -> pick("unb", "mobile")?.let { "tb:$it" }
            Platform.JD -> (pick("pin") ?: cookieValue(cred.token, "pin"))?.let { "jd:$it" }
            Platform.SF -> pick("userId", "mobile")?.let { "sf:$it" }
        } ?: "token:${cred.token}"
    }

    private fun cookieValue(token: String, name: String): String? = token.split(';')
        .asSequence()
        .map { it.trim() }
        // 京东真实 Cookie 里用户名键是 pt_pin，部分导出格式写作 pin；两种都认，避免同账号刷新被误判成换号。
        .firstOrNull { part ->
            part.startsWith("$name=") || (name == "pin" && part.startsWith("pt_pin="))
        }
        ?.substringAfter('=')
        ?.trim()
        ?.takeIf { it.isNotEmpty() }
}

/** 限频冷却倒计时（秒，向上取整）。 */
object ParcelCooldown {
    fun remainingSeconds(until: Long, now: Long): Int {
        val remain = until - now
        if (remain <= 0L) return 0
        return ((remain + 999L) / 1000L).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
    }
}

/** 身份码到期倒计时：纯计算，供 ViewModel 按 expireAt 驱动协程 tick。 */
object ParcelCountdown {
    /** 剩余秒数（向上取整，最小 0）；expireAt 为空表示无有效期，返回 null。 */
    fun remainingSeconds(expireAt: Long?, now: Long): Int? {
        if (expireAt == null) return null
        val remain = expireAt - now
        if (remain <= 0L) return 0
        return ((remain + 999L) / 1000L).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
    }

    /** 距下一次整秒边界（或到期时刻）的毫秒数，保证显示从 N 递减到 0 时不跳秒。 */
    fun nextTickDelay(expireAt: Long, now: Long): Long {
        val remain = expireAt - now
        if (remain <= 0L) return 0L
        val mod = remain % 1000L
        return if (mod == 0L) 1000L else mod
    }
}
