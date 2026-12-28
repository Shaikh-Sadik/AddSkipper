package com.focusguard.app.ui

import android.app.AlarmManager
import android.content.Context
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Toast
import androidx.core.content.ContextCompat
import androidx.fragment.app.Fragment
import androidx.recyclerview.widget.LinearLayoutManager
import com.focusguard.app.FocusGuardApp
import com.focusguard.app.R
import com.focusguard.app.alarm.AlarmItem
import com.focusguard.app.alarm.AlarmScheduler
import com.focusguard.app.alarm.AlarmStore
import com.focusguard.app.alarm.ParagraphDifficulty
import com.focusguard.app.core.SystemSafety
import com.focusguard.app.databinding.DialogAlarmEditBinding
import com.focusguard.app.databinding.FragmentAlarmsBinding
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

class AlarmsFragment : Fragment(), RefreshableFragment {

    private var _binding: FragmentAlarmsBinding? = null
    private val binding get() = _binding!!
    private lateinit var store: AlarmStore
    private lateinit var adapter: AlarmAdapter
    private var detectedClockAlarmMs: Long? = null
    private var detectedClockLabel: String = "Clock Alarm"

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        _binding = FragmentAlarmsBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        store = AlarmStore(requireContext())
        adapter = AlarmAdapter(
            onToggle = { alarm, enabled ->
                val updated = store.save(alarm.copy(enabled = enabled))
                val trigger = AlarmScheduler.schedule(requireContext(), updated)
                if (enabled && trigger != null) {
                    val mins = ((trigger - System.currentTimeMillis()) / 60_000L).coerceAtLeast(1L)
                    val h = mins / 60
                    val m = mins % 60
                    val msg = if (h > 0) "Alarm set for ${h}h ${m}m from now" else "Alarm set for ${m}m from now"
                    Toast.makeText(requireContext(), msg, Toast.LENGTH_SHORT).show()
                }
                refreshList()
            },
            onEdit = { alarm -> showAlarmDialog(alarm) },
            onDelete = { alarm ->
                AlarmScheduler.cancel(requireContext(), alarm.id)
                store.delete(alarm.id)
                refreshList()
            }
        )

        binding.rvAlarms.layoutManager = LinearLayoutManager(requireContext())
        binding.rvAlarms.adapter = adapter

        binding.fabAddAlarm.setOnClickListener { showAlarmDialog(null) }

        binding.btnTestAlarm.setOnClickListener {
            AlarmScheduler.scheduleTestInSeconds(requireContext(), 5)
            Toast.makeText(requireContext(), "Test alarm will ring in 5 seconds", Toast.LENGTH_SHORT).show()
        }

        binding.btnGrantMic.setOnClickListener {
            (requireActivity() as MainActivity).requestMicPermission()
        }

        val app = requireActivity().application as FocusGuardApp
        binding.swInterceptClock.isChecked = app.prefs.interceptClockAlarms
        binding.swInterceptClock.setOnCheckedChangeListener { _, checked ->
            app.prefs.interceptClockAlarms = checked
            refreshClockSyncCard()
        }

        binding.btnClockAccess.setOnClickListener {
            SystemSafety.openNotificationListenerSettings(requireContext())
        }

