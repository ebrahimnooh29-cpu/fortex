package com.yasser.fortexguard.ui

import android.content.Intent
import android.os.Bundle
import android.provider.Settings
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.fragment.app.Fragment
import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView
import com.google.android.material.switchmaterial.SwitchMaterial
import com.google.android.material.textfield.TextInputEditText
import com.yasser.fortexguard.R
import com.yasser.fortexguard.data.AppPrefs
import com.yasser.fortexguard.data.GuardDatabase
import com.yasser.fortexguard.data.HotspotDataSource
import com.yasser.fortexguard.model.MonitorMode
import com.yasser.fortexguard.service.MonitorService

class SettingsFragment : Fragment(), RefreshableTab {

    private lateinit var prefs: AppPrefs
    private lateinit var db: GuardDatabase
    private lateinit var hotspotSource: HotspotDataSource

    private lateinit var rgMonitorMode: RadioGroup
    private lateinit var rbModeModem: RadioButton
    private lateinit var rbModeHotspot: RadioButton
    private lateinit var hotspotSettingsContainer: LinearLayout
    private lateinit var modemSettingsContainer: MaterialCardView
    private lateinit var btnGrantUsageAccess: MaterialButton
    private lateinit var swRootPerDevice: SwitchMaterial

    private lateinit var etRouterUrl: TextInputEditText
    private lateinit var etApiUrl: TextInputEditText
    private lateinit var etRouterPassword: TextInputEditText
    private lateinit var swThrottleBrowser: SwitchMaterial

    private lateinit var etIntervalSec: TextInputEditText
    private lateinit var etPackageGb: TextInputEditText
    private lateinit var etPackagePrice: TextInputEditText
    private lateinit var etAlertThreshold: TextInputEditText
    private lateinit var btnSaveSettings: MaterialButton
    private lateinit var btnResetModeData: MaterialButton

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View = inflater.inflate(R.layout.fragment_settings, container, false)

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        prefs = AppPrefs(requireContext())
        db = GuardDatabase(requireContext())
        hotspotSource = HotspotDataSource(requireContext())

        rgMonitorMode = view.findViewById(R.id.rgMonitorMode)
        rbModeModem = view.findViewById(R.id.rbModeModem)
        rbModeHotspot = view.findViewById(R.id.rbModeHotspot)
        hotspotSettingsContainer = view.findViewById(R.id.hotspotSettingsContainer)
        modemSettingsContainer = view.findViewById(R.id.modemSettingsContainer)
        btnGrantUsageAccess = view.findViewById(R.id.btnGrantUsageAccess)
        swRootPerDevice = view.findViewById(R.id.swRootPerDevice)

        etRouterUrl = view.findViewById(R.id.etRouterUrl)
        etApiUrl = view.findViewById(R.id.etApiUrl)
        etRouterPassword = view.findViewById(R.id.etRouterPassword)
        swThrottleBrowser = view.findViewById(R.id.swThrottleBrowser)

        etIntervalSec = view.findViewById(R.id.etIntervalSec)
        etPackageGb = view.findViewById(R.id.etPackageGb)
        etPackagePrice = view.findViewById(R.id.etPackagePrice)
        etAlertThreshold = view.findViewById(R.id.etAlertThreshold)
        btnSaveSettings = view.findViewById(R.id.btnSaveSettings)
        btnResetModeData = view.findViewById(R.id.btnResetModeData)

        loadSettingsIntoUi()

        rgMonitorMode.setOnCheckedChangeListener { _, checkedId ->
            val mode = if (checkedId == R.id.rbModeHotspot) MonitorMode.HOTSPOT else MonitorMode.MODEM
            updateModeVisibility(mode)
        }

