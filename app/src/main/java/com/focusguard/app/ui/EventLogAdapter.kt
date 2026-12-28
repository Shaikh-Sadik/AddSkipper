package com.focusguard.app.ui

import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.RecyclerView
import com.focusguard.app.R
import com.focusguard.app.core.EventType
import com.focusguard.app.core.GuardEvent
import com.focusguard.app.databinding.ItemEventLogBinding
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class EventLogAdapter : RecyclerView.Adapter<EventLogAdapter.VH>() {

    private var items: List<GuardEvent> = emptyList()
    private val fmt = SimpleDateFormat("HH:mm", Locale.getDefault())

    fun submit(list: List<GuardEvent>) {
        items = list
        notifyDataSetChanged()
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
        val binding = ItemEventLogBinding.inflate(LayoutInflater.from(parent.context), parent, false)
        return VH(binding)
    }

    override fun onBindViewHolder(holder: VH, position: Int) {
        holder.bind(items[position])
    }

    override fun getItemCount(): Int = items.size

    inner class VH(private val binding: ItemEventLogBinding) : RecyclerView.ViewHolder(binding.root) {
        fun bind(event: GuardEvent) {
            val ctx = binding.root.context
            binding.tvEventBadge.text = event.type.label
            binding.tvEventTitle.text = event.title
            binding.tvEventDetail.text = event.detail
            binding.tvEventTime.text = fmt.format(Date(event.timestampMs))

            when (event.type) {
                EventType.AD -> {
                    binding.tvEventBadge.setBackgroundResource(R.drawable.bg_pill_emerald)
                    binding.tvEventBadge.setTextColor(ContextCompat.getColor(ctx, R.color.accent_emerald))
                }
                EventType.ADULT, EventType.ALARM -> {
                    binding.tvEventBadge.setBackgroundResource(R.drawable.bg_pill_amber)
                    binding.tvEventBadge.setTextColor(ContextCompat.getColor(ctx, R.color.accent_amber))
                }
                EventType.LOCK -> {
                    binding.tvEventBadge.setBackgroundResource(R.drawable.bg_pill_crimson)
                    binding.tvEventBadge.setTextColor(ContextCompat.getColor(ctx, R.color.accent_crimson))
                }
            }
        }
    }
}
