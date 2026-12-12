package com.fortex.guard.ui

import android.annotation.SuppressLint
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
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
import com.fortex.guard.data.SortOption
import com.fortex.guard.engine.ReportGenerator
import com.fortex.guard.service.GuardWatchdogWorker
import com.fortex.guard.service.MonitorService
import java.util.Locale

class DashboardFragment : Fragment() {

    private lateinit var db: GuardDatabase
    private lateinit var adapter: UsageAdapter
    private var personMode = true
    private var currentSort = SortOption.USAGE_DESC
    private var onlineOnly = false
    private var searchQuery = ""

    private lateinit var bannerPowerSaveWarning: LinearLayout
    private lateinit var tvPowerSaveText: TextView
    private lateinit var tvServiceBadge: TextView
    private lateinit var tvTotalUsage: TextView
    private lateinit var tvOnlineCountBadge: TextView
    private lateinit var tvSubMetrics: TextView
    private lateinit var tvQuotaInfo: TextView
    private lateinit var tvLastPollStatus: TextView
    private lateinit var tvEmptyState: TextView
    private lateinit var progressQuota: ProgressBar
    private lateinit var btnToggleService: Button
    private lateinit var btnModePersons: Button
    private lateinit var btnModeDevices: Button
    private lateinit var btnSortMode: Button
    private lateinit var btnFilterOnline: Button
    private lateinit var etSearchDevice: EditText

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            refreshUi()
        }
    }

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        return inflater.inflate(R.layout.fragment_dashboard, container, false)
    }

    @SuppressLint("BatteryLife")
    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        db = GuardDatabase(requireContext())

        val savedCfg = db.getConfig()
        currentSort = try {
            SortOption.valueOf(savedCfg.sortOption)
        } catch (_: Exception) {
            SortOption.USAGE_DESC
        }
        onlineOnly = savedCfg.onlineOnlyFilter

        // Auto-recover MonitorService if it was previously enabled by user but killed by system
        if (savedCfg.serviceEnabled && !MonitorService.isRunning) {
            GuardWatchdogWorker.schedule(requireContext())
            GuardWatchdogWorker.ensureServiceStarted(requireContext())
        }

        bannerPowerSaveWarning = view.findViewById(R.id.bannerPowerSaveWarning)
        tvPowerSaveText = view.findViewById(R.id.tvPowerSaveText)
        tvServiceBadge = view.findViewById(R.id.tvServiceBadge)
        tvTotalUsage = view.findViewById(R.id.tvTotalUsage)
        tvOnlineCountBadge = view.findViewById(R.id.tvOnlineCountBadge)
        tvSubMetrics = view.findViewById(R.id.tvSubMetrics)
        tvQuotaInfo = view.findViewById(R.id.tvQuotaInfo)
        tvLastPollStatus = view.findViewById(R.id.tvLastPollStatus)
        tvEmptyState = view.findViewById(R.id.tvEmptyState)
        progressQuota = view.findViewById(R.id.progressQuota)
        btnToggleService = view.findViewById(R.id.btnToggleService)
        btnModePersons = view.findViewById(R.id.btnModePersons)
        btnModeDevices = view.findViewById(R.id.btnModeDevices)
        btnSortMode = view.findViewById(R.id.btnSortMode)
        btnFilterOnline = view.findViewById(R.id.btnFilterOnline)
        etSearchDevice = view.findViewById(R.id.etSearchDevice)

        view.findViewById<Button>(R.id.btnFixBatteryBanner).setOnClickListener {
            try {
                val pm = requireContext().getSystemService(Context.POWER_SERVICE) as PowerManager
                if (pm.isPowerSaveMode) {
                    startActivity(Intent(Settings.ACTION_BATTERY_SAVER_SETTINGS))
                } else {
                    val intent = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).apply {
                        data = Uri.parse("package:${requireContext().packageName}")
                    }
                    startActivity(intent)
                }
            } catch (_: Exception) {
                startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
            }
        }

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

        btnSortMode.setOnClickListener {
            showSortPickerDialog()
        }

        btnFilterOnline.setOnClickListener {
            onlineOnly = !onlineOnly
            db.saveSortAndFilter(currentSort, onlineOnly)
            updateSortFilterButtons()
            refreshUi()
        }

        etSearchDevice.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                searchQuery = s?.toString()?.trim()?.lowercase(Locale.US) ?: ""
                refreshUi()
            }
            override fun afterTextChanged(s: Editable?) {}
        })

        updateModeButtons()
        updateSortFilterButtons()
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

    override fun onHiddenChanged(hidden: Boolean) {
        super.onHiddenChanged(hidden)
        if (!hidden) refreshUi()
    }

    private fun updateBatteryWarningBanner() {
        try {
            val pm = requireContext().getSystemService(Context.POWER_SERVICE) as PowerManager
            val isPowerSave = pm.isPowerSaveMode
            val isExempt = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                pm.isIgnoringBatteryOptimizations(requireContext().packageName)
            } else true

            when {
                isPowerSave -> {
                    bannerPowerSaveWarning.visibility = View.VISIBLE
                    tvPowerSaveText.text = "⚠️ وضع «توفير شحن البطارية» مفعّل في النظام — قد يوقف الحارس عند إطفاء الشاشة أو الشبكة."
                }
                !isExempt -> {
                    bannerPowerSaveWarning.visibility = View.VISIBLE
                    tvPowerSaveText.text = "⚠️ التطبيق غير مستثنى من قيود البطارية — استثنه لضمان عدم توقفه في الخلفية."
                }
                else -> {
                    bannerPowerSaveWarning.visibility = View.GONE
                }
            }
        } catch (_: Exception) {
            bannerPowerSaveWarning.visibility = View.GONE
        }
    }

    private fun showSortPickerDialog() {
        val options = SortOption.values()
        val labels = options.map { it.label }.toTypedArray()
        val selectedIndex = options.indexOf(currentSort).coerceAtLeast(0)

        AlertDialog.Builder(requireContext())
            .setTitle("ترتيب القائمة حسب")
            .setSingleChoiceItems(labels, selectedIndex) { dialog, which ->
                currentSort = options[which]
                db.saveSortAndFilter(currentSort, onlineOnly)
                updateSortFilterButtons()
                refreshUi()
                dialog.dismiss()
            }
            .setNegativeButton("إغلاق", null)
            .show()
    }

    private fun updateSortFilterButtons() {
        val ctx = requireContext()
        btnSortMode.text = "فرز: ${currentSort.label} ▾"
        if (onlineOnly) {
            btnFilterOnline.text = "عرض: المتصلون فقط"
            btnFilterOnline.setTextColor(ContextCompat.getColor(ctx, R.color.accent_emerald))
        } else {
            btnFilterOnline.text = "عرض: الكل"
            btnFilterOnline.setTextColor(ContextCompat.getColor(ctx, R.color.text_primary))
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
        updateBatteryWarningBanner()

        val cfg = db.getConfig()
        val allDevices = db.getAllDevices()
        val totalBytes = allDevices.sumOf { it.accTotalBytes }
        val todayBytes = allDevices.sumOf { it.todayTotalBytes }
        val totalResets = allDevices.sumOf { it.resetCount }
        val totalGlitches = allDevices.sumOf { it.glitchCount }
        val onlineDevicesCount = allDevices.count { it.isOnline }
        val now = System.currentTimeMillis()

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
        tvOnlineCountBadge.text = "متصلون: $onlineDevicesCount / ${allDevices.size}"
        tvSubMetrics.text = "اليوم: ${FormatUtils.formatBytes(todayBytes)} | تصفير تم إنقاذه: $totalResets | قفزات مرفوضة: $totalGlitches"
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

        val denom = totalBytes.coerceAtLeast(1L).toDouble()

        val cards = if (personMode) {
            var persons = db.getPersonSummaries()
            if (onlineOnly) {
                persons = persons.filter { it.onlineDeviceCount > 0 }
            }
            if (searchQuery.isNotEmpty()) {
                persons = persons.filter { p ->
                    p.personName.lowercase(Locale.US).contains(searchQuery) ||
                        p.deviceKeys.any { it.lowercase(Locale.US).contains(searchQuery) }
                }
            }
            persons = when (currentSort) {
                SortOption.USAGE_DESC -> persons.sortedByDescending { it.accTotalBytes }
                SortOption.TODAY_DESC -> persons.sortedByDescending { it.todayTotalBytes }
                SortOption.USAGE_ASC -> persons.sortedBy { it.accTotalBytes }
                SortOption.ONLINE_FIRST -> persons.sortedWith(
                    compareByDescending<com.fortex.guard.data.PersonSummary> { it.onlineDeviceCount > 0 }
                        .thenByDescending { it.accTotalBytes }
                )
                SortOption.RECENT_ACTIVE -> persons.sortedByDescending { it.latestSeenAt }
                SortOption.NAME_ASC -> persons.sortedBy { it.personName.lowercase(Locale.US) }
            }

            persons.map { p ->
                val pct = ((p.accTotalBytes * 100.0) / denom).toInt()
                val costStr = computeCostSnippet(p.accTotalBytes, pct, cfg.quotaGb, cfg.packageCost, cfg.currency)
                val statusDot = if (p.onlineDeviceCount > 0) "🟢 متصل الآن" else "⚪ غير متصل"
                UsageCardItem(
                    id = p.personName,
                    title = p.personName,
                    subtitle = "$statusDot • الأجهزة: ${p.deviceCount}$costStr",
                    totalFormatted = FormatUtils.formatBytes(p.accTotalBytes),
                    detailsLine = "اليوم: ${FormatUtils.formatBytes(p.todayTotalBytes)} | النسبة: $pct%",
                    percent = pct,
                    liveDeltaBytes = p.liveDeltaBytes,
                    resetsSaved = p.totalResetsSaved,
                    isPersonMode = true
                )
            }
        } else {
            var devices = allDevices
            if (onlineOnly) {
                devices = devices.filter { it.isOnline }
            }
            if (searchQuery.isNotEmpty()) {
                devices = devices.filter { d ->
                    d.personName.lowercase(Locale.US).contains(searchQuery) ||
                        d.mac.lowercase(Locale.US).contains(searchQuery) ||
                        d.lastIp.lowercase(Locale.US).contains(searchQuery) ||
                        d.hostName.lowercase(Locale.US).contains(searchQuery)
                }
            }
            devices = when (currentSort) {
                SortOption.USAGE_DESC -> devices.sortedByDescending { it.accTotalBytes }
                SortOption.TODAY_DESC -> devices.sortedByDescending { it.todayTotalBytes }
                SortOption.USAGE_ASC -> devices.sortedBy { it.accTotalBytes }
                SortOption.ONLINE_FIRST -> devices.sortedWith(
                    compareByDescending<com.fortex.guard.data.TrackedDevice> { it.isOnline }
                        .thenByDescending { it.accTotalBytes }
                )
                SortOption.RECENT_ACTIVE -> devices.sortedByDescending { it.lastSeenAt }
                SortOption.NAME_ASC -> devices.sortedBy { it.personName.lowercase(Locale.US) }
            }

            devices.map { d ->
                val pct = ((d.accTotalBytes * 100.0) / denom).toInt()
                val statusDot = if (d.isOnline) "🟢" else "⚪"
                val liveDelta = if ((now - d.lastDeltaAt) < 120_000L) d.lastDeltaBytes else 0L
                UsageCardItem(
                    id = d.deviceKey,
                    title = "$statusDot ${d.personName}",
                    subtitle = "MAC: ${d.mac.ifBlank { "--" }} | IP: ${d.lastIp.ifBlank { "--" }}",
                    totalFormatted = FormatUtils.formatBytes(d.accTotalBytes),
                    detailsLine = "اليوم: ${FormatUtils.formatBytes(d.todayTotalBytes)} | عداد المودم: ${FormatUtils.formatBytes(d.lastRawTotal)}",
                    percent = pct,
                    liveDeltaBytes = liveDelta,
                    resetsSaved = d.resetCount,
                    isPersonMode = false
                )
            }
        }

        tvEmptyState.visibility = if (cards.isEmpty()) View.VISIBLE else View.GONE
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

        val title = if (item.isPersonMode) "إدارة حساب: ${item.id}" else "إدارة الجهاز (${item.id})"
        AlertDialog.Builder(requireContext())
            .setTitle(title)
            .setMessage("تلميح: لدمج عدة أجهزة لشخص واحد امنحهما نفس الاسم.")
            .setView(input)
            .setPositiveButton("حفظ الاسم") { _, _ ->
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
            .setNeutralButton("خيارات الرصيد") { _, _ ->
                showBalanceOptionsDialog(item)
            }
            .setNegativeButton("إلغاء", null)
            .show()
    }

    private fun showBalanceOptionsDialog(item: UsageCardItem) {
        val options = if (item.isPersonMode) {
            arrayOf("تعديل الرصيد يدوياً (+/- MB)", "تصفير رصيده بالكامل (تحاسب)")
        } else {
            arrayOf("تعديل الرصيد يدوياً (+/- MB)", "تصفير رصيد هذا الجهاز فقط", "حذف الجهاز من السجل")
        }

        AlertDialog.Builder(requireContext())
            .setTitle("إدارة رصيد: ${item.id}")
            .setItems(options) { _, which ->
                when (which) {
                    0 -> showManualAdjustDialog(item)
                    1 -> {
                        if (item.isPersonMode) {
                            db.resetPersonUsage(item.id)
                            Toast.makeText(requireContext(), "تم تصفير رصيد ${item.id}", Toast.LENGTH_SHORT).show()
                        } else {
                            db.resetSingleDeviceUsage(item.id)
                            Toast.makeText(requireContext(), "تم تصفير رصيد الجهاز", Toast.LENGTH_SHORT).show()
                        }
                        refreshUi()
                    }
                    2 -> if (!item.isPersonMode) {
                        db.deleteDevice(item.id)
                        Toast.makeText(requireContext(), "تم حذف الجهاز من السجل", Toast.LENGTH_SHORT).show()
                        refreshUi()
                    }
                }
            }
            .show()
    }

    private fun showManualAdjustDialog(item: UsageCardItem) {
        val adjustInput = EditText(requireContext()).apply {
            hint = "مثال: -150 لخصم 150 MB أو 200 لإضافة 200 MB"
            inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_SIGNED
        }

        AlertDialog.Builder(requireContext())
            .setTitle("تعديل الرصيد بالميجابايت (MB)")
            .setMessage("أدخل القيمة بالميجابايت (+ للإضافة، - للخصم لتصحيح أي قفزة سابقة):")
            .setView(adjustInput)
            .setPositiveButton("تطبيق") { _, _ ->
                val mbVal = adjustInput.text.toString().trim().toLongOrNull()
                if (mbVal != null && mbVal != 0L) {
                    val bytesDelta = mbVal * 1024L * 1024L
                    if (item.isPersonMode) {
                        db.adjustPersonUsageByDelta(item.id, bytesDelta)
                    } else {
                        db.adjustDeviceUsageByDelta(item.id, bytesDelta)
                    }
                    refreshUi()
                    Toast.makeText(requireContext(), "تم تعديل الرصيد بمقدار $mbVal MB", Toast.LENGTH_SHORT).show()
                }
            }
            .setNegativeButton("إلغاء", null)
            .show()
    }
}
