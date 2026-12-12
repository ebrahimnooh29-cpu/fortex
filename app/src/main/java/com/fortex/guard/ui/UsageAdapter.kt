package com.fortex.guard.ui

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ProgressBar
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView
import com.fortex.guard.R

data class UsageCardItem(
    val id: String,
    val title: String,
    val subtitle: String,
    val totalFormatted: String,
    val detailsLine: String,
    val percent: Int,
    val liveDeltaBytes: Long,
    val resetsSaved: Int,
    val isPersonMode: Boolean
)

class UsageAdapter(
    private val onClick: (UsageCardItem) -> Unit
) : RecyclerView.Adapter<UsageAdapter.VH>() {

    private val items = mutableListOf<UsageCardItem>()

    fun submitList(newItems: List<UsageCardItem>) {
        items.clear()
        items.addAll(newItems)
        notifyDataSetChanged()
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
        val v = LayoutInflater.from(parent.context).inflate(R.layout.item_usage_card, parent, false)
        return VH(v)
    }

    override fun onBindViewHolder(holder: VH, position: Int) {
        val item = items[position]
        holder.tvName.text = item.title
        holder.tvTotal.text = item.totalFormatted
        holder.tvSubtitle.text = item.subtitle
        holder.tvDetails.text = item.detailsLine
        holder.pbShare.progress = item.percent.coerceIn(0, 100)

        if (item.liveDeltaBytes > 1024L) {
            holder.tvLiveBadge.visibility = View.VISIBLE
            holder.tvLiveBadge.text = "🔥 +${FormatUtils.formatBytes(item.liveDeltaBytes)}"
        } else {
            holder.tvLiveBadge.visibility = View.GONE
        }

        if (item.resetsSaved > 0) {
            holder.tvResetBadge.visibility = View.VISIBLE
            holder.tvResetBadge.text = "إنقاذ تصفير: ${item.resetsSaved}"
        } else {
            holder.tvResetBadge.visibility = View.GONE
        }

        holder.itemView.setOnClickListener { onClick(item) }
    }

    override fun getItemCount(): Int = items.size

    class VH(v: View) : RecyclerView.ViewHolder(v) {
        val tvName: TextView = v.findViewById(R.id.tvItemName)
        val tvTotal: TextView = v.findViewById(R.id.tvItemTotal)
        val tvSubtitle: TextView = v.findViewById(R.id.tvItemSubtitle)
        val tvDetails: TextView = v.findViewById(R.id.tvItemDetails)
        val tvLiveBadge: TextView = v.findViewById(R.id.tvItemLiveBadge)
        val tvResetBadge: TextView = v.findViewById(R.id.tvItemResetsBadge)
        val pbShare: ProgressBar = v.findViewById(R.id.pbItemShare)
    }
}
