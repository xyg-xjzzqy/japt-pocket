package com.japt.pocket.v2.data.widget

/**
 * 快递业务到桌面组件的输出端口。
 *
 * 业务层只知道“发布一份脱敏快照”，不需要认识 Android AppWidget、Hilt 或通知渠道；
 * 真正的持久化与桌面刷新由 widgets 平台适配器实现，并在装配根绑定。
 */
interface ParcelWidgetPublisher {
    /** 当前账号代次；发布时应读取当时值，再由 [publish] 与落盘时的代次做 CAS。 */
    fun currentGeneration(): Long

    fun publish(snapshot: ParcelWidgetSnapshot, expectedGeneration: Long)
}
