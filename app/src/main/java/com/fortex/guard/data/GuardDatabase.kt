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
        private const val DB_VERSION = 1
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
        // Reserved for future schema migrations without data loss
    }

    fun getConfig(): GuardConfig {
        return GuardConfig(
            baseUrl = prefs.getString("base_url", "http://192.168.8.1") ?: "http://192.168.8.1",
            customEndpoint = prefs.getString("custom_endpoint", "") ?: "",
            username = prefs.getString("username", "admin") ?: "admin",
            password = prefs.getString("password", "") ?: "",
            intervalSec = prefs.getInt("interval_sec", 15).coerceAtLeast(5),
            maxSpeedMBps = prefs.getInt("max_speed_mbps", 50).coerceAtLeast(10),
            quotaGb = prefs.getFloat("quota_gb", 0f).toDouble(),
            packageCost = prefs.getFloat("package_cost", 0f).toDouble(),
            currency = prefs.getString("currency", "ريال") ?: "ريال",
            serviceEnabled = prefs.getBoolean("service_enabled", false)
        )
    }

    fun saveConfig(cfg: GuardConfig) {
        prefs.edit()
            .putString("base_url", cfg.baseUrl.trimEnd('/'))
            .putString("custom_endpoint", cfg.customEndpoint.trim())
            .putString("username", cfg.username.trim())
            .putString("password", cfg.password)
            .putInt("interval_sec", cfg.intervalSec.coerceAtLeast(5))
            .putInt("max_speed_mbps", cfg.maxSpeedMBps.coerceAtLeast(10))
            .putFloat("quota_gb", cfg.quotaGb.toFloat())
            .putFloat("package_cost", cfg.packageCost.toFloat())
            .putString("currency", cfg.currency.ifBlank { "ريال" })
            .putBoolean("service_enabled", cfg.serviceEnabled)
            .apply()
    }

    fun setServiceEnabled(enabled: Boolean) {
        prefs.edit().putBoolean("service_enabled", enabled).apply()
    }

    fun saveLastRawResponse(raw: String, source: String) {
        val trimmed = if (raw.length > 12000) raw.substring(0, 12000) + "\n...[مقتطع]" else raw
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
            put("pending_zero_count", d.pendingZeroCount)
            put("reset_count", d.resetCount)
            put("glitch_count", d.glitchCount)
            put("is_online", if (d.isOnline) 1 else 0)
            put("last_seen_at", d.lastSeenAt)
            put("last_poll_at", d.lastPollAt)
        }
        writableDatabase.insertWithOnConflict("devices", null, cv, SQLiteDatabase.CONFLICT_REPLACE)
    }

    @Synchronized
    fun markAbsentDevicesOffline(presentKeys: Set<String>) {
        val all = getAllDevices()
        writableDatabase.beginTransaction()
        try {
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
                    pending_zero_count = 0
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
                put("reset_count", d.resetCount)
                put("glitch_count", d.glitchCount)
            })
        }
        root.put("devices", arr)
        return root.toString(2)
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
            pendingZeroCount = c.getInt(c.getColumnIndexOrThrow("pending_zero_count")),
            resetCount = c.getInt(c.getColumnIndexOrThrow("reset_count")),
            glitchCount = c.getInt(c.getColumnIndexOrThrow("glitch_count")),
            isOnline = c.getInt(c.getColumnIndexOrThrow("is_online")) == 1,
            lastSeenAt = c.getLong(c.getColumnIndexOrThrow("last_seen_at")),
            lastPollAt = c.getLong(c.getColumnIndexOrThrow("last_poll_at"))
        )
    }
}