        btnGrantUsageAccess.setOnClickListener {
            startActivity(Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS))
        }

        btnSaveSettings.setOnClickListener {
            saveSettings()
        }

        btnResetModeData.setOnClickListener {
            val mode = if (rbModeHotspot.isChecked) MonitorMode.HOTSPOT else MonitorMode.MODEM
            AlertDialog.Builder(requireContext())
                .setTitle("تصفير البيانات")
                .setMessage("هل تريد حذف جميع قراءات ${mode.arabicLabel} والبدء بخط أساس جديد؟")
                .setPositiveButton("تصفير") { _, _ ->
                    db.resetModeData(mode)
                    val intent = Intent(MonitorService.ACTION_DATA_UPDATED).setPackage(requireContext().packageName)
                    requireContext().sendBroadcast(intent)
                    Toast.makeText(requireContext(), "تم تصفير بيانات ${mode.arabicLabel}", Toast.LENGTH_SHORT).show()
                }
                .setNegativeButton("إلغاء", null)
                .show()
        }
    }

    override fun onResume() {
        super.onResume()
        val selected = if (rbModeHotspot.isChecked) MonitorMode.HOTSPOT else MonitorMode.MODEM
        updateModeVisibility(selected)
    }

    override fun onTabSelectedRefresh() {
        if (isAdded) {
            val selected = if (rbModeHotspot.isChecked) MonitorMode.HOTSPOT else MonitorMode.MODEM
            updateModeVisibility(selected)
        }
    }

    private fun loadSettingsIntoUi() {
        val currentMode = prefs.monitorMode
        if (currentMode == MonitorMode.HOTSPOT) {
            rbModeHotspot.isChecked = true
        } else {
            rbModeModem.isChecked = true
        }
        updateModeVisibility(currentMode)

        swRootPerDevice.isChecked = prefs.useRootPerDevice
        etRouterUrl.setText(prefs.routerBaseUrl)
        etApiUrl.setText(prefs.apiUrl)
        etRouterPassword.setText(prefs.routerPassword)
        swThrottleBrowser.isChecked = prefs.throttleBrowserCapture

        etIntervalSec.setText(prefs.checkIntervalSec.toString())
        etPackageGb.setText(prefs.packageSizeGb.toString())
        etPackagePrice.setText(prefs.packagePrice.toInt().toString())
        etAlertThreshold.setText(prefs.alertThresholdPercent.toString())
    }

    private fun updateModeVisibility(mode: MonitorMode) {
        val isHotspot = (mode == MonitorMode.HOTSPOT)
        hotspotSettingsContainer.visibility = if (isHotspot) View.VISIBLE else View.GONE
        modemSettingsContainer.visibility = if (isHotspot) View.GONE else View.VISIBLE
        btnGrantUsageAccess.visibility =
            if (isHotspot && !hotspotSource.hasUsageStatsPermission()) View.VISIBLE else View.GONE
    }

    private fun saveSettings() {
        val newMode = if (rbModeHotspot.isChecked) MonitorMode.HOTSPOT else MonitorMode.MODEM
        prefs.monitorMode = newMode
        prefs.useRootPerDevice = swRootPerDevice.isChecked
        prefs.routerBaseUrl = etRouterUrl.text?.toString().orEmpty().ifBlank { "http://mobile.router" }
        prefs.apiUrl = etApiUrl.text?.toString().orEmpty().ifBlank {
            "http://mobile.router/api.cgi?path=statistics&method=get_user_data_limit_list&timeout=20"
        }
        prefs.routerPassword = etRouterPassword.text?.toString().orEmpty()
        prefs.throttleBrowserCapture = swThrottleBrowser.isChecked

        prefs.checkIntervalSec = etIntervalSec.text?.toString()?.toIntOrNull() ?: 30
        prefs.packageSizeGb = etPackageGb.text?.toString()?.toDoubleOrNull() ?: 50.0
        prefs.packagePrice = etPackagePrice.text?.toString()?.toDoubleOrNull() ?: 10000.0
        prefs.alertThresholdPercent = etAlertThreshold.text?.toString()?.toIntOrNull() ?: 85

        db.insertLog("SYSTEM", "تم حفظ الإعدادات — الوضع: ${newMode.arabicLabel} • الفاصل: ${prefs.checkIntervalSec}ث")

        if (prefs.isGuardRunning) {
            MonitorService.restart(requireContext())
        } else {
            val intent = Intent(MonitorService.ACTION_DATA_UPDATED).setPackage(requireContext().packageName)
            requireContext().sendBroadcast(intent)
        }

        Toast.makeText(requireContext(), "تم حفظ الإعدادات بنجاح", Toast.LENGTH_SHORT).show()
    }
}
