package com.fortex.guard.engine

import com.fortex.guard.data.GuardDatabase
import com.fortex.guard.data.ParsedModemSnapshot
import com.fortex.guard.data.RawDeviceSample
import com.fortex.guard.data.TrackedDevice
import com.fortex.guard.ui.FormatUtils
import kotlin.math.max
import kotlin.math.min

class AccuracyEngine(private val db: GuardDatabase) {

    companion object {
        private const val MIN_SPIKE_FLOOR_BYTES = 120L * 1024L * 1024L
        private const val APPROX_JITTER_FLOOR_BYTES = 16L * 1024L * 1024L
        private const val EXACT_SOURCE_PRIORITY_WINDOW_MS = 10L * 60L * 1000L // 10 minutes
    }

    @Synchronized
    fun processSnapshot(snapshot: ParsedModemSnapshot): Int {
        val now = System.currentTimeMillis()
        val cfg = db.getConfig()
        val maxSpeedBytesPerSec = cfg.maxSpeedMBps.toLong() * 1024L * 1024L
        val maxSingleJumpBytes = cfg.maxSingleJumpMb.toLong() * 1024L * 1024L

        var processedCount = 0
        for (sample in snapshot.devices) {
            if (!sample.hasTrafficData) continue
            processSingleDevice(sample, now, maxSpeedBytesPerSec, maxSingleJumpBytes)
            processedCount++
        }

        val gTotal = snapshot.globalTotalBytes ?: run {
            val grx = snapshot.globalRxBytes
            val gtx = snapshot.globalTxBytes
            if (grx != null || gtx != null) (grx ?: 0L) + (gtx ?: 0L) else null
        }
        if (gTotal != null && gTotal >= 0L) {
            processGlobalCounter(gTotal, now, maxSpeedBytesPerSec, maxSingleJumpBytes)
        }

        return processedCount
    }

