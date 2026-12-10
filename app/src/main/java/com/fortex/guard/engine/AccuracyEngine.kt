package com.fortex.guard.engine

import com.fortex.guard.data.GuardDatabase
import com.fortex.guard.data.ParsedModemSnapshot
import com.fortex.guard.data.RawDeviceSample
import com.fortex.guard.data.TrackedDevice
import com.fortex.guard.ui.FormatUtils
import kotlin.math.max

class AccuracyEngine(private val db: GuardDatabase) {

    companion object {
        private const val MIN_SPIKE_FLOOR_BYTES = 150L * 1024L * 1024L
        private const val ROUNDING_NOISE_TOLERANCE = 512L * 1024L
    }

    @Synchronized
    fun processSnapshot(snapshot: ParsedModemSnapshot): Int {
        val now = System.currentTimeMillis()
        val cfg = db.getConfig()
        val maxSpeedBytesPerSec = cfg.maxSpeedMBps.toLong() * 1024L * 1024L

        val presentKeys = mutableSetOf<String>()

        for (sample in snapshot.devices) {
            presentKeys.add(sample.key)
            processSingleDevice(sample, now, maxSpeedBytesPerSec)
        }

        if (presentKeys.isNotEmpty()) {
            db.markAbsentDevicesOffline(presentKeys)
        }

        val gTotal = snapshot.globalTotalBytes ?: run {
            val grx = snapshot.globalRxBytes
            val gtx = snapshot.globalTxBytes
            if (grx != null || gtx != null) (grx ?: 0L) + (gtx ?: 0L) else null
        }
        if (gTotal != null && gTotal >= 0L) {
            processGlobalCounter(gTotal, now, maxSpeedBytesPerSec)
        }

        return presentKeys.size
    }

