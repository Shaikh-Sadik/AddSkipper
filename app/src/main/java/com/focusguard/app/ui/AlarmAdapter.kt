package com.focusguard.app.ui

import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.recyclerview.widget.RecyclerView
import com.focusguard.app.alarm.AlarmItem
import com.focusguard.app.databinding.ItemAlarmBinding

class AlarmAdapter(
    private val onToggle: (AlarmItem, Boolean) -> Unit,
    private val onEdit: (AlarmItem) -> Unit,
    private val onDelete: (AlarmItem) -> Unit
) : RecyclerView.Adapter<AlarmAdapter.VH>() {

    private var items: List<AlarmItem> = emptyList()

    fun submit(list: List<AlarmItem>) {
        items = list
        notifyDataSetChanged()
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
        val binding = ItemAlarmBinding.inflate(LayoutInflater.from(parent.context), parent, false)
        return VH(binding)
    }

    override fun onBindViewHolder(holder: VH, position: Int) {
        holder.bind(items[position])
    }

    override fun getItemCount(): Int = items.size

    inner class VH(private val binding: ItemAlarmBinding) : RecyclerView.ViewHolder(binding.root) {
        fun bind(item: AlarmItem) {
            val (time, amPm) = item.formattedTime12()
            binding.tvAlarmTime.text = time
            binding.tvAlarmAmPm.text = amPm
            binding.tvAlarmLabel.text = item.label
            binding.tvAlarmMeta.text =
                "${item.repeatSummary()} • ${item.difficulty.label} • ${item.requiredAccuracyPct}%"

            binding.swAlarmEnabled.setOnCheckedChangeListener(null)
            binding.swAlarmEnabled.isChecked = item.enabled
            binding.swAlarmEnabled.setOnCheckedChangeListener { _, checked ->
                onToggle(item, checked)
            }

            binding.root.setOnClickListener { onEdit(item) }
            binding.btnDeleteAlarm.setOnClickListener { onDelete(item) }
        }
    }
}
