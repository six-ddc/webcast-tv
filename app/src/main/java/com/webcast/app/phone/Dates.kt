package com.webcast.app.phone

import android.content.Context
import android.text.format.DateFormat
import android.text.format.DateUtils
import com.webcast.app.R
import java.util.Calendar
import java.util.Date

/** Dates and times in the device's language and format. */
object Dates {
    fun time(context: Context, millis: Long): String = DateFormat.getTimeFormat(context).format(Date(millis))

    fun isToday(millis: Long): Boolean = daysAgo(millis) == 0

    fun day(context: Context, millis: Long): String = when (daysAgo(millis)) {
        0 -> context.getString(R.string.today)
        1 -> context.getString(R.string.yesterday)
        else -> DateUtils.formatDateTime(context, millis, DateUtils.FORMAT_SHOW_DATE)
    }

    fun relative(context: Context, millis: Long): String {
        val minutes = ((System.currentTimeMillis() - millis) / 60_000).toInt()
        return when {
            minutes < 1 -> context.getString(R.string.just_now)
            minutes < 60 -> context.resources.getQuantityString(R.plurals.minutes_ago, minutes, minutes)
            isToday(millis) -> context.getString(R.string.today_at, time(context, millis))
            else -> day(context, millis)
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
