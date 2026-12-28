package com.focusguard.app.ui

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.res.ColorStateList
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.core.content.ContextCompat
import androidx.fragment.app.Fragment
import com.focusguard.app.FocusGuardApp
import com.focusguard.app.R
import com.focusguard.app.core.SystemSafety
import com.focusguard.app.databinding.FragmentShieldBinding
import com.focusguard.app.databinding.ItemHealthRowBinding
import com.focusguard.app.dns.AdBlockVpnService

class ShieldFragment : Fragment(), RefreshableFragment {

    private var _binding: FragmentShieldBinding? = null
    private val binding get() = _binding!!
    private val handler = Handler(Looper.getMainLooper())
    private var receiverRegistered = false

    private val statusReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (_binding != null) refreshUi()
        }
    }

    private val ticker = object : Runnable {
        override fun run() {
            if (_binding != null) {
                refreshCounters()
                handler.postDelayed(this, 2000L)
            }
        }
    }

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        _binding = FragmentShieldBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        val app = requireActivity().application as FocusGuardApp
        val prefs = app.prefs
        val act = requireActivity() as MainActivity

        binding.swAdBlock.isChecked = prefs.adBlockEnabled
        binding.swAdultBlock.isChecked = prefs.adultBlockEnabled

        binding.swAdBlock.setOnCheckedChangeListener { _, checked ->
            prefs.adBlockEnabled = checked
            act.notifyVpnRefresh()
            refreshUi()
        }

        binding.swAdultBlock.setOnCheckedChangeListener { _, checked ->
            prefs.adultBlockEnabled = checked
            act.notifyVpnRefresh()
            refreshUi()
        }

        val toggleVpn = View.OnClickListener {
            if (AdBlockVpnService.isRunning) {
                act.stopVpnService()
            } else {
                act.requestStartVpn()
            }
        }
        binding.btnToggleVpn.setOnClickListener(toggleVpn)
        binding.shieldRing.setOnClickListener(toggleVpn)

        binding.btnFixPrivateDns.setOnClickListener {
            SystemSafety.openPrivateDnsSettings(requireContext())
        }
    }

    override fun onResume() {
        super.onResume()
        if (!receiverRegistered) {
            ContextCompat.registerReceiver(
                requireContext(),
                statusReceiver,
                IntentFilter(AdBlockVpnService.ACTION_STATUS_CHANGED),
                ContextCompat.RECEIVER_NOT_EXPORTED
            )
            receiverRegistered = true
        }
        refreshUi()
        handler.removeCallbacks(ticker)
        handler.postDelayed(ticker, 2000L)
    }

    override fun onPause() {
        super.onPause()
        handler.removeCallbacks(ticker)
        if (receiverRegistered) {
            runCatching { requireContext().unregisterReceiver(statusReceiver) }
            receiverRegistered = false
        }
    }

    override fun refreshUiState() {
        if (_binding != null && isAdded) refreshUi()
    }

    private fun refreshUi() {
        val ctx = requireContext()
        val app = requireActivity().application as FocusGuardApp
        val running = AdBlockVpnService.isRunning

        binding.swAdBlock.setOnCheckedChangeListener(null)
        binding.swAdultBlock.setOnCheckedChangeListener(null)
        binding.swAdBlock.isChecked = app.prefs.adBlockEnabled
        binding.swAdultBlock.isChecked = app.prefs.adultBlockEnabled
        val act = requireActivity() as MainActivity
        binding.swAdBlock.setOnCheckedChangeListener { _, checked ->
            app.prefs.adBlockEnabled = checked
            act.notifyVpnRefresh()
            refreshUi()
        }
        binding.swAdultBlock.setOnCheckedChangeListener { _, checked ->
            val locked = app.prefs.antiUninstallAlways ||
                (app.prefs.antiUninstallDuringLock && app.appLockManager.getActiveLocks().isNotEmpty())
            if (!checked && locked) {
                binding.swAdultBlock.isChecked = true
                android.widget.Toast.makeText(
                    ctx,
                    "Locked by Anti-Uninstall protection",
                    android.widget.Toast.LENGTH_SHORT
                ).show()
                return@setOnCheckedChangeListener
            }
            app.prefs.adultBlockEnabled = checked
            act.notifyVpnRefresh()
            refreshUi()
        }

        if (running) {
            binding.shieldRing.setBackgroundResource(R.drawable.bg_ring_on)
            binding.ivShieldIcon.setColorFilter(ContextCompat.getColor(ctx, R.color.accent_emerald))
            binding.tvStatusPill.text = "ACTIVE"
            binding.tvStatusPill.setBackgroundResource(R.drawable.bg_pill_emerald)
            binding.tvStatusPill.setTextColor(ContextCompat.getColor(ctx, R.color.accent_emerald))
            binding.tvHeroState.text = "DNS Shield is active"
            binding.tvHeroDetail.text = "Filtering DNS locally via ${app.prefs.effectiveDnsPreset().label}"
            binding.btnToggleVpn.text = "Pause DNS Shield"
            binding.btnToggleVpn.backgroundTintList = ColorStateList.valueOf(ContextCompat.getColor(ctx, R.color.bg_elevated))
            binding.btnToggleVpn.setTextColor(ContextCompat.getColor(ctx, R.color.text_primary))
        } else {
            binding.shieldRing.setBackgroundResource(R.drawable.bg_ring_off)
            binding.ivShieldIcon.setColorFilter(ContextCompat.getColor(ctx, R.color.text_muted))
            binding.tvStatusPill.text = "OFF"
            binding.tvStatusPill.setBackgroundResource(R.drawable.bg_pill_amber)
            binding.tvStatusPill.setTextColor(ContextCompat.getColor(ctx, R.color.accent_amber))
            binding.tvHeroState.text = "Protection paused"
            binding.tvHeroDetail.text = "Start DNS Shield to block ads and adult sites across apps"
            binding.btnToggleVpn.text = "Start DNS Shield"
            binding.btnToggleVpn.backgroundTintList = ColorStateList.valueOf(ContextCompat.getColor(ctx, R.color.accent_emerald))
            binding.btnToggleVpn.setTextColor(ContextCompat.getColor(ctx, R.color.bg_canvas))
        }

        binding.tvAdListMeta.text = "${app.blocklist.adDomainCount} ad & tracker domains loaded"
        val socialLabel = if (app.prefs.socialGuardEnabled) " + Reddit/X guard" else ""
        binding.tvAdultListMeta.text = "${app.blocklist.adultDomainCount} adult domains + SafeSearch$socialLabel + 24h lock"

        val privateDnsOn = SystemSafety.isPrivateDnsActive(ctx)
        binding.bannerPrivateDns.visibility = if (privateDnsOn) View.VISIBLE else View.GONE
        if (privateDnsOn) {
            val host = SystemSafety.privateDnsServerName(ctx)
            val detail = if (!host.isNullOrBlank()) {
                "Android Private DNS ($host) bypasses local VPN DNS. Set it to Off in Network Settings."
            } else {
                "Android Private DNS is active and can bypass local VPN DNS. Set it to Off in Network Settings."
            }
            binding.tvPrivateDnsDetail.text = detail
        }

        refreshCounters()
        buildHealthRows()
    }

    private fun refreshCounters() {
        val app = requireActivity().application as FocusGuardApp
        binding.tvAdsCount.text = app.prefs.adsBlockedCount.toString()
        binding.tvAdultCount.text = app.prefs.adultBlockedCount.toString()
        binding.tvLocksCount.text = app.appLockManager.getActiveLocks().size.toString()
    }

    private fun buildHealthRows() {
        val ctx = requireContext()
        val act = requireActivity() as MainActivity
        val container = binding.containerHealth
        container.removeAllViews()

        addHealthRow(
            title = "Accessibility Guard",
            desc = "Detects adult searches/URLs & enforces 24h locks",
            ok = SystemSafety.isAccessibilityEnabled(ctx),
            onClick = { SystemSafety.openAccessibilitySettings(ctx) }
        )

        addHealthRow(
            title = "Microphone (Voice Alarm)",
            desc = "Lets you read paragraphs aloud to dismiss alarms",
            ok = SystemSafety.isMicGranted(ctx),
            onClick = { act.requestMicPermission() }
        )

        addHealthRow(
            title = "Exact Alarms",
            desc = "Ensures wake-up alarms fire reliably in Doze mode",
            ok = SystemSafety.canScheduleExactAlarms(ctx),
            onClick = { SystemSafety.openExactAlarmSettings(ctx) }
        )

        addHealthRow(
            title = "Clock Alarm Detection",
            desc = "Catches ringing alarms from Google/Samsung/system Clock",
            ok = SystemSafety.isNotificationListenerEnabled(ctx),
            onClick = { SystemSafety.openNotificationListenerSettings(ctx) }
        )

        addHealthRow(
            title = "Uninstall Protection (Device Admin)",
            desc = "Stops Android from uninstalling FocusGuard directly",
            ok = SystemSafety.isDeviceAdminActive(ctx),
            onClick = {
                val comp = android.content.ComponentName(ctx, com.focusguard.app.guard.GuardDeviceAdminReceiver::class.java)
                val intent = Intent(android.app.admin.DevicePolicyManager.ACTION_ADD_DEVICE_ADMIN).apply {
                    putExtra(android.app.admin.DevicePolicyManager.EXTRA_DEVICE_ADMIN, comp)
                    putExtra(
                        android.app.admin.DevicePolicyManager.EXTRA_ADD_EXPLANATION,
                        "Prevents uninstalling FocusGuard directly from your home screen or Settings."
                    )
                }
                startActivity(intent)
            }
        )

        addHealthRow(
            title = "Notifications",
            desc = "Shows VPN shield status and ringing alarm screen",
            ok = SystemSafety.isNotificationsGranted(ctx),
            onClick = { act.requestNotificationPermission() }
        )
    }

    private fun addHealthRow(title: String, desc: String, ok: Boolean, onClick: () -> Unit) {
        val ctx = requireContext()
        val row = ItemHealthRowBinding.inflate(layoutInflater, binding.containerHealth, false)
        row.tvHealthTitle.text = title
        row.tvHealthDesc.text = desc
        if (ok) {
            row.tvHealthStatus.text = "Ready"
            row.tvHealthStatus.setBackgroundResource(R.drawable.bg_pill_emerald)
            row.tvHealthStatus.setTextColor(ContextCompat.getColor(ctx, R.color.accent_emerald))
            row.root.setOnClickListener(null)
        } else {
            row.tvHealthStatus.text = "Enable"
            row.tvHealthStatus.setBackgroundResource(R.drawable.bg_pill_amber)
            row.tvHealthStatus.setTextColor(ContextCompat.getColor(ctx, R.color.accent_amber))
            row.root.setOnClickListener { onClick() }
        }
        binding.containerHealth.addView(row.root)
    }

    override fun onDestroyView() {
        super.onDestroyView()
        _binding = null
    }
}
