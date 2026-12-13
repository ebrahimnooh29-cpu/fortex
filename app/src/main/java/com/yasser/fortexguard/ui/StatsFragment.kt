package com.yasser.fortexguard.ui

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import android.os.Bundle
import android.text.InputType
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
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
import com.google.android.material.button.MaterialButton
import com.yasser.fortexguard.R
import com.yasser.fortexguard.data.AppPrefs
import com.yasser.fortexguard.data.GuardDatabase
import com.yasser.fortexguard.data.HotspotDataSource
import com.yasser.fortexguard.model.MonitorMode
import com.yasser.fortexguard.service.MonitorService
import com.yasser.fortexguard.util.FormatUtils
import java.util.Locale

class StatsFragment : Fragment(), RefreshableTab {

    private lateinit var prefs: AppPrefs
    private lateinit var db: GuardDatabase
    private lateinit var hotspotSource: HotspotDataSource

    private lateinit var tvModeBadge: TextView
    private lateinit var tvHotspotStateBanner: TextView
    private lateinit var tvGuardStatus: TextView
    private lateinit var tvLastUpdate: TextView
    private lateinit var tvTotalUsage: TextView
    private lateinit var tvTodayUsage: TextView
    private lateinit var progressPackage: ProgressBar
    private lateinit var tvPackageInfo: TextView
    private lateinit var btnToggleGuard: MaterialButton
    private lateinit var btnCheckNow: MaterialButton
    private lateinit var btnViewDevices: MaterialButton
    private lateinit var btnViewPersons: MaterialButton
    private lateinit var tvEmptyState: TextView
    private lateinit var rvItems: RecyclerView

    private var groupByPerson = false
    private val adapter = UsageAdapter { deviceKey -> openDeviceEditDialog(deviceKey) }

