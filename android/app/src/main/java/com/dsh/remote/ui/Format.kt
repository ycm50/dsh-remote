package com.dsh.remote.ui

import java.util.Calendar
import java.util.Locale

/** 相对时间：刚刚 / N 分钟前 / N 小时前 / 昨天 / N 天前 / 2026-12-14。 */
fun relativeTime(timestamp: Long, now: Long = System.currentTimeMillis()): String {
    if (timestamp <= 0L) return "未知时间"
    val delta = now - timestamp
    if (delta <= 0L) return "刚刚"
    val minutes = delta / 60000L
    if (minutes < 1L) return "刚刚"
    if (minutes < 60L) return minutes.toString() + " 分钟前"
    val hours = minutes / 60L
    if (hours < 24L) return hours.toString() + " 小时前"
    val days = hours / 24L
    if (days == 1L) return "昨天"
    if (days < 7L) return days.toString() + " 天前"
    val calendar = Calendar.getInstance()
    calendar.timeInMillis = timestamp
    return String.format(
        Locale.US,
        "%04d-%02d-%02d",
        calendar.get(Calendar.YEAR),
        calendar.get(Calendar.MONTH) + 1,
        calendar.get(Calendar.DAY_OF_MONTH),
    )
}

/** HH:mm，用于用户消息气泡下方的时间。 */
fun clockTime(timestamp: Long): String {
    if (timestamp <= 0L) return ""
    val calendar = Calendar.getInstance()
    calendar.timeInMillis = timestamp
    return String.format(
        Locale.US,
        "%02d:%02d",
        calendar.get(Calendar.HOUR_OF_DAY),
        calendar.get(Calendar.MINUTE),
    )
}

/** 轮次用时：不足 1 秒 / 12.3 秒 / 2 分 05 秒。 */
fun formatDuration(durationMs: Long): String {
    if (durationMs < 1000L) return "不足 1 秒"
    val totalSeconds = durationMs / 1000L
    if (totalSeconds < 60L) {
        return String.format(Locale.US, "%.1f 秒", durationMs / 1000.0)
    }
    val minutes = totalSeconds / 60L
    val seconds = totalSeconds % 60L
    return minutes.toString() + " 分 " + String.format(Locale.US, "%02d", seconds) + " 秒"
}
