package com.focusguard.app.ui

import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Toast
import androidx.core.content.ContextCompat
import androidx.fragment.app.Fragment
import androidx.recyclerview.widget.LinearLayoutManager
import com.focusguard.app.FocusGuardApp
import com.focusguard.app.R
import com.focusguard.app.core.EventType
import com.focusguard.app.core.SystemSafety
import com.focusguard.app.databinding.DialogDomainsBinding
import com.focusguard.app.databinding.FragmentLocksBinding
import com.focusguard.app.dns.BlocklistStore
import com.google.android.material.dialog.MaterialAlertDialogBuilder

class LocksFragment : Fragment() {

    private var _binding: FragmentLocksBinding? = null
    private val binding get() = _binding!!
    private lateinit var lockAdapter: LockedAppAdapter
    private lateinit var eventAdapter: EventLogAdapter
    private var currentFilter: EventType? = null
    private var lastEventSignature: String = ""
    private var lastLocksWereEmpty: Boolean? = null
    private val handler = Handler(Looper.getMainLooper())

    private val ticker = object : Runnable {
        override fun run() {
            if (_binding != null) {
                refreshLocksAndEvents()
                handler.postDelayed(this, 1000L)
            }
        }
    }

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        _binding = FragmentLocksBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        val app = requireActivity().application as FocusGuardApp
        lockAdapter = LockedAppAdapter(app.appLockManager)
        eventAdapter = EventLogAdapter()

        binding.rvLockedApps.layoutManager = LinearLayoutManager(requireContext())
        binding.rvLockedApps.adapter = lockAdapter

        binding.rvEvents.layoutManager = LinearLayoutManager(requireContext())
        binding.rvEvents.adapter = eventAdapter

        binding.btnFilterAll.setOnClickListener { setFilter(null) }
        binding.btnFilterAds.setOnClickListener { setFilter(EventType.AD) }
        binding.btnFilterAdult.setOnClickListener { setFilter(EventType.ADULT) }
        binding.btnFilterLocks.setOnClickListener { setFilter(EventType.LOCK) }

        binding.btnLockAppManual.setOnClickListener { showManualLockDialog() }
        binding.btnManageDomains.setOnClickListener { showDomainsDialog() }
        updateFilterTabColors()
    }

    override fun onResume() {
        super.onResume()
        refreshLocksAndEvents()
        handler.removeCallbacks(ticker)
        handler.postDelayed(ticker, 1000L)
    }

    override fun onPause() {
        super.onPause()
        handler.removeCallbacks(ticker)
    }

    private fun setFilter(filter: EventType?) {
        currentFilter = filter
        updateFilterTabColors()
        refreshLocksAndEvents()
    }

    private fun updateFilterTabColors() {
        val ctx = requireContext()
        val active = ContextCompat.getColor(ctx, R.color.accent_emerald)
        val muted = ContextCompat.getColor(ctx, R.color.text_muted)
        binding.btnFilterAll.setTextColor(if (currentFilter == null) active else muted)
        binding.btnFilterAds.setTextColor(if (currentFilter == EventType.AD) active else muted)
        binding.btnFilterAdult.setTextColor(if (currentFilter == EventType.ADULT) active else muted)
        binding.btnFilterLocks.setTextColor(if (currentFilter == EventType.LOCK) active else muted)
    }

    private fun refreshLocksAndEvents() {
        val app = requireActivity().application as FocusGuardApp
        val locks = app.appLockManager.getActiveLocks()
        if (locks.isNotEmpty() || lastLocksWereEmpty != true) {
            lockAdapter.submit(locks)
        }
        if (lastLocksWereEmpty != locks.isEmpty()) {
            lastLocksWereEmpty = locks.isEmpty()
            binding.tvNoLocks.visibility = if (locks.isEmpty()) View.VISIBLE else View.GONE
            binding.rvLockedApps.visibility = if (locks.isEmpty()) View.GONE else View.VISIBLE
        }

        val events = app.eventLogs.list(currentFilter)
        val sig = "${currentFilter?.name ?: "ALL"}:${events.size}:${events.firstOrNull()?.timestampMs ?: 0L}"
        if (sig != lastEventSignature) {
            lastEventSignature = sig
            eventAdapter.submit(events)
            binding.tvNoEvents.visibility = if (events.isEmpty()) View.VISIBLE else View.GONE
            binding.rvEvents.visibility = if (events.isEmpty()) View.GONE else View.VISIBLE
        }
    }

    private fun showManualLockDialog() {
        val ctx = requireContext()
        val app = requireActivity().application as FocusGuardApp
        val pm = ctx.packageManager
        val launcherIntent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val apps = pm.queryIntentActivities(launcherIntent, 0)
            .map { it.activityInfo.packageName }
            .distinct()
            .filter { pkg ->
                !SystemSafety.isCriticalSystemOrSelf(ctx, pkg) &&
                    !SystemSafety.isPaymentOrMessagingApp(pkg)
            }
            .map { pkg -> pkg to SystemSafety.getAppLabel(ctx, pkg) }
            .sortedBy { it.second.lowercase() }

        if (apps.isEmpty()) {
            Toast.makeText(ctx, "No lockable apps found", Toast.LENGTH_SHORT).show()
            return
        }

        val labels = apps.map { it.second }.toTypedArray()
        MaterialAlertDialogBuilder(ctx)
            .setTitle("Lock an App")
            .setItems(labels) { _, which ->
                val (pkg, label) = apps[which]
                val durations = arrayOf("1 minute (Test)", "24 hours")
                MaterialAlertDialogBuilder(ctx)
                    .setTitle("Lock $label for:")
                    .setItems(durations) { _, dIdx ->
                        val ms = if (dIdx == 0) 60_000L else com.focusguard.app.guard.AppLockManager.LOCK_DURATION_MS
                        val reason = if (dIdx == 0) "Test lock (1 min)" else "Manual 24h lock"
                        val entry = app.appLockManager.lockForDuration(pkg, ms, reason)
                        if (entry != null) {
                            app.eventLogs.record(EventType.LOCK, "$label locked", reason)
                            Toast.makeText(ctx, "$label locked", Toast.LENGTH_SHORT).show()
                            refreshLocksAndEvents()
                        }
                    }
                    .setNegativeButton("Cancel", null)
                    .show()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun showDomainsDialog() {
        val app = requireActivity().application as FocusGuardApp
        val dialogBinding = DialogDomainsBinding.inflate(layoutInflater)
        dialogBinding.etCustomBlock.setText(app.prefs.customBlockedDomains.sorted().joinToString("\n"))
        dialogBinding.etCustomAllow.setText(app.prefs.customAllowedDomains.sorted().joinToString("\n"))

        MaterialAlertDialogBuilder(requireContext())
            .setTitle("Custom Domains")
            .setView(dialogBinding.root)
            .setPositiveButton("Save") { _, _ ->
                val blockSet = dialogBinding.etCustomBlock.text.toString()
                    .lines()
                    .mapNotNull { BlocklistStore.normalizeDomain(it) }
                    .toSet()
                val allowSet = dialogBinding.etCustomAllow.text.toString()
                    .lines()
                    .mapNotNull { BlocklistStore.normalizeDomain(it) }
                    .toSet()
                app.prefs.customBlockedDomains = blockSet
                app.prefs.customAllowedDomains = allowSet
                app.blocklist.refreshCustomLists(app.prefs)
                (requireActivity() as MainActivity).notifyVpnRefresh()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    override fun onDestroyView() {
        super.onDestroyView()
        _binding = null
    }
}
