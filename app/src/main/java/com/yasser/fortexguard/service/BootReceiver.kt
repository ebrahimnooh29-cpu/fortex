package com.yasser.fortexguard.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.yasser.fortexguard.data.AppPrefs

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == Intent.ACTION_BOOT_COMPLETED) {
            val prefs = AppPrefs(context)
            if (prefs.isGuardRunning) {
                MonitorService.start(context)
            }
        }
    }
}
