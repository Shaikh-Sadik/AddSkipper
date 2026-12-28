package com.focusguard.app.guard

import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AppCompatActivity
import com.focusguard.app.FocusGuardApp
import com.focusguard.app.databinding.ActivityLockOverlayBinding
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class LockOverlayActivity : AppCompatActivity() {

    private lateinit var binding: ActivityLockOverlayBinding
    private lateinit var lockManager: AppLockManager
    private val handler = Handler(Looper.getMainLooper())
    private var targetPkg: String = ""
    private val timeFmt = SimpleDateFormat("MMM d, hh:mm a", Locale.getDefault())

    private val ticker = object : Runnable {
        override fun run() {
            val active = lockManager.getActiveLock(targetPkg)
            if (active == null) {
                finish()
                return
            }
            val rem = lockManager.remainingMs(active)
            binding.tvCountdown.text = AppLockManager.formatCountdown(rem)
            val unlockAt = System.currentTimeMillis() + rem
            binding.tvUnlockAt.text = "Unlocks ${timeFmt.format(Date(unlockAt))}"
            handler.postDelayed(this, 1000L)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityLockOverlayBinding.inflate(layoutInflater)
        setContentView(binding.root)

        lockManager = (application as FocusGuardApp).appLockManager
        targetPkg = intent.getStringExtra(EXTRA_PKG).orEmpty()
        val label = intent.getStringExtra(EXTRA_LABEL) ?: "App"
        val reason = intent.getStringExtra(EXTRA_REASON) ?: "Adult content detected"

        binding.tvLockedApp.text = "$label is locked"
        binding.tvLockReason.text = "$reason • 24-hour cooldown active"

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                goHome()
            }
        })

        binding.btnGoHome.setOnClickListener { goHome() }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        targetPkg = intent.getStringExtra(EXTRA_PKG) ?: targetPkg
        intent.getStringExtra(EXTRA_LABEL)?.let { binding.tvLockedApp.text = "$it is locked" }
        intent.getStringExtra(EXTRA_REASON)?.let { binding.tvLockReason.text = "$it • 24-hour cooldown active" }
    }

    override fun onResume() {
        super.onResume()
        handler.removeCallbacks(ticker)
        handler.post(ticker)
    }

    override fun onPause() {
        handler.removeCallbacks(ticker)
        super.onPause()
    }

    private fun goHome() {
        val home = Intent(Intent.ACTION_MAIN).apply {
            addCategory(Intent.CATEGORY_HOME)
            flags = Intent.FLAG_ACTIVITY_NEW_TASK
        }
        startActivity(home)
        finish()
    }

    companion object {
        const val EXTRA_PKG = "extra_pkg"
        const val EXTRA_LABEL = "extra_label"
        const val EXTRA_REASON = "extra_reason"
    }
}
