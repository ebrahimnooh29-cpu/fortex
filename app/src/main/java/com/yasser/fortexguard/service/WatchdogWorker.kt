package com.yasser.fortexguard.service

import android.content.Context
import androidx.work.Worker
import androidx.work.WorkerParameters
import com.yasser.fortexguard.data.AppPrefs

class WatchdogWorker(
    appContext: Context,
    params: WorkerParameters
) : Worker(appContext, params) {

    override fun doWork(): Result {
        val prefs = AppPrefs(applicationContext)
        if (prefs.isGuardRunning) {
            MonitorService.start(applicationContext)
        }
        return Result.success()
    }
}
