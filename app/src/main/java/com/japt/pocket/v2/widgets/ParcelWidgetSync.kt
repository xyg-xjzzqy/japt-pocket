package com.japt.pocket.v2.widgets

import android.content.Context
import com.japt.pocket.v2.data.widget.ParcelWidgetPublisher
import com.japt.pocket.v2.data.widget.ParcelWidgetSnapshot
import com.japt.pocket.v2.data.widget.WidgetSnapshotStore
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 快递桌面组件的平台适配器。
 *
 * 业务层只负责生成快照并通过 [ParcelWidgetPublisher] 发布；这里负责写入私有存储与刷新 AppWidget。
 * 快照只包含脱敏展示字段，不写入账号、Cookie、Token、手机号等凭据。
 */
@Singleton
class ParcelWidgetSync @Inject constructor(
    @ApplicationContext private val context: Context,
    private val snapshotStore: WidgetSnapshotStore,
) : ParcelWidgetPublisher {
    override fun currentGeneration(): Long = snapshotStore.currentGeneration()

    override fun publish(snapshot: ParcelWidgetSnapshot, expectedGeneration: Long) {
        if (snapshotStore.saveParcelsIfCurrent(snapshot, expectedGeneration)) {
            ParcelWidgetProvider.updateAll(context)
        }
    }
}
