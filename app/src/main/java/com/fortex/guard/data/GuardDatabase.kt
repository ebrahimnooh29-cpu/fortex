package com.fortex.guard.data

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class GuardDatabase(context: Context) : SQLiteOpenHelper(context, DB_NAME, null, DB_VERSION) {

    companion object {
        private const val DB_NAME = "fortex_guard.db"
        private const val DB_VERSION = 3
        private const val PREFS_NAME = "fortex_guard_config"

        fun currentDayKey(): String {
            return SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date())
        }
    }

    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    override fun onConfigure(db: SQLiteDatabase) {
        super.onConfigure(db)
        db.enableWriteAheadLogging()
    }

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL("""
            CREATE TABLE devices (
                device_key TEXT PRIMARY KEY,
                mac TEXT NOT NULL,
                last_ip TEXT NOT NULL,
                host_name TEXT NOT NULL,
                person_name TEXT NOT NULL,
                acc_rx INTEGER NOT NULL DEFAULT 0,
                acc_tx INTEGER NOT NULL DEFAULT 0,
                acc_total INTEGER NOT NULL DEFAULT 0,
                today_total INTEGER NOT NULL DEFAULT 0,
                today_date_key TEXT NOT NULL DEFAULT '',
                last_delta_bytes INTEGER NOT NULL DEFAULT 0,
                last_delta_at INTEGER NOT NULL DEFAULT 0,
                last_raw_rx INTEGER NOT NULL DEFAULT 0,
                last_raw_tx INTEGER NOT NULL DEFAULT 0,
                last_raw_total INTEGER NOT NULL DEFAULT 0,
                has_traffic_baseline INTEGER NOT NULL DEFAULT 0,
                last_exact_traffic_at INTEGER NOT NULL DEFAULT 0,
                pending_reset_raw INTEGER NOT NULL DEFAULT 0,
                pending_zero_count INTEGER NOT NULL DEFAULT 0,
                reset_count INTEGER NOT NULL DEFAULT 0,
                glitch_count INTEGER NOT NULL DEFAULT 0,
                is_online INTEGER NOT NULL DEFAULT 0,
                last_seen_at INTEGER NOT NULL DEFAULT 0,
                last_poll_at INTEGER NOT NULL DEFAULT 0
            )
        """.trimIndent())

        db.execSQL("""
            CREATE TABLE global_counter (
                id INTEGER PRIMARY KEY CHECK (id = 1),
                acc_total INTEGER NOT NULL DEFAULT 0,
                last_raw_total INTEGER NOT NULL DEFAULT 0,
                pending_zero_count INTEGER NOT NULL DEFAULT 0,
                reset_count INTEGER NOT NULL DEFAULT 0,
                last_poll_at INTEGER NOT NULL DEFAULT 0
            )
        """.trimIndent())

        db.execSQL("INSERT INTO global_counter (id) VALUES (1)")

        db.execSQL("""
            CREATE TABLE audit_logs (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                timestamp INTEGER NOT NULL,
                level TEXT NOT NULL,
                device_key TEXT NOT NULL,
                message TEXT NOT NULL
            )
        """.trimIndent())
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        if (oldVersion < 2) {
            try { db.execSQL("ALTER TABLE devices ADD COLUMN has_traffic_baseline INTEGER NOT NULL DEFAULT 0") } catch (_: Exception) {}
            try { db.execSQL("ALTER TABLE devices ADD COLUMN last_exact_traffic_at INTEGER NOT NULL DEFAULT 0") } catch (_: Exception) {}
            try { db.execSQL("ALTER TABLE devices ADD COLUMN pending_reset_raw INTEGER NOT NULL DEFAULT 0") } catch (_: Exception) {}
            try { db.execSQL("UPDATE devices SET has_traffic_baseline = 1 WHERE last_raw_total > 0") } catch (_: Exception) {}
        }
        if (oldVersion < 3) {
            try { db.execSQL("ALTER TABLE devices ADD COLUMN today_total INTEGER NOT NULL DEFAULT 0") } catch (_: Exception) {}
            try { db.execSQL("ALTER TABLE devices ADD COLUMN today_date_key TEXT NOT NULL DEFAULT ''") } catch (_: Exception) {}
            try { db.execSQL("ALTER TABLE devices ADD COLUMN last_delta_bytes INTEGER NOT NULL DEFAULT 0") } catch (_: Exception) {}
            try { db.execSQL("ALTER TABLE devices ADD COLUMN last_delta_at INTEGER NOT NULL DEFAULT 0") } catch (_: Exception) {}
        }
    }

    private fun normalizeUrl(raw: String): String {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return ""
        return when {
            trimmed.startsWith("http://", ignoreCase = true) -> "http://" + trimmed.substring(7)
            trimmed.startsWith("https://", ignoreCase = true) -> "https://" + trimmed.substring(8)
            else -> trimmed
        }
    }

    fun getConfig(): GuardConfig {
        return GuardConfig(
            baseUrl = normalizeUrl(prefs.getString("base_url", "http://mobile.router") ?: "http://mobile.router").trimEnd('/'),
            customEndpoint = normalizeUrl(prefs.getString("custom_endpoint", "") ?: ""),
            usagePageUrl = normalizeUrl(prefs.getString("usage_page_url", "") ?: ""),
            username = prefs.getString("username", "admin") ?: "admin",
            password = prefs.getString("password", "") ?: "",
            autoLoginEnabled = prefs.getBoolean("auto_login_enabled", true),
            intervalSec = prefs.getInt("interval_sec", 30).coerceAtLeast(5),
            maxSpeedMBps = prefs.getInt("max_speed_mbps", 15).coerceAtLeast(5),
            maxSingleJumpMb = prefs.getInt("max_single_jump_mb", 500).coerceAtLeast(50),
            quotaGb = prefs.getFloat("quota_gb", 0f).toDouble(),
            packageCost = prefs.getFloat("package_cost", 0f).toDouble(),
            currency = prefs.getString("currency", "ريال") ?: "ريال",
            hourlyAlertMb = prefs.getInt("hourly_alert_mb", 500).coerceAtLeast(0),
            serviceEnabled = prefs.getBoolean("service_enabled", false),
            sortOption = prefs.getString("sort_option", SortOption.USAGE_DESC.name) ?: SortOption.USAGE_DESC.name,
            onlineOnlyFilter = prefs.getBoolean("online_only_filter", false)
        )
    }

    fun saveConfig(cfg: GuardConfig) {
        prefs.edit()
            .putString("base_url", normalizeUrl(cfg.baseUrl).trimEnd('/'))
            .putString("custom_endpoint", normalizeUrl(cfg.customEndpoint))
            .putString("usage_page_url", normalizeUrl(cfg.usagePageUrl))
            .putString("username", cfg.username.trim())
            .putString("password", cfg.password)
            .putBoolean("auto_login_enabled", cfg.autoLoginEnabled)
            .putInt("interval_sec", cfg.intervalSec.coerceAtLeast(5))
            .putInt("max_speed_mbps", cfg.maxSpeedMBps.coerceAtLeast(5))
            .putInt("max_single_jump_mb", cfg.maxSingleJumpMb.coerceAtLeast(50))
            .putFloat("quota_gb", cfg.quotaGb.toFloat())
            .putFloat("package_cost", cfg.packageCost.toFloat())
            .putString("currency", cfg.currency.ifBlank { "ريال" })
            .putInt("hourly_alert_mb", cfg.hourlyAlertMb.coerceAtLeast(0))
            .putBoolean("service_enabled", cfg.serviceEnabled)
            .putString("sort_option", cfg.sortOption)
            .putBoolean("online_only_filter", cfg.onlineOnlyFilter)
            .apply()
    }

    fun saveSortAndFilter(sortOption: SortOption, onlineOnly: Boolean) {
        prefs.edit()
            .putString("sort_option", sortOption.name)
            .putBoolean("online_only_filter", onlineOnly)
            .apply()
    }

    fun setServiceEnabled(enabled: Boolean) {
        prefs.edit().putBoolean("service_enabled", enabled).apply()
    }

    fun setBrowserAutoWatch(enabled: Boolean) {
        prefs.edit().putBoolean("browser_auto_watch", enabled).apply()
    }

    fun isBrowserAutoWatchEnabled(): Boolean {
        return prefs.getBoolean("browser_auto_watch", false)
    }

    fun getLastQuotaAlertLevel(): Int = prefs.getInt("last_quota_alert_pct", 0)
    fun setLastQuotaAlertLevel(pct: Int) {
        prefs.edit().putInt("last_quota_alert_pct", pct).apply()
    }

    fun getLastDeviceAlertTime(deviceKey: String): Long = prefs.getLong("alert_ts_$deviceKey", 0L)
    fun setLastDeviceAlertTime(deviceKey: String, ts: Long) {
        prefs.edit().putLong("alert_ts_$deviceKey", ts).apply()
    }

    fun saveLastRawResponse(raw: String, source: String) {
        val trimmed = if (raw.length > 14000) raw.substring(0, 14000) + "\n...[مقتطع]" else raw
        prefs.edit()
            .putString("last_raw_response", trimmed)
            .putString("last_raw_source", source)
            .putLong("last_poll_status_time", System.currentTimeMillis())
            .apply()
    }

    fun getLastRawResponse(): Pair<String, String> {
        val src = prefs.getString("last_raw_source", "لا يوجد") ?: "لا يوجد"
        val raw = prefs.getString("last_raw_response", "لم يتم استلام استجابة بعد.") ?: ""
        return Pair(src, raw)
    }

    fun saveLastStatusMessage(msg: String) {
        prefs.edit().putString("last_status_msg", msg).apply()
    }

    fun getLastStatusMessage(): String {
        return prefs.getString("last_status_msg", "بانتظار بدء الفحص...") ?: ""
    }

    @Synchronized
    fun getDevice(deviceKey: String): TrackedDevice? {
        readableDatabase.rawQuery("SELECT * FROM devices WHERE device_key = ?", arrayOf(deviceKey)).use { c ->
            if (!c.moveToFirst()) return null
            return cursorToDevice(c)
        }
    }

    @Synchronized
    fun getAllDevices(): List<TrackedDevice> {
        val list = mutableListOf<TrackedDevice>()
        val today = currentDayKey()
        readableDatabase.rawQuery("SELECT * FROM devices ORDER BY acc_total DESC", null).use { c ->
            while (c.moveToNext()) {
                val dev = cursorToDevice(c)
                list.add(if (dev.todayDateKey == today) dev else dev.copy(todayTotalBytes = 0L, todayDateKey = today))
            }
        }
        return list
    }

    @Synchronized
    fun getPersonSummaries(): List<PersonSummary> {
        val devices = getAllDevices()
        val now = System.currentTimeMillis()
        return devices.groupBy { it.personName.ifBlank { it.deviceKey } }
            .map { (person, devList) ->
                PersonSummary(
                    personName = person,
                    deviceCount = devList.size,
                    onlineDeviceCount = devList.count { it.isOnline },
                    accRxBytes = devList.sumOf { it.accRxBytes },
                    accTxBytes = devList.sumOf { it.accTxBytes },
                    accTotalBytes = devList.sumOf { it.accTotalBytes },
                    todayTotalBytes = devList.sumOf { it.todayTotalBytes },
                    liveDeltaBytes = devList.filter { (now - it.lastDeltaAt) < 120_000L }.sumOf { it.lastDeltaBytes },
                    totalResetsSaved = devList.sumOf { it.resetCount },
                    latestSeenAt = devList.maxOfOrNull { it.lastSeenAt } ?: 0L,
                    deviceKeys = devList.map { it.deviceKey }
                )
            }.sortedByDescending { it.accTotalBytes }
    }

    @Synchronized
    fun upsertDevice(d: TrackedDevice) {
        val cv = ContentValues().apply {
            put("device_key", d.deviceKey)
            put("mac", d.mac)
            put("last_ip", d.lastIp)
            put("host_name", d.hostName)
            put("person_name", d.personName)
            put("acc_rx", d.accRxBytes)
            put("acc_tx", d.accTxBytes)
            put("acc_total", d.accTotalBytes)
            put("today_total", d.todayTotalBytes)
            put("today_date_key", d.todayDateKey)
            put("last_delta_bytes", d.lastDeltaBytes)
            put("last_delta_at", d.lastDeltaAt)
            put("last_raw_rx", d.lastRawRx)
            put("last_raw_tx", d.lastRawTx)
            put("last_raw_total", d.lastRawTotal)
            put("has_traffic_baseline", if (d.hasTrafficBaseline) 1 else 0)
            put("last_exact_traffic_at", d.lastExactTrafficAt)
            put("pending_reset_raw", d.pendingResetRaw)
            put("pending_zero_count", d.pendingResetCount)
            put("reset_count", d.resetCount)
            put("glitch_count", d.glitchCount)
            put("is_online", if (d.isOnline) 1 else 0)
            put("last_seen_at", d.lastSeenAt)
            put("last_poll_at", d.lastPollAt)
        }
        writableDatabase.insertWithOnConflict("devices", null, cv, SQLiteDatabase.CONFLICT_REPLACE)
    }

    @Synchronized
    fun adjustDeviceUsageByDelta(deviceKey: String, deltaBytes: Long) {
        val dev = getDevice(deviceKey) ?: return
        val today = currentDayKey()
        val currentToday = if (dev.todayDateKey == today) dev.todayTotalBytes else 0L
        val updated = dev.copy(
            accTotalBytes = (dev.accTotalBytes + deltaBytes).coerceAtLeast(0L),
            todayTotalBytes = (currentToday + deltaBytes).coerceAtLeast(0L),
            todayDateKey = today
        )
        upsertDevice(updated)
        addAuditLog("INFO", dev.personName, "تعديل يدوي للرصيد بمقدار ${if (deltaBytes >= 0) "+" else ""}${deltaBytes / (1024 * 1024)} MB.")
    }

    @Synchronized
    fun adjustPersonUsageByDelta(personName: String, deltaBytes: Long) {
        val devices = getAllDevices().filter { it.personName == personName }
        val primary = devices.maxByOrNull { it.accTotalBytes } ?: return
        adjustDeviceUsageByDelta(primary.deviceKey, deltaBytes)
    }

    @Synchronized
    fun deleteDevice(deviceKey: String) {
        writableDatabase.delete("devices", "device_key = ?", arrayOf(deviceKey))
    }

    @Synchronized
    fun resetSingleDeviceUsage(deviceKey: String) {
        val cv = ContentValues().apply {
            put("acc_rx", 0L)
            put("acc_tx", 0L)
            put("acc_total", 0L)
            put("today_total", 0L)
            put("last_delta_bytes", 0L)
            put("reset_count", 0)
            put("glitch_count", 0)
            put("pending_zero_count", 0)
            put("pending_reset_raw", 0L)
        }
        writableDatabase.update("devices", cv, "device_key = ?", arrayOf(deviceKey))
        addAuditLog("INFO", deviceKey, "تم تصفير الرصيد التراكمي لهذا الجهاز يدوياً مع حفظ نقطة الأساس.")
    }

    @Synchronized
    fun resetPersonUsage(personName: String) {
        val cv = ContentValues().apply {
            put("acc_rx", 0L)
            put("acc_tx", 0L)
            put("acc_total", 0L)
            put("today_total", 0L)
            put("last_delta_bytes", 0L)
            put("reset_count", 0)
            put("glitch_count", 0)
            put("pending_zero_count", 0)
            put("pending_reset_raw", 0L)
        }
        writableDatabase.update("devices", cv, "person_name = ?", arrayOf(personName))
        addAuditLog("INFO", personName, "تم تصفير الرصيد التراكمي للشخص (بعد التحاسب) مع حفظ نقاط الأساس.")
    }

    @Synchronized
    fun updatePresenceList(onlineSamples: List<PresenceSample>) {
        val now = System.currentTimeMillis()
        val today = currentDayKey()
        val presentKeys = onlineSamples.map { it.key }.toSet()

        writableDatabase.beginTransaction()
        try {
            for (p in onlineSamples) {
                val existing = getDevice(p.key)
                if (existing == null) {
                    val cleanName = if (p.hostName.isNotBlank() && p.hostName != "-" && !p.hostName.equals("UNKNOWN", true)) {
                        p.hostName
                    } else {
                        p.key
                    }
                    upsertDevice(
                        TrackedDevice(
                            deviceKey = p.key,
                            mac = p.mac,
                            lastIp = p.ip,
                            hostName = p.hostName,
                            personName = cleanName,
                            accRxBytes = 0L,
                            accTxBytes = 0L,
                            accTotalBytes = 0L,
                            todayTotalBytes = 0L,
                            todayDateKey = today,
                            lastDeltaBytes = 0L,
                            lastDeltaAt = 0L,
                            lastRawRx = 0L,
                            lastRawTx = 0L,
                            lastRawTotal = 0L,
                            hasTrafficBaseline = false,
                            lastExactTrafficAt = 0L,
                            pendingResetRaw = 0L,
                            pendingResetCount = 0,
                            resetCount = 0,
                            glitchCount = 0,
                            isOnline = true,
                            lastSeenAt = now,
                            lastPollAt = 0L
                        )
                    )
                } else {
                    val betterHost = if (p.hostName.isNotBlank() && !p.hostName.equals("UNKNOWN", true)) p.hostName else existing.hostName
                    val betterPerson = if (existing.personName == existing.deviceKey && betterHost.isNotBlank() && !betterHost.equals("UNKNOWN", true)) {
                        betterHost
                    } else {
                        existing.personName
                    }
                    upsertDevice(
                        existing.copy(
                            mac = p.mac.ifBlank { existing.mac },
                            lastIp = p.ip.ifBlank { existing.lastIp },
                            hostName = betterHost,
                            personName = betterPerson,
                            isOnline = true,
                            lastSeenAt = now
                        )
                    )
                }
            }

            val all = getAllDevices()
            for (d in all) {
                if (d.isOnline && !presentKeys.contains(d.deviceKey)) {
                    val cv = ContentValues().apply { put("is_online", 0) }
                    writableDatabase.update("devices", cv, "device_key = ?", arrayOf(d.deviceKey))
                }
            }
            writableDatabase.setTransactionSuccessful()
        } finally {
            writableDatabase.endTransaction()
        }
    }

    @Synchronized
    fun assignPersonToDevice(deviceKey: String, personName: String) {
        val cv = ContentValues().apply { put("person_name", personName.trim()) }
        writableDatabase.update("devices", cv, "device_key = ?", arrayOf(deviceKey))
    }

    @Synchronized
    fun renamePerson(oldName: String, newName: String) {
        val cv = ContentValues().apply { put("person_name", newName.trim()) }
        writableDatabase.update("devices", cv, "person_name = ?", arrayOf(oldName))
    }

    @Synchronized
    fun resetCycleKeepBaselines() {
        writableDatabase.beginTransaction()
        try {
            writableDatabase.execSQL("""
                UPDATE devices SET
                    acc_rx = 0,
                    acc_tx = 0,
                    acc_total = 0,
                    today_total = 0,
                    last_delta_bytes = 0,
                    reset_count = 0,
                    glitch_count = 0,
                    pending_zero_count = 0,
                    pending_reset_raw = 0
            """.trimIndent())
            writableDatabase.execSQL("""
                UPDATE global_counter SET
                    acc_total = 0,
                    reset_count = 0,
                    pending_zero_count = 0
                WHERE id = 1
            """.trimIndent())
            writableDatabase.setTransactionSuccessful()
        } finally {
            writableDatabase.endTransaction()
        }
        setLastQuotaAlertLevel(0)
        addAuditLog("INFO", "SYSTEM", "تم بدء دورة باقة جديدة مع تثبيت القراءات الحالية للمودم كنقطة صفرية.")
    }

    @Synchronized
    fun getGlobalCounter(): GlobalCounterState {
        readableDatabase.rawQuery("SELECT * FROM global_counter WHERE id = 1", null).use { c ->
            if (!c.moveToFirst()) return GlobalCounterState(0, 0, 0, 0, 0)
            return GlobalCounterState(
                accTotalBytes = c.getLong(c.getColumnIndexOrThrow("acc_total")),
                lastRawTotal = c.getLong(c.getColumnIndexOrThrow("last_raw_total")),
                pendingZeroCount = c.getInt(c.getColumnIndexOrThrow("pending_zero_count")),
                resetCount = c.getInt(c.getColumnIndexOrThrow("reset_count")),
                lastPollAt = c.getLong(c.getColumnIndexOrThrow("last_poll_at"))
            )
        }
    }

    @Synchronized
    fun saveGlobalCounter(state: GlobalCounterState) {
        val cv = ContentValues().apply {
            put("acc_total", state.accTotalBytes)
            put("last_raw_total", state.lastRawTotal)
            put("pending_zero_count", state.pendingZeroCount)
            put("reset_count", state.resetCount)
            put("last_poll_at", state.lastPollAt)
        }
        writableDatabase.update("global_counter", cv, "id = 1", null)
    }

    @Synchronized
    fun addAuditLog(level: String, deviceKey: String, message: String) {
        val cv = ContentValues().apply {
            put("timestamp", System.currentTimeMillis())
            put("level", level)
            put("device_key", deviceKey)
            put("message", message)
        }
        writableDatabase.insert("audit_logs", null, cv)
        writableDatabase.execSQL("""
            DELETE FROM audit_logs WHERE id NOT IN (
                SELECT id FROM audit_logs ORDER BY id DESC LIMIT 400
            )
        """.trimIndent())
    }

    @Synchronized
    fun getAuditLogs(limit: Int = 150): List<AuditLogEntry> {
        val list = mutableListOf<AuditLogEntry>()
        readableDatabase.rawQuery("SELECT * FROM audit_logs ORDER BY id DESC LIMIT ?", arrayOf(limit.toString())).use { c ->
            while (c.moveToNext()) {
                list.add(
                    AuditLogEntry(
                        id = c.getLong(c.getColumnIndexOrThrow("id")),
                        timestamp = c.getLong(c.getColumnIndexOrThrow("timestamp")),
                        level = c.getString(c.getColumnIndexOrThrow("level")),
                        deviceKey = c.getString(c.getColumnIndexOrThrow("device_key")),
                        message = c.getString(c.getColumnIndexOrThrow("message"))
                    )
                )
            }
        }
        return list
    }

    @Synchronized
    fun clearAuditLogs() {
        writableDatabase.delete("audit_logs", null, null)
    }

    @Synchronized
    fun exportBackupJson(): String {
        val root = JSONObject()
        root.put("version", 3)
        root.put("exported_at", System.currentTimeMillis())
        root.put("global_acc_total", getGlobalCounter().accTotalBytes)
        val arr = JSONArray()
        for (d in getAllDevices()) {
            arr.put(JSONObject().apply {
                put("device_key", d.deviceKey)
                put("mac", d.mac)
                put("last_ip", d.lastIp)
                put("host_name", d.hostName)
                put("person_name", d.personName)
                put("acc_rx", d.accRxBytes)
                put("acc_tx", d.accTxBytes)
                put("acc_total", d.accTotalBytes)
                put("today_total", d.todayTotalBytes)
                put("today_date_key", d.todayDateKey)
                put("last_raw_total", d.lastRawTotal)
                put("reset_count", d.resetCount)
                put("glitch_count", d.glitchCount)
            })
        }
        root.put("devices", arr)
        return root.toString(2)
    }

    @Synchronized
    fun importBackupJson(jsonText: String): Int {
        val root = JSONObject(jsonText)
        val arr = root.getJSONArray("devices")
        val now = System.currentTimeMillis()
        val today = currentDayKey()
        var count = 0
        writableDatabase.beginTransaction()
        try {
            for (i in 0 until arr.length()) {
                val obj = arr.getJSONObject(i)
                val key = obj.getString("device_key").trim().uppercase()
                if (key.isEmpty()) continue
                val existing = getDevice(key)
                val rawTotal = obj.optLong("last_raw_total", existing?.lastRawTotal ?: 0L)
                val dev = TrackedDevice(
                    deviceKey = key,
                    mac = obj.optString("mac", key),
                    lastIp = obj.optString("last_ip", existing?.lastIp ?: ""),
                    hostName = obj.optString("host_name", existing?.hostName ?: ""),
                    personName = obj.optString("person_name", key),
                    accRxBytes = obj.optLong("acc_rx", 0L),
                    accTxBytes = obj.optLong("acc_tx", 0L),
                    accTotalBytes = obj.optLong("acc_total", 0L),
                    todayTotalBytes = obj.optLong("today_total", 0L),
                    todayDateKey = obj.optString("today_date_key", today),
                    lastDeltaBytes = 0L,
                    lastDeltaAt = 0L,
                    lastRawRx = existing?.lastRawRx ?: 0L,
                    lastRawTx = existing?.lastRawTx ?: 0L,
                    lastRawTotal = rawTotal,
                    hasTrafficBaseline = rawTotal > 0L || (existing?.hasTrafficBaseline ?: false),
                    lastExactTrafficAt = existing?.lastExactTrafficAt ?: 0L,
                    pendingResetRaw = 0L,
                    pendingResetCount = 0,
                    resetCount = obj.optInt("reset_count", 0),
                    glitchCount = obj.optInt("glitch_count", 0),
                    isOnline = existing?.isOnline ?: false,
                    lastSeenAt = now,
                    lastPollAt = now
                )
                upsertDevice(dev)
                count++
            }
            writableDatabase.setTransactionSuccessful()
        } finally {
            writableDatabase.endTransaction()
        }
        addAuditLog("INFO", "SYSTEM", "تم استرجاع نسخة احتياطية لـ $count جهاز بنجاح.")
        return count
    }

    private fun cursorToDevice(c: android.database.Cursor): TrackedDevice {
        return TrackedDevice(
            deviceKey = c.getString(c.getColumnIndexOrThrow("device_key")),
            mac = c.getString(c.getColumnIndexOrThrow("mac")),
            lastIp = c.getString(c.getColumnIndexOrThrow("last_ip")),
            hostName = c.getString(c.getColumnIndexOrThrow("host_name")),
            personName = c.getString(c.getColumnIndexOrThrow("person_name")),
            accRxBytes = c.getLong(c.getColumnIndexOrThrow("acc_rx")),
            accTxBytes = c.getLong(c.getColumnIndexOrThrow("acc_tx")),
            accTotalBytes = c.getLong(c.getColumnIndexOrThrow("acc_total")),
            todayTotalBytes = c.getLong(c.getColumnIndexOrThrow("today_total")),
            todayDateKey = c.getString(c.getColumnIndexOrThrow("today_date_key")),
            lastDeltaBytes = c.getLong(c.getColumnIndexOrThrow("last_delta_bytes")),
            lastDeltaAt = c.getLong(c.getColumnIndexOrThrow("last_delta_at")),
            lastRawRx = c.getLong(c.getColumnIndexOrThrow("last_raw_rx")),
            lastRawTx = c.getLong(c.getColumnIndexOrThrow("last_raw_tx")),
            lastRawTotal = c.getLong(c.getColumnIndexOrThrow("last_raw_total")),
            hasTrafficBaseline = c.getInt(c.getColumnIndexOrThrow("has_traffic_baseline")) == 1,
            lastExactTrafficAt = c.getLong(c.getColumnIndexOrThrow("last_exact_traffic_at")),
            pendingResetRaw = c.getLong(c.getColumnIndexOrThrow("pending_reset_raw")),
            pendingResetCount = c.getInt(c.getColumnIndexOrThrow("pending_zero_count")),
            resetCount = c.getInt(c.getColumnIndexOrThrow("reset_count")),
            glitchCount = c.getInt(c.getColumnIndexOrThrow("glitch_count")),
            isOnline = c.getInt(c.getColumnIndexOrThrow("is_online")) == 1,
            lastSeenAt = c.getLong(c.getColumnIndexOrThrow("last_seen_at")),
            lastPollAt = c.getLong(c.getColumnIndexOrThrow("last_poll_at"))
        )
    }
}
