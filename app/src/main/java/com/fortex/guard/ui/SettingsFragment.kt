package com.fortex.guard.ui

import android.annotation.SuppressLint
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.fragment.app.Fragment
import com.fortex.guard.R
import com.fortex.guard.data.GuardDatabase
import com.fortex.guard.service.MonitorService

class SettingsFragment : Fragment() {

    private lateinit var db: GuardDatabase

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        return inflater.inflate(R.layout.fragment_settings, container, false)
    }

    @SuppressLint("BatteryLife")
    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        db = GuardDatabase(requireContext())

        val etBaseUrl = view.findViewById<EditText>(R.id.etBaseUrl)
        val etCustomEndpoint = view.findViewById<EditText>(R.id.etCustomEndpoint)
        val etUsagePageUrl = view.findViewById<EditText>(R.id.etUsagePageUrl)
        val etModemUser = view.findViewById<EditText>(R.id.etModemUser)
        val etModemPass = view.findViewById<EditText>(R.id.etModemPass)
        val cbAutoLogin = view.findViewById<CheckBox>(R.id.cbAutoLogin)
        val etIntervalSec = view.findViewById<EditText>(R.id.etIntervalSec)
        val etMaxSpeedMBps = view.findViewById<EditText>(R.id.etMaxSpeedMBps)
        val etMaxSingleJumpMb = view.findViewById<EditText>(R.id.etMaxSingleJumpMb)
        val etQuotaGb = view.findViewById<EditText>(R.id.etQuotaGb)
        val etPackageCost = view.findViewById<EditText>(R.id.etPackageCost)
        val etCurrency = view.findViewById<EditText>(R.id.etCurrency)
        val etHourlyAlertMb = view.findViewById<EditText>(R.id.etHourlyAlertMb)

        val cfg = db.getConfig()
        etBaseUrl.setText(cfg.baseUrl)
        etCustomEndpoint.setText(cfg.customEndpoint)
        etUsagePageUrl.setText(cfg.usagePageUrl)
        etModemUser.setText(cfg.username)
        etModemPass.setText(cfg.password)
        cbAutoLogin.isChecked = cfg.autoLoginEnabled
        etIntervalSec.setText(cfg.intervalSec.toString())
        etMaxSpeedMBps.setText(cfg.maxSpeedMBps.toString())
        etMaxSingleJumpMb.setText(cfg.maxSingleJumpMb.toString())
        if (cfg.quotaGb > 0.0) etQuotaGb.setText(cfg.quotaGb.toString())
        if (cfg.packageCost > 0.0) etPackageCost.setText(cfg.packageCost.toString())
        etCurrency.setText(cfg.currency)
        etHourlyAlertMb.setText(cfg.hourlyAlertMb.toString())

        view.findViewById<Button>(R.id.btnSaveSettings).setOnClickListener {
            val updated = db.getConfig().copy(
                baseUrl = etBaseUrl.text.toString().trim().ifEmpty { "http://mobile.router" },
                customEndpoint = etCustomEndpoint.text.toString().trim(),
                usagePageUrl = etUsagePageUrl.text.toString().trim(),
                username = etModemUser.text.toString().trim(),
                password = etModemPass.text.toString(),
                autoLoginEnabled = cbAutoLogin.isChecked,
                intervalSec = etIntervalSec.text.toString().toIntOrNull()?.coerceAtLeast(5) ?: 30,
                maxSpeedMBps = etMaxSpeedMBps.text.toString().toIntOrNull()?.coerceAtLeast(5) ?: 15,
                maxSingleJumpMb = etMaxSingleJumpMb.text.toString().toIntOrNull()?.coerceAtLeast(50) ?: 500,
                quotaGb = etQuotaGb.text.toString().toDoubleOrNull()?.coerceAtLeast(0.0) ?: 0.0,
                packageCost = etPackageCost.text.toString().toDoubleOrNull()?.coerceAtLeast(0.0) ?: 0.0,
                currency = etCurrency.text.toString().trim().ifEmpty { "ريال" },
                hourlyAlertMb = etHourlyAlertMb.text.toString().toIntOrNull()?.coerceAtLeast(0) ?: 500
            )
            db.saveConfig(updated)
            requireContext().sendBroadcast(Intent(MonitorService.ACTION_DATA_UPDATED).setPackage(requireContext().packageName))
            Toast.makeText(requireContext(), "تم حفظ الإعدادات بنجاح", Toast.LENGTH_SHORT).show()
        }

        view.findViewById<Button>(R.id.btnBatteryExempt).setOnClickListener {
            try {
                val intent = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).apply {
                    data = Uri.parse("package:${requireContext().packageName}")
                }
                startActivity(intent)
            } catch (_: Exception) {
                startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
            }
        }

        view.findViewById<Button>(R.id.btnExportBackup).setOnClickListener {
            val json = db.exportBackupJson()
            val cm = requireContext().getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            cm.setPrimaryClip(ClipData.newPlainText("FortexGuardBackup", json))
            Toast.makeText(requireContext(), "تم نسخ النسخة الاحتياطية (JSON) إلى الحافظة!", Toast.LENGTH_LONG).show()
        }

        view.findViewById<Button>(R.id.btnImportBackup).setOnClickListener {
            val input = EditText(requireContext()).apply {
                hint = "الصق نص النسخة الاحتياطية (JSON) هنا"
                minLines = 4
            }
            AlertDialog.Builder(requireContext())
                .setTitle("استرجاع نسخة احتياطية")
                .setView(input)
                .setPositiveButton("استرجاع") { _, _ ->
                    try {
                        val count = db.importBackupJson(input.text.toString().trim())
                        requireContext().sendBroadcast(Intent(MonitorService.ACTION_DATA_UPDATED).setPackage(requireContext().packageName))
                        Toast.makeText(requireContext(), "تم استرجاع بيانات $count جهاز بنجاح!", Toast.LENGTH_LONG).show()
                    } catch (_: Exception) {
                        Toast.makeText(requireContext(), "نص JSON غير صالح!", Toast.LENGTH_LONG).show()
                    }
                }
                .setNegativeButton("إلغاء", null)
                .show()
        }

        view.findViewById<Button>(R.id.btnResetNewCycle).setOnClickListener {
            AlertDialog.Builder(requireContext())
                .setTitle("بدء دورة باقة جديدة")
                .setMessage("سيتم تصفير الرصيد التراكمي لجميع الأجهزة والبدء من الصفر مع الاحتفاظ بأسماء الأصدقاء وتثبيت قراءة المودم الحالية كنقطة بداية. هل أنت متأكد؟")
                .setPositiveButton("نعم، ابدأ دورة جديدة") { _, _ ->
                    db.resetCycleKeepBaselines()
                    requireContext().sendBroadcast(Intent(MonitorService.ACTION_DATA_UPDATED).setPackage(requireContext().packageName))
                    Toast.makeText(requireContext(), "تم بدء الدورة الجديدة بنجاح", Toast.LENGTH_SHORT).show()
                }
                .setNegativeButton("إلغاء", null)
                .show()
        }
    }
}
