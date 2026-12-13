package com.yasser.fortexguard.ui

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.fragment.app.Fragment
import com.google.android.material.bottomnavigation.BottomNavigationView
import com.yasser.fortexguard.R

class MainActivity : AppCompatActivity() {

    private lateinit var statsFragment: Fragment
    private lateinit var browserFragment: Fragment
    private lateinit var logsFragment: Fragment
    private lateinit var settingsFragment: Fragment
    private var activeTag: String = TAG_STATS

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        requestNotificationPermissionIfNeeded()

        activeTag = savedInstanceState?.getString(KEY_ACTIVE_TAG) ?: TAG_STATS

        // Always reuse FragmentManager-managed instances on Activity recreation to prevent tab-switch freezes
        statsFragment = supportFragmentManager.findFragmentByTag(TAG_STATS) ?: StatsFragment()
        browserFragment = supportFragmentManager.findFragmentByTag(TAG_BROWSER) ?: BrowserFragment()
        logsFragment = supportFragmentManager.findFragmentByTag(TAG_LOGS) ?: AccuracyLogFragment()
        settingsFragment = supportFragmentManager.findFragmentByTag(TAG_SETTINGS) ?: SettingsFragment()

        val tx = supportFragmentManager.beginTransaction()
        if (!statsFragment.isAdded) tx.add(R.id.fragmentContainer, statsFragment, TAG_STATS)
        if (!browserFragment.isAdded) tx.add(R.id.fragmentContainer, browserFragment, TAG_BROWSER)
        if (!logsFragment.isAdded) tx.add(R.id.fragmentContainer, logsFragment, TAG_LOGS)
        if (!settingsFragment.isAdded) tx.add(R.id.fragmentContainer, settingsFragment, TAG_SETTINGS)

        val all = mapOf(
            TAG_STATS to statsFragment,
            TAG_BROWSER to browserFragment,
            TAG_LOGS to logsFragment,
            TAG_SETTINGS to settingsFragment
        )
        all.forEach { (tag, frag) ->
            if (tag == activeTag) tx.show(frag) else tx.hide(frag)
        }
        tx.commitNowAllowingStateLoss()

        val bottomNav = findViewById<BottomNavigationView>(R.id.bottomNav)
        bottomNav.selectedItemId = when (activeTag) {
            TAG_BROWSER -> R.id.nav_browser
            TAG_LOGS -> R.id.nav_logs
            TAG_SETTINGS -> R.id.nav_settings
            else -> R.id.nav_stats
        }

        bottomNav.setOnItemSelectedListener { item ->
            val targetTag = when (item.itemId) {
                R.id.nav_stats -> TAG_STATS
                R.id.nav_browser -> TAG_BROWSER
                R.id.nav_logs -> TAG_LOGS
                R.id.nav_settings -> TAG_SETTINGS
                else -> TAG_STATS
            }
            switchToTab(targetTag)
            true
        }
    }

    private fun switchToTab(targetTag: String) {
        val all = mapOf(
            TAG_STATS to statsFragment,
            TAG_BROWSER to browserFragment,
            TAG_LOGS to logsFragment,
            TAG_SETTINGS to settingsFragment
        )
        val target = all[targetTag] ?: return
        val tx = supportFragmentManager.beginTransaction()
        all.forEach { (tag, frag) ->
            if (tag == targetTag) tx.show(frag) else tx.hide(frag)
        }
        tx.commitAllowingStateLoss()
        activeTag = targetTag
        (target as? RefreshableTab)?.onTabSelectedRefresh()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString(KEY_ACTIVE_TAG, activeTag)
    }

    private fun requestNotificationPermissionIfNeeded() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val granted = ContextCompat.checkSelfPermission(
                this,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
            if (!granted) {
                ActivityCompat.requestPermissions(
                    this,
                    arrayOf(Manifest.permission.POST_NOTIFICATIONS),
                    101
                )
            }
        }
    }

    companion object {
        private const val KEY_ACTIVE_TAG = "active_tab_tag"
        private const val TAG_STATS = "stats"
        private const val TAG_BROWSER = "browser"
        private const val TAG_LOGS = "logs"
        private const val TAG_SETTINGS = "settings"
    }
}

interface RefreshableTab {
    fun onTabSelectedRefresh()
}
