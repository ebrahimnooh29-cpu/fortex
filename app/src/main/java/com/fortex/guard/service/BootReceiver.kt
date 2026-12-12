package com.fortex.guard.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.fortex.guard.data.GuardDatabase

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        val action = intent?.action ?: return
        if (action == Intent.ACTION_BOOT_COMPLETED || action == Intent.ACTION_MY_PACKAGE_REPLACED) {
            val db = GuardDatabase(context)
            if (db.getConfig().serviceEnabled) {
                GuardWatchdogWorker.schedule(context)
                GuardWatchdogWorker.ensureServiceStarted(context)
            }
        }
    }
}
