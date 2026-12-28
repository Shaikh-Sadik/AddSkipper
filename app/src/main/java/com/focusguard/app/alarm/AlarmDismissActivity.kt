package com.focusguard.app.alarm

import android.Manifest
import android.app.KeyguardManager
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.text.InputFilter
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.view.ActionMode
import android.view.Menu
import android.view.MenuItem
import android.view.View
import android.view.WindowManager
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import com.focusguard.app.FocusGuardApp
import com.focusguard.app.core.EventType
import com.focusguard.app.databinding.ActivityAlarmDismissBinding
import java.util.Locale

/**
 * Full-screen wake-up alarm screen.
 * The alarm stays active until the user reads the random English paragraph aloud past
 * the required accuracy threshold (with an exact-type no-paste fallback if no mic/STT exists).
 */
class AlarmDismissActivity : AppCompatActivity() {

    private lateinit var binding: ActivityAlarmDismissBinding
    private val handler = Handler(Looper.getMainLooper())

    private var speechRecognizer: SpeechRecognizer? = null
    private var listening = false
    private var dismissed = false
    private var preferOffline = true
    private var typingFallbackVisible = false
    private var consecutiveHardErrors = 0

    private lateinit var paragraph: String
    private lateinit var targetTokens: List<String>
    private lateinit var wordRanges: List<IntRange>
    private var matchedIndices: Set<Int> = emptySet()
    private var requiredAccuracyPct = 85
    private var alarmLabel = "Wake up"
    private var unlockSettingsMode = false

