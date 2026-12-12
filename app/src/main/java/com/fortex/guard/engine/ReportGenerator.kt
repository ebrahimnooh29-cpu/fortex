package com.fortex.guard.engine

import com.fortex.guard.data.GuardDatabase
import com.fortex.guard.ui.FormatUtils
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

object ReportGenerator {
    fun buildArabicWhatsAppReport(db: GuardDatabase): String {
        val cfg = db.getConfig()
        val persons = db.getPersonSummaries()
        val totalAll = persons.sumOf { it.accTotalBytes }.coerceAtLeast(1L)
        val totalToday = persons.sumOf { it.todayTotalBytes }
        val totalResets = persons.sumOf { it.totalResetsSaved }
        val dateStr = SimpleDateFormat("yyyy/MM/dd HH:mm", Locale.US).format(Date())

        val sb = StringBuilder()
        sb.append("📊 *تقرير استهلاك الإنترنت (مودم فورتكس)*\n")
        sb.append("🗓 التاريخ: ").append(dateStr).append("\n")
        sb.append("━━━━━━━━━━━━━━━\n")
        sb.append("📦 *الإجمالي التراكمي:* ").append(FormatUtils.formatBytes(persons.sumOf { it.accTotalBytes })).append("\n")
        sb.append("📅 *استهلاك اليوم:* ").append(FormatUtils.formatBytes(totalToday)).append("\n")
        if (cfg.quotaGb > 0.0) {
            sb.append("🎯 *حجم الباقة:* ").append(String.format(Locale.US, "%.1f GB", cfg.quotaGb)).append("\n")
        }
        if (totalResets > 0) {
            sb.append("🛡️ *عمليات إنقاذ التصفير:* ").append(totalResets).append("\n")
        }
        sb.append("━━━━━━━━━━━━━━━\n")
        sb.append("👥 *تفاصيل استهلاك الأصدقاء:*\n\n")

        persons.forEachIndexed { idx, p ->
            val pct = (p.accTotalBytes * 100.0) / totalAll.toDouble()
            sb.append("${idx + 1}. *${p.personName}*\n")
            sb.append("   • الإجمالي: *${FormatUtils.formatBytes(p.accTotalBytes)}* (${String.format(Locale.US, "%.1f%%", pct)})\n")
            sb.append("   • اليوم: ${FormatUtils.formatBytes(p.todayTotalBytes)}\n")
            if (cfg.packageCost > 0.0) {
                val fairCost = if (cfg.quotaGb > 0.0) {
                    val usedGb = p.accTotalBytes / (1024.0 * 1024.0 * 1024.0)
                    (usedGb / cfg.quotaGb) * cfg.packageCost
                } else {
                    (pct / 100.0) * cfg.packageCost
                }
                sb.append("   • التكلفة المستحقة: *${String.format(Locale.US, "%.0f", fairCost)} ${cfg.currency}*\n")
            }
            sb.append("\n")
        }

        sb.append("━━━━━━━━━━━━━━━\n")
        sb.append("تم التوليد بدقة عبر تطبيق *حارس فورتكس v2.2*")
        return sb.toString()
    }
}