    private fun processSingleDevice(sample: RawDeviceSample, now: Long, maxSpeedBps: Long) {
        val normTotal = if (sample.totalBytes > 0L) sample.totalBytes else (sample.rxBytes + sample.txBytes)
        val existing = db.getDevice(sample.key)

        if (existing == null) {
            val defaultName = when {
                sample.hostName.isNotBlank() && sample.hostName != "-" -> sample.hostName
                else -> sample.key
            }
            val newDev = TrackedDevice(
                deviceKey = sample.key,
                mac = sample.mac,
                lastIp = sample.ip,
                hostName = sample.hostName,
                personName = defaultName,
                accRxBytes = sample.rxBytes,
                accTxBytes = sample.txBytes,
                accTotalBytes = normTotal,
                lastRawRx = sample.rxBytes,
                lastRawTx = sample.txBytes,
                lastRawTotal = normTotal,
                pendingZeroCount = 0,
                resetCount = 0,
                glitchCount = 0,
                isOnline = sample.isOnline,
                lastSeenAt = now,
                lastPollAt = now
            )
            db.upsertDevice(newDev)
            db.addAuditLog("INFO", sample.key, "تم اكتشاف جهاز جديد ($defaultName) برصيد أولي ${FormatUtils.formatBytes(normTotal)}")
            return
        }

        val dtSec = max(1L, (now - existing.lastPollAt) / 1000L)
        val maxPlausibleDelta = max(MIN_SPIKE_FLOOR_BYTES, dtSec * maxSpeedBps)

        var accRx = existing.accRxBytes
        var accTx = existing.accTxBytes
        var accTotal = existing.accTotalBytes
        var lastRawRx = existing.lastRawRx
        var lastRawTx = existing.lastRawTx
        var lastRawTotal = existing.lastRawTotal
        var pendingZero = existing.pendingZeroCount
        var resetCount = existing.resetCount
        var glitchCount = existing.glitchCount

        // Case 1: Transient Zero Protection (prevents double-counting on temporary 0 glitches)
        if (normTotal == 0L && lastRawTotal > 0L) {
            pendingZero += 1
            if (pendingZero < 2) {
                db.addAuditLog(
                    "INFO",
                    existing.personName,
                    "قراءة صفرية مفاجئة (السابق ${FormatUtils.formatBytes(lastRawTotal)}) - بانتظار الفحص التالي لمنع الازدواج."
                )
            } else {
                resetCount += 1
                lastRawRx = 0L
                lastRawTx = 0L
                lastRawTotal = 0L
                pendingZero = 0
                db.addAuditLog(
                    "RESET",
                    existing.personName,
                    "تم تأكيد تصفير المودم لعداد الجهاز — تم حفظ الرصيد التراكمي (${FormatUtils.formatBytes(accTotal)}) بنجاح."
                )
            }
        }
        // Case 2: Normal Monotonic Increase
        else if (normTotal >= lastRawTotal) {
            pendingZero = 0
            val deltaTotal = normTotal - lastRawTotal

            if (deltaTotal > maxPlausibleDelta) {
                glitchCount += 1
                db.addAuditLog(
                    "GLITCH",
                    existing.personName,
                    "تم رفض قفزة وهمية من المودم قدرها ${FormatUtils.formatBytes(deltaTotal)} خلال ${dtSec}ث!"
                )
            } else {
                val hasSplit = (sample.rxBytes > 0L || sample.txBytes > 0L)
                val deltaRx = if (hasSplit) {
                    if (sample.rxBytes >= lastRawRx) sample.rxBytes - lastRawRx else sample.rxBytes
                } else 0L
                val deltaTx = if (hasSplit) {
                    if (sample.txBytes >= lastRawTx) sample.txBytes - lastRawTx else sample.txBytes
                } else 0L

                accRx += deltaRx
                accTx += deltaTx
                accTotal += deltaTotal
                lastRawRx = sample.rxBytes
                lastRawTx = sample.txBytes
                lastRawTotal = normTotal
            }
        }
        // Case 3: Mid-interval modem reset (0 < normTotal < lastRawTotal)
        else {
            val drop = lastRawTotal - normTotal
            if (drop <= ROUNDING_NOISE_TOLERANCE && normTotal > 5L * 1024L * 1024L) {
                pendingZero = 0
            } else {
                pendingZero = 0
                if (normTotal > maxPlausibleDelta) {
                    glitchCount += 1
                    db.addAuditLog(
                        "GLITCH",
                        existing.personName,
                        "رفض قراءة شاذة بعد تصفير (${FormatUtils.formatBytes(normTotal)})."
                    )
                } else {
                    resetCount += 1
                    accRx += sample.rxBytes
                    accTx += sample.txBytes
                    accTotal += normTotal
                    db.addAuditLog(
                        "RESET",
                        existing.personName,
                        "إنقاذ تصفير! هبط عداد المودم من ${FormatUtils.formatBytes(lastRawTotal)} إلى ${FormatUtils.formatBytes(normTotal)}. التراكمي المحفوظ: ${FormatUtils.formatBytes(accTotal)}"
                    )
                    lastRawRx = sample.rxBytes
                    lastRawTx = sample.txBytes
                    lastRawTotal = normTotal
                }
            }
        }

        val updated = existing.copy(
            mac = sample.mac.ifBlank { existing.mac },
            lastIp = sample.ip.ifBlank { existing.lastIp },
            hostName = sample.hostName.ifBlank { existing.hostName },
            accRxBytes = accRx,
            accTxBytes = accTx,
            accTotalBytes = accTotal,
            lastRawRx = lastRawRx,
            lastRawTx = lastRawTx,
            lastRawTotal = lastRawTotal,
            pendingZeroCount = pendingZero,
            resetCount = resetCount,
            glitchCount = glitchCount,
            isOnline = sample.isOnline,
            lastSeenAt = now,
            lastPollAt = now
        )
        db.upsertDevice(updated)
    }

    private fun processGlobalCounter(rawGlobal: Long, now: Long, maxSpeedBps: Long) {
        val state = db.getGlobalCounter()
        if (state.lastPollAt == 0L) {
            db.saveGlobalCounter(
                state.copy(
                    accTotalBytes = 0L,
                    lastRawTotal = rawGlobal,
                    lastPollAt = now
                )
            )
            return
        }

        val dtSec = max(1L, (now - state.lastPollAt) / 1000L)
        val maxPlausible = max(MIN_SPIKE_FLOOR_BYTES * 2, dtSec * maxSpeedBps * 2)

        var acc = state.accTotalBytes
        var lastRaw = state.lastRawTotal
        var pendingZero = state.pendingZeroCount
        var resets = state.resetCount

        if (rawGlobal == 0L && lastRaw > 0L) {
            pendingZero += 1
            if (pendingZero >= 2) {
                resets += 1
                lastRaw = 0L
                pendingZero = 0
            }
        } else if (rawGlobal >= lastRaw) {
            pendingZero = 0
            val delta = rawGlobal - lastRaw
            if (delta <= maxPlausible) {
                acc += delta
                lastRaw = rawGlobal
            }
        } else {
            pendingZero = 0
            if (rawGlobal <= maxPlausible) {
                resets += 1
                acc += rawGlobal
                lastRaw = rawGlobal
            }
        }

        db.saveGlobalCounter(
            state.copy(
                accTotalBytes = acc,
                lastRawTotal = lastRaw,
                pendingZeroCount = pendingZero,
                resetCount = resets,
                lastPollAt = now
            )
        )
    }
}
