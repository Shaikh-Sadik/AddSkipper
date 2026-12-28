package com.focusguard.app.ui

import android.app.Activity
import android.app.admin.DevicePolicyManager
import android.content.ClipData
import android.content.ClipboardManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import com.focusguard.app.FocusGuardApp
import com.focusguard.app.R
import com.focusguard.app.alarm.AlarmDismissActivity
import com.focusguard.app.alarm.AlarmScheduler
import com.focusguard.app.alarm.ParagraphDifficulty
import com.focusguard.app.core.DnsPreset
import com.focusguard.app.core.SystemSafety
import com.focusguard.app.databinding.FragmentSettingsBinding
import com.focusguard.app.dns.BlocklistUpdater
import com.focusguard.app.guard.DeviceOwnerHelper
import com.focusguard.app.guard.GuardDeviceAdminReceiver
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class SettingsFragment : Fragment() {

    private var _binding: FragmentSettingsBinding? = null
    private val binding get() = _binding!!
    private var pendingUnlockAction: String = ACTION_UNLOCK_ALWAYS

    private val unlockAlwaysGuardLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { res ->
        if (res.resultCode == Activity.RESULT_OK && _binding != null) {
            val ctx = requireContext()
            val app = requireActivity().application as FocusGuardApp
            when (pendingUnlockAction) {
                ACTION_UNLOCK_OS_UNINSTALL -> {
                    DeviceOwnerHelper.setUninstallBlocked(ctx, false)
                    Toast.makeText(ctx, "OS-level uninstall lock turned OFF", Toast.LENGTH_SHORT).show()
                }
                ACTION_RELEASE_DO -> {
                    val released = DeviceOwnerHelper.clearDeviceOwnerSafely(ctx, app.appLockManager.getActiveLocks())
                    Toast.makeText(
                        ctx,
                        if (released) "All apps unhidden and Device Owner removed" else "Could not remove Device Owner",
                        Toast.LENGTH_LONG
                    ).show()
                }
                else -> {
                    app.prefs.antiUninstallAlways = false
                    Toast.makeText(ctx, "Protect FocusGuard Always turned OFF", Toast.LENGTH_SHORT).show()
                }
            }
            refreshMeta()
        }
    }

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
        binding.swAntiUninstallAlways.isChecked = prefs.antiUninstallAlways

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

        binding.swAntiUninstallAlways.setOnCheckedChangeListener { _, checked ->
            if (!checked) {
                binding.swAntiUninstallAlways.isChecked = true
                requestUnlockAlwaysGuard(app)
                return@setOnCheckedChangeListener
            }
            prefs.antiUninstallAlways = true
            Toast.makeText(
                requireContext(),
                "FocusGuard protected always. Enable Device Admin above too for best protection.",
                Toast.LENGTH_LONG
            ).show()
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

        binding.btnCopyAdb.setOnClickListener {
            val cm = requireContext().getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
            cm?.setPrimaryClip(ClipData.newPlainText("FocusGuard ADB", DeviceOwnerHelper.ADB_COMMAND))
            Toast.makeText(requireContext(), "ADB command copied", Toast.LENGTH_SHORT).show()
        }

        binding.btnReleaseDeviceOwner.setOnClickListener {
            if (app.appLockManager.getActiveLocks().isNotEmpty()) {
                Toast.makeText(
                    requireContext(),
                    "Wait until active 24-hour locks expire before removing Device Owner",
                    Toast.LENGTH_LONG
                ).show()
                return@setOnClickListener
            }
            MaterialAlertDialogBuilder(requireContext())
                .setTitle("Remove Device Owner?")
                .setMessage("Unhides every app FocusGuard hid, turns off OS-level uninstall lock, and restores your phone to normal. Requires reading a long English paragraph aloud.")
                .setPositiveButton("Continue") { _, _ ->
                    launchParagraphUnlock(ACTION_RELEASE_DO, "Remove Device Owner")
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
        binding.swAntiUninstallAlways.setOnCheckedChangeListener(null)
        binding.swSafeSearch.isChecked = app.prefs.safeSearchEnabled
        binding.swAutoLock.isChecked = app.prefs.lockBrowsersOnAdultSearch
        binding.swSocialGuard.isChecked = app.prefs.socialGuardEnabled
        binding.swAntiUninstall.isChecked = app.prefs.antiUninstallDuringLock
        binding.swAntiUninstallAlways.isChecked = app.prefs.antiUninstallAlways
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
        binding.swAntiUninstallAlways.setOnCheckedChangeListener { _, checked ->
            if (!checked) {
                binding.swAntiUninstallAlways.isChecked = true
                requestUnlockAlwaysGuard(app)
                return@setOnCheckedChangeListener
            }
            app.prefs.antiUninstallAlways = true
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
        val isDo = DeviceOwnerHelper.isDeviceOwner(ctx)
        if (isDo) {
            binding.tvDeviceAdminState.text = "Device Owner active — managed protection enabled"
            binding.tvDeviceAdminAction.text = "MDM"
            binding.tvDeviceAdminAction.setTextColor(ContextCompat.getColor(ctx, R.color.accent_emerald))
        } else if (isAdmin) {
            binding.tvDeviceAdminState.text = "Active — extra uninstall friction enabled"
            binding.tvDeviceAdminAction.text = "Disable"
            binding.tvDeviceAdminAction.setTextColor(ContextCompat.getColor(ctx, R.color.accent_amber))
        } else {
            binding.tvDeviceAdminState.text = "Inactive — tap to enable Device Admin"
            binding.tvDeviceAdminAction.text = "Enable"
            binding.tvDeviceAdminAction.setTextColor(ContextCompat.getColor(ctx, R.color.accent_emerald))
        }

        if (isDo) {
            binding.tvDeviceOwnerBadge.text = "ACTIVE"
            binding.tvDeviceOwnerBadge.setBackgroundResource(R.drawable.bg_pill_emerald)
            binding.tvDeviceOwnerBadge.setTextColor(ContextCompat.getColor(ctx, R.color.accent_emerald))
            val hiddenCount = DeviceOwnerHelper.hiddenAppsCount(ctx)
            binding.tvDeviceOwnerDesc.text =
                "Locked apps are literally hidden by Android OS ($hiddenCount hidden right now) and auto-restore when their 24h lock expires."
            binding.tvAdbCommand.visibility = View.GONE
            binding.btnCopyAdb.visibility = View.GONE
            binding.panelDeviceOwnerActive.visibility = View.VISIBLE

            binding.swOsUninstallBlock.setOnCheckedChangeListener(null)
            binding.swOsUninstallBlock.isChecked = DeviceOwnerHelper.isUninstallBlocked(ctx)
            binding.swOsUninstallBlock.setOnCheckedChangeListener { _, checked ->
                if (!checked) {
                    binding.swOsUninstallBlock.isChecked = true
                    if (app.appLockManager.getActiveLocks().isNotEmpty()) {
                        showAntiTamperBlockedToast()
                    } else {
                        launchParagraphUnlock(ACTION_UNLOCK_OS_UNINSTALL, "Unlock OS Uninstall")
                    }
                    return@setOnCheckedChangeListener
                }
                val ok = DeviceOwnerHelper.setUninstallBlocked(ctx, true)
                Toast.makeText(
                    ctx,
                    if (ok) "OS-level uninstall lock enabled" else "Failed to enable uninstall lock",
                    Toast.LENGTH_SHORT
                ).show()
            }
        } else {
            binding.tvDeviceOwnerBadge.text = "OFF"
            binding.tvDeviceOwnerBadge.setBackgroundResource(R.drawable.bg_pill_amber)
            binding.tvDeviceOwnerBadge.setTextColor(ContextCompat.getColor(ctx, R.color.accent_amber))
            binding.tvAdbCommand.visibility = View.VISIBLE
            binding.btnCopyAdb.visibility = View.VISIBLE
            binding.panelDeviceOwnerActive.visibility = View.GONE
        }
    }

    private fun isLockedByAntiTamper(app: FocusGuardApp): Boolean =
        app.prefs.antiUninstallAlways ||
            (app.prefs.antiUninstallDuringLock && app.appLockManager.getActiveLocks().isNotEmpty())

    private fun requestUnlockAlwaysGuard(app: FocusGuardApp) {
        if (app.appLockManager.getActiveLocks().isNotEmpty()) {
            showAntiTamperBlockedToast()
            return
        }
        launchParagraphUnlock(ACTION_UNLOCK_ALWAYS, "Unlock Anti-Uninstall")
    }

    private fun launchParagraphUnlock(action: String, title: String) {
        pendingUnlockAction = action
        val intent = Intent(requireContext(), AlarmDismissActivity::class.java).apply {
            putExtra(AlarmDismissActivity.EXTRA_UNLOCK_SETTINGS_MODE, true)
            putExtra(AlarmScheduler.EXTRA_LABEL, title)
            putExtra(AlarmScheduler.EXTRA_DIFFICULTY, ParagraphDifficulty.LONG.id)
            putExtra(AlarmScheduler.EXTRA_ACCURACY, 85)
        }
        unlockAlwaysGuardLauncher.launch(intent)
    }

    private fun showAntiTamperBlockedToast() {
        Toast.makeText(
            requireContext(),
            "Protected — turn off Always-On (read paragraph) or wait for 24h lock to expire",
            Toast.LENGTH_SHORT
        ).show()
    }

    private fun toggleDeviceAdmin() {
        val ctx = requireContext()
        if (DeviceOwnerHelper.isDeviceOwner(ctx)) {
            Toast.makeText(
                ctx,
                "Device Owner is active — use 'Remove Device Owner' below to disable it",
                Toast.LENGTH_LONG
            ).show()
            return
        }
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

    companion object {
        private const val ACTION_UNLOCK_ALWAYS = "unlock_always"
        private const val ACTION_UNLOCK_OS_UNINSTALL = "unlock_os_uninstall"
        private const val ACTION_RELEASE_DO = "release_do"
    }
}
