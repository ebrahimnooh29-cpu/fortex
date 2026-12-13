package com.yasser.fortexguard.data

import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import com.yasser.fortexguard.model.AccuracyLogEntry
import com.yasser.fortexguard.model.DeviceRecord
import com.yasser.fortexguard.model.MonitorMode
import com.yasser.fortexguard.model.PersonSummary
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class GuardDatabase(context: Context) : SQLiteOpenHelper(context, DB_NAME, null, DB_VERSION) {

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE devices (
                device_key TEXT NOT NULL,
                source_mode TEXT NOT NULL,
                hostname TEXT NOT NULL DEFAULT '',
                person_name TEXT NOT NULL DEFAULT '',
                last_raw_total INTEGER NOT NULL DEFAULT 0,
                total_bytes INTEGER NOT NULL DEFAULT 0,
                today_total_bytes INTEGER NOT NULL DEFAULT 0,
                day_key TEXT NOT NULL DEFAULT '',
                last_delta_bytes INTEGER NOT NULL DEFAULT 0,
                last_delta_at INTEGER NOT NULL DEFAULT 0,
                manual_adjustment_bytes INTEGER NOT NULL DEFAULT 0,
                quota_bytes INTEGER NOT NULL DEFAULT 0,
                pending_drop_raw INTEGER NOT NULL DEFAULT -1,
                pending_drop_count INTEGER NOT NULL DEFAULT 0,
                updated_at INTEGER NOT NULL DEFAULT 0,
                PRIMARY KEY (device_key, source_mode)
            )
            """.trimIndent()
        )

        db.execSQL(
            """
            CREATE TABLE accuracy_logs (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                timestamp INTEGER NOT NULL,
                tag TEXT NOT NULL,
                message TEXT NOT NULL
            )
            """.trimIndent()
        )
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        db.execSQL("DROP TABLE IF EXISTS devices")
        db.execSQL("DROP TABLE IF EXISTS accuracy_logs")
        onCreate(db)
    }

    fun getDevice(deviceKey: String, mode: MonitorMode): DeviceRecord? {
        readableDatabase.rawQuery(
            "SELECT * FROM devices WHERE device_key = ? AND source_mode = ?",
            arrayOf(deviceKey, mode.key)
        ).use { cursor ->
            return if (cursor.moveToFirst()) readDevice(cursor) else null
        }
    }

    fun getDevicesForMode(mode: MonitorMode): List<DeviceRecord> {
        val today = currentDayKey()
        val list = mutableListOf<DeviceRecord>()
        readableDatabase.rawQuery(
            "SELECT * FROM devices WHERE source_mode = ? ORDER BY (total_bytes + manual_adjustment_bytes) DESC",
            arrayOf(mode.key)
        ).use { cursor ->
            while (cursor.moveToNext()) {
                val rec = readDevice(cursor)
                val normalized = if (rec.dayKey == today) rec else rec.copy(todayTotalBytes = 0L)
                list.add(normalized)
            }
        }
        return list
    }

    fun upsertDevice(record: DeviceRecord) {
        val cv = ContentValues().apply {
            put("device_key", record.deviceKey)
            put("source_mode", record.sourceMode)
            put("hostname", record.hostname)
            put("person_name", record.personName)
            put("last_raw_total", record.lastRawTotal)
            put("total_bytes", record.totalBytes)
            put("today_total_bytes", record.todayTotalBytes)
            put("day_key", record.dayKey)
            put("last_delta_bytes", record.lastDeltaBytes)
            put("last_delta_at", record.lastDeltaAt)
            put("manual_adjustment_bytes", record.manualAdjustmentBytes)
            put("quota_bytes", record.quotaBytes)
            put("pending_drop_raw", record.pendingDropRaw)
            put("pending_drop_count", record.pendingDropCount)
            put("updated_at", record.updatedAt)
        }
        writableDatabase.insertWithOnConflict("devices", null, cv, SQLiteDatabase.CONFLICT_REPLACE)
    }

    fun updateDevicePerson(deviceKey: String, mode: MonitorMode, personName: String) {
        val cv = ContentValues().apply {
            put("person_name", personName.trim())
        }
        writableDatabase.update(
            "devices",
            cv,
            "device_key = ? AND source_mode = ?",
            arrayOf(deviceKey, mode.key)
        )
    }

    fun addManualAdjustment(deviceKey: String, mode: MonitorMode, deltaBytes: Long) {
        val existing = getDevice(deviceKey, mode) ?: return
        val updated = existing.copy(
            manualAdjustmentBytes = existing.manualAdjustmentBytes + deltaBytes,
            updatedAt = System.currentTimeMillis()
        )
        upsertDevice(updated)
    }

    fun resetModeData(mode: MonitorMode) {
        writableDatabase.delete("devices", "source_mode = ?", arrayOf(mode.key))
        insertLog("SYSTEM", "تم تصفير بيانات ${mode.arabicLabel}")
    }

    fun getPersonSummaries(mode: MonitorMode, packageSizeGb: Double, packagePrice: Double): List<PersonSummary> {
        val devices = getDevicesForMode(mode)
        if (devices.isEmpty()) return emptyList()
        val now = System.currentTimeMillis()
        val packageBytes = (packageSizeGb * 1024.0 * 1024.0 * 1024.0).coerceAtLeast(1.0)
        val totalAll = devices.sumOf { it.effectiveTotalBytes }.coerceAtLeast(1L)

        return devices.groupBy { it.displayTitle() }.map { (name, group) ->
            val groupTotal = group.sumOf { it.effectiveTotalBytes }
            val groupToday = group.sumOf { it.todayTotalBytes }
            val liveDelta = group.sumOf { dev ->
                if (now - dev.lastDeltaAt <= LIVE_WINDOW_MS) dev.lastDeltaBytes else 0L
            }
            val cost = (groupTotal.toDouble() / packageBytes) * packagePrice
            val share = (groupTotal.toDouble() / totalAll.toDouble()) * 100.0
            PersonSummary(
                personName = name,
                deviceCount = group.size,
                totalBytes = groupTotal,
                todayTotalBytes = groupToday,
                liveDeltaBytes = liveDelta,
                estimatedCost = cost,
                sharePercent = share,
                primaryDeviceKey = group.first().deviceKey
            )
        }.sortedByDescending { it.totalBytes }
    }

    fun insertLog(tag: String, message: String) {
        val db = writableDatabase
        val cv = ContentValues().apply {
            put("timestamp", System.currentTimeMillis())
            put("tag", tag)
            put("message", message)
        }
        db.insert("accuracy_logs", null, cv)
        db.execSQL(
            "DELETE FROM accuracy_logs WHERE id NOT IN (SELECT id FROM accuracy_logs ORDER BY id DESC LIMIT 400)"
        )
    }

    fun getRecentLogs(limit: Int = 200): List<AccuracyLogEntry> {
        val list = mutableListOf<AccuracyLogEntry>()
        readableDatabase.rawQuery(
            "SELECT id, timestamp, tag, message FROM accuracy_logs ORDER BY id DESC LIMIT ?",
            arrayOf(limit.toString())
        ).use { cursor ->
            while (cursor.moveToNext()) {
                list.add(
                    AccuracyLogEntry(
                        id = cursor.getLong(0),
                        timestamp = cursor.getLong(1),
                        tag = cursor.getString(2),
                        message = cursor.getString(3)
                    )
                )
            }
        }
        return list
    }

    fun clearLogs() {
        writableDatabase.delete("accuracy_logs", null, null)
    }

    private fun readDevice(c: Cursor): DeviceRecord {
        return DeviceRecord(
            deviceKey = c.getString(c.getColumnIndexOrThrow("device_key")),
            sourceMode = c.getString(c.getColumnIndexOrThrow("source_mode")),
            hostname = c.getString(c.getColumnIndexOrThrow("hostname")),
            personName = c.getString(c.getColumnIndexOrThrow("person_name")),
            lastRawTotal = c.getLong(c.getColumnIndexOrThrow("last_raw_total")),
            totalBytes = c.getLong(c.getColumnIndexOrThrow("total_bytes")),
            todayTotalBytes = c.getLong(c.getColumnIndexOrThrow("today_total_bytes")),
            dayKey = c.getString(c.getColumnIndexOrThrow("day_key")),
            lastDeltaBytes = c.getLong(c.getColumnIndexOrThrow("last_delta_bytes")),
            lastDeltaAt = c.getLong(c.getColumnIndexOrThrow("last_delta_at")),
            manualAdjustmentBytes = c.getLong(c.getColumnIndexOrThrow("manual_adjustment_bytes")),
            quotaBytes = c.getLong(c.getColumnIndexOrThrow("quota_bytes")),
            pendingDropRaw = c.getLong(c.getColumnIndexOrThrow("pending_drop_raw")),
            pendingDropCount = c.getInt(c.getColumnIndexOrThrow("pending_drop_count")),
            updatedAt = c.getLong(c.getColumnIndexOrThrow("updated_at"))
        )
    }

    companion object {
        private const val DB_NAME = "fortex_guard_v23.db"
        private const val DB_VERSION = 1
        const val LIVE_WINDOW_MS = 120_000L

        fun currentDayKey(): String {
            return SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date())
        }
    }
}