    private fun processSingleDevice(sample: RawDeviceSample, now: Long, maxSpeedBps: Long, maxSingleJumpBytes: Long) {
        val normTotal = if (sample.totalBytes > 0L) sample.totalBytes else (sample.rxBytes + sample.txBytes)
        val existing = db.getDevice(sample.key)
        val today = GuardDatabase.currentDayKey()

        if (existing == null) {
            val defaultName = pickBestDisplayName(sample.hostName, sample.key)
            val newDev = TrackedDevice(
                deviceKey = sample.key,
                mac = sample.mac,
                lastIp = sample.ip,
                hostName = sample.hostName,
                personName = defaultName,
                accRxBytes = sample.rxBytes,
                accTxBytes = sample.txBytes,
                accTotalBytes = normTotal,
                todayTotalBytes = 0L,
                todayDateKey = today,
                lastDeltaBytes = 0L,
                lastDeltaAt = 0L,
                lastRawRx = sample.rxBytes,
                lastRawTx = sample.txBytes,
                lastRawTotal = normTotal,
                hasTrafficBaseline = true,
                lastExactTrafficAt = if (!sample.isApproximate) now else 0L,
                pendingResetRaw = 0L,
                pendingResetCount = 0,
                resetCount = 0,
                glitchCount = 0,
                isOnline = sample.isOnline ?: false,
                lastSeenAt = now,
                lastPollAt = now
            )
            db.upsertDevice(newDev)
            db.addAuditLog("INFO", defaultName, "تأسيس جهاز جديد برصيد أولي من المودم: ${FormatUtils.formatBytes(normTotal)}")
            return
        }

        if (sample.isApproximate && existing.lastExactTrafficAt > 0L && (now - existing.lastExactTrafficAt) < EXACT_SOURCE_PRIORITY_WINDOW_MS) {
            return
        }

        val currentToday = if (existing.todayDateKey == today) existing.todayTotalBytes else 0L

        if (!existing.hasTrafficBaseline) {
            val betterHost = pickBetterHost(sample.hostName, existing.hostName)
            val betterPerson = if (existing.personName == existing.deviceKey) pickBestDisplayName(betterHost, existing.deviceKey) else existing.personName
            val baselined = existing.copy(
                mac = sample.mac.ifBlank { existing.mac },
                lastIp = sample.ip.ifBlank { existing.lastIp },
                hostName = betterHost,
                personName = betterPerson,
                accRxBytes = existing.accRxBytes + sample.rxBytes,
                accTxBytes = existing.accTxBytes + sample.txBytes,
                accTotalBytes = existing.accTotalBytes + normTotal,
                todayTotalBytes = currentToday,
                todayDateKey = today,
                lastRawRx = sample.rxBytes,
                lastRawTx = sample.txBytes,
                lastRawTotal = normTotal,
                hasTrafficBaseline = true,
                lastExactTrafficAt = if (!sample.isApproximate) now else existing.lastExactTrafficAt,
                pendingResetRaw = 0L,
                pendingResetCount = 0,
                isOnline = sample.isOnline ?: existing.isOnline,
                lastSeenAt = now,
                lastPollAt = now
            )
            db.upsertDevice(baselined)
            db.addAuditLog("INFO", betterPerson, "تثبيت خط الأساس لأول قراءة استهلاك: ${FormatUtils.formatBytes(normTotal)}")
            return
        }

        val dtSec = max(1L, if (existing.lastPollAt > 0L) (now - existing.lastPollAt) / 1000L else 15L)
        val speedCap = max(MIN_SPIKE_FLOOR_BYTES, dtSec * maxSpeedBps)
        val maxPlausibleDelta = min(speedCap, maxSingleJumpBytes)

        var accRx = existing.accRxBytes
        var accTx = existing.accTxBytes
        var accTotal = existing.accTotalBytes
        var todayTotal = currentToday
        var lastDeltaBytes = if ((now - existing.lastDeltaAt) < 120_000L) existing.lastDeltaBytes else 0L
        var lastDeltaAt = existing.lastDeltaAt
        var lastRawRx = existing.lastRawRx
        var lastRawTx = existing.lastRawTx
        var lastRawTotal = existing.lastRawTotal
        var pendingResetRaw = existing.pendingResetRaw
        var pendingResetCount = existing.pendingResetCount
        var resetCount = existing.resetCount
        var glitchCount = existing.glitchCount

        if (normTotal >= lastRawTotal) {
            pendingResetCount = 0
            pendingResetRaw = 0L

            val deltaTotal = normTotal - lastRawTotal
            if (deltaTotal > maxPlausibleDelta) {
                glitchCount += 1
                db.addAuditLog(
                    "GLITCH",
                    existing.personName,
                    "رفض قفزة وهمية قدرها ${FormatUtils.formatBytes(deltaTotal)} خلال ${dtSec}ث (السقف: ${FormatUtils.formatBytes(maxPlausibleDelta)})."
                )
            } else if (deltaTotal > 0L) {
                val hasSplit = (sample.rxBytes > 0L || sample.txBytes > 0L)
                val deltaRx = if (hasSplit && sample.rxBytes >= lastRawRx) sample.rxBytes - lastRawRx else 0L
                val deltaTx = if (hasSplit && sample.txBytes >= lastRawTx) sample.txBytes - lastRawTx else 0L

                accRx += deltaRx
                accTx += deltaTx
                accTotal += deltaTotal
                todayTotal += deltaTotal
                lastDeltaBytes = deltaTotal
                lastDeltaAt = now
                lastRawRx = sample.rxBytes
                lastRawTx = sample.txBytes
                lastRawTotal = normTotal
            }
        } else {
            val drop = lastRawTotal - normTotal
            val jitterTolerance = if (sample.isApproximate) {
                max(APPROX_JITTER_FLOOR_BYTES, (lastRawTotal * 2L) / 100L)
            } else {
                1024L * 1024L
            }

            if (normTotal > 0L && drop <= jitterTolerance) {
                pendingResetCount = 0
                pendingResetRaw = 0L
            } else {
                pendingResetCount += 1
                if (pendingResetCount < 2) {
                    pendingResetRaw = normTotal
                    db.addAuditLog(
                        "INFO",
                        existing.personName,
                        "انخفاض مؤقت للعداد (${FormatUtils.formatBytes(lastRawTotal)} ← ${FormatUtils.formatBytes(normTotal)}) — بانتظار الفحص التالي للتأكيد ومنع الازدواج."
                    )
                } else {
                    if (normTotal > maxPlausibleDelta) {
                        glitchCount += 1
                        pendingResetCount = 0
                        pendingResetRaw = 0L
                        db.addAuditLog(
                            "GLITCH",
                            existing.personName,
                            "رفض قراءة شاذة بعد تأكيد التصفير (${FormatUtils.formatBytes(normTotal)})."
                        )
                    } else {
                        resetCount += 1
                        accRx += sample.rxBytes
                        accTx += sample.txBytes
                        accTotal += normTotal
                        todayTotal += normTotal
                        if (normTotal > 0L) {
                            lastDeltaBytes = normTotal
                            lastDeltaAt = now
                        }
                        db.addAuditLog(
                            "RESET",
                            existing.personName,
                            "تم تأكيد تصفير المودم (${FormatUtils.formatBytes(lastRawTotal)} ← ${FormatUtils.formatBytes(normTotal)}) — حُفظ الرصيد التراكمي: ${FormatUtils.formatBytes(accTotal)}"
                        )
                        lastRawRx = sample.rxBytes
                        lastRawTx = sample.txBytes
                        lastRawTotal = normTotal
                        pendingResetCount = 0
                        pendingResetRaw = 0L
                    }
                }
            }
        }

        val betterHost = pickBetterHost(sample.hostName, existing.hostName)
        val betterPerson = if (existing.personName == existing.deviceKey) pickBestDisplayName(betterHost, existing.deviceKey) else existing.personName

        val updated = existing.copy(
            mac = sample.mac.ifBlank { existing.mac },
            lastIp = sample.ip.ifBlank { existing.lastIp },
            hostName = betterHost,
            personName = betterPerson,
            accRxBytes = accRx,
            accTxBytes = accTx,
            accTotalBytes = accTotal,
            todayTotalBytes = todayTotal,
            todayDateKey = today,
            lastDeltaBytes = lastDeltaBytes,
            lastDeltaAt = lastDeltaAt,
            lastRawRx = lastRawRx,
            lastRawTx = lastRawTx,
            lastRawTotal = lastRawTotal,
            hasTrafficBaseline = true,
            lastExactTrafficAt = if (!sample.isApproximate) now else existing.lastExactTrafficAt,
            pendingResetRaw = pendingResetRaw,
            pendingResetCount = pendingResetCount,
            resetCount = resetCount,
            glitchCount = glitchCount,
            isOnline = sample.isOnline ?: existing.isOnline,
            lastSeenAt = now,
            lastPollAt = now
        )
        db.upsertDevice(updated)
    }

