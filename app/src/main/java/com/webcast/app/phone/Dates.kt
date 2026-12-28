package com.webcast.app.phone

import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

object Dates {
    fun time(millis: Long): String = SimpleDateFormat("HH:mm", Locale.CHINA).format(Date(millis))

    /** "今天", "昨天" or a date. */
    fun day(millis: Long): String = when (val days = daysAgo(millis)) {
        0 -> "今天"
        1 -> "昨天"
        else -> SimpleDateFormat(if (days < 300) "M 月 d 日" else "yyyy 年 M 月 d 日", Locale.CHINA).format(Date(millis))
    }

    fun relative(millis: Long): String {
        val minutes = (System.currentTimeMillis() - millis) / 60_000
        return when {
            minutes < 1 -> "刚刚"
            minutes < 60 -> "$minutes 分钟前"
            daysAgo(millis) == 0 -> "今天 ${time(millis)}"
            else -> day(millis)
        }
    }

    private fun daysAgo(millis: Long): Int {
        val startOfToday = Calendar.getInstance().apply {
            set(Calendar.HOUR_OF_DAY, 0)
            set(Calendar.MINUTE, 0)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }.timeInMillis
        if (millis >= startOfToday) return 0
        return ((startOfToday - millis - 1) / 86_400_000L).toInt() + 1
    }
}
