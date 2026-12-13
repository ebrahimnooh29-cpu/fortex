package com.yasser.fortexguard.data

import android.content.Context
import com.yasser.fortexguard.model.MonitorMode

class AppPrefs(context: Context) {
    private val prefs = context.getSharedPreferences("fortex_guard_prefs", Context.MODE_PRIVATE)

    var monitorMode: MonitorMode
        get() = MonitorMode.fromKey(prefs.getString("monitor_mode", MonitorMode.MODEM.key))
        set(value) = prefs.edit().putString("monitor_mode", value.key).apply()

    var routerBaseUrl: String
        get() = prefs.getString("router_base_url", "http://mobile.router") ?: "http://mobile.router"
        set(value) = prefs.edit().putString("router_base_url", value.trim()).apply()

    var apiUrl: String
        get() = prefs.getString(
            "api_url",
            "http://mobile.router/api.cgi?path=statistics&method=get_user_data_limit_list&timeout=20"
        ) ?: "http://mobile.router/api.cgi?path=statistics&method=get_user_data_limit_list&timeout=20"
        set(value) = prefs.edit().putString("api_url", value.trim()).apply()

    var routerPassword: String
        get() = prefs.getString("router_password", "admin") ?: "admin"
        set(value) = prefs.edit().putString("router_password", value).apply()

    var savedCookie: String
        get() = prefs.getString("saved_cookie", "") ?: ""
        set(value) = prefs.edit().putString("saved_cookie", value).apply()

    var checkIntervalSec: Int
        get() = prefs.getInt("check_interval_sec", 30).coerceIn(10, 600)
        set(value) = prefs.edit().putInt("check_interval_sec", value.coerceIn(10, 600)).apply()

    var packageSizeGb: Double
        get() = prefs.getFloat("package_size_gb", 50f).toDouble().coerceAtLeast(0.1)
        set(value) = prefs.edit().putFloat("package_size_gb", value.toFloat().coerceAtLeast(0.1f)).apply()

    var packagePrice: Double
        get() = prefs.getFloat("package_price", 10000f).toDouble().coerceAtLeast(0.0)
        set(value) = prefs.edit().putFloat("package_price", value.toFloat().coerceAtLeast(0f)).apply()

    var alertThresholdPercent: Int
        get() = prefs.getInt("alert_threshold_percent", 85).coerceIn(50, 100)
        set(value) = prefs.edit().putInt("alert_threshold_percent", value.coerceIn(50, 100)).apply()

    var useRootPerDevice: Boolean
        get() = prefs.getBoolean("use_root_per_device", false)
        set(value) = prefs.edit().putBoolean("use_root_per_device", value).apply()

    var throttleBrowserCapture: Boolean
        get() = prefs.getBoolean("throttle_browser_capture", true)
        set(value) = prefs.edit().putBoolean("throttle_browser_capture", value).apply()

    var browserAutoRead: Boolean
        get() = prefs.getBoolean("browser_auto_read", false)
        set(value) = prefs.edit().putBoolean("browser_auto_read", value).apply()

    var isGuardRunning: Boolean
        get() = prefs.getBoolean("is_guard_running", false)
        set(value) = prefs.edit().putBoolean("is_guard_running", value).apply()

    var isHotspotCurrentlyActive: Boolean
        get() = prefs.getBoolean("is_hotspot_currently_active", false)
        set(value) = prefs.edit().putBoolean("is_hotspot_currently_active", value).apply()

    var lastSyncAt: Long
        get() = prefs.getLong("last_sync_at", 0L)
        set(value) = prefs.edit().putLong("last_sync_at", value).apply()

    var lastSyncSource: String
        get() = prefs.getString("last_sync_source", "") ?: ""
        set(value) = prefs.edit().putString("last_sync_source", value).apply()

    var lastAlertSentDay: String
        get() = prefs.getString("last_alert_sent_day", "") ?: ""
        set(value) = prefs.edit().putString("last_alert_sent_day", value).apply()
}
