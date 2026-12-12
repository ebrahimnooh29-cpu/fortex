package com.fortex.guard.data

data class RawDeviceSample(
    val key: String,
    val mac: String,
    val ip: String,
    val hostName: String,
    val rxBytes: Long,
    val txBytes: Long,
    val totalBytes: Long,
    val hasTrafficData: Boolean = true,
    val isApproximate: Boolean = false,
    val isOnline: Boolean? = null
)

data class PresenceSample(
    val key: String,
    val mac: String,
    val ip: String,
    val hostName: String
)

data class ParsedModemSnapshot(
    val devices: List<RawDeviceSample>,
    val globalRxBytes: Long? = null,
    val globalTxBytes: Long? = null,
    val globalTotalBytes: Long? = null,
    val sourceLabel: String = "unknown"
)

data class TrackedDevice(
    val deviceKey: String,
    val mac: String,
    val lastIp: String,
    val hostName: String,
    val personName: String,
    val accRxBytes: Long,
    val accTxBytes: Long,
    val accTotalBytes: Long,
    val todayTotalBytes: Long,
    val todayDateKey: String,
    val lastDeltaBytes: Long,
    val lastDeltaAt: Long,
    val lastRawRx: Long,
    val lastRawTx: Long,
    val lastRawTotal: Long,
    val hasTrafficBaseline: Boolean,
    val lastExactTrafficAt: Long,
    val pendingResetRaw: Long,
    val pendingResetCount: Int,
    val resetCount: Int,
    val glitchCount: Int,
    val isOnline: Boolean,
    val lastSeenAt: Long,
    val lastPollAt: Long
)

data class PersonSummary(
    val personName: String,
    val deviceCount: Int,
    val onlineDeviceCount: Int,
    val accRxBytes: Long,
    val accTxBytes: Long,
    val accTotalBytes: Long,
    val todayTotalBytes: Long,
    val liveDeltaBytes: Long,
    val totalResetsSaved: Int,
    val latestSeenAt: Long,
    val deviceKeys: List<String>
)

data class AuditLogEntry(
    val id: Long,
    val timestamp: Long,
    val level: String,
    val deviceKey: String,
    val message: String
)

data class GlobalCounterState(
    val accTotalBytes: Long,
    val lastRawTotal: Long,
    val pendingZeroCount: Int,
    val resetCount: Int,
    val lastPollAt: Long
)

enum class SortOption(val label: String) {
    USAGE_DESC("الأكثر استهلاكاً"),
    TODAY_DESC("الأكثر استهلاكاً اليوم"),
    ONLINE_FIRST("المتصلون الآن أولاً"),
    RECENT_ACTIVE("الأحدث نشاطاً"),
    USAGE_ASC("الأقل استهلاكاً"),
    NAME_ASC("الاسم (أبجدياً)")
}

data class GuardConfig(
    val baseUrl: String = "http://mobile.router",
    val customEndpoint: String = "",
    val usagePageUrl: String = "",
    val username: String = "admin",
    val password: String = "",
    val autoLoginEnabled: Boolean = true,
    val intervalSec: Int = 30,
    val maxSpeedMBps: Int = 15,
    val maxSingleJumpMb: Int = 500,
    val quotaGb: Double = 0.0,
    val packageCost: Double = 0.0,
    val currency: String = "ريال",
    val hourlyAlertMb: Int = 500,
    val serviceEnabled: Boolean = false,
    val sortOption: String = SortOption.USAGE_DESC.name,
    val onlineOnlyFilter: Boolean = false
)
