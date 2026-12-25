package com.japt.pocket.v2.widgets

import android.content.Context
import com.japt.pocket.v2.data.notification.BackgroundPollPort
import com.japt.pocket.v2.data.notification.WaitingParcelSnapshot
import com.japt.pocket.v2.data.widget.ParcelWidgetPublisher
import com.japt.pocket.v2.data.widget.ParcelWidgetSnapshot
import com.japt.pocket.v2.data.widget.WidgetSnapshotStore
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 快递桌面组件的平台适配器。
 *
 * 业务层只负责生成快照并通过 [ParcelWidgetPublisher] 发布；这里负责写入私有存储、刷新 AppWidget，
 * 并在发现新到站取件码时触发差分通知（已提醒过的包裹不会重复打扰）。
 */
@Singleton
class ParcelWidgetSync @Inject constructor(
    @ApplicationContext private val context: Context,
    private val snapshotStore: WidgetSnapshotStore,
    private val backgroundPollPort: BackgroundPollPort,
) : ParcelWidgetPublisher {
    override fun currentGeneration(): Long = snapshotStore.currentGeneration()

    override fun publish(snapshot: ParcelWidgetSnapshot, expectedGeneration: Long) {
        if (snapshotStore.saveParcelsIfCurrent(snapshot, expectedGeneration)) {
            ParcelWidgetProvider.updateAll(context)
            val waiting = snapshot.items
                .filter { !it.inTransit }
                .map {
                    WaitingParcelSnapshot(
                        platformLabel = it.platformLabel,
                        station = it.station,
                        pickupCode = it.pickupCode.orEmpty(),
                    )
                }
            runCatching { backgroundPollPort.evaluateParcelSnapshotNow(waiting) }
        }
    }
}
