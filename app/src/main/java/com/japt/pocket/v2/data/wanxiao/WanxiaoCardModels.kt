package com.japt.pocket.v2.data.wanxiao

import com.japt.pocket.v2.data.portal.CardField
import com.japt.pocket.v2.data.portal.PortalOverviewParser
import kotlinx.serialization.Serializable

@Serializable
data class WanxiaoCardTransaction(
    val id: String,
    val title: String,
    val merchant: String = "",
    val timeText: String = "",
    val amountYuan: Double,
    val isIncome: Boolean,
    val balanceAfterYuan: Double? = null,
    val cardTypeText: String = "",
) {
    fun toParsedCardTransaction(): PortalOverviewParser.ParsedCardTransaction {
        val displayTitle = when {
            title.isNotBlank() && merchant.isNotBlank() && !title.contains(merchant) -> "$title · $merchant"
            merchant.isNotBlank() -> merchant
            else -> title.ifBlank { if (isIncome) "校园卡入账" else "校园卡消费" }
        }
        val subtitle = listOf(timeText, cardTypeText)
            .filter { it.isNotBlank() }
            .joinToString(" · ")
        val amtText = if (isIncome) "+¥%.2f".format(amountYuan) else "-¥%.2f".format(amountYuan)
        val balText = balanceAfterYuan?.let { "¥%.2f".format(it) }.orEmpty()
        val extras = buildList {
            if (title.isNotBlank()) add(CardField("交易类型", title))
            if (merchant.isNotBlank()) add(CardField("消费终端", merchant))
            if (timeText.isNotBlank()) add(CardField("交易时间", timeText))
            if (cardTypeText.isNotBlank()) add(CardField("介质类型", cardTypeText))
        }
        return PortalOverviewParser.ParsedCardTransaction(
            title = displayTitle,
            subtitle = subtitle,
            amountText = amtText,
            isIncome = isIncome,
            balanceAfter = balText,
            extras = extras,
        )
    }
}

@Serializable
data class WanxiaoCardSnapshot(
    /** 完美校园官方卡面总余额（元）= 主钱包余额 + 补助余额。 */
    val totalBalance: Double,
    val mainFare: Double,
    val subsidyFare: Double = 0.0,
    val cardStatus: String = "正常",
    val cardNo: String = "",
    val studentId: String = "",
    val userName: String = "",
    val schoolName: String = "",
    val validUntil: String = "",
    val phoneMasked: String = "",
    val autoRenewEnabled: Boolean = false,
    val transactions: List<WanxiaoCardTransaction> = emptyList(),
    val diagnostic: String = "",
) {
    fun summaryFields(): List<CardField> = buildList {
        add(CardField("主钱包余额", "¥%.2f".format(mainFare)))
        add(CardField("补助余额", "¥%.2f".format(subsidyFare)))
        if (schoolName.isNotBlank()) add(CardField("所属学校", schoolName))
        if (validUntil.isNotBlank()) add(CardField("有效期至", validUntil))
        add(CardField("保活方式", if (autoRenewEnabled) "密码加密托管 · 无感续期" else "短信令牌持久缓存"))
        if (phoneMasked.isNotBlank()) add(CardField("绑定手机", phoneMasked))
    }
}
