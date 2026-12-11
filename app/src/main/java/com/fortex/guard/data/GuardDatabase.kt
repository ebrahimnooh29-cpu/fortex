package com.fortex.guard.data

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import org.json.JSONArray
import org.json.JSONObject

class GuardDatabase(context: Context) : SQLiteOpenHelper(context, DB_NAME, null, DB_VERSION) {

    companion object {
        private const val DB_NAME = "fortex_guard.db"
        private const val DB_VERSION = 2
        private const val PREFS_NAME = "fortex_guard_config"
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
            try {
                db.execSQL("ALTER TABLE devices ADD COLUMN has_traffic_baseline INTEGER NOT NULL DEFAULT 0")
            } catch (_: Exception) {}
            try {
                db.execSQL("ALTER TABLE devices ADD COLUMN last_exact_traffic_at INTEGER NOT NULL DEFAULT 0")
            } catch (_: Exception) {}
            try {
                db.execSQL("ALTER TABLE devices ADD COLUMN pending_reset_raw INTEGER NOT NULL DEFAULT 0")
            } catch (_: Exception) {}
            try {
                db.execSQL("UPDATE devices SET has_traffic_baseline = 1 WHERE last_raw_total > 0")
            } catch (_: Exception) {}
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
            maxSpeedMBps = prefs.getInt("max_speed_mbps", 50).coerceAtLeast(10),
            quotaGb = prefs.getFloat("quota_gb", 0f).toDouble(),
            packageCost = prefs.getFloat("package_cost", 0f).toDouble(),
            currency = prefs.getString("currency", "ريال") ?: "ريال",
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
            .putInt("max_speed_mbps", cfg.maxSpeedMBps.coerceAtLeast(10))
            .putFloat("quota_gb", cfg.quotaGb.toFloat())
            .putFloat("package_cost", cfg.packageCost.toFloat())
            .putString("currency", cfg.currency.ifBlank { "ريال" })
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
        readableDatabase.rawQuery("SELECT * FROM devices ORDER BY acc_total DESC", null).use { c ->
            while (c.moveToNext()) {
                list.add(cursorToDevice(c))
            }
        }
        return list
    }

    @Synchronized
    fun getPersonSummaries(): List<PersonSummary> {
        val devices = getAllDevices()
        return devices.groupBy { it.personName.ifBlank { it.deviceKey } }
            .map { (person, devList) ->
                PersonSummary(
                    personName = person,
                    deviceCount = devList.size,
                    onlineDeviceCount = devList.count { it.isOnline },
                    accRxBytes = devList.sumOf { it.accRxBytes },
                    accTxBytes = devList.sumOf { it.accTxBytes },
                    accTotalBytes = devList.sumOf { it.accTotalBytes },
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
    fun deleteDevice(deviceKey: String) {
        writableDatabase.delete("devices", "device_key = ?", arrayOf(deviceKey))
    }

    @Synchronized
    fun resetSingleDeviceUsage(deviceKey: String) {
        val cv = ContentValues().apply {
            put("acc_rx", 0L)
            put("acc_tx", 0L)
            put("acc_total", 0L)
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
        root.put("version", 2)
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
