package com.yasser.fortexguard.model

import android.content.Context

enum class MonitorMode(val key: String, val arabicLabel: String) {
    MODEM("modem", "وضع المودم"),
    HOTSPOT("hotspot", "وضع نقطة البث");

    companion object {
        private const val PREFS_NAME = "fortex_guard_prefs"
        private const val KEY_MONITOR_MODE = "monitor_mode"

        fun fromKey(key: String?): MonitorMode {
            return entries.firstOrNull { it.key == key } ?: MODEM
        }

        fun getCurrent(context: Context): MonitorMode {
            val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            return fromKey(prefs.getString(KEY_MONITOR_MODE, MODEM.key))
        }

        fun save(context: Context, mode: MonitorMode) {
            context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit()
                .putString(KEY_MONITOR_MODE, mode.key)
                .apply()
        }
    }
}

data class UnifiedDeviceReading(
    val deviceKey: String,
    val hostname: String,
    val currentUsageBytes: Long,
    val quotaBytes: Long = 0L,
    val isApproximate: Boolean = false,
    val baselineStartsAtZero: Boolean = false
)

data class DeviceRecord(
    val deviceKey: String,
    val sourceMode: String,
    val hostname: String,
    val personName: String,
    val lastRawTotal: Long,
    val totalBytes: Long,
    val todayTotalBytes: Long,
    val dayKey: String,
    val lastDeltaBytes: Long,
    val lastDeltaAt: Long,
    val manualAdjustmentBytes: Long,
    val quotaBytes: Long,
    val pendingDropRaw: Long,
    val pendingDropCount: Int,
    val updatedAt: Long
) {
    val effectiveTotalBytes: Long
        get() = (totalBytes + manualAdjustmentBytes).coerceAtLeast(0L)

    fun displayTitle(): String {
        return when {
            personName.isNotBlank() -> personName
            hostname.isNotBlank() && !hostname.equals("UNKNOWN", ignoreCase = true) -> hostname
            else -> deviceKey
        }
    }
}

data class PersonSummary(
    val personName: String,
    val deviceCount: Int,
    val totalBytes: Long,
    val todayTotalBytes: Long,
    val liveDeltaBytes: Long,
    val estimatedCost: Double,
    val sharePercent: Double,
    val primaryDeviceKey: String
)

data class AccuracyLogEntry(
    val id: Long,
    val timestamp: Long,
    val tag: String,
    val message: String
)
