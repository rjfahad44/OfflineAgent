package com.fahad.offlineagent.ui

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.util.Locale

private val timeFmt = DateTimeFormatter.ofPattern("HH:mm", Locale.getDefault())
private val dateFmt = DateTimeFormatter.ofPattern("d MMM", Locale.getDefault())
private val weekdayFmt = DateTimeFormatter.ofPattern("EEE", Locale.getDefault())

fun formatTime(ts: Long): String {
    val zoned = Instant.ofEpochMilli(ts).atZone(ZoneId.systemDefault())
    return zoned.format(dateFmt) + " · " + zoned.format(timeFmt)
}

/** Compact timestamp for history rows: "14:32", "Yesterday", "Tue", "12 Mar". */
fun formatRelative(ts: Long): String {
    val zone = ZoneId.systemDefault()
    val day = Instant.ofEpochMilli(ts).atZone(zone).toLocalDate()
    val today = LocalDate.now(zone)
    val days = ChronoUnit.DAYS.between(day, today)
    val time = Instant.ofEpochMilli(ts).atZone(zone).format(timeFmt)
    return when {
        days == 0L -> time
        days == 1L -> "Yesterday"
        days < 7L -> Instant.ofEpochMilli(ts).atZone(zone).format(weekdayFmt)
        else -> Instant.ofEpochMilli(ts).atZone(zone).format(dateFmt)
    }
}

/** History bucket label used by the drawer. */
fun dayBucket(ts: Long): String {
    val zone = ZoneId.systemDefault()
    val day = Instant.ofEpochMilli(ts).atZone(zone).toLocalDate()
    val days = ChronoUnit.DAYS.between(day, LocalDate.now(zone))
    return when {
        days == 0L -> "Today"
        days == 1L -> "Yesterday"
        days < 7L -> "Previous 7 days"
        days < 30L -> "Previous 30 days"
        else -> "Older"
    }
}
