package com.focusguard.app.ui

import android.app.admin.DevicePolicyManager
import android.content.ComponentName
import android.content.Intent
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Toast
import androidx.core.content.ContextCompat
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import com.focusguard.app.FocusGuardApp
import com.focusguard.app.R
import com.focusguard.app.core.DnsPreset
import com.focusguard.app.core.SystemSafety
import com.focusguard.app.databinding.FragmentSettingsBinding
import com.focusguard.app.dns.BlocklistUpdater
import com.focusguard.app.guard.GuardDeviceAdminReceiver
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class SettingsFragment : Fragment() {

    private var _binding: FragmentSettingsBinding? = null
    private val binding get() = _binding!!

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        _binding = FragmentSettingsBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        val app = requireActivity().application as FocusGuardApp
        val prefs = app.prefs
        val act = requireActivity() as MainActivity

        binding.swSafeSearch.isChecked = prefs.safeSearchEnabled
        binding.swAutoLock.isChecked = prefs.lockBrowsersOnAdultSearch
        binding.swSocialGuard.isChecked = prefs.socialGuardEnabled
        binding.swAntiUninstall.isChecked = prefs.antiUninstallDuringLock

        binding.swSafeSearch.setOnCheckedChangeListener { _, checked ->
            prefs.safeSearchEnabled = checked
            act.notifyVpnRefresh()
        }

        binding.swAutoLock.setOnCheckedChangeListener { _, checked ->
            if (!checked && isLockedByAntiTamper(app)) {
                binding.swAutoLock.isChecked = true
                showAntiTamperBlockedToast()
                return@setOnCheckedChangeListener
            }
            prefs.lockBrowsersOnAdultSearch = checked
        }

        binding.swSocialGuard.setOnCheckedChangeListener { _, checked ->
            if (!checked && isLockedByAntiTamper(app)) {
                binding.swSocialGuard.isChecked = true
                showAntiTamperBlockedToast()
                return@setOnCheckedChangeListener
            }
            prefs.socialGuardEnabled = checked
        }

        binding.swAntiUninstall.setOnCheckedChangeListener { _, checked ->
            if (!checked && isLockedByAntiTamper(app)) {
                binding.swAntiUninstall.isChecked = true
                showAntiTamperBlockedToast()
                return@setOnCheckedChangeListener
            }
            prefs.antiUninstallDuringLock = checked
        }

        binding.rowDnsPreset.setOnClickListener {
            val presets = DnsPreset.values()
            val labels = presets.map { it.label }.toTypedArray()
            val currentIdx = presets.indexOf(prefs.dnsPreset).coerceAtLeast(0)
            MaterialAlertDialogBuilder(requireContext())
                .setTitle("Upstream DNS Resolver")
                .setSingleChoiceItems(labels, currentIdx) { dialog, which ->
                    prefs.dnsPreset = presets[which]
                    binding.tvDnsPresetValue.text = presets[which].label
                    act.notifyVpnRefresh()
                    dialog.dismiss()
                }
                .setNegativeButton("Cancel", null)
                .show()
        }

        binding.btnUpdateLists.setOnClickListener {
            binding.btnUpdateLists.isEnabled = false
            binding.btnUpdateLists.text = "Updating..."
            binding.tvBlocklistStatus.text = "Downloading AdAway & StevenBlack hosts lists over HTTPS..."

            viewLifecycleOwner.lifecycleScope.launch {
                val res = BlocklistUpdater.updateLists(app.blocklist, prefs)
                if (_binding == null) return@launch
                binding.btnUpdateLists.isEnabled = true
                binding.btnUpdateLists.text = "Update lists"
                if (res.error == null) {
                    binding.tvBlocklistStatus.text =
                        "Updated: +${res.adsAdded} ad hosts and +${res.adultAdded} adult hosts merged."
                    act.notifyVpnRefresh()
                } else {
                    binding.tvBlocklistStatus.text = res.error
                }
                refreshMeta()
            }
        }

        binding.btnResetLists.setOnClickListener {
            BlocklistUpdater.clearDownloadedLists(app.blocklist, prefs)
            binding.tvBlocklistStatus.text = "Cleared downloaded lists. Using built-in defaults."
            act.notifyVpnRefresh()
            refreshMeta()
        }

        binding.rowDeviceAdmin.setOnClickListener {
            toggleDeviceAdmin()
        }

        binding.rowClearLogs.setOnClickListener {
            MaterialAlertDialogBuilder(requireContext())
                .setTitle("Clear activity log?")
                .setMessage("Resets blocked counters and removes log entries. Active 24-hour app locks are NOT affected.")
                .setPositiveButton("Clear") { _, _ ->
                    app.eventLogs.clear()
                    app.prefs.resetCounters()
                    Toast.makeText(requireContext(), "Logs and counters cleared", Toast.LENGTH_SHORT).show()
                }
                .setNegativeButton("Cancel", null)
                .show()
        }
    }

    override fun onResume() {
        super.onResume()
        refreshMeta()
    }

    private fun refreshMeta() {
        val ctx = requireContext()
        val app = requireActivity().application as FocusGuardApp
        binding.swSafeSearch.setOnCheckedChangeListener(null)
        binding.swAutoLock.setOnCheckedChangeListener(null)
        binding.swSocialGuard.setOnCheckedChangeListener(null)
        binding.swAntiUninstall.setOnCheckedChangeListener(null)
        binding.swSafeSearch.isChecked = app.prefs.safeSearchEnabled
        binding.swAutoLock.isChecked = app.prefs.lockBrowsersOnAdultSearch
        binding.swSocialGuard.isChecked = app.prefs.socialGuardEnabled
        binding.swAntiUninstall.isChecked = app.prefs.antiUninstallDuringLock
        val act = requireActivity() as MainActivity
        binding.swSafeSearch.setOnCheckedChangeListener { _, checked ->
            app.prefs.safeSearchEnabled = checked
            act.notifyVpnRefresh()
        }
        binding.swAutoLock.setOnCheckedChangeListener { _, checked ->
            if (!checked && isLockedByAntiTamper(app)) {
                binding.swAutoLock.isChecked = true
                showAntiTamperBlockedToast()
                return@setOnCheckedChangeListener
            }
            app.prefs.lockBrowsersOnAdultSearch = checked
        }
        binding.swSocialGuard.setOnCheckedChangeListener { _, checked ->
            if (!checked && isLockedByAntiTamper(app)) {
                binding.swSocialGuard.isChecked = true
                showAntiTamperBlockedToast()
                return@setOnCheckedChangeListener
            }
            app.prefs.socialGuardEnabled = checked
        }
        binding.swAntiUninstall.setOnCheckedChangeListener { _, checked ->
            if (!checked && isLockedByAntiTamper(app)) {
                binding.swAntiUninstall.isChecked = true
                showAntiTamperBlockedToast()
                return@setOnCheckedChangeListener
            }
            app.prefs.antiUninstallDuringLock = checked
        }
        binding.tvDnsPresetValue.text = app.prefs.dnsPreset.label
        binding.tvBlocklistCounts.text =
            "Loaded: ${app.blocklist.adDomainCount} ad domains • ${app.blocklist.adultDomainCount} adult domains"

        val updatedMs = app.prefs.lastListUpdateMs
        if (updatedMs > 0L) {
            val fmt = SimpleDateFormat("MMM d, hh:mm a", Locale.getDefault())
            binding.tvBlocklistStatus.text = "Last external list update: ${fmt.format(Date(updatedMs))}"
        }

        val isAdmin = SystemSafety.isDeviceAdminActive(ctx)
        if (isAdmin) {
            binding.tvDeviceAdminState.text = "Active — extra uninstall friction enabled"
            binding.tvDeviceAdminAction.text = "Disable"
            binding.tvDeviceAdminAction.setTextColor(ContextCompat.getColor(ctx, R.color.accent_amber))
        } else {
            binding.tvDeviceAdminState.text = "Inactive — tap to enable Device Admin"
            binding.tvDeviceAdminAction.text = "Enable"
            binding.tvDeviceAdminAction.setTextColor(ContextCompat.getColor(ctx, R.color.accent_emerald))
        }
    }

    private fun isLockedByAntiTamper(app: FocusGuardApp): Boolean =
        app.prefs.antiUninstallDuringLock && app.appLockManager.getActiveLocks().isNotEmpty()

    private fun showAntiTamperBlockedToast() {
        Toast.makeText(
            requireContext(),
            "Locked until your active 24-hour cooldown expires",
            Toast.LENGTH_SHORT
        ).show()
    }

    private fun toggleDeviceAdmin() {
        val ctx = requireContext()
        val app = requireActivity().application as FocusGuardApp
        val comp = ComponentName(ctx, GuardDeviceAdminReceiver::class.java)
        val dpm = ctx.getSystemService(DevicePolicyManager::class.java) ?: return
        if (dpm.isAdminActive(comp)) {
            if (isLockedByAntiTamper(app)) {
                showAntiTamperBlockedToast()
                return
            }
            dpm.removeActiveAdmin(comp)
            Toast.makeText(ctx, "Uninstall protection disabled", Toast.LENGTH_SHORT).show()
            refreshMeta()
        } else {
            val intent = Intent(DevicePolicyManager.ACTION_ADD_DEVICE_ADMIN).apply {
                putExtra(DevicePolicyManager.EXTRA_DEVICE_ADMIN, comp)
                putExtra(
                    DevicePolicyManager.EXTRA_ADD_EXPLANATION,
                    "Helps prevent uninstalling FocusGuard impulsively while staying protected."
                )
            }
            startActivity(intent)
        }
    }

    override fun onDestroyView() {
        super.onDestroyView()
        _binding = null
    }
}
