package com.fortex.guard.data

data class RawDeviceSample(
    val key: String,
    val mac: String,
    val ip: String,
    val hostName: String,
    val rxBytes: Long,
    val txBytes: Long,
    val totalBytes: Long,
    val isOnline: Boolean = true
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
    val lastRawRx: Long,
    val lastRawTx: Long,
    val lastRawTotal: Long,
    val pendingZeroCount: Int,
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
    val totalResetsSaved: Int,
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

data class GuardConfig(
    val baseUrl: String = "http://192.168.8.1",
    val customEndpoint: String = "",
    val username: String = "admin",
    val password: String = "",
    val intervalSec: Int = 15,
    val maxSpeedMBps: Int = 50,
    val quotaGb: Double = 0.0,
    val packageCost: Double = 0.0,
    val currency: String = "ريال",
    val serviceEnabled: Boolean = false
)
