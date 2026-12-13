package com.yasser.fortexguard.service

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
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import com.yasser.fortexguard.R
import com.yasser.fortexguard.data.AppPrefs
import com.yasser.fortexguard.data.GuardDatabase
import com.yasser.fortexguard.data.HotspotDataSource
import com.yasser.fortexguard.data.ModemApiClient
import com.yasser.fortexguard.engine.AccuracyEngine
import com.yasser.fortexguard.model.MonitorMode
import com.yasser.fortexguard.ui.MainActivity
import com.yasser.fortexguard.util.FormatUtils
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.util.concurrent.TimeUnit

class MonitorService : Service() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var pollingJob: Job? = null
    private var wifiCallback: ConnectivityManager.NetworkCallback? = null
    private var loggedHotspotPaused = false

    private lateinit var prefs: AppPrefs
    private lateinit var db: GuardDatabase
    private lateinit var engine: AccuracyEngine
    private lateinit var modemClient: ModemApiClient
    private lateinit var hotspotSource: HotspotDataSource

    override fun onCreate() {
        super.onCreate()
        prefs = AppPrefs(applicationContext)
        db = GuardDatabase(applicationContext)
        engine = AccuracyEngine(applicationContext, db, prefs)
        modemClient = ModemApiClient(applicationContext, prefs, db)
        hotspotSource = HotspotDataSource(applicationContext, db)
        createNotificationChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                prefs.isGuardRunning = false
                unregisterWifiCallback()
                pollingJob?.cancel()
                cancelWatchdog()
                broadcastDataUpdated()
                ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
                stopSelf()
                return START_NOT_STICKY
            }

            ACTION_CHECK_NOW -> {
                ensureForeground()
                serviceScope.launch {
                    performSingleCheck(manual = true)
                    if (!prefs.isGuardRunning) {
                        ServiceCompat.stopForeground(this@MonitorService, ServiceCompat.STOP_FOREGROUND_REMOVE)
                        stopSelf()
                    }
                }
                return START_STICKY
            }

            ACTION_RESTART, ACTION_START, null -> {
                prefs.isGuardRunning = true
                loggedHotspotPaused = false
                ensureForeground()
                scheduleWatchdog()
                setupWifiCallbackIfNeeded()
                startPollingLoop()
                return START_STICKY
            }
        }
        return START_STICKY
    }

    private fun ensureForeground() {
        val mode = prefs.monitorMode
        val interval = prefs.checkIntervalSec
        val notif = buildNotification("نشط (${mode.arabicLabel}) • كل ${interval}ث")
        val fgType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
        } else {
            0
        }
        ServiceCompat.startForeground(this, NOTIFICATION_ID, notif, fgType)
    }

    private fun startPollingLoop() {
        pollingJob?.cancel()
        pollingJob = serviceScope.launch {
            while (isActive && prefs.isGuardRunning) {
                performSingleCheck(manual = false)
                val intervalMs = prefs.checkIntervalSec * 1000L
                delay(intervalMs)
            }
        }
    }

    private suspend fun performSingleCheck(manual: Boolean) {
        val mode = prefs.monitorMode
        val sourceTag = when (mode) {
            MonitorMode.MODEM -> if (manual) "MODEM_MANUAL" else "MODEM_API"
            MonitorMode.HOTSPOT -> if (manual) "HOTSPOT_MANUAL" else "HOTSPOT"
        }

        when (mode) {
            MonitorMode.MODEM -> {
                val readings = modemClient.fetchUserUsageList()
                if (readings.isNotEmpty()) {
                    engine.processReadings(readings, MonitorMode.MODEM, sourceTag)
                    val todaySum = db.getDevicesForMode(MonitorMode.MODEM).sumOf { it.todayTotalBytes }
                    updateNotification(
                        "المودم • اليوم: ${FormatUtils.formatBytes(todaySum)} • كل ${prefs.checkIntervalSec}ث"
                    )
                    broadcastDataUpdated()
                }
            }

            MonitorMode.HOTSPOT -> {
                val hotspotOn = hotspotSource.isHotspotEnabled(allowRootCheck = prefs.useRootPerDevice)
                prefs.isHotspotCurrentlyActive = hotspotOn
                if (!hotspotOn) {
                    updateNotification("نقطة البث متوقفة • بانتظار التفعيل")
                    if (!loggedHotspotPaused || manual) {
                        loggedHotspotPaused = true
                        db.insertLog("HOTSPOT", "نقطة البث غير مفعّلة حالياً — تم إيقاف الاحتساب تلقائياً")
                    }
                    broadcastDataUpdated()
                    return
                }
                loggedHotspotPaused = false

                if (!prefs.useRootPerDevice && !hotspotSource.hasUsageStatsPermission()) {
                    updateNotification("نقطة البث: يرجى منح صلاحية الوصول للاستخدام")
                    db.insertLog("HOTSPOT", "صلاحية الوصول للاستخدام (Usage Access) غير مفعلة")
                    broadcastDataUpdated()
                    return
                }

                val readings = hotspotSource.fetchReadings(useRootPerDevice = prefs.useRootPerDevice)
                if (readings.isNotEmpty()) {
                    engine.processReadings(readings, MonitorMode.HOTSPOT, sourceTag)
                    val todaySum = db.getDevicesForMode(MonitorMode.HOTSPOT).sumOf { it.todayTotalBytes }
                    updateNotification(
                        "نقطة البث • اليوم: ${FormatUtils.formatBytes(todaySum)} • كل ${prefs.checkIntervalSec}ث"
                    )
                    broadcastDataUpdated()
                }
            }
        }
    }

    private fun setupWifiCallbackIfNeeded() {
        unregisterWifiCallback()
        if (prefs.monitorMode != MonitorMode.MODEM) return

        val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val request = NetworkRequest.Builder()
            .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
            .build()

        val cb = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                if (prefs.monitorMode != MonitorMode.MODEM || !prefs.isGuardRunning) return
                serviceScope.launch {
                    delay(1200L)
                    performSingleCheck(manual = false)
                }
            }
        }
        try {
            cm.registerNetworkCallback(request, cb)
            wifiCallback = cb
        } catch (_: Exception) {
        }
    }

    private fun unregisterWifiCallback() {
        val cb = wifiCallback ?: return
        val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        try {
            cm.unregisterNetworkCallback(cb)
        } catch (_: Exception) {
        }
        wifiCallback = null
    }

    private fun scheduleWatchdog() {
        val work = PeriodicWorkRequestBuilder<WatchdogWorker>(15, TimeUnit.MINUTES).build()
        WorkManager.getInstance(applicationContext).enqueueUniquePeriodicWork(
            WATCHDOG_WORK_NAME,
            ExistingPeriodicWorkPolicy.KEEP,
            work
        )
    }

    private fun cancelWatchdog() {
        WorkManager.getInstance(applicationContext).cancelUniqueWork(WATCHDOG_WORK_NAME)
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "خدمة مراقبة FortexGuard",
                NotificationManager.IMPORTANCE_LOW
            )
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            nm.createNotificationChannel(channel)
        }
    }

    private fun buildNotification(contentText: String): Notification {
        val openIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_shield)
            .setContentTitle("FortexGuard v2.3.1")
            .setContentText(contentText)
            .setContentIntent(openIntent)
            .setOngoing(true)
            .build()
    }

    private fun updateNotification(text: String) {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        try {
            nm.notify(NOTIFICATION_ID, buildNotification(text))
        } catch (_: SecurityException) {
        }
    }

    private fun broadcastDataUpdated() {
        val intent = Intent(ACTION_DATA_UPDATED).setPackage(packageName)
        sendBroadcast(intent)
    }

    override fun onDestroy() {
        unregisterWifiCallback()
        serviceScope.cancel()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        const val ACTION_START = "com.yasser.fortexguard.ACTION_START"
        const val ACTION_STOP = "com.yasser.fortexguard.ACTION_STOP"
        const val ACTION_RESTART = "com.yasser.fortexguard.ACTION_RESTART"
        const val ACTION_CHECK_NOW = "com.yasser.fortexguard.ACTION_CHECK_NOW"
        const val ACTION_DATA_UPDATED = "com.yasser.fortexguard.ACTION_DATA_UPDATED"

        private const val CHANNEL_ID = "fortex_guard_monitor_channel"
        private const val NOTIFICATION_ID = 1001
        private const val WATCHDOG_WORK_NAME = "fortex_guard_watchdog"

        fun start(context: Context) {
            val i = Intent(context, MonitorService::class.java).setAction(ACTION_START)
            ContextCompat.startForegroundService(context, i)
        }

        fun stop(context: Context) {
            val i = Intent(context, MonitorService::class.java).setAction(ACTION_STOP)
            context.startService(i)
        }

        fun restart(context: Context) {
            val i = Intent(context, MonitorService::class.java).setAction(ACTION_RESTART)
            ContextCompat.startForegroundService(context, i)
        }

        fun checkNow(context: Context) {
            val i = Intent(context, MonitorService::class.java).setAction(ACTION_CHECK_NOW)
            ContextCompat.startForegroundService(context, i)
        }
    }
}