    private fun pickBetterHost(candidate: String, existing: String): String {
        val c = candidate.trim()
        if (c.isBlank() || c == "-" || c.equals("UNKNOWN", true) || c == "متاح" || c == "غير" || c.contains("{")) {
            return existing
        }
        return c
    }

    private fun pickBestDisplayName(hostName: String, key: String): String {
        val c = hostName.trim()
        return if (c.isBlank() || c == "-" || c.equals("UNKNOWN", true) || c == "متاح" || c == "غير" || c.contains("{")) {
            key
        } else {
            c
        }
    }

    private fun processGlobalCounter(rawGlobal: Long, now: Long, maxSpeedBps: Long, maxSingleJumpBytes: Long) {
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
        val maxPlausible = min(max(MIN_SPIKE_FLOOR_BYTES * 2, dtSec * maxSpeedBps * 2), maxSingleJumpBytes * 2)

        var acc = state.accTotalBytes
        var lastRaw = state.lastRawTotal
        var pendingZero = state.pendingZeroCount
        var resets = state.resetCount

        if (rawGlobal >= lastRaw) {
            pendingZero = 0
            val delta = rawGlobal - lastRaw
            if (delta <= maxPlausible) {
                acc += delta
                lastRaw = rawGlobal
            }
        } else {
            pendingZero += 1
            if (pendingZero >= 2 && rawGlobal <= maxPlausible) {
                resets += 1
                acc += rawGlobal
                lastRaw = rawGlobal
                pendingZero = 0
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
