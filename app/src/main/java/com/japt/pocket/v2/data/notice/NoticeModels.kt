package com.japt.pocket.v2.data.notice

import com.japt.pocket.v2.core.config.SchoolConfig
import kotlinx.serialization.Serializable

data class NoticeChannel(
    val id: String,
    val name: String,
    val source: String,
    val listUrl: String,
)

val NOTICE_CHANNELS: List<NoticeChannel> = listOf(
    NoticeChannel("school_tzgg", "全校通知", "学校官网", "${SchoolConfig.NOTICE_SITE}/tzgg.htm"),
    NoticeChannel("jwc_tzgg", "教务公告", "教务处", "${SchoolConfig.NOTICE_SITE}/jwc/tzgg.htm"),
    NoticeChannel("xgc_tzgg", "学工公告", "学工处", "${SchoolConfig.NOTICE_SITE}/xgc/tzgg.htm"),
    NoticeChannel("xgc_jdzx", "奖贷助学", "学工处", "${SchoolConfig.NOTICE_SITE}/xgc/jdzx.htm"),
    NoticeChannel("jyxxw_zpxx", "招聘实习", "就业网", "${SchoolConfig.NOTICE_SITE}/jyxxw/zpxx.htm"),
    NoticeChannel("jwc_bslc", "教务办事", "教务处", "${SchoolConfig.NOTICE_SITE}/jwc/jxyx/bslc.htm"),
    NoticeChannel("school_jzyw", "吉职要闻", "学校官网", "${SchoolConfig.NOTICE_SITE}/jzyw.htm"),
    NoticeChannel("jwc_jwdt", "教务动态", "教务处", "${SchoolConfig.NOTICE_SITE}/jwc/jwdt.htm"),
    NoticeChannel("xgc_xljk", "心理健康", "学工处", "${SchoolConfig.NOTICE_SITE}/xgc/xljk.htm"),
    NoticeChannel("xgc_xgdt", "学工动态", "学工处", "${SchoolConfig.NOTICE_SITE}/xgc/xgdt.htm"),
)

const val NOTICE_CHANNEL_ALL = "all"

@Serializable
data class NoticeItem(
    val id: String,
    val title: String,
    val url: String,
    val channelId: String,
    val channelName: String,
    val source: String,
    val date: String = "",
    val summary: String = "",
    val pinned: Boolean = false,
) {
    val dateKey: String get() = date.ifBlank { "0000-00-00" }
}

@Serializable
data class NoticeListSnapshot(val items: List<NoticeItem>)

@Serializable
data class ReadNoticeIdsSnapshot(val ids: Set<String>)

data class NoticePage(
    val items: List<NoticeItem> = emptyList(),
    val nextUrl: String = "",
    val totalText: String = "",
) {
    val isEmpty: Boolean get() = items.isEmpty()
}

sealed interface NoticeBlock {
    data class Paragraph(val text: String) : NoticeBlock
    data class Image(val url: String, val alt: String = "") : NoticeBlock
    data class Table(val rows: List<List<String>>) : NoticeBlock
    data class Link(val text: String, val url: String, val attachment: Boolean = false) : NoticeBlock
    data class Unsupported(val label: String) : NoticeBlock
}

data class NoticeDetail(
    val url: String,
    val title: String = "",
    val date: String = "",
    val origin: String = "",
    val blocks: List<NoticeBlock> = emptyList(),
    val diagnostic: String = "",
    /** 非空表示返回的是登录页/错误页/空壳/无正文页面，调用方不得把它当作公告正文展示。 */
    val rejectedReason: String = "",
) {
    val isEmpty: Boolean get() = blocks.isEmpty()
}