    private val updateReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (isAdded) refreshUi()
        }
    }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View = inflater.inflate(R.layout.fragment_stats, container, false)

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        prefs = AppPrefs(requireContext())
        db = GuardDatabase(requireContext())
        hotspotSource = HotspotDataSource(requireContext())

        tvModeBadge = view.findViewById(R.id.tvModeBadge)
        tvHotspotStateBanner = view.findViewById(R.id.tvHotspotStateBanner)
        tvGuardStatus = view.findViewById(R.id.tvGuardStatus)
        tvLastUpdate = view.findViewById(R.id.tvLastUpdate)
        tvTotalUsage = view.findViewById(R.id.tvTotalUsage)
        tvTodayUsage = view.findViewById(R.id.tvTodayUsage)
        progressPackage = view.findViewById(R.id.progressPackage)
        tvPackageInfo = view.findViewById(R.id.tvPackageInfo)
        btnToggleGuard = view.findViewById(R.id.btnToggleGuard)
        btnCheckNow = view.findViewById(R.id.btnCheckNow)
        btnViewDevices = view.findViewById(R.id.btnViewDevices)
        btnViewPersons = view.findViewById(R.id.btnViewPersons)
        tvEmptyState = view.findViewById(R.id.tvEmptyState)
        rvItems = view.findViewById(R.id.rvItems)

        rvItems.layoutManager = LinearLayoutManager(requireContext())
        rvItems.adapter = adapter

        btnToggleGuard.setOnClickListener {
            if (prefs.isGuardRunning) {
                MonitorService.stop(requireContext())
                prefs.isGuardRunning = false
            } else {
                MonitorService.start(requireContext())
                prefs.isGuardRunning = true
            }
            refreshUi()
        }

        btnCheckNow.setOnClickListener {
            MonitorService.checkNow(requireContext())
            Toast.makeText(requireContext(), "جاري الفحص الآن...", Toast.LENGTH_SHORT).show()
        }

        btnViewDevices.setOnClickListener {
            groupByPerson = false
            refreshUi()
        }

        btnViewPersons.setOnClickListener {
            groupByPerson = true
            refreshUi()
        }

        refreshUi()
    }

    override fun onResume() {
        super.onResume()
        val filter = IntentFilter(MonitorService.ACTION_DATA_UPDATED)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            requireContext().registerReceiver(updateReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
        } else {
            @Suppress("DEPRECATION")
            requireContext().registerReceiver(updateReceiver, filter)
        }
        refreshUi()
    }

    override fun onPause() {
        super.onPause()
        try {
            requireContext().unregisterReceiver(updateReceiver)
        } catch (_: Exception) {
        }
    }

    override fun onTabSelectedRefresh() {
        if (isAdded) refreshUi()
    }

    private fun refreshUi() {
        val mode = prefs.monitorMode
        tvModeBadge.text = mode.arabicLabel

        if (mode == MonitorMode.HOTSPOT) {
            val hotspotActive = hotspotSource.isHotspotEnabled(allowRootCheck = false)
            prefs.isHotspotCurrentlyActive = hotspotActive
            tvHotspotStateBanner.visibility = if (hotspotActive) View.GONE else View.VISIBLE
        } else {
            tvHotspotStateBanner.visibility = View.GONE
        }

        if (prefs.isGuardRunning) {
            if (mode == MonitorMode.HOTSPOT && !prefs.isHotspotCurrentlyActive) {
                tvGuardStatus.text = "معلّق (النقطة مطفأة)"
            } else {
                tvGuardStatus.text = "نشط • كل ${prefs.checkIntervalSec}ث"
            }
            btnToggleGuard.text = "إيقاف الحارس"
        } else {
            tvGuardStatus.text = "متوقف"
            btnToggleGuard.text = "تشغيل الحارس"
        }

        val lastSync = prefs.lastSyncAt
        tvLastUpdate.text = if (lastSync > 0L) {
            "آخر تحديث: ${FormatUtils.formatShortTime(lastSync)} (${prefs.lastSyncSource})"
        } else {
            "آخر تحديث: --"
        }

        val devices = db.getDevicesForMode(mode)
        val totalBytes = devices.sumOf { it.effectiveTotalBytes }
        val todayBytes = devices.sumOf { it.todayTotalBytes }
        val pkgBytes = (prefs.packageSizeGb * 1024.0 * 1024.0 * 1024.0).toLong().coerceAtLeast(1L)
        val pct = ((totalBytes.toDouble() / pkgBytes.toDouble()) * 100.0).toInt().coerceIn(0, 100)
        val remaining = (pkgBytes - totalBytes).coerceAtLeast(0L)

        tvTotalUsage.text = FormatUtils.formatBytes(totalBytes)
        tvTodayUsage.text = FormatUtils.formatBytes(todayBytes)
        progressPackage.progress = pct
        tvPackageInfo.text = "الباقة (${prefs.packageSizeGb} GB): مستهلك $pct% • المتبقي ${FormatUtils.formatBytes(remaining)}"

        val tintColor = if (pct >= prefs.alertThresholdPercent) R.color.accent_red else R.color.accent_cyan
        progressPackage.progressTintList = ContextCompat.getColorStateList(requireContext(), tintColor)

        btnViewDevices.alpha = if (groupByPerson) 0.65f else 1.0f
        btnViewPersons.alpha = if (groupByPerson) 1.0f else 0.65f

        if (devices.isEmpty()) {
            tvEmptyState.visibility = View.VISIBLE
            adapter.submitItems(emptyList())
            return
        }
        tvEmptyState.visibility = View.GONE

        val now = System.currentTimeMillis()
        if (groupByPerson) {
            val persons = db.getPersonSummaries(mode, prefs.packageSizeGb, prefs.packagePrice)
            adapter.submitItems(persons.map { p ->
                UsageCardItem(
                    key = p.primaryDeviceKey,
                    title = p.personName,
                    subtitle = "${p.deviceCount} جهاز • النسبة ${String.format(Locale.US, "%.1f%%", p.sharePercent)}",
                    totalText = "الإجمالي: ${FormatUtils.formatBytes(p.totalBytes)}",
                    todayText = "اليوم: ${FormatUtils.formatBytes(p.todayTotalBytes)}",
                    liveDeltaBytes = p.liveDeltaBytes,
                    extraText = String.format(Locale.US, "التكلفة التقديرية: %.0f", p.estimatedCost)
                )
            })
        } else {
            adapter.submitItems(devices.map { d ->
                val live = if (now - d.lastDeltaAt <= GuardDatabase.LIVE_WINDOW_MS) d.lastDeltaBytes else 0L
                val extraParts = mutableListOf<String>()
                if (d.quotaBytes > 0L) extraParts.add("الحصة: ${FormatUtils.formatBytes(d.quotaBytes)}")
                if (d.manualAdjustmentBytes != 0L) {
                    extraParts.add("تعديل يدوي: ${FormatUtils.formatBytes(d.manualAdjustmentBytes)}")
                }
                extraParts.add("عداد خام: ${FormatUtils.formatBytes(d.lastRawTotal)}")

                UsageCardItem(
                    key = d.deviceKey,
                    title = d.displayTitle(),
                    subtitle = if (d.hostname.isNotBlank() && d.hostname != d.displayTitle()) {
                        "${d.hostname} • ${d.deviceKey}"
                    } else {
                        d.deviceKey
                    },
                    totalText = "الإجمالي: ${FormatUtils.formatBytes(d.effectiveTotalBytes)}",
                    todayText = "اليوم: ${FormatUtils.formatBytes(d.todayTotalBytes)}",
                    liveDeltaBytes = live,
                    extraText = extraParts.joinToString(" | ")
                )
            })
        }
    }

    private fun openDeviceEditDialog(deviceKey: String) {
        val mode = prefs.monitorMode
        val device = db.getDevice(deviceKey, mode) ?: return

        val container = LinearLayout(requireContext()).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(48, 24, 48, 8)
        }

        val etName = EditText(requireContext()).apply {
            hint = "اسم الشخص / صاحب الجهاز"
            setText(device.personName)
        }
        val etAdjustMb = EditText(requireContext()).apply {
            hint = "تعديل رصيد يدوي بالميجابايت (مثال: 50 أو -25)"
            inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_SIGNED or InputType.TYPE_NUMBER_FLAG_DECIMAL
        }

        container.addView(etName)
        container.addView(etAdjustMb)

        AlertDialog.Builder(requireContext())
            .setTitle("تعديل: ${device.displayTitle()}")
            .setMessage("المعرّف: ${device.deviceKey}\nالاستهلاك الخام: ${FormatUtils.formatBytes(device.lastRawTotal)}")
            .setView(container)
            .setPositiveButton("حفظ") { _, _ ->
                db.updateDevicePerson(deviceKey, mode, etName.text.toString())
                val adjustMb = etAdjustMb.text.toString().trim().toDoubleOrNull()
                if (adjustMb != null && adjustMb != 0.0) {
                    val deltaBytes = (adjustMb * 1024.0 * 1024.0).toLong()
                    db.addManualAdjustment(deviceKey, mode, deltaBytes)
                    db.insertLog("MANUAL", "تعديل يدوي لـ ${device.displayTitle()}: ${FormatUtils.formatBytes(deltaBytes)}")
                }
                refreshUi()
            }
            .setNegativeButton("إلغاء", null)
            .show()
    }
}

