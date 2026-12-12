package com.fortex.guard.service

import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.work.*
import com.fortex.guard.data.GuardDatabase
import java.util.concurrent.TimeUnit

class GuardWatchdogWorker(
    appContext: Context,
    params: WorkerParameters
) : Worker(appContext, params) {

    override fun doWork(): Result {
        val db = GuardDatabase(applicationContext)
        if (db.getConfig().serviceEnabled && !MonitorService.isRunning) {
            ensureServiceStarted(applicationContext)
        }
        return Result.success()
    }

    companion object {
        private const val WORK_NAME = "fortex_guard_watchdog_work"

        fun schedule(context: Context) {
            val constraints = Constraints.Builder()
                .setRequiredNetworkType(NetworkType.CONNECTED)
                .build()

            val req = PeriodicWorkRequestBuilder<GuardWatchdogWorker>(15, TimeUnit.MINUTES)
                .setConstraints(constraints)
                .build()

            WorkManager.getInstance(context.applicationContext).enqueueUniquePeriodicWork(
                WORK_NAME,
                ExistingPeriodicWorkPolicy.KEEP,
                req
            )
        }

        fun cancel(context: Context) {
            WorkManager.getInstance(context.applicationContext).cancelUniqueWork(WORK_NAME)
        }

        fun ensureServiceStarted(context: Context) {
            try {
                val intent = Intent(context.applicationContext, MonitorService::class.java)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    context.applicationContext.startForegroundService(intent)
                } else {
                    context.applicationContext.startService(intent)
                }
            } catch (_: Exception) {
            }
        }
    }
}
