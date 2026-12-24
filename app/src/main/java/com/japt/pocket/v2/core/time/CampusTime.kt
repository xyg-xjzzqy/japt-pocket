package com.japt.pocket.v2.core.time

import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime

/** 校历节次是校园当地墙上时间；桌面组件与上课提醒固定按学校时区解释，出差/改时区不漂移。 */
object CampusTime {
    val ZONE: ZoneId = ZoneId.of("Asia/Shanghai")

    /** 校园墙上时间的“今天”；所有面向用户的校历/倒计时日期分组均以此为准。 */
    fun today(clock: Clock = Clock.system(ZONE)): LocalDate = LocalDate.now(clock.withZone(ZONE))

    fun now(clock: Clock = Clock.system(ZONE)): ZonedDateTime = ZonedDateTime.now(clock.withZone(ZONE))

    fun localTime(clock: Clock = Clock.system(ZONE)): LocalTime = LocalTime.now(clock.withZone(ZONE))

    fun todayAt(epochMillis: Long): LocalDate = Instant.ofEpochMilli(epochMillis).atZone(ZONE).toLocalDate()

    fun localTimeAt(epochMillis: Long): LocalTime = Instant.ofEpochMilli(epochMillis).atZone(ZONE).toLocalTime()
}
