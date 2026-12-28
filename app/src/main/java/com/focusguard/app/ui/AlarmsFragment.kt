package com.focusguard.app.ui

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Toast
import androidx.fragment.app.Fragment
import androidx.recyclerview.widget.LinearLayoutManager
import com.focusguard.app.R
import com.focusguard.app.alarm.AlarmItem
import com.focusguard.app.alarm.AlarmScheduler
import com.focusguard.app.alarm.AlarmStore
import com.focusguard.app.alarm.ParagraphDifficulty
import com.focusguard.app.core.SystemSafety
import com.focusguard.app.databinding.DialogAlarmEditBinding
import com.focusguard.app.databinding.FragmentAlarmsBinding
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import java.util.Calendar

class AlarmsFragment : Fragment(), RefreshableFragment {

    private var _binding: FragmentAlarmsBinding? = null
    private val binding get() = _binding!!
    private lateinit var store: AlarmStore
    private lateinit var adapter: AlarmAdapter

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
    }

    override fun onResume() {
        super.onResume()
        refreshUiState()
    }

    override fun refreshUiState() {
        if (_binding == null || !isAdded) return
        val hasMic = SystemSafety.isMicGranted(requireContext())
        binding.bannerAlarmWarning.visibility = if (hasMic) View.GONE else View.VISIBLE
        refreshList()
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
