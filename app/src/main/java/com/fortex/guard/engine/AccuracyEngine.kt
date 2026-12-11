package com.fortex.guard.engine

import com.fortex.guard.data.GuardDatabase
import com.fortex.guard.data.ParsedModemSnapshot
import com.fortex.guard.data.RawDeviceSample
import com.fortex.guard.data.TrackedDevice
import com.fortex.guard.ui.FormatUtils
import kotlin.math.max

/**
 * المحرك الإحصائي المطور (الإصدار 2.0):
 * 1. يفصل تماماً بين بيانات الاستهلاك وبيانات الاتصال (لا يقبل قراءات صفرية من قوائم الاتصال فقط).
 * 2. يعالج التأسيس الأولي (hasTrafficBaseline) فلا يرفض الاستهلاك القائم مسبقاً كـ "قفزة وهمية".
 * 3. يحمي من اختلاف التقريب بين DOM المقرب (1.39Gb) والبايتات الدقيقة من API (يمنع التصفير الكاذب).
 * 4. يطبق تأكيداً ثنائياً (2-Poll Confirmation) على أي هبوط أو تصفير قبل اعتماده، مما يمنع الازدواج نهائياً.
 * 5. يرفض القفزات الوهمية التي تتجاوز السقف الفيزيائي للسرعة.
 */
class AccuracyEngine(private val db: GuardDatabase) {

    companion object {
        private const val MIN_SPIKE_FLOOR_BYTES = 200L * 1024L * 1024L      // 200 MB floor
        private const val APPROX_JITTER_FLOOR_BYTES = 16L * 1024L * 1024L   // 16 MB (~0.015 GB rounding tolerance)
        private const val EXACT_SOURCE_PRIORITY_WINDOW_MS = 90_000L         // Prefer exact API over rounded DOM for 90s
    }

    @Synchronized
    fun processSnapshot(snapshot: ParsedModemSnapshot): Int {
        val now = System.currentTimeMillis()
        val cfg = db.getConfig()
        val maxSpeedBytesPerSec = cfg.maxSpeedMBps.toLong() * 1024L * 1024L

        var processedCount = 0
        for (sample in snapshot.devices) {
            if (!sample.hasTrafficData) continue
            processSingleDevice(sample, now, maxSpeedBytesPerSec)
            processedCount++
        }

        val gTotal = snapshot.globalTotalBytes ?: run {
            val grx = snapshot.globalRxBytes
            val gtx = snapshot.globalTxBytes
            if (grx != null || gtx != null) (grx ?: 0L) + (gtx ?: 0L) else null
        }
        if (gTotal != null && gTotal >= 0L) {
            processGlobalCounter(gTotal, now, maxSpeedBytesPerSec)
        }

        return processedCount
    }

    private fun processSingleDevice(sample: RawDeviceSample, now: Long, maxSpeedBps: Long) {
        val normTotal = if (sample.totalBytes > 0L) sample.totalBytes else (sample.rxBytes + sample.txBytes)
        val existing = db.getDevice(sample.key)

        // Brand-new device discovered directly from a traffic source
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

        // If an approximate DOM scrape arrives while exact JSON API is actively working, skip it to prevent rounding jitter!
        if (sample.isApproximate && existing.lastExactTrafficAt > 0L && (now - existing.lastExactTrafficAt) < EXACT_SOURCE_PRIORITY_WINDOW_MS) {
            return
        }

        // First real traffic reading for a device that was previously created ONLY by presence list (get_conn_clients_info)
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
        val maxPlausibleDelta = max(MIN_SPIKE_FLOOR_BYTES, dtSec * maxSpeedBps)

        var accRx = existing.accRxBytes
        var accTx = existing.accTxBytes
        var accTotal = existing.accTotalBytes
        var lastRawRx = existing.lastRawRx
        var lastRawTx = existing.lastRawTx
        var lastRawTotal = existing.lastRawTotal
        var pendingResetRaw = existing.pendingResetRaw
        var pendingResetCount = existing.pendingResetCount
        var resetCount = existing.resetCount
        var glitchCount = existing.glitchCount

        // Case A: Monotonic increase or unchanged (normTotal >= lastRawTotal)
        if (normTotal >= lastRawTotal) {
            // If we had a pending drop, it was a false transient dip — cancel it cleanly!
            pendingResetCount = 0
            pendingResetRaw = 0L

            val deltaTotal = normTotal - lastRawTotal
            if (deltaTotal > maxPlausibleDelta) {
                glitchCount += 1
                db.addAuditLog(
                    "GLITCH",
                    existing.personName,
                    "رفض قفزة وهمية قدرها ${FormatUtils.formatBytes(deltaTotal)} خلال ${dtSec}ث (السابق: ${FormatUtils.formatBytes(lastRawTotal)})."
                )
            } else if (deltaTotal > 0L) {
                val hasSplit = (sample.rxBytes > 0L || sample.txBytes > 0L)
                val deltaRx = if (hasSplit && sample.rxBytes >= lastRawRx) sample.rxBytes - lastRawRx else 0L
                val deltaTx = if (hasSplit && sample.txBytes >= lastRawTx) sample.txBytes - lastRawTx else 0L

                accRx += deltaRx
                accTx += deltaTx
                accTotal += deltaTotal
                lastRawRx = sample.rxBytes
                lastRawTx = sample.txBytes
                lastRawTotal = normTotal
            }
        }
        // Case B: Reading dropped below previous raw counter (normTotal < lastRawTotal)
        else {
            val drop = lastRawTotal - normTotal
            // Guard against Mb/Gb rounding jitter (e.g., 1.39 GB rounded vs exact bytes)
            val jitterTolerance = if (sample.isApproximate) {
                max(APPROX_JITTER_FLOOR_BYTES, (lastRawTotal * 2L) / 100L) // 2% or 16 MB for rounded DOM strings
            } else {
                1024L * 1024L // 1 MB tolerance for exact integer counters
            }

            if (normTotal > 0L && drop <= jitterTolerance) {
                // Minor backward rounding jitter — ignore without resetting or adding!
                pendingResetCount = 0
                pendingResetRaw = 0L
            } else {
                // Significant drop (either to 0 or genuine mid-interval counter reset)
                // Require 2 consecutive low readings before confirming reset to eliminate transient double-counting!
                pendingResetCount += 1
                if (pendingResetCount < 2) {
                    pendingResetRaw = normTotal
                    db.addAuditLog(
                        "INFO",
                        existing.personName,
                        "انخفاض مؤقت للعداد (${FormatUtils.formatBytes(lastRawTotal)} ← ${FormatUtils.formatBytes(normTotal)}) — بانتظار الفحص التالي للتأكيد ومنع الازدواج."
                    )
                } else {
                    // Confirmed genuine modem counter reset!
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
