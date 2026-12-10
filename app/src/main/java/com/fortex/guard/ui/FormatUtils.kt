package com.fortex.guard.ui

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

object FormatUtils {
    fun formatBytes(bytes: Long): String {
        val b = bytes.coerceAtLeast(0L).toDouble()
        val kb = 1024.0
        val mb = kb * 1024.0
        val gb = mb * 1024.0
        return when {
            b >= gb -> String.format(Locale.US, "%.2f GB", b / gb)
            b >= mb -> String.format(Locale.US, "%.2f MB", b / mb)
            b >= kb -> String.format(Locale.US, "%.1f KB", b / kb)
            else -> String.format(Locale.US, "%d B", bytes)
        }
    }

    fun formatTime(epochMs: Long): String {
        if (epochMs <= 0L) return "--"
        return SimpleDateFormat("MM/dd HH:mm:ss", Locale.US).format(Date(epochMs))
    }
}
