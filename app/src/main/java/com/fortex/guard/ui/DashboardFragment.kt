package com.fortex.guard.ui

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.core.content.ContextCompat
import androidx.fragment.app.Fragment
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.fortex.guard.R
import com.fortex.guard.data.GuardDatabase
import com.fortex.guard.engine.ReportGenerator
import com.fortex.guard.service.MonitorService
import java.util.Locale

class DashboardFragment : Fragment() {

    private lateinit var db: GuardDatabase
    private lateinit var adapter: UsageAdapter
    private var personMode = true

    private lateinit var tvServiceBadge: TextView
    private lateinit var tvTotalUsage: TextView
    private lateinit var tvSubMetrics: TextView
    private lateinit var tvQuotaInfo: TextView
    private lateinit var tvLastPollStatus: TextView
    private lateinit var tvEmptyState: TextView
    private lateinit var progressQuota: ProgressBar
    private lateinit var btnToggleService: Button
    private lateinit var btnModePersons: Button
    private lateinit var btnModeDevices: Button

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            refreshUi()
        }
    }

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        return inflater.inflate(R.layout.fragment_dashboard, container, false)
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        db = GuardDatabase(requireContext())

        tvServiceBadge = view.findViewById(R.id.tvServiceBadge)
        tvTotalUsage = view.findViewById(R.id.tvTotalUsage)
        tvSubMetrics = view.findViewById(R.id.tvSubMetrics)
        tvQuotaInfo = view.findViewById(R.id.tvQuotaInfo)
        tvLastPollStatus = view.findViewById(R.id.tvLastPollStatus)
        tvEmptyState = view.findViewById(R.id.tvEmptyState)
        progressQuota = view.findViewById(R.id.progressQuota)
        btnToggleService = view.findViewById(R.id.btnToggleService)
        btnModePersons = view.findViewById(R.id.btnModePersons)
        btnModeDevices = view.findViewById(R.id.btnModeDevices)

        val rv = view.findViewById<RecyclerView>(R.id.rvUsageList)
        rv.layoutManager = LinearLayoutManager(requireContext())
        adapter = UsageAdapter { item -> showAssignOrRenameDialog(item) }
        rv.adapter = adapter

        btnToggleService.setOnClickListener {
            if (MonitorService.isRunning) {
                val stopIntent = Intent(requireContext(), MonitorService::class.java).apply {
                    action = MonitorService.ACTION_STOP
                }
                requireContext().startService(stopIntent)
                Toast.makeText(requireContext(), "تم إيقاف الحارس", Toast.LENGTH_SHORT).show()
            } else {
                val startIntent = Intent(requireContext(), MonitorService::class.java)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    requireContext().startForegroundService(startIntent)
                } else {
                    requireContext().startService(startIntent)
                }
                Toast.makeText(requireContext(), "تم تشغيل الحارس المستمر", Toast.LENGTH_SHORT).show()
            }
            view.postDelayed({ refreshUi() }, 350)
        }

        view.findViewById<Button>(R.id.btnSyncNow).setOnClickListener {
            val intent = Intent(requireContext(), MonitorService::class.java).apply {
                action = MonitorService.ACTION_SYNC_NOW
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                requireContext().startForegroundService(intent)
            } else {
                requireContext().startService(intent)
            }
            Toast.makeText(requireContext(), "جاري فحص المودم الآن...", Toast.LENGTH_SHORT).show()
        }

        view.findViewById<Button>(R.id.btnShareReport).setOnClickListener {
            val report = ReportGenerator.buildArabicWhatsAppReport(db)
            val send = Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(Intent.EXTRA_TEXT, report)
            }
            startActivity(Intent.createChooser(send, "مشاركة تقرير الاستهلاك"))
        }

        btnModePersons.setOnClickListener {
            personMode = true
            updateModeButtons()
            refreshUi()
        }

        btnModeDevices.setOnClickListener {
            personMode = false
            updateModeButtons()
            refreshUi()
        }

        updateModeButtons()
        refreshUi()
    }

    override fun onResume() {
        super.onResume()
        val filter = IntentFilter(MonitorService.ACTION_DATA_UPDATED)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            requireContext().registerReceiver(receiver, filter, Context.RECEIVER_NOT_EXPORTED)
        } else {
            @Suppress("DEPRECATION")
            requireContext().registerReceiver(receiver, filter)
        }
        refreshUi()
    }

    override fun onPause() {
        super.onPause()
        try {
            requireContext().unregisterReceiver(receiver)
        } catch (_: Exception) {
        }
    }

    private fun updateModeButtons() {
        val ctx = requireContext()
        if (personMode) {
            btnModePersons.setBackgroundColor(ContextCompat.getColor(ctx, R.color.accent_cyan))
            btnModePersons.setTextColor(0xFF041317.toInt())
            btnModeDevices.setBackgroundColor(ContextCompat.getColor(ctx, R.color.surface_elevated))
            btnModeDevices.setTextColor(ContextCompat.getColor(ctx, R.color.text_primary))
        } else {
            btnModeDevices.setBackgroundColor(ContextCompat.getColor(ctx, R.color.accent_cyan))
            btnModeDevices.setTextColor(0xFF041317.toInt())
            btnModePersons.setBackgroundColor(ContextCompat.getColor(ctx, R.color.surface_elevated))
            btnModePersons.setTextColor(ContextCompat.getColor(ctx, R.color.text_primary))
        }
    }

    fun refreshUi() {
        if (!isAdded) return
        val cfg = db.getConfig()
        val devices = db.getAllDevices()
        val totalBytes = devices.sumOf { it.accTotalBytes }
        val totalResets = devices.sumOf { it.resetCount }
        val totalGlitches = devices.sumOf { it.glitchCount }
        val globalAcc = db.getGlobalCounter().accTotalBytes

        if (MonitorService.isRunning) {
            tvServiceBadge.text = "نشط • كل ${cfg.intervalSec}ث"
            tvServiceBadge.setBackgroundResource(R.drawable.bg_pill_online)
            tvServiceBadge.setTextColor(ContextCompat.getColor(requireContext(), R.color.accent_emerald))
            btnToggleService.text = "إيقاف الحارس"
        } else {
            tvServiceBadge.text = "متوقف"
            tvServiceBadge.setBackgroundResource(R.drawable.bg_pill_offline)
            tvServiceBadge.setTextColor(ContextCompat.getColor(requireContext(), R.color.text_secondary))
            btnToggleService.text = "تشغيل الحارس"
        }

        tvTotalUsage.text = FormatUtils.formatBytes(totalBytes)
        val globalText = if (globalAcc > 0L) FormatUtils.formatBytes(globalAcc) else "--"
        tvSubMetrics.text = "المودم العام: $globalText | تصفير تم إنقاذه: $totalResets | قفزات مرفوضة: $totalGlitches"
        tvLastPollStatus.text = db.getLastStatusMessage()

        if (cfg.quotaGb > 0.0) {
            val quotaBytes = (cfg.quotaGb * 1024.0 * 1024.0 * 1024.0).toLong().coerceAtLeast(1L)
            val pct = ((totalBytes * 100.0) / quotaBytes.toDouble()).toInt().coerceIn(0, 100)
            progressQuota.progress = pct
            val remaining = (quotaBytes - totalBytes).coerceAtLeast(0L)
            tvQuotaInfo.text = "المستهلك $pct% من ${String.format(Locale.US, "%.1f GB", cfg.quotaGb)} • المتبقي: ${FormatUtils.formatBytes(remaining)}"
        } else {
            progressQuota.progress = 0
            tvQuotaInfo.text = "اضبط حجم وسعر الباقة في الإعدادات لحساب التكلفة العادلة لكل صديق تلقائياً."
        }

        if (devices.isEmpty()) {
            tvEmptyState.visibility = View.VISIBLE
            adapter.submitList(emptyList())
            return
        }
        tvEmptyState.visibility = View.GONE

        val denom = totalBytes.coerceAtLeast(1L).toDouble()

        val cards = if (personMode) {
            db.getPersonSummaries().map { p ->
                val pct = ((p.accTotalBytes * 100.0) / denom).toInt()
                val costStr = computeCostSnippet(p.accTotalBytes, pct, cfg.quotaGb, cfg.packageCost, cfg.currency)
                val statusDot = if (p.onlineDeviceCount > 0) "🟢 متصل الآن" else "⚪ غير متصل"
                val rxTxPart = if (p.accRxBytes > 0L || p.accTxBytes > 0L) {
                    "تنزيل: ${FormatUtils.formatBytes(p.accRxBytes)} | رفع: ${FormatUtils.formatBytes(p.accTxBytes)} | "
                } else ""
                UsageCardItem(
                    id = p.personName,
                    title = p.personName,
                    subtitle = "$statusDot • الأجهزة: ${p.deviceCount}$costStr",
                    totalFormatted = FormatUtils.formatBytes(p.accTotalBytes),
                    detailsLine = "${rxTxPart}النسبة من الإجمالي: $pct%",
                    percent = pct,
                    resetsSaved = p.totalResetsSaved,
                    isPersonMode = true
                )
            }
        } else {
            devices.map { d ->
                val pct = ((d.accTotalBytes * 100.0) / denom).toInt()
                val statusDot = if (d.isOnline) "🟢" else "⚪"
                UsageCardItem(
                    id = d.deviceKey,
                    title = "$statusDot ${d.personName}",
                    subtitle = "MAC: ${d.mac.ifBlank { "--" }} | IP: ${d.lastIp.ifBlank { "--" }}",
                    totalFormatted = FormatUtils.formatBytes(d.accTotalBytes),
                    detailsLine = "عداد المودم الحالي: ${FormatUtils.formatBytes(d.lastRawTotal)} | النسبة: $pct%",
                    percent = pct,
                    resetsSaved = d.resetCount,
                    isPersonMode = false
                )
            }
        }
        adapter.submitList(cards)
    }

    private fun computeCostSnippet(bytes: Long, pct: Int, quotaGb: Double, cost: Double, currency: String): String {
        if (cost <= 0.0) return ""
        val amount = if (quotaGb > 0.0) {
            val gb = bytes / (1024.0 * 1024.0 * 1024.0)
            (gb / quotaGb) * cost
        } else {
            (pct / 100.0) * cost
        }
        return " | المستحق: ${String.format(Locale.US, "%.0f", amount)} $currency"
    }

    private fun showAssignOrRenameDialog(item: UsageCardItem) {
        val input = EditText(requireContext()).apply {
            hint = "اكتب اسم الشخص (لدمج أكثر من جهاز اكتب نفس الاسم)"
            setText(item.title.replace("🟢 ", "").replace("⚪ ", ""))
        }

        val title = if (item.isPersonMode) "إعادة تسمية الشخص" else "إدارة الجهاز (${item.id})"
        val builder = AlertDialog.Builder(requireContext())
            .setTitle(title)
            .setMessage("تلميح: إذا كان لصديقك أكثر من جهاز أو MAC متغير، امنحهما نفس الاسم ليتم جمع استهلاكهما معاً تلقائياً.")
            .setView(input)
            .setPositiveButton("حفظ") { _, _ ->
                val newName = input.text.toString().trim()
                if (newName.isNotEmpty()) {
                    if (item.isPersonMode) {
                        db.renamePerson(item.id, newName)
                    } else {
                        db.assignPersonToDevice(item.id, newName)
                    }
                    refreshUi()
                }
            }
            .setNegativeButton("إلغاء", null)

        if (!item.isPersonMode) {
            builder.setNeutralButton("حذف الجهاز") { _, _ ->
                db.deleteDevice(item.id)
                refreshUi()
                Toast.makeText(requireContext(), "تم حذف الجهاز من السجل", Toast.LENGTH_SHORT).show()
            }
        }

        builder.show()
    }
}
