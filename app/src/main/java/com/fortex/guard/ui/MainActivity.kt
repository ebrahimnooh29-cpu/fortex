package com.fortex.guard.ui

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.fragment.app.Fragment
import com.fortex.guard.R
import com.google.android.material.bottomnavigation.BottomNavigationView

class MainActivity : AppCompatActivity() {

    private lateinit var dashboardFragment: DashboardFragment
    private lateinit var browserFragment: BrowserFragment
    private lateinit var auditFragment: AuditFragment
    private lateinit var settingsFragment: SettingsFragment
    private var activeFragment: Fragment? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        requestNotificationPermissionIfNeeded()

        if (savedInstanceState == null) {
            dashboardFragment = DashboardFragment()
            browserFragment = BrowserFragment()
            auditFragment = AuditFragment()
            settingsFragment = SettingsFragment()

            supportFragmentManager.beginTransaction()
                .add(R.id.fragmentContainer, settingsFragment, "settings").hide(settingsFragment)
                .add(R.id.fragmentContainer, auditFragment, "audit").hide(auditFragment)
                .add(R.id.fragmentContainer, browserFragment, "browser").hide(browserFragment)
                .add(R.id.fragmentContainer, dashboardFragment, "dashboard")
                .commit()
            activeFragment = dashboardFragment
        } else {
            dashboardFragment = supportFragmentManager.findFragmentByTag("dashboard") as? DashboardFragment ?: DashboardFragment()
            browserFragment = supportFragmentManager.findFragmentByTag("browser") as? BrowserFragment ?: BrowserFragment()
            auditFragment = supportFragmentManager.findFragmentByTag("audit") as? AuditFragment ?: AuditFragment()
            settingsFragment = supportFragmentManager.findFragmentByTag("settings") as? SettingsFragment ?: SettingsFragment()
            activeFragment = listOf(dashboardFragment, browserFragment, auditFragment, settingsFragment).firstOrNull { !it.isHidden } ?: dashboardFragment
        }

        val bottomNav = findViewById<BottomNavigationView>(R.id.bottomNav)
        bottomNav.setOnItemSelectedListener { item ->
            when (item.itemId) {
                R.id.nav_dashboard -> switchFragment(dashboardFragment)
                R.id.nav_browser -> switchFragment(browserFragment)
                R.id.nav_audit -> switchFragment(auditFragment)
                R.id.nav_settings -> switchFragment(settingsFragment)
                else -> false
            }
        }
    }

    private fun switchFragment(target: Fragment): Boolean {
        val current = activeFragment
        if (current === target) return true
        val tx = supportFragmentManager.beginTransaction()
        if (current != null) tx.hide(current)
        tx.show(target).commit()
        activeFragment = target
        return true
    }

    private fun requestNotificationPermissionIfNeeded() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED
            ) {
                ActivityCompat.requestPermissions(
                    this,
                    arrayOf(Manifest.permission.POST_NOTIFICATIONS),
                    1001
                )
            }
        }
    }
}
