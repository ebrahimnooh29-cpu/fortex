package com.fortex.guard.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.wifi.WifiManager
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import com.fortex.guard.R
import com.fortex.guard.data.GuardDatabase
import com.fortex.guard.engine.AccuracyEngine
import com.fortex.guard.engine.ModemClient
import com.fortex.guard.ui.FormatUtils
import com.fortex.guard.ui.MainActivity
import kotlinx.coroutines.*
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class MonitorService : Service() {

    companion object {
        const val ACTION_DATA_UPDATED = "com.fortex.guard.DATA_UPDATED"
        const val ACTION_SYNC_NOW = "com.fortex.guard.SYNC_NOW"
        const val ACTION_STOP = "com.fortex.guard.STOP"
        private const val CHANNEL_ID = "fortex_guard_monitor_channel"
        private const val NOTIF_ID = 4041

        @Volatile
        var isRunning: Boolean = false
            private set
    }

    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private lateinit var db: GuardDatabase
    private lateinit var engine: AccuracyEngine
    private val modemClient = ModemClient()
    private var wakeLock: PowerManager.WakeLock? = null
    private var wifiLock: WifiManager.WifiLock? = null
    private var loopJob: Job? = null

    override fun onCreate() {
        super.onCreate()
        db = GuardDatabase(applicationContext)
        engine = AccuracyEngine(db)
        createNotificationChannel()
        acquireLocks()
        isRunning = true
        db.setServiceEnabled(true)

        val notif = buildNotification("جاري الاتصال بمودم فورتكس...")
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(NOTIF_ID, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } else {
            startForeground(NOTIF_ID, notif)
        }

        startPollingLoop()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                db.setServiceEnabled(false)
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_SYNC_NOW -> {
                scope.launch { performSinglePoll() }
            }
        }
        return START_STICKY
    }

    private fun startPollingLoop() {
        loopJob?.cancel()
        loopJob = scope.launch {
            while (isActive) {
                performSinglePoll()
                val intervalMs = db.getConfig().intervalSec.coerceAtLeast(5) * 1000L
                delay(intervalMs)
            }
        }
    }

    private fun performSinglePoll() {
        val cfg = db.getConfig()
        val timeStr = SimpleDateFormat("HH:mm:ss", Locale.US).format(Date())
        try {
            val res = modemClient.fetchAll(cfg)
            if (res.rawBody.isNotBlank()) {
                db.saveLastRawResponse(res.rawBody, res.endpointUsed)
            }

            // Update connected clients online/offline status strictly from presence list
            res.onlineClients?.let { online ->
                db.updatePresenceList(online)
            }

            if (res.snapshot != null && res.snapshot.devices.isNotEmpty()) {
                val count = engine.processSnapshot(res.snapshot)
                val totalAcc = db.getAllDevices().sumOf { it.accTotalBytes }
                val onlineCount = res.onlineClients?.size ?: db.getAllDevices().count { it.isOnline }
                val msg = "متصل ($timeStr) | بيانات: $count جهاز | متصلون الآن: $onlineCount"
                db.saveLastStatusMessage(msg)
                updateNotification("الإجمالي: ${FormatUtils.formatBytes(totalAcc)} | متصلون: $onlineCount")
            } else if (res.sessionExpired) {
                val msg = "انتهت الجلسة ($timeStr): افتح (المتصفح الذكي) وسجّل الدخول."
                db.saveLastStatusMessage(msg)
                updateNotification("⚠️ انتهت جلسة المودم — سجّل الدخول في المتصفح الذكي")
            } else {
                val err = res.errorMessage ?: "تعذر قراءة بيانات المودم"
                db.saveLastStatusMessage("تنبيه ($timeStr): $err")
                updateNotification("بانتظار تسجيل الدخول عبر المتصفح الذكي")
            }
        } catch (e: Exception) {
            val errMsg = "خطأ اتصال ($timeStr): ${e.message ?: "غير معروف"}"
            db.saveLastStatusMessage(errMsg)
        }
        sendBroadcast(Intent(ACTION_DATA_UPDATED).setPackage(packageName))
    }

    private fun acquireLocks() {
        try {
            val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
            wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "FortexGuard::MonitorWakeLock").apply {
                setReferenceCounted(false)
                acquire()
            }
            val wm = applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
            val mode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                WifiManager.WIFI_MODE_FULL_LOW_LATENCY
            } else {
                @Suppress("DEPRECATION")
                WifiManager.WIFI_MODE_FULL_HIGH_PERF
            }
            wifiLock = wm.createWifiLock(mode, "FortexGuard::WifiLock").apply {
                setReferenceCounted(false)
                acquire()
            }
        } catch (_: Exception) {
        }
    }

    private fun releaseLocks() {
        try {
            if (wakeLock?.isHeld == true) wakeLock?.release()
            if (wifiLock?.isHeld == true) wifiLock?.release()
        } catch (_: Exception) {
        }
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val ch = NotificationChannel(
                CHANNEL_ID,
                "حارس استهلاك مودم فورتكس",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "إشعار مستمر لحفظ استهلاك الأجهزة ومنع تصفير العداد"
            }
            getSystemService(NotificationManager::class.java).createNotificationChannel(ch)
        }
    }

    private fun buildNotification(text: String): Notification {
        val openIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("حارس فورتكس نشط 🛡️")
            .setContentText(text)
            .setSmallIcon(R.drawable.ic_notif_shield)
            .setOngoing(true)
            .setContentIntent(openIntent)
            .build()
    }

    private fun updateNotification(text: String) {
        val nm = getSystemService(NotificationManager::class.java)
        nm.notify(NOTIF_ID, buildNotification(text))
    }

    override fun onDestroy() {
        isRunning = false
        loopJob?.cancel()
        scope.cancel()
        releaseLocks()
        sendBroadcast(Intent(ACTION_DATA_UPDATED).setPackage(packageName))
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
