package com.focusguard.app.ui

import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.recyclerview.widget.RecyclerView
import com.focusguard.app.databinding.ItemLockedAppBinding
import com.focusguard.app.guard.AppLockEntry
import com.focusguard.app.guard.AppLockManager

class LockedAppAdapter(
    private val lockManager: AppLockManager
) : RecyclerView.Adapter<LockedAppAdapter.VH>() {

    private var items: List<AppLockEntry> = emptyList()

    fun submit(list: List<AppLockEntry>) {
        items = list
        notifyDataSetChanged()
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
        val binding = ItemLockedAppBinding.inflate(LayoutInflater.from(parent.context), parent, false)
        return VH(binding)
    }

    override fun onBindViewHolder(holder: VH, position: Int) {
        holder.bind(items[position])
    }

    override fun getItemCount(): Int = items.size

    inner class VH(private val binding: ItemLockedAppBinding) : RecyclerView.ViewHolder(binding.root) {
        fun bind(entry: AppLockEntry) {
            binding.tvLockedName.text = entry.appLabel
            val hidden = com.focusguard.app.guard.DeviceOwnerHelper.isPackageTrackedHidden(
                binding.root.context,
                entry.packageName
            )
            binding.tvLockedReason.text = if (hidden) {
                "${entry.reason} • Hidden by Android OS"
            } else {
                entry.reason
            }
            binding.tvLockedCountdown.text = AppLockManager.formatCountdown(lockManager.remainingMs(entry))
        }
    }
}
