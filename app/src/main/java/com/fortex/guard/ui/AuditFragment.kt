package com.fortex.guard.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.fragment.app.Fragment
import com.fortex.guard.R
import com.fortex.guard.data.GuardDatabase

class AuditFragment : Fragment() {

    private lateinit var db: GuardDatabase
    private lateinit var tvAuditLogs: TextView

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        return inflater.inflate(R.layout.fragment_audit, container, false)
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        db = GuardDatabase(requireContext())
        tvAuditLogs = view.findViewById(R.id.tvAuditLogs)

        view.findViewById<Button>(R.id.btnClearAudit).setOnClickListener {
            db.clearAuditLogs()
            renderLogs()
        }

        view.findViewById<Button>(R.id.btnShowRawResponse).setOnClickListener {
            val (src, raw) = db.getLastRawResponse()
            AlertDialog.Builder(requireContext())
                .setTitle("آخر استجابة خام ($src)")
                .setMessage(raw)
                .setPositiveButton("نسخ النص") { _, _ ->
                    val cm = requireContext().getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                    cm.setPrimaryClip(ClipData.newPlainText("FortexRaw", "SOURCE: $src\n$raw"))
                    Toast.makeText(requireContext(), "تم نسخ الاستجابة الخام إلى الحافظة", Toast.LENGTH_SHORT).show()
                }
                .setNegativeButton("إغلاق", null)
                .show()
        }

        renderLogs()
    }

    override fun onResume() {
        super.onResume()
        renderLogs()
    }

    override fun onHiddenChanged(hidden: Boolean) {
        super.onHiddenChanged(hidden)
        if (!hidden) renderLogs()
    }

    private fun renderLogs() {
        if (!isAdded) return
        val logs = db.getAuditLogs(150)
        if (logs.isEmpty()) {
            tvAuditLogs.text = "لا توجد أحداث مسجلة بعد.\nعند حدوث أي تصفير لعداد المودم أو قفزة وهمية سيظهر توثيقها هنا فوراً."
            return
        }
        val sb = StringBuilder()
        for (entry in logs) {
            val icon = when (entry.level) {
                "RESET" -> "🛡️ [إنقاذ تصفير]"
                "GLITCH" -> "🚫 [رفض قفزة]"
                "ERROR" -> "❌ [خطأ]"
                else -> "ℹ️ [معلومة]"
            }
            sb.append("${FormatUtils.formatTime(entry.timestamp)} $icon\n")
            sb.append("(${entry.deviceKey}) ${entry.message}\n")
            sb.append("──────────────────────────\n")
        }
        tvAuditLogs.text = sb.toString()
    }
}
