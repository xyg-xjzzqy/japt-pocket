package com.japt.pocket.v2.core.time

import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/** 车票出行日期按中国标准时间计算，不随设备时区改变。 */
object TrafficTime {
    val ZONE: ZoneId = ZoneId.of("Asia/Shanghai")

    fun today(clock: Clock = Clock.system(ZONE)): LocalDate = LocalDate.now(clock.withZone(ZONE))

    fun startOfDayMillis(date: LocalDate): Long = date.atStartOfDay(ZONE).toInstant().toEpochMilli()

    fun dateAt(epochMillis: Long): LocalDate = Instant.ofEpochMilli(epochMillis).atZone(ZONE).toLocalDate()
}
