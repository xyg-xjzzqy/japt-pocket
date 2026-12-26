package com.japt.pocket.v2.widgets

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import com.japt.pocket.v2.R
import com.japt.pocket.v2.core.navigation.NotificationRoute
import com.japt.pocket.v2.core.time.CampusTime
import com.japt.pocket.v2.data.notification.CampusNotificationDispatcher
import com.japt.pocket.v2.data.notification.CapsuleScenario
import com.japt.pocket.v2.data.notification.StatusBarCapsuleProtocol
import com.japt.pocket.v2.data.notification.StatusBarCapsuleSpec
import com.japt.pocket.v2.data.prefs.NotificationPolicyMirror
import java.time.Instant
import java.time.format.DateTimeFormatter

/** 课前十分钟通知：高优先级通道、明确写“记得带书”，点击直接打开吉通。 */
object ClassReminderNotifier {
    const val CHANNEL_ID = "class_reminder_v1"
    private val timeFormat = DateTimeFormatter.ofPattern("HH:mm")
    const val REMINDER_TITLE = "10 分钟后上课"

    fun titleFor(courseName: String): String = "$REMINDER_TITLE · $courseName"

    fun ensureChannel(context: Context) {
        CampusNotificationDispatcher.ensureAllChannels(context)
    }

    @Suppress("MissingPermission")
    fun show(
        context: Context,
        courseId: Long,
        courseName: String,
        room: String,
        sectionLabel: String,
        startMs: Long,
        endMs: Long,
        title: String = titleFor(courseName),
        notificationId: Int = ((courseId * 31L) xor (startMs / 60_000L)).toInt(),
    ) {
        if (Build.VERSION.SDK_INT >= 33 &&
            context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) return
        ensureChannel(context)
        val zone = CampusTime.ZONE
        val start = Instant.ofEpochMilli(startMs).atZone(zone)
        val end = Instant.ofEpochMilli(endMs).atZone(zone)
        val location = room.ifBlank { "上课地点待定" }
        val timeText = "${start.format(timeFormat)}–${end.format(timeFormat)}"
        val body = "$timeText · $location · $sectionLabel。记得带好课本和文具，别迟到啦！"
        val openIntent = launchAppIntent(context, targetRoute = NotificationRoute.SCHEDULE)
        val contentIntent = PendingIntent.getActivity(
            context,
            notificationId,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val builder = Notification.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_class)
            .setColor(StatusBarCapsuleSpec.APPLE_BLUE_INT)
            .setContentTitle(title)
            .setContentText(body)
            .setStyle(Notification.BigTextStyle().bigText(body))
            .setSubText("吉通 · 上课提醒")
            .setCategory(Notification.CATEGORY_EVENT)
            .setAutoCancel(true)
            .setContentIntent(contentIntent)
        if (NotificationPolicyMirror.isCapsuleEnabledFor(context, CapsuleScenario.CLASS.key)) {
            val nowMs = System.currentTimeMillis()
            val remainingMin = ((startMs - nowMs).coerceAtLeast(0L) / 60_000L).coerceAtLeast(1L)
            val durationMs = (endMs - nowMs).coerceIn(15 * 60_000L, 120 * 60_000L)
            val capsuleSpec = StatusBarCapsuleSpec(
                scenario = CapsuleScenario.CLASS,
                capsuleText = "${remainingMin}分上课",
                badgeText = location.take(8),
                title = title,
                subtitle = "$timeText · $location · $sectionLabel",
                targetRoute = NotificationRoute.SCHEDULE,
                ongoing = true,
                targetEpochMs = startMs,
                useChronometer = startMs > nowMs,
                countDown = startMs > nowMs,
                timeoutMs = durationMs,
            )
            StatusBarCapsuleProtocol.applyToBuilder(builder, capsuleSpec)
        }
        context.getSystemService(NotificationManager::class.java)
            ?.notify(notificationId, builder.build())
    }
}