    private val restartListenerTask = Runnable {
        if (!dismissed && !typingFallbackVisible) {
            startListening()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        configureLockScreenWake()
        super.onCreate(savedInstanceState)
        isShowing = true
        binding = ActivityAlarmDismissBinding.inflate(layoutInflater)
        setContentView(binding.root)

        alarmLabel = intent.getStringExtra(AlarmScheduler.EXTRA_LABEL) ?: "Wake up"
        unlockSettingsMode = intent.getBooleanExtra(EXTRA_UNLOCK_SETTINGS_MODE, false)
        val diff = ParagraphDifficulty.fromId(intent.getStringExtra(AlarmScheduler.EXTRA_DIFFICULTY))
        requiredAccuracyPct = intent.getIntExtra(AlarmScheduler.EXTRA_ACCURACY, 85).coerceIn(60, 100)

        paragraph = ParagraphBank.pickRandom(diff)
        targetTokens = SpeechMatcher.tokenize(paragraph)
        wordRanges = computeWordRanges(paragraph)

        binding.tvAlarmLabel.text = alarmLabel
        binding.tvTargetBadge.text = if (unlockSettingsMode) {
            "Read aloud to unlock • Goal $requiredAccuracyPct%"
        } else {
            "Read aloud • Goal $requiredAccuracyPct%"
        }
        renderParagraphProgress()
        updateProgressUi(0)

        // Prevent swiping back to silence the alarm (allow back when merely unlocking settings)
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (dismissed || unlockSettingsMode) finish()
            }
        })

        // Disable copy/paste menus AND keyboard-clipboard bulk paste on typing fallback
        val blockSelectionCallback = object : ActionMode.Callback {
            override fun onCreateActionMode(mode: ActionMode?, menu: Menu?) = false
            override fun onPrepareActionMode(mode: ActionMode?, menu: Menu?) = false
            override fun onActionItemClicked(mode: ActionMode?, item: MenuItem?) = false
            override fun onDestroyActionMode(mode: ActionMode?) {}
        }
        binding.etFallbackType.customSelectionActionModeCallback = blockSelectionCallback
        binding.etFallbackType.customInsertionActionModeCallback = blockSelectionCallback
        binding.etFallbackType.filters = arrayOf(
            InputFilter { _, start, end, _, dstart, dend ->
                val added = end - start
                val replaced = dend - dstart
                if (added > 3 && (added - replaced > 3 || added > 12)) {
                    binding.tvFallbackError.visibility = View.VISIBLE
                    binding.tvFallbackError.text = "Paste is disabled — type the paragraph yourself."
                    ""
                } else {
                    null
                }
            }
        )

        binding.btnMicToggle.setOnClickListener {
            if (listening) {
                stopListening(restoreVolume = true)
            } else {
                consecutiveHardErrors = 0
                typingFallbackVisible = false
                binding.layoutFallback.visibility = View.GONE
                binding.btnToggleFallback.text = "No mic? Type instead"
                startListening()
            }
        }

        binding.btnNewParagraph.setOnClickListener {
            if (matchedIndices.isEmpty()) {
                paragraph = ParagraphBank.pickRandom(diff)
                targetTokens = SpeechMatcher.tokenize(paragraph)
                wordRanges = computeWordRanges(paragraph)
                matchedIndices = emptySet()
                binding.etFallbackType.setText("")
                binding.tvFallbackError.visibility = View.GONE
                renderParagraphProgress()
                updateProgressUi(0)
            } else {
                binding.tvStatusHint.text = "Keep reading the current paragraph to finish"
            }
        }

        binding.btnToggleFallback.setOnClickListener {
            typingFallbackVisible = !typingFallbackVisible
            binding.layoutFallback.visibility = if (typingFallbackVisible) View.VISIBLE else View.GONE
            if (typingFallbackVisible) {
                stopListening(restoreVolume = true)
                binding.btnToggleFallback.text = "Use voice instead"
            } else {
                consecutiveHardErrors = 0
                binding.btnToggleFallback.text = "No mic? Type instead"
                startListening()
            }
        }

        binding.btnVerifyTyped.setOnClickListener {
            val typed = binding.etFallbackType.text?.toString().orEmpty()
            if (SpeechMatcher.matchesTypedFallback(paragraph, typed)) {
                completeDismiss("Alarm dismissed (typed)")
            } else {
                binding.tvFallbackError.visibility = View.VISIBLE
                binding.tvFallbackError.text = "Text does not match yet. Check every word carefully."
            }
        }

        // Auto-start listening if microphone & speech engine are available
        val hasMic = ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED
        if (hasMic && SpeechRecognizer.isRecognitionAvailable(this)) {
            handler.postDelayed({ startListening() }, 400L)
        } else {
            typingFallbackVisible = true
            binding.layoutFallback.visibility = View.VISIBLE
            binding.btnMicToggle.isEnabled = false
            binding.btnToggleFallback.isEnabled = false
            binding.btnToggleFallback.text = "Voice unavailable"
            binding.tvStatusHint.text = if (!hasMic) {
                "Microphone permission not granted. Type the paragraph to dismiss."
            } else {
                "Speech recognition unavailable. Type the paragraph to dismiss."
            }
        }
    }

    private fun configureLockScreenWake() {
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
            setShowWhenLocked(true)
            setTurnScreenOn(true)
            val km = getSystemService(KeyguardManager::class.java)
            km?.requestDismissKeyguard(this, null)
        } else {
            @Suppress("DEPRECATION")
            window.addFlags(
                WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED or
                    WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON or
                    WindowManager.LayoutParams.FLAG_DISMISS_KEYGUARD
            )
        }
    }

    private fun startListening() {
        if (dismissed || typingFallbackVisible) return
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            binding.tvStatusHint.text = "Grant microphone access or use typing fallback."
            return
        }
        if (!SpeechRecognizer.isRecognitionAvailable(this)) {
            binding.tvStatusHint.text = "No speech engine found. Use typing fallback."
            return
        }

        // Duck alarm volume so mic captures speech cleanly
        sendServiceAction(AlarmRingingService.ACTION_DUCK)

        runCatching {
            if (speechRecognizer == null) {
                speechRecognizer = SpeechRecognizer.createSpeechRecognizer(this).apply {
                    setRecognitionListener(listener)
                }
            }
            val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                putExtra(RecognizerIntent.EXTRA_LANGUAGE, Locale.ENGLISH.toLanguageTag())
                putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
                putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, preferOffline)
                putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 3)
            }
            speechRecognizer?.startListening(intent)
            listening = true
            binding.btnMicToggle.text = "Listening... Tap to pause"
            binding.tvStatusHint.text = if (preferOffline) {
                "Speak clearly (alarm softened while listening)"
            } else {
                "Listening online (speak clearly)"
            }
        }.onFailure {
            listening = false
            binding.tvStatusHint.text = "Could not start mic. Tap Read Aloud to retry."
        }
    }

    private fun stopListening(restoreVolume: Boolean) {
        handler.removeCallbacks(restartListenerTask)
        listening = false
        runCatching { speechRecognizer?.stopListening() }
        binding.btnMicToggle.text = "Tap to Read Aloud"
        if (restoreVolume && !dismissed) {
            sendServiceAction(AlarmRingingService.ACTION_RESTORE_VOLUME)
        }
    }

    private val listener = object : RecognitionListener {
        override fun onReadyForSpeech(params: Bundle?) {
            consecutiveHardErrors = 0
            binding.tvStatusHint.text = "Go ahead — read the paragraph out loud"
        }

        override fun onBeginningOfSpeech() {
            consecutiveHardErrors = 0
        }
        override fun onRmsChanged(rmsdB: Float) {}
        override fun onBufferReceived(buffer: ByteArray?) {}

        override fun onEndOfSpeech() {
            listening = false
        }

        override fun onError(error: Int) {
            listening = false
            if (dismissed || typingFallbackVisible) return

            // If offline recognition isn't downloaded, automatically fall back to online STT
            if (preferOffline && (error == SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE ||
                    error == SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED ||
                    error == SpeechRecognizer.ERROR_CLIENT)
            ) {
                preferOffline = false
            }

            if (error == SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS) {
                openFallbackOnSpeechFailure(
                    "Microphone permission missing. Alarm volume restored — type the paragraph to dismiss.",
                    disableMic = true
                )
                return
            }

            val isHardError = error == SpeechRecognizer.ERROR_AUDIO ||
                error == SpeechRecognizer.ERROR_NETWORK ||
                error == SpeechRecognizer.ERROR_NETWORK_TIMEOUT ||
                error == SpeechRecognizer.ERROR_SERVER ||
                error == ERROR_TOO_MANY_REQUESTS ||
                error == ERROR_SERVER_DISCONNECTED

            if (isHardError) {
                consecutiveHardErrors++
                if (consecutiveHardErrors >= MAX_CONSECUTIVE_HARD_ERRORS) {
                    openFallbackOnSpeechFailure(
                        "Voice recognition failed repeatedly. Alarm volume restored — type the paragraph or retry voice.",
                        disableMic = false
                    )
                    return
                }
            }

            val delayMs = if (error == SpeechRecognizer.ERROR_NO_MATCH ||
                error == SpeechRecognizer.ERROR_SPEECH_TIMEOUT
            ) {
                350L
            } else {
                900L
            }
            binding.tvStatusHint.text = "Keep reading — restarting mic..."
            handler.removeCallbacks(restartListenerTask)
            handler.postDelayed(restartListenerTask, delayMs)
        }

        override fun onResults(results: Bundle?) {
            listening = false
            consecutiveHardErrors = 0
            processBundle(results)
            if (!dismissed && !typingFallbackVisible) {
                handler.removeCallbacks(restartListenerTask)
                handler.postDelayed(restartListenerTask, 280L)
            }
        }

        override fun onPartialResults(partialResults: Bundle?) {
            processBundle(partialResults)
        }

        override fun onEvent(eventType: Int, params: Bundle?) {}
    }

    private fun processBundle(bundle: Bundle?) {
        if (dismissed || bundle == null) return
        val candidates = bundle.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION) ?: return
        if (candidates.isEmpty()) return

        binding.tvTranscript.text = "Heard: ${candidates[0]}"

        var best = SpeechMatcher.updateProgress(targetTokens, matchedIndices, candidates[0], requiredAccuracyPct)
        for (i in 1 until candidates.size) {
            val alt = SpeechMatcher.updateProgress(targetTokens, matchedIndices, candidates[i], requiredAccuracyPct)
            if (alt.matchedTargetIndices.size > best.matchedTargetIndices.size) {
                best = alt
            }
        }

        if (best.matchedTargetIndices.size > matchedIndices.size) {
            matchedIndices = best.matchedTargetIndices
            renderParagraphProgress()
            updateProgressUi(best.accuracyPct)
        }

        if (best.passed) {
            completeDismiss("Alarm dismissed (${best.accuracyPct}% read)")
        }
    }

    private fun completeDismiss(summary: String) {
        if (dismissed) return
        dismissed = true
        stopListening(restoreVolume = false)
        if (unlockSettingsMode) {
            (application as FocusGuardApp).eventLogs.record(
                EventType.LOCK,
                "Anti-uninstall unlocked",
                "Verified paragraph read aloud"
            )
            setResult(RESULT_OK)
        } else {
            lastDismissedAtMs = System.currentTimeMillis()
            (application as FocusGuardApp).prefs.pendingClockTakeoverKey = null
            getSystemService(android.app.NotificationManager::class.java)
                ?.cancel(ClockAlarmListenerService.EXTERNAL_NOTIF_ID)
            sendServiceAction(AlarmRingingService.ACTION_STOP)
            (application as FocusGuardApp).eventLogs.record(
                EventType.ALARM,
                alarmLabel,
                summary
            )
        }

        binding.progressRead.progress = 100
        binding.tvAccuracy.text = "100% — Done!"
        binding.tvStatusHint.text = if (unlockSettingsMode) {
            "Unlocked. You can now change protection settings."
        } else {
            "Good morning. Alarm turned off."
        }
        binding.btnMicToggle.isEnabled = false
        binding.btnToggleFallback.isEnabled = false
        binding.btnNewParagraph.isEnabled = false

        handler.postDelayed({ finish() }, 700L)
    }

    private fun renderParagraphProgress() {
        val sb = SpannableStringBuilder(paragraph)
        val matchedColor = Color.parseColor("#16B378")
        val pendingColor = Color.parseColor("#DCE6F2")

        for ((idx, range) in wordRanges.withIndex()) {
            val color = if (idx in matchedIndices) matchedColor else pendingColor
            sb.setSpan(
                ForegroundColorSpan(color),
                range.first,
                range.last + 1,
                Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
            )
        }
        binding.tvParagraph.text = sb
    }

    private fun updateProgressUi(accuracyPct: Int) {
        binding.progressRead.progress = accuracyPct
        binding.tvAccuracy.text = "$accuracyPct% / $requiredAccuracyPct%"
    }

    private fun sendServiceAction(action: String) {
        if (unlockSettingsMode) return
        runCatching {
            startService(Intent(this, AlarmRingingService::class.java).apply { this.action = action })
        }
    }

    /**
     * Maps each SpeechMatcher token index back to its exact character span in the displayed paragraph.
     */
    private fun computeWordRanges(text: String): List<IntRange> {
        val ranges = ArrayList<IntRange>()
        var start = -1
        for (i in text.indices) {
            val c = text[i]
            val partOfWord = c.isLetterOrDigit() || c == '\'' || c == '\u2019'
            if (partOfWord) {
                if (start == -1) start = i
            } else if (start != -1) {
                ranges.add(start until i)
                start = -1
            }
        }
        if (start != -1) {
            ranges.add(start until text.length)
        }
        return ranges
    }

    private fun openFallbackOnSpeechFailure(message: String, disableMic: Boolean) {
        stopListening(restoreVolume = true)
        typingFallbackVisible = true
        binding.layoutFallback.visibility = View.VISIBLE
        if (disableMic) {
            binding.btnMicToggle.isEnabled = false
            binding.btnToggleFallback.isEnabled = false
            binding.btnToggleFallback.text = "Voice unavailable"
        } else {
            binding.btnToggleFallback.text = "Retry voice instead"
        }
        binding.tvStatusHint.text = message
    }

    override fun onDestroy() {
        isShowing = false
        handler.removeCallbacks(restartListenerTask)
        runCatching { speechRecognizer?.destroy() }
        speechRecognizer = null
        super.onDestroy()
    }

    companion object {
        const val EXTRA_UNLOCK_SETTINGS_MODE = "extra_unlock_settings_mode"
        private const val MAX_CONSECUTIVE_HARD_ERRORS = 4
        // SpeechRecognizer.ERROR_TOO_MANY_REQUESTS / ERROR_SERVER_DISCONNECTED (API 31+)
        private const val ERROR_TOO_MANY_REQUESTS = 10
        private const val ERROR_SERVER_DISCONNECTED = 11

        @Volatile
        var isShowing: Boolean = false
            private set

        @Volatile
        var lastDismissedAtMs: Long = 0L
            private set
    }
}