data class UsageCardItem(
    val key: String,
    val title: String,
    val subtitle: String,
    val totalText: String,
    val todayText: String,
    val liveDeltaBytes: Long,
    val extraText: String
)

class UsageAdapter(
    private val onClick: (String) -> Unit
) : RecyclerView.Adapter<UsageAdapter.VH>() {

    private var items: List<UsageCardItem> = emptyList()

    fun submitItems(list: List<UsageCardItem>) {
        items = list
        notifyDataSetChanged()
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
        val v = LayoutInflater.from(parent.context).inflate(R.layout.item_usage_card, parent, false)
        return VH(v)
    }

    override fun onBindViewHolder(holder: VH, position: Int) {
        val item = items[position]
        holder.tvTitle.text = item.title
        holder.tvSubtitle.text = item.subtitle
        holder.tvTotal.text = item.totalText
        holder.tvToday.text = item.todayText
        if (item.liveDeltaBytes > 0L) {
            holder.tvLive.visibility = View.VISIBLE
            holder.tvLive.text = "🔥 +${FormatUtils.formatBytes(item.liveDeltaBytes)}"
        } else {
            holder.tvLive.visibility = View.GONE
        }
        if (item.extraText.isNotBlank()) {
            holder.tvExtra.visibility = View.VISIBLE
            holder.tvExtra.text = item.extraText
        } else {
            holder.tvExtra.visibility = View.GONE
        }
        holder.itemView.setOnClickListener { onClick(item.key) }
    }

    override fun getItemCount(): Int = items.size

    class VH(v: View) : RecyclerView.ViewHolder(v) {
        val tvTitle: TextView = v.findViewById(R.id.tvCardTitle)
        val tvSubtitle: TextView = v.findViewById(R.id.tvCardSubtitle)
        val tvTotal: TextView = v.findViewById(R.id.tvCardTotal)
        val tvToday: TextView = v.findViewById(R.id.tvCardToday)
        val tvLive: TextView = v.findViewById(R.id.tvLiveBadge)
        val tvExtra: TextView = v.findViewById(R.id.tvCardExtra)
    }
}
