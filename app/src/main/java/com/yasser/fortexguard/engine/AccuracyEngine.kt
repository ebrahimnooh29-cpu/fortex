package com.yasser.fortexguard.engine

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.os.Build
import androidx.core.app.NotificationCompat
import com.yasser.fortexguard.R
import com.yasser.fortexguard.data.AppPrefs
import com.yasser.fortexguard.data.GuardDatabase
import com.yasser.fortexguard.model.DeviceRecord
import com.yasser.fortexguard.model.MonitorMode
import com.yasser.fortexguard.model.UnifiedDeviceReading
import com.yasser.fortexguard.util.FormatUtils

class AccuracyEngine(
    private val context: Context,
    private val db: GuardDatabase,
    private val prefs: AppPrefs
) {
    companion object {
        private const val MAX_REASONABLE_SPEED_BYTES_PER_SEC = 50L * 1024L * 1024L
        private const val MIN_SPIKE_THRESHOLD_BYTES = 250L * 1024L * 1024L
        private const val ALERT_CHANNEL_ID = "fortex_alerts_channel"
    }

    @Synchronized
    fun processReadings(
        readings: List<UnifiedDeviceReading>,
        mode: MonitorMode,
        sourceTag: String
    ): Int {
        if (readings.isEmpty()) return 0
        val now = System.currentTimeMillis()
        val today = GuardDatabase.currentDayKey()
        var updatedCount = 0

        for (reading in readings) {
            val key = reading.deviceKey.trim().uppercase()
            if (key.isEmpty()) continue
            val raw = reading.currentUsageBytes.coerceAtLeast(0L)
            val existing = db.getDevice(key, mode)

            if (existing == null) {
                val baseline = DeviceRecord(
                    deviceKey = key,
                    sourceMode = mode.key,
                    hostname = reading.hostname,
                    personName = "",
                    lastRawTotal = raw,
                    totalBytes = raw,
                    todayTotalBytes = 0L,
                    dayKey = today,
                    lastDeltaBytes = 0L,
                    lastDeltaAt = 0L,
                    manualAdjustmentBytes = 0L,
                    quotaBytes = reading.quotaBytes,
                    pendingDropRaw = -1L,
                    pendingDropCount = 0,
                    updatedAt = now
                )
                db.upsertDevice(baseline)
                db.insertLog(
                    "BASELINE",
                    "[$sourceTag] تثبيت خط أساس ${baseline.displayTitle()}: ${FormatUtils.formatBytes(raw)}"
                )
                updatedCount++
                continue
            }

            val baseToday = if (existing.dayKey == today) existing.todayTotalBytes else 0L
            val host = if (reading.hostname.isNotBlank()) reading.hostname else existing.hostname
            val quota = if (reading.quotaBytes > 0L) reading.quotaBytes else existing.quotaBytes

            when {
                raw == existing.lastRawTotal -> {
                    if (existing.pendingDropCount > 0 || existing.dayKey != today || host != existing.hostname) {
                        db.upsertDevice(
                            existing.copy(
                                hostname = host,
                                quotaBytes = quota,
                                todayTotalBytes = baseToday,
                                dayKey = today,
                                pendingDropRaw = -1L,
                                pendingDropCount = 0,
                                updatedAt = now
                            )
                        )
                    }
                }

                raw > existing.lastRawTotal -> {
                    val delta = raw - existing.lastRawTotal
                    val elapsedSec = ((now - existing.updatedAt) / 1000L).coerceAtLeast(1L)
                    val maxAllowed = (elapsedSec * MAX_REASONABLE_SPEED_BYTES_PER_SEC)
                        .coerceAtLeast(MIN_SPIKE_THRESHOLD_BYTES)

                    if (delta > maxAllowed) {
                        db.insertLog(
                            "GLITCH",
                            "[$sourceTag] رفض قفزة غير منطقية لـ ${existing.displayTitle()}: +${FormatUtils.formatBytes(delta)} خلال ${elapsedSec}ث"
                        )
                    } else {
                        val updated = existing.copy(
                            hostname = host,
                            quotaBytes = quota,
                            lastRawTotal = raw,
                            totalBytes = existing.totalBytes + delta,
                            todayTotalBytes = baseToday + delta,
                            dayKey = today,
                            lastDeltaBytes = delta,
                            lastDeltaAt = now,
                            pendingDropRaw = -1L,
                            pendingDropCount = 0,
                            updatedAt = now
                        )
                        db.upsertDevice(updated)
                        updatedCount++
                    }
                }

                else -> {
                    val nextCount = existing.pendingDropCount + 1
                    if (nextCount >= 2) {
                        val rescuedDelta = raw
                        val updated = existing.copy(
                            hostname = host,
                            quotaBytes = quota,
                            lastRawTotal = raw,
                            totalBytes = existing.totalBytes + rescuedDelta,
                            todayTotalBytes = baseToday + rescuedDelta,
                            dayKey = today,
                            lastDeltaBytes = if (rescuedDelta > 0L) rescuedDelta else existing.lastDeltaBytes,
                            lastDeltaAt = if (rescuedDelta > 0L) now else existing.lastDeltaAt,
                            pendingDropRaw = -1L,
                            pendingDropCount = 0,
                            updatedAt = now
                        )
                        db.upsertDevice(updated)
                        db.insertLog(
                            "RESET",
                            "[$sourceTag] إنقاذ تصفير لـ ${existing.displayTitle()} (من ${FormatUtils.formatBytes(existing.lastRawTotal)} إلى ${FormatUtils.formatBytes(raw)})"
                        )
                        updatedCount++
                    } else {
                        db.upsertDevice(
                            existing.copy(
                                hostname = host,
                                quotaBytes = quota,
                                pendingDropRaw = raw,
                                pendingDropCount = nextCount,
                                updatedAt = now
                            )
                        )
                        db.insertLog(
                            "SYSTEM",
                            "[$sourceTag] رصد هبوط مبدئي (1/2) لـ ${existing.displayTitle()} — بانتظار التأكيد"
                        )
                    }
                }
            }
        }

        prefs.lastSyncAt = now
        prefs.lastSyncSource = sourceTag
        checkCriticalThreshold(mode)
        return updatedCount
    }

    private fun checkCriticalThreshold(mode: MonitorMode) {
        val today = GuardDatabase.currentDayKey()
        if (prefs.lastAlertSentDay == today) return

        val devices = db.getDevicesForMode(mode)
        val totalUsed = devices.sumOf { it.effectiveTotalBytes }
        val packageBytes = (prefs.packageSizeGb * 1024.0 * 1024.0 * 1024.0).toLong().coerceAtLeast(1L)
        val pct = ((totalUsed.toDouble() / packageBytes.toDouble()) * 100.0).toInt()

        if (pct >= prefs.alertThresholdPercent) {
            prefs.lastAlertSentDay = today
            db.insertLog("ALERT", "تنبيه حرج: وصل الاستهلاك إلى $pct% (${FormatUtils.formatBytes(totalUsed)})")
            sendThresholdNotification(pct, totalUsed)
        }
    }

    private fun sendThresholdNotification(percent: Int, totalUsed: Long) {
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                ALERT_CHANNEL_ID,
                "تنبيهات الباقة الحرجة",
                NotificationManager.IMPORTANCE_HIGH
            )
            nm.createNotificationChannel(channel)
        }
        val notif = NotificationCompat.Builder(context, ALERT_CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_shield)
            .setContentTitle("تنبيه استهلاك FortexGuard ($percent%)")
            .setContentText("بلغ الاستهلاك ${FormatUtils.formatBytes(totalUsed)} من الباقة المحددة.")
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setAutoCancel(true)
            .build()
        try {
            nm.notify(2002, notif)
        } catch (_: SecurityException) {
        }
    }
}
