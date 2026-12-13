package com.yasser.fortexguard.util

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.abs

object FormatUtils {
    fun formatBytes(bytes: Long): String {
        val sign = if (bytes < 0) "-" else ""
        val value = abs(bytes).toDouble()
        return when {
            value >= 1024.0 * 1024.0 * 1024.0 -> String.format(Locale.US, "%s%.2f GB", sign, value / (1024.0 * 1024.0 * 1024.0))
            value >= 1024.0 * 1024.0 -> String.format(Locale.US, "%s%.2f MB", sign, value / (1024.0 * 1024.0))
            value >= 1024.0 -> String.format(Locale.US, "%s%.1f KB", sign, value / 1024.0)
            else -> "$sign${abs(bytes)} B"
        }
    }

    fun formatTimestamp(ms: Long): String {
        if (ms <= 0L) return "--"
        val sdf = SimpleDateFormat("MM/dd HH:mm:ss", Locale.US)
        return sdf.format(Date(ms))
    }

    fun formatShortTime(ms: Long): String {
        if (ms <= 0L) return "--"
        val sdf = SimpleDateFormat("HH:mm:ss", Locale.US)
        return sdf.format(Date(ms))
    }
}
