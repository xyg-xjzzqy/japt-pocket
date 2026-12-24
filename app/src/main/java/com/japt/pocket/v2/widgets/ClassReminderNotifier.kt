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
import com.japt.pocket.v2.core.time.CampusTime
import java.time.Instant
import java.time.format.DateTimeFormatter

/** 课前十分钟通知：高优先级通道、明确写“记得带书”，点击直接打开吉通。 */
object ClassReminderNotifier {
    const val CHANNEL_ID = "class_reminder_v1"
    private val timeFormat = DateTimeFormatter.ofPattern("HH:mm")
    const val REMINDER_TITLE = "10 分钟后上课"

    fun titleFor(courseName: String): String = "$REMINDER_TITLE · $courseName"

    fun ensureChannel(context: Context) {
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        if (manager.getNotificationChannel(CHANNEL_ID) != null) return
        val channel = NotificationChannel(
            CHANNEL_ID,
            "上课提醒",
            NotificationManager.IMPORTANCE_HIGH,
        ).apply {
            description = "课前十分钟提醒下一节课的时间、教室，并提醒带好课本"
            enableVibration(true)
        }
        manager.createNotificationChannel(channel)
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
        val openIntent = launchAppIntent(context)
        val contentIntent = PendingIntent.getActivity(
            context,
            notificationId,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val notification = Notification.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_class)
            .setColor(0xFF2563EB.toInt())
            .setContentTitle(title)
            .setContentText(body)
            .setStyle(Notification.BigTextStyle().bigText(body))
            .setSubText("吉通 · 上课提醒")
            .setCategory(Notification.CATEGORY_EVENT)
            .setAutoCancel(true)
            .setContentIntent(contentIntent)
            .build()
        context.getSystemService(NotificationManager::class.java)
            ?.notify(notificationId, notification)
    }
}
