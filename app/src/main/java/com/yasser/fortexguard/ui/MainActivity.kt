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

    private val statsFragment = StatsFragment()
    private val browserFragment = BrowserFragment()
    private val logsFragment = AccuracyLogFragment()
    private val settingsFragment = SettingsFragment()
    private var activeFragment: Fragment = statsFragment

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        requestNotificationPermissionIfNeeded()

        if (savedInstanceState == null) {
            supportFragmentManager.beginTransaction()
                .add(R.id.fragmentContainer, settingsFragment, "settings").hide(settingsFragment)
                .add(R.id.fragmentContainer, logsFragment, "logs").hide(logsFragment)
                .add(R.id.fragmentContainer, browserFragment, "browser").hide(browserFragment)
                .add(R.id.fragmentContainer, statsFragment, "stats")
                .commit()
        }

        val bottomNav = findViewById<BottomNavigationView>(R.id.bottomNav)
        bottomNav.setOnItemSelectedListener { item ->
            val target = when (item.itemId) {
                R.id.nav_stats -> statsFragment
                R.id.nav_browser -> browserFragment
                R.id.nav_logs -> logsFragment
                R.id.nav_settings -> settingsFragment
                else -> statsFragment
            }
            if (target != activeFragment) {
                supportFragmentManager.beginTransaction()
                    .hide(activeFragment)
                    .show(target)
                    .commit()
                activeFragment = target
            }
            (target as? RefreshableTab)?.onTabSelectedRefresh()
            true
        }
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
}

interface RefreshableTab {
    fun onTabSelectedRefresh()
}
