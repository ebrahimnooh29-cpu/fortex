package com.fortex.guard.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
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
        private const val ALERT_CHANNEL_ID = "fortex_guard_alerts_channel"
        private const val NOTIF_ID = 4041

        @Volatile
        var isRunning: Boolean = false
            private set
    }

    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private lateinit var db: GuardDatabase
    private lateinit var engine: AccuracyEngine
    private lateinit var modemClient: ModemClient
    private var wakeLock: PowerManager.WakeLock? = null
    private var wifiLock: WifiManager.WifiLock? = null
    private var loopJob: Job? = null
    private var wifiCallback: ConnectivityManager.NetworkCallback? = null

    override fun onCreate() {
        super.onCreate()
        db = GuardDatabase(applicationContext)
        engine = AccuracyEngine(db)
        modemClient = ModemClient(applicationContext)
        createNotificationChannels()
        acquireLocks()
        registerWifiCallback()

        isRunning = true
        db.setServiceEnabled(true)
        GuardWatchdogWorker.schedule(applicationContext)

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
                GuardWatchdogWorker.cancel(applicationContext)
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_SYNC_NOW -> {
                scope.launch { performSinglePoll() }
            }
        }
        return START_STICKY
    }

    private fun registerWifiCallback() {
        try {
            val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
            val req = NetworkRequest.Builder()
                .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
                .build()

            val cb = object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) {
                    modemClient.resetConnections()
                    scope.launch {
                        delay(1200L)
                        performSinglePoll()
                    }
                }

                override fun onLost(network: Network) {
                    modemClient.resetConnections()
                    val timeStr = SimpleDateFormat("HH:mm:ss", Locale.US).format(Date())
                    db.saveLastStatusMessage("انقطع الواي فاي ($timeStr) — بانتظار عودة شبكة فورتكس...")
                    updateNotification("الواي فاي مقطوع — بانتظار عودة الشبكة")
                    sendBroadcast(Intent(ACTION_DATA_UPDATED).setPackage(packageName))
                }
            }
            wifiCallback = cb
            cm.registerNetworkCallback(req, cb)
        } catch (_: Exception) {
        }
    }

    private fun unregisterWifiCallback() {
        try {
            val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
            wifiCallback?.let { cm.unregisterNetworkCallback(it) }
        } catch (_: Exception) {
        }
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

            if (res.autoRelogged) {
                db.addAuditLog("INFO", "SYSTEM", "تم تجديد جلسة المودم تلقائياً في الخلفية بنجاح.")
            }

            res.onlineClients?.let { online ->
                db.updatePresenceList(online)
            }

            if (res.wifiDisconnected) {
                val msg = "الواي فاي مقطوع ($timeStr) — سيعاود الحارس الفحص تلقائياً فور عودة الشبكة."
                db.saveLastStatusMessage(msg)
                updateNotification("الواي فاي مقطوع — بانتظار عودة الشبكة")
            } else if (res.snapshot != null && res.snapshot.devices.isNotEmpty()) {
                val count = engine.processSnapshot(res.snapshot)
                val allDevices = db.getAllDevices()
                val totalAcc = allDevices.sumOf { it.accTotalBytes }
                val todayAcc = allDevices.sumOf { it.todayTotalBytes }
                val onlineCount = res.onlineClients?.size ?: allDevices.count { it.isOnline }
                val msg = "متصل ($timeStr) | أجهزة: $count | متصلون: $onlineCount | اليوم: ${FormatUtils.formatBytes(todayAcc)}"
                db.saveLastStatusMessage(msg)
                updateNotification("الإجمالي: ${FormatUtils.formatBytes(totalAcc)} | اليوم: ${FormatUtils.formatBytes(todayAcc)}")
                checkSmartAlerts(totalAcc)
            } else if (res.sessionExpired) {
                val msg = "انتهت الجلسة ($timeStr): افتح (المتصفح الذكي) أو تأكد من كلمة المرور في الإعدادات."
                db.saveLastStatusMessage(msg)
                updateNotification("⚠️ انتهت جلسة المودم — افتح المتصفح الذكي")
            } else {
                val err = res.errorMessage ?: "تعذر قراءة بيانات المودم"
                db.saveLastStatusMessage("تنبيه ($timeStr): $err")
                updateNotification("متوقف مؤقتاً: تعذر الوصول للمودم")
            }
        } catch (e: Exception) {
            val errMsg = "خطأ اتصال ($timeStr): ${e.message ?: "غير معروف"}"
            db.saveLastStatusMessage(errMsg)
        }
        sendBroadcast(Intent(ACTION_DATA_UPDATED).setPackage(packageName))
    }

    private fun checkSmartAlerts(totalAccBytes: Long) {
        val cfg = db.getConfig()
        val nm = getSystemService(NotificationManager::class.java)

        // 1. Quota threshold alerts (80% & 90%)
        if (cfg.quotaGb > 0.0) {
            val quotaBytes = (cfg.quotaGb * 1024.0 * 1024.0 * 1024.0).toLong().coerceAtLeast(1L)
            val pct = ((totalAccBytes * 100.0) / quotaBytes.toDouble()).toInt()
            val lastAlertPct = db.getLastQuotaAlertLevel()
            if (pct >= 90 && lastAlertPct < 90) {
                db.setLastQuotaAlertLevel(90)
                sendAlertNotification(nm, 5001, "⚠️ تنبيه الباقة: وصل الاستهلاك إلى $pct%", "المستهلك ${FormatUtils.formatBytes(totalAccBytes)} من ${cfg.quotaGb} GB.")
            } else if (pct >= 80 && lastAlertPct < 80) {
                db.setLastQuotaAlertLevel(80)
                sendAlertNotification(nm, 5001, "📊 تنبيه الباقة: تجاوز الاستهلاك 80%", "المستهلك ${FormatUtils.formatBytes(totalAccBytes)} من ${cfg.quotaGb} GB.")
            }
        }

        // 2. High usage spike / daily alert per person
        if (cfg.hourlyAlertMb > 0) {
            val limitBytes = cfg.hourlyAlertMb.toLong() * 1024L * 1024L
            val now = System.currentTimeMillis()
            for (p in db.getPersonSummaries()) {
                if (p.todayTotalBytes >= limitBytes) {
                    val lastTs = db.getLastDeviceAlertTime(p.personName)
                    if (now - lastTs > 3L * 3600L * 1000L) {
                        db.setLastDeviceAlertTime(p.personName, now)
                        sendAlertNotification(
                            nm,
                            5100 + (p.personName.hashCode() and 0xFF),
                            "🔥 تنبيه استهلاك مرتفع: ${p.personName}",
                            "وصل استهلاك ${p.personName} اليوم إلى ${FormatUtils.formatBytes(p.todayTotalBytes)}."
                        )
                    }
                }
            }
        }
    }

    private fun sendAlertNotification(nm: NotificationManager, id: Int, title: String, text: String) {
        val openIntent = PendingIntent.getActivity(
            this,
            id,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val alert = NotificationCompat.Builder(this, ALERT_CHANNEL_ID)
            .setContentTitle(title)
            .setContentText(text)
            .setSmallIcon(R.drawable.ic_notif_shield)
            .setAutoCancel(true)
            .setContentIntent(openIntent)
            .build()
        nm.notify(id, alert)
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

    private fun createNotificationChannels() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = getSystemService(NotificationManager::class.java)
            val ch = NotificationChannel(
                CHANNEL_ID,
                "حارس استهلاك مودم فورتكس",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "إشعار مستمر لحفظ استهلاك الأجهزة ومنع تصفير العداد"
            }
            nm.createNotificationChannel(ch)

            val alertCh = NotificationChannel(
                ALERT_CHANNEL_ID,
                "تنبيهات الباقة والاستهلاك المرتفع",
                NotificationManager.IMPORTANCE_DEFAULT
            ).apply {
                description = "تنبيهات عند اقتراب انتهاء الباقة أو ارتفاع استهلاك أحد الأجهزة"
            }
            nm.createNotificationChannel(alertCh)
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

    override fun onTaskRemoved(rootIntent: Intent?) {
        if (db.getConfig().serviceEnabled) {
            GuardWatchdogWorker.schedule(applicationContext)
        }
        super.onTaskRemoved(rootIntent)
    }

    override fun onDestroy() {
        isRunning = false
        unregisterWifiCallback()
        loopJob?.cancel()
        scope.cancel()
        releaseLocks()
        sendBroadcast(Intent(ACTION_DATA_UPDATED).setPackage(packageName))
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