        binding.btnImportClockAlarm.setOnClickListener {
            val triggerMs = detectedClockAlarmMs ?: return@setOnClickListener
            val cal = Calendar.getInstance().apply { timeInMillis = triggerMs }
            val h = cal.get(Calendar.HOUR_OF_DAY)
            val m = cal.get(Calendar.MINUTE)
            val duplicate = store.list().any { it.hour == h && it.minute == m }
            if (duplicate) {
                Toast.makeText(
                    requireContext(),
                    "That alarm time is already in FocusGuard. Android only shares the soonest Clock alarm — every Clock alarm is auto-caught when it rings.",
                    Toast.LENGTH_LONG
                ).show()
                refreshClockSyncCard()
                return@setOnClickListener
            }
            val imported = store.save(
                AlarmItem(
                    id = 0,
                    hour = h,
                    minute = m,
                    label = detectedClockLabel,
                    enabled = true,
                    repeatDaysMask = 0,
                    difficulty = ParagraphDifficulty.MEDIUM,
                    requiredAccuracyPct = 85
                )
            )
            AlarmScheduler.schedule(requireContext(), imported)
            Toast.makeText(
                requireContext(),
                "Imported ${imported.formattedTime12().first} ${imported.formattedTime12().second} alarm",
                Toast.LENGTH_SHORT
            ).show()
            refreshClockSyncCard()
            refreshList()
        }
    }

    override fun onResume() {
        super.onResume()
        refreshUiState()
    }

    override fun refreshUiState() {
        if (_binding == null || !isAdded) return
        val hasMic = SystemSafety.isMicGranted(requireContext())
        binding.bannerAlarmWarning.visibility = if (hasMic) View.GONE else View.VISIBLE
        refreshClockSyncCard()
        refreshList()
    }

    private fun refreshClockSyncCard() {
        val ctx = requireContext()
        val app = requireActivity().application as FocusGuardApp
        binding.swInterceptClock.setOnCheckedChangeListener(null)
        binding.swInterceptClock.isChecked = app.prefs.interceptClockAlarms
        binding.swInterceptClock.setOnCheckedChangeListener { _, checked ->
            app.prefs.interceptClockAlarms = checked
            refreshClockSyncCard()
        }

        val listenerReady = SystemSafety.isNotificationListenerEnabled(ctx)
        if (listenerReady) {
            binding.btnClockAccess.text = if (app.prefs.interceptClockAlarms) {
                "Auto-intercept active"
            } else {
                "Auto-intercept paused"
            }
            binding.btnClockAccess.setTextColor(
                ContextCompat.getColor(
                    ctx,
                    if (app.prefs.interceptClockAlarms) R.color.accent_emerald else R.color.text_muted
                )
            )
        } else {
            binding.btnClockAccess.text = "Enable Notification Access"
            binding.btnClockAccess.setTextColor(ContextCompat.getColor(ctx, R.color.accent_amber))
        }

        val am = ctx.getSystemService(Context.ALARM_SERVICE) as? AlarmManager
        val next = am?.nextAlarmClock
        val creatorPkg = next?.showIntent?.creatorPackage
        if (next != null && creatorPkg != ctx.packageName) {
            detectedClockAlarmMs = next.triggerTime
            val cal = Calendar.getInstance().apply { timeInMillis = next.triggerTime }
            val alreadyAdded = store.list().any {
                it.hour == cal.get(Calendar.HOUR_OF_DAY) && it.minute == cal.get(Calendar.MINUTE)
            }
            val appName = if (!creatorPkg.isNullOrBlank()) SystemSafety.getAppLabel(ctx, creatorPkg) else "Clock"
            detectedClockLabel = "$appName Alarm"
            val fmt = SimpleDateFormat("EEE, h:mm a", Locale.getDefault())
            binding.tvNextClockAlarm.text = if (alreadyAdded) {
                "Next: ${fmt.format(Date(next.triggerTime))} • $appName (already added; Android shares only the soonest)"
            } else {
                "Next: ${fmt.format(Date(next.triggerTime))} • $appName"
            }
            binding.btnImportClockAlarm.visibility = View.VISIBLE
            binding.btnImportClockAlarm.isEnabled = !alreadyAdded
            binding.btnImportClockAlarm.text = if (alreadyAdded) "Imported" else "Import"
        } else {
            detectedClockAlarmMs = null
            binding.tvNextClockAlarm.text = if (listenerReady) {
                "All ringing Clock alarms are auto-caught"
            } else {
                "Allow Notification Access to catch alarms from Clock apps"
            }
            binding.btnImportClockAlarm.visibility = View.GONE
        }
    }

    private fun refreshList() {
        val list = store.list()
        adapter.submit(list)
        binding.emptyAlarms.visibility = if (list.isEmpty()) View.VISIBLE else View.GONE
        binding.rvAlarms.visibility = if (list.isEmpty()) View.GONE else View.VISIBLE
    }

    private fun showAlarmDialog(existing: AlarmItem?) {
        val dialogBinding = DialogAlarmEditBinding.inflate(layoutInflater)
        val cal = Calendar.getInstance().apply {
            if (existing == null) add(Calendar.MINUTE, 5)
        }

        dialogBinding.timePicker.setIs24HourView(false)
        dialogBinding.timePicker.hour = existing?.hour ?: cal.get(Calendar.HOUR_OF_DAY)
        dialogBinding.timePicker.minute = existing?.minute ?: cal.get(Calendar.MINUTE)
        dialogBinding.etAlarmLabel.setText(existing?.label ?: "Morning Wake-Up")

        val dayChecks = listOf(
            dialogBinding.cbSun,
            dialogBinding.cbMon,
            dialogBinding.cbTue,
            dialogBinding.cbWed,
            dialogBinding.cbThu,
            dialogBinding.cbFri,
            dialogBinding.cbSat
        )
        val mask = existing?.repeatDaysMask ?: 0
        for (i in 0..6) {
            dayChecks[i].isChecked = (mask and (1 shl i)) != 0
        }

        when (existing?.difficulty ?: ParagraphDifficulty.MEDIUM) {
            ParagraphDifficulty.SHORT -> dialogBinding.rbShort.isChecked = true
            ParagraphDifficulty.MEDIUM -> dialogBinding.rbMedium.isChecked = true
            ParagraphDifficulty.LONG -> dialogBinding.rbLong.isChecked = true
        }

        when (existing?.requiredAccuracyPct ?: 85) {
            75 -> dialogBinding.rbAcc75.isChecked = true
            92 -> dialogBinding.rbAcc92.isChecked = true
            else -> dialogBinding.rbAcc85.isChecked = true
        }

        MaterialAlertDialogBuilder(requireContext())
            .setTitle(if (existing == null) "New Voice Alarm" else "Edit Voice Alarm")
            .setView(dialogBinding.root)
            .setPositiveButton("Save") { _, _ ->
                var newMask = 0
                for (i in 0..6) {
                    if (dayChecks[i].isChecked) newMask = newMask or (1 shl i)
                }
                val diff = when (dialogBinding.rgDifficulty.checkedRadioButtonId) {
                    R.id.rbShort -> ParagraphDifficulty.SHORT
                    R.id.rbLong -> ParagraphDifficulty.LONG
                    else -> ParagraphDifficulty.MEDIUM
                }
                val acc = when (dialogBinding.rgAccuracy.checkedRadioButtonId) {
                    R.id.rbAcc75 -> 75
                    R.id.rbAcc92 -> 92
                    else -> 85
                }
                val label = dialogBinding.etAlarmLabel.text?.toString()?.trim().orEmpty()
                    .ifEmpty { "Wake up" }

                val saved = store.save(
                    AlarmItem(
                        id = existing?.id ?: 0,
                        hour = dialogBinding.timePicker.hour,
                        minute = dialogBinding.timePicker.minute,
                        label = label,
                        enabled = true,
                        repeatDaysMask = newMask,
                        difficulty = diff,
                        requiredAccuracyPct = acc
                    )
                )
                AlarmScheduler.schedule(requireContext(), saved)
                if (!SystemSafety.isMicGranted(requireContext())) {
                    (requireActivity() as MainActivity).requestMicPermission()
                }
                refreshList()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    override fun onDestroyView() {
        super.onDestroyView()
        _binding = null
    }
}
