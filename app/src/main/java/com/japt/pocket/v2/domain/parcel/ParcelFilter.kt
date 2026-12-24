package com.japt.pocket.v2.domain.parcel

/**
 * 列表过滤 tab（对齐后端模型注释的三分区）：
 * 待取件=WAIT_PICKUP；运输中=IN_TRANSIT+UNKNOWN；已签收=PICKED+TIMEOUT；另有“全部”。
 */
enum class ParcelFilter(val label: String) {
    WAIT_PICKUP("待取件"),
    IN_TRANSIT("运输中"),
    PICKED("已签收"),
    ALL("全部"),
}
