package com.japt.pocket.v2.data.logistics

import com.japt.pocket.v2.core.config.SchoolConfig
import kotlinx.serialization.Serializable

@Serializable
data class LogisticsSession(
    val token: String = "",
    val prikey: String = "",
    val exp: String = "",
    val username: String = "",
    val mobile: String = "",
    val school: String = "",
    val casVersion: Long = -1L,
) {
    val isValid: Boolean get() = token.isNotBlank() && prikey.isNotBlank()
}

@Serializable
data class LogisticsMemberProfile(
    val username: String = "",
    val mobile: String = "",
    val school: String = "",
    val orderCount: Int = 0,
    val guestbookCount: Int = 0,
    val lostCount: Int = 0,
    val tradingCount: Int = 0,
)

@Serializable
data class LogisticsAttrNode(
    val id: String,
    val name: String,
    val fatherId: String = "",
    val level: Int = 0,
    val children: List<LogisticsAttrNode> = emptyList(),
)

@Serializable
data class RepairSubItem(
    val pid1: String = "",
    val pid2: String = "",
    val pid3: String = "",
    val pname1: String = "",
    val pname2: String = "",
    val pname3: String = "",
) {
    fun displayLabel(): String = listOf(pname1, pname2, pname3)
        .filter { it.isNotBlank() }
        .joinToString(" / ")
}

@Serializable
data class RepairOrder(
    val id: String,
    val status: Int = 0,
    val repairsTypeId: String = "2000",
    val school: String = "",
    val realPrice: String = "",
    val itemAmount: Int = 0,
    val items: List<RepairSubItem> = emptyList(),
    val projectId: String = "",
    val projectName: String = "",
    val expectedTime: String = "",
    val needModem: String = "",
    val remarks: String = "",
    val star: Int = 0,
    val createDate: String = "",
) {
    val statusLabel: String
        get() = when (status) {
            0 -> "待派单"
            1 -> "待确认"
            2 -> "已确认"
            3 -> "维修完成"
            4 -> "作废单"
            9 -> "已撤单"
            else -> "处理中"
        }

    val canCancel: Boolean get() = status in 0..2
    val canRate: Boolean get() = status == 3 && star == 0
    val isBroadband: Boolean get() = repairsTypeId == "3000"
}

@Serializable
data class GuestbookReply(
    val id: String = "",
    val type: String = "回复",
    val msg: String = "",
    val uname: String = "",
    val timeText: String = "",
    val isTop: Boolean = false,
)

@Serializable
data class GuestbookPost(
    val id: String,
    val type: String = "留言",
    val msg: String = "",
    val uname: String = "",
    val timeText: String = "",
    val school: String = "",
    val replyCount: Int = 0,
    val isTop: Boolean = false,
    val photoUrls: List<String> = emptyList(),
    val replies: List<GuestbookReply> = emptyList(),
)

@Serializable
data class LostFoundItem(
    val id: String = "",
    val typeId: String = "1",
    val message: String = "",
    val createDate: String = "",
    val linkman: String = "",
    val tel: String = "",
    val address: String = "",
    val photoUrls: List<String> = emptyList(),
) {
    val typeLabel: String get() = if (typeId == "2") "寻物启事" else "招领启事"
}

@Serializable
data class SecondHandComment(
    val id: String = "",
    val username: String = "",
    val message: String = "",
    val createTime: String = "",
    val canDelete: Boolean = false,
)

@Serializable
data class SecondHandItem(
    val id: String,
    val commType: String = "qita",
    val degree: String = "",
    val price: String = "",
    val tradingWay: String = "",
    val content: String = "",
    val linkman: String = "",
    val mobile: String = "",
    val wxqq: String = "",
    val school: String = "",
    val createDate: String = "",
    val validDays: String = "7",
    val hits: Int = 0,
    val reviewCount: Int = 0,
    val photoUrls: List<String> = emptyList(),
) {
    val categoryLabel: String get() = TradingCategory.labelOf(commType)
}

enum class TradingCategory(val code: String, val label: String) {
    ALL("", "全部"),
    SHOUJI("shouji", "手机配件"),
    DIANNAO("diannao", "电脑办公"),
    SHUMA("shuma", "3C数码"),
    FUZHUANG("fuzhuang", "服饰箱包"),
    TUSHU("tushu", "书籍资料"),
    WENTI("wenti", "文体户外"),
    CHE("che", "代步车辆"),
    LIPIN("lipin", "礼品饰品"),
    KAQUAN("kaquan", "卡券票务"),
    QITA("qita", "其它闲置");

    companion object {
        val publishable: List<TradingCategory> = entries.filter { it != ALL }
        fun labelOf(code: String): String =
            entries.firstOrNull { it.code.equals(code, ignoreCase = true) }?.label ?: "其它闲置"
    }
}

@Serializable
data class LogisticsCacheSnapshot(
    val profile: LogisticsMemberProfile? = null,
    val repairOrders: List<RepairOrder> = emptyList(),
    val attrTree: List<LogisticsAttrNode> = emptyList(),
    val guestbook: List<GuestbookPost> = emptyList(),
    val lostFoundFound: List<LostFoundItem> = emptyList(),
    val lostFoundLost: List<LostFoundItem> = emptyList(),
    val secondHand: List<SecondHandItem> = emptyList(),
    // 旧版本缓存没有该字段（反序列化为 -1），视为账号未知，不再展示或混用。
    val casVersion: Long = -1L,
)

data class CreateRepairRequest(
    val bxType: String = "2000",
    val schoolId: String,
    val schoolName: String,
    val campusId: String,
    val campusName: String,
    val subCampusId: String = "",
    val subCampusName: String = "",
    val address: String = "",
    val remarks: String = "",
    val linkman: String,
    val mobile: String,
    val items: List<RepairSubItem>,
    val photoPaths: List<String> = emptyList(),
    val netOrderType: String = "",
    val netOperatorId: String = "",
    val needModem: String = "0",
    val expectedTime: String = "",
)

data class CreateSecondHandRequest(
    val commType: String,
    val degree: String,
    val tradingWay: String,
    val price: String,
    val validDays: String = "7",
    val content: String,
    val linkman: String,
    val mobile: String,
    val wxqq: String = "",
    val photoPaths: List<String> = emptyList(),
)

internal fun resolveBxPhotoUrl(raw: String): String {
    val trimmed = raw.trim()
    if (trimmed.isEmpty()) return ""
    if (trimmed.startsWith("http://") || trimmed.startsWith("https://")) return trimmed
    val clean = trimmed.removePrefix("../img_upload").removePrefix("/img_upload")
    val normalized = if (clean.startsWith("/")) clean else "/$clean"
    return "${SchoolConfig.BX_IMG_PREFIX}$normalized"
}
