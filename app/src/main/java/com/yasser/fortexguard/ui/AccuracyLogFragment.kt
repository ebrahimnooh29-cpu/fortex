package com.yasser.fortexguard.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.ContextCompat
import androidx.fragment.app.Fragment
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.button.MaterialButton
import com.yasser.fortexguard.R
import com.yasser.fortexguard.data.GuardDatabase
import com.yasser.fortexguard.model.AccuracyLogEntry
import com.yasser.fortexguard.util.FormatUtils

class AccuracyLogFragment : Fragment(), RefreshableTab {

    private lateinit var db: GuardDatabase
    private lateinit var rvLogs: RecyclerView
    private val adapter = LogAdapter()

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View = inflater.inflate(R.layout.fragment_logs, container, false)

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        db = GuardDatabase(requireContext())
        rvLogs = view.findViewById(R.id.rvLogs)
        rvLogs.layoutManager = LinearLayoutManager(requireContext())
        rvLogs.adapter = adapter

        view.findViewById<MaterialButton>(R.id.btnClearLogs).setOnClickListener {
            db.clearLogs()
            refreshLogs()
        }

        view.findViewById<MaterialButton>(R.id.btnCopyLogs).setOnClickListener {
            val logs = db.getRecentLogs(100)
            val text = logs.joinToString("\n") {
                "${FormatUtils.formatTimestamp(it.timestamp)} [${it.tag}] ${it.message}"
            }
            val cm = requireContext().getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            cm.setPrimaryClip(ClipData.newPlainText("FortexGuard Logs", text))
            Toast.makeText(requireContext(), "تم نسخ السجل", Toast.LENGTH_SHORT).show()
        }

        refreshLogs()
    }

    override fun onResume() {
        super.onResume()
        refreshLogs()
    }

    override fun onTabSelectedRefresh() {
        if (isAdded) refreshLogs()
    }

    private fun refreshLogs() {
        adapter.submit(db.getRecentLogs(200))
    }
}

class LogAdapter : RecyclerView.Adapter<LogAdapter.VH>() {
    private var logs: List<AccuracyLogEntry> = emptyList()

    fun submit(list: List<AccuracyLogEntry>) {
        logs = list
        notifyDataSetChanged()
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
        val v = LayoutInflater.from(parent.context).inflate(R.layout.item_log_entry, parent, false)
        return VH(v)
    }

    override fun onBindViewHolder(holder: VH, position: Int) {
        val item = logs[position]
        holder.tvTag.text = "[${item.tag}]"
        holder.tvTime.text = FormatUtils.formatTimestamp(item.timestamp)
        holder.tvMessage.text = item.message

        val colorRes = when (item.tag) {
            "RESET" -> R.color.accent_green
            "GLITCH", "ALERT" -> R.color.accent_red
            "BASELINE", "HOTSPOT", "HOTSPOT_ROOT" -> R.color.accent_amber
            else -> R.color.accent_cyan
        }
        holder.tvTag.setTextColor(ContextCompat.getColor(holder.itemView.context, colorRes))
    }

    override fun getItemCount(): Int = logs.size

    class VH(v: View) : RecyclerView.ViewHolder(v) {
        val tvTag: TextView = v.findViewById(R.id.tvLogTag)
        val tvTime: TextView = v.findViewById(R.id.tvLogTime)
        val tvMessage: TextView = v.findViewById(R.id.tvLogMessage)
    }
}
