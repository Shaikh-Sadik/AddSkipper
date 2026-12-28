package com.focusguard.app.guard

import android.accessibilityservice.AccessibilityService
import android.content.Intent
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.Toast
import com.focusguard.app.FocusGuardApp
import com.focusguard.app.core.AppPrefs
import com.focusguard.app.core.EventLogStore
import com.focusguard.app.core.EventType
import com.focusguard.app.core.SystemSafety
import com.focusguard.app.dns.BlocklistStore

/**
 * Local on-device AccessibilityService:
 * 1. Immediately enforces 24-hour locks when a locked app opens.
 * 2. Scans browser address bars & search fields locally for adult URLs/search queries.
 *    Nothing ever leaves the device.
 */
class GuardAccessibilityService : AccessibilityService() {

    private lateinit var prefs: AppPrefs
    private lateinit var blocklist: BlocklistStore
    private lateinit var lockManager: AppLockManager
    private lateinit var eventLogs: EventLogStore
    private var powerManager: PowerManager? = null

    private val strikeTracker = SocialStrikeTracker()
    private val mainHandler = Handler(Looper.getMainLooper())
    private val recentBounceLogTimes = HashMap<String, Long>()

    private var lastScanTimeMs = 0L
    private var lastMultiWindowScanMs = 0L
    private var lastTamperScanMs = 0L
    private var lastLockOverlayMs = 0L
    private var lastLockedPkg = ""
    private var lastSocialBounceMs = 0L
    private var lastSocialBouncePkg = ""
    private var lastTamperBounceMs = 0L

    override fun onServiceConnected() {
        super.onServiceConnected()
        val app = application as FocusGuardApp
        prefs = app.prefs
        blocklist = app.blocklist
        lockManager = app.appLockManager
        eventLogs = app.eventLogs
        powerManager = getSystemService(PowerManager::class.java)
        isConnected = true
    }

    override fun onUnbind(intent: Intent?): Boolean {
        isConnected = false
        mainHandler.removeCallbacksAndMessages(null)
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        isConnected = false
        mainHandler.removeCallbacksAndMessages(null)
        super.onDestroy()
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event == null) return
        if (powerManager?.isInteractive == false) return
        eventsSeen++
        val pkg = event.packageName?.toString() ?: return
        val eventType = event.eventType

        // 0. Pre-launch block: tapping a locked app's icon on the Home screen / app drawer
        //    opens LockOverlayActivity immediately before the locked app can start.
        if (eventType == AccessibilityEvent.TYPE_VIEW_CLICKED &&
            lockManager.hasActiveLocks() &&
            SystemSafety.isHomeLauncher(this, pkg)
        ) {
            val activeLocks = lockManager.getActiveLocks()
            if (activeLocks.isNotEmpty()) {
                val clicked = ArrayList<String>(4)
                event.text.forEach { clicked.add(it.toString()) }
                event.contentDescription?.toString()?.let { clicked.add(it) }
                val src = event.source
                try {
                    src?.text?.toString()?.let { clicked.add(it) }
                    src?.contentDescription?.toString()?.let { clicked.add(it) }
                } finally {
                    recycleCompat(src)
                }
                TamperGuardDetector.findMatchingLockedApp(clicked, activeLocks)?.let { locked ->
                    showLockOverlay(locked)
                    return
                }
            }
        }

        // 0b. Anti-uninstall guard: blocks FocusGuard's own Uninstall / Force Stop / Clear Data /
        //     Deactivate Admin / Disable Accessibility screens when Always-On OR during a 24h lock.
        val tamperGuardActive = prefs.antiUninstallAlways ||
            (prefs.antiUninstallDuringLock && lockManager.hasActiveLocks())
        if (tamperGuardActive && TamperGuardDetector.isSettingsOrInstallerPackage(pkg)) {
            val nowTamper = System.currentTimeMillis()
            val immediateTamper = eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED ||
                eventType == AccessibilityEvent.TYPE_VIEW_CLICKED
            if (immediateTamper || nowTamper - lastTamperScanMs >= TAMPER_SCAN_INTERVAL_MS) {
                lastTamperScanMs = nowTamper
                if (detectAndBlockSelfTamper(pkg)) return
            }
        }

        if (SystemSafety.isCriticalSystemOrSelf(this, pkg)) return

        // 1. Always enforce active 24h locks right away
        val activeLock = lockManager.getActiveLock(pkg)
        if (activeLock != null) {
            showLockOverlay(activeLock)
            return
        }

        // 2. Skip scanning if adult shield is off or app is payment/messaging
        if (!prefs.adultBlockEnabled) return
        if (SystemSafety.isPaymentOrMessagingApp(pkg)) return

        val isBrowser = SystemSafety.isBrowser(pkg)
        val isSocial = prefs.socialGuardEnabled && SystemSafety.isSocialApp(pkg)
        if (!isBrowser && !isSocial && !prefs.lockBrowsersOnAdultSearch) return

        // Direct text-change events catch typed search queries immediately.
        // In non-browser apps, restrict to search-bar view IDs (or search-hinted fields on social apps)
        // so Notes/Docs/comments aren't locked.
        if (eventType == AccessibilityEvent.TYPE_VIEW_TEXT_CHANGED && !event.isPassword && prefs.lockBrowsersOnAdultSearch) {
            val shouldInspectText = if (isBrowser) {
                true
            } else {
                val src = event.source
                try {
                    isSearchNode(src, allowHintFallback = isSocial)
                } finally {
                    recycleCompat(src)
                }
            }
            if (shouldInspectText) {
                val joined = event.text.joinToString(" ")
                if (joined.length >= 3) {
                    val result = when {
                        isSocial -> ContentDetector.inspectSocialSearch(joined) { blocklist.isAdultDomain(it) }
                        isBrowser -> ContentDetector.inspectAddressOrQuery(joined) { blocklist.isAdultDomain(it) }
                        else -> ContentDetector.inspectSearchText(joined)
                    }
                    if (result != null) {
                        triggerLock(pkg, result)
                        return
                    }
                }
            }
        }

        // Only traverse full window trees on browsers & social apps — keeps games, YouTube,
        // Photos, Maps, and everyday apps at zero window-scan CPU/IPC overhead.
        if (!isBrowser && !isSocial) return

        // Immediately inspect window-state event text/description on social apps (dialogs, popups, headers)
        val isWindowChange = eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED
        if (isSocial && isWindowChange) {
            val eventText = (event.text.joinToString(" ") + " " + (event.contentDescription ?: "")).trim()
            if (eventText.length >= 3) {
                ContentDetector.inspectSocialContent(eventText) { blocklist.isAdultDomain(it) }?.let { hit ->
                    handleSocialBounce(pkg, hit)
                    return
                }
            }
        }

        // Throttled visible-window inspection for URL bars, search queries, and Reddit/X NSFW gates.
        // Always scan immediately on window-state changes so dialogs aren't skipped by a spinner event.
        val now = System.currentTimeMillis()
        if (!isWindowChange && now - lastScanTimeMs < SCAN_INTERVAL_MS) return
        lastScanTimeMs = now

        // Multi-window IPC (catching separate modal sheets/popups) runs immediately on window
        // changes / clicks, or periodically on social apps — never on every scroll tick.
        val includeOtherWindows = isWindowChange ||
            eventType == AccessibilityEvent.TYPE_VIEW_CLICKED ||
            (isSocial && now - lastMultiWindowScanMs >= MULTI_WINDOW_INTERVAL_MS)
        if (includeOtherWindows) {
            lastMultiWindowScanMs = now
        }

        val rootsToScan = collectCandidateRoots(pkg, includeOtherWindows)
        if (rootsToScan.isEmpty()) return
        try {
            for (root in rootsToScan) {
                val rootPkg = root.packageName?.toString() ?: pkg
                if (rootPkg != pkg) {
                    if (SystemSafety.isCriticalSystemOrSelf(this, rootPkg)) continue
                    if (SystemSafety.isPaymentOrMessagingApp(rootPkg)) continue
                }

                val rootIsBrowser = if (rootPkg == pkg) isBrowser else SystemSafety.isBrowser(rootPkg)
                val rootIsSocial = if (rootPkg == pkg) isSocial else (prefs.socialGuardEnabled && SystemSafety.isSocialApp(rootPkg))
                val detection = scanWindow(root, rootIsBrowser, rootIsSocial) ?: continue
                if (detection.reason.isSoftSocialBounce) {
                    handleSocialBounce(rootPkg, detection)
                    return
                } else if (prefs.lockBrowsersOnAdultSearch) {
                    triggerLock(rootPkg, detection)
                    return
                }
            }
        } finally {
            for (r in rootsToScan) recycleCompat(r)
        }
    }

    /**
     * Collects interactive application windows (catches modal bottom sheets / 18+ popup dialogs
     * on Reddit & X that live in a separate window from rootInActiveWindow).
     */
    private fun collectCandidateRoots(
        fallbackPkg: String,
        includeOtherWindows: Boolean = true
    ): List<AccessibilityNodeInfo> {
        val out = ArrayList<AccessibilityNodeInfo>(3)
        val active = rootInActiveWindow
        if (active != null) out.add(active)
        if (!includeOtherWindows) return out

        runCatching {
            val winList = windows ?: return@runCatching
            for (w in winList) {
                val root = w.root ?: continue
                val rPkg = root.packageName?.toString()
                if (rPkg == null || SystemSafety.isCriticalSystemOrSelf(this, rPkg)) {
                    recycleCompat(root)
                    continue
                }
                val isDuplicate = out.any { existing -> existing == root }
                if (isDuplicate || (out.isNotEmpty() && rPkg != fallbackPkg && !SystemSafety.isSocialApp(rPkg))) {
                    recycleCompat(root)
                } else {
                    out.add(root)
                }
            }
        }
        return out
    }

    private fun scanWindow(root: AccessibilityNodeInfo, isBrowser: Boolean, isSocial: Boolean): DetectionResult? {
        val queue = ArrayDeque<Pair<AccessibilityNodeInfo, Int>>()
        queue.add(root to 0)
        var visited = 0
        var softBounceHit: DetectionResult? = null
        val maxNodes = when {
            isSocial -> MAX_SOCIAL_NODES
            isBrowser -> MAX_BROWSER_NODES
            else -> MAX_NODES
        }
        val maxDepth = when {
            isSocial -> MAX_SOCIAL_DEPTH
            isBrowser -> MAX_BROWSER_DEPTH
            else -> MAX_DEPTH
        }

        try {
            while (queue.isNotEmpty() && visited < maxNodes) {
                val (node, depth) = queue.removeFirst()
                val isRoot = node === root
                try {
                    visited++
                    if (depth > maxDepth || node.isPassword) continue
                    // Skip invisible recycled/off-screen nodes on browsers & social apps so we don't waste budget
                    if ((isSocial || isBrowser) && !isRoot && !node.isVisibleToUser) continue

                    val viewId = node.viewIdResourceName?.lowercase().orEmpty()
                    val text = node.text?.toString().orEmpty()
                    val contentDesc = if (isSocial) node.contentDescription?.toString().orEmpty() else ""

                    if (text.length in 3..600) {
                        val isUrlBar = URL_BAR_HINTS.any { viewId.contains(it) }
                        val isSearchField = isSearchNode(node, allowHintFallback = isSocial, isBrowser = isBrowser)

                        val searchHit = when {
                            isBrowser && (isUrlBar || isSearchField) ->
                                ContentDetector.inspectAddressOrQuery(text) { blocklist.isAdultDomain(it) }
                            isSocial && isSearchField ->
                                ContentDetector.inspectSocialSearch(text) { blocklist.isAdultDomain(it) }
                            !isBrowser && !isSocial && isSearchField ->
                                ContentDetector.inspectSearchText(text)
                            else -> null
                        }
                        if (searchHit != null) return searchHit

                        if (isSocial && softBounceHit == null) {
                            softBounceHit = ContentDetector.inspectSocialContent(text) { blocklist.isAdultDomain(it) }
                        }
                    }

                    if (isSocial && softBounceHit == null && contentDesc.length in 3..600) {
                        softBounceHit = ContentDetector.inspectSocialContent(contentDesc) { blocklist.isAdultDomain(it) }
                    }

                    val childCount = node.childCount
                    for (i in 0 until childCount) {
                        val child = node.getChild(i) ?: continue
                        queue.add(child to (depth + 1))
                    }
                } finally {
                    if (!isRoot) recycleCompat(node)
                }
            }
        } finally {
            // Recycle any child nodes still queued when returning early on a match or cap
            while (queue.isNotEmpty()) {
                val (remaining, _) = queue.removeFirst()
                if (remaining !== root) recycleCompat(remaining)
            }
        }
        return softBounceHit
    }

    private fun isSearchNode(
        node: AccessibilityNodeInfo?,
        allowHintFallback: Boolean,
        isBrowser: Boolean = false
    ): Boolean {
        if (node == null) return false
        val viewId = node.viewIdResourceName?.lowercase().orEmpty()
        if (SEARCH_BAR_HINTS.any { viewId.contains(it) }) return true
        if (isBrowser && node.isEditable) return true
        if (allowHintFallback && node.isEditable) {
            val hint = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                node.hintText?.toString()?.lowercase().orEmpty()
            } else {
                ""
            }
            val desc = node.contentDescription?.toString()?.lowercase().orEmpty()
            if (hint.contains("search") || desc.contains("search") ||
                hint.contains("find anything") || hint.contains("ask anything")
            ) {
                return true
            }
        }
        return false
    }

    private fun detectAndBlockSelfTamper(pkg: String): Boolean {
        val roots = collectCandidateRoots(pkg)
        if (roots.isEmpty()) return false
        val texts = ArrayList<String>(80)

        try {
            for (root in roots) {
                val queue = ArrayDeque<Pair<AccessibilityNodeInfo, Int>>()
                queue.add(root to 0)
                var visited = 0
                try {
                    while (queue.isNotEmpty() && visited < 140) {
                        val (node, depth) = queue.removeFirst()
                        val isRoot = node === root
                        try {
                            visited++
                            if (depth > 18 || !node.isVisibleToUser) continue
                            node.text?.toString()?.let { if (it.isNotBlank()) texts.add(it) }
                            node.contentDescription?.toString()?.let { if (it.isNotBlank()) texts.add(it) }
                            for (i in 0 until node.childCount) {
                                val child = node.getChild(i) ?: continue
                                queue.add(child to (depth + 1))
                            }
                        } finally {
                            if (!isRoot) recycleCompat(node)
                        }
                    }
                } finally {
                    while (queue.isNotEmpty()) {
                        val (remaining, _) = queue.removeFirst()
                        if (remaining !== root) recycleCompat(remaining)
                    }
                }
            }
        } finally {
            for (r in roots) recycleCompat(r)
        }

        val appName = getString(com.focusguard.app.R.string.app_name)
        val isInstaller = pkg.lowercase().contains("packageinstaller")
        if (TamperGuardDetector.isTamperingWithSelf(pkg, packageName, appName, texts, isInstaller)) {
            // Always bounce Home immediately; only throttle log & toast spam
            performGlobalAction(GLOBAL_ACTION_HOME)
            val now = System.currentTimeMillis()
            if (now - lastTamperBounceMs > 1200L) {
                lastTamperBounceMs = now
                val why = if (prefs.antiUninstallAlways) {
                    "Protect FocusGuard Always is ON"
                } else {
                    "Active 24h lock protects FocusGuard"
                }
                eventLogs.record(EventType.LOCK, "Uninstall/stop blocked", why)
                mainHandler.post {
                    Toast.makeText(
                        applicationContext,
                        "FocusGuard cannot be stopped or uninstalled ($why)",
                        Toast.LENGTH_SHORT
                    ).show()
                }
            }
            return true
        }
        return false
    }

    private fun handleSocialBounce(pkg: String, result: DetectionResult) {
        val now = System.currentTimeMillis()
        if (pkg == lastSocialBouncePkg && now - lastSocialBounceMs < SOCIAL_BOUNCE_COOLDOWN_MS) return
        lastSocialBouncePkg = pkg
        lastSocialBounceMs = now

        val (strikes, shouldLock) = strikeTracker.recordAndShouldLock(pkg, now)
        val appLabel = SystemSafety.getAppLabel(this, pkg)

        if (shouldLock && prefs.lockBrowsersOnAdultSearch) {
            strikeTracker.reset(pkg)
            triggerLock(pkg, DetectionResult(MatchReason.ADULT_DOMAIN, "$appLabel repeated NSFW ($strikes hits)"))
            return
        }

        // Push back out of the NSFW post / profile / warning gate immediately
        performGlobalAction(GLOBAL_ACTION_BACK)

        val logKey = "$pkg:${result.reason.name}"
        val lastLog = recentBounceLogTimes[logKey] ?: 0L
        if (now - lastLog > 10_000L) {
            if (recentBounceLogTimes.size > 100) {
                recentBounceLogTimes.entries.removeIf { now - it.value > 60_000L }
            }
            recentBounceLogTimes[logKey] = now
            eventLogs.record(
                EventType.ADULT,
                "Blocked on $appLabel ($strikes/${SocialStrikeTracker.DEFAULT_LOCK_THRESHOLD})",
                "${result.reason.label} (${result.label})"
            )
        }

        val toastMsg = if (prefs.lockBrowsersOnAdultSearch) {
            "Adult content blocked on $appLabel ($strikes/${SocialStrikeTracker.DEFAULT_LOCK_THRESHOLD} before 24h lock)"
        } else {
            "Adult content blocked on $appLabel"
        }
        mainHandler.post {
            Toast.makeText(applicationContext, toastMsg, Toast.LENGTH_SHORT).show()
        }
    }

    private fun recycleCompat(node: AccessibilityNodeInfo?) {
        if (node != null && Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
            @Suppress("DEPRECATION")
            node.recycle()
        }
    }

    private fun triggerLock(pkg: String, result: DetectionResult) {
        val entry = lockManager.lockFor24Hours(pkg, result.reason.label) ?: return
        eventLogs.record(
            EventType.LOCK,
            "${entry.appLabel} locked for 24h",
            "${result.reason.label} (${result.label})"
        )
        showLockOverlay(entry)
    }

    private fun showLockOverlay(entry: AppLockEntry) {
        // Always push the locked app out of view right away, even during overlay launch debounce
        performGlobalAction(GLOBAL_ACTION_HOME)

        val now = System.currentTimeMillis()
        if (entry.packageName == lastLockedPkg && now - lastLockOverlayMs < 600L) return
        lastLockedPkg = entry.packageName
        lastLockOverlayMs = now

        val intent = Intent(this, LockOverlayActivity::class.java).apply {
            addFlags(
                Intent.FLAG_ACTIVITY_NEW_TASK or
                    Intent.FLAG_ACTIVITY_CLEAR_TOP or
                    Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS
            )
            putExtra(LockOverlayActivity.EXTRA_PKG, entry.packageName)
            putExtra(LockOverlayActivity.EXTRA_LABEL, entry.appLabel)
            putExtra(LockOverlayActivity.EXTRA_REASON, entry.reason)
        }
        // Short delay lets Home transition finish so OEM launchers don't swallow LockOverlayActivity
        mainHandler.postDelayed({
            runCatching { startActivity(intent) }
        }, 120L)
    }

    override fun onInterrupt() {
        isConnected = false
    }

    companion object {
        private const val SCAN_INTERVAL_MS = 450L
        private const val MULTI_WINDOW_INTERVAL_MS = 1200L
        private const val TAMPER_SCAN_INTERVAL_MS = 200L
        private const val SOCIAL_BOUNCE_COOLDOWN_MS = 1200L
        private const val MAX_NODES = 80
        private const val MAX_BROWSER_NODES = 220
        private const val MAX_SOCIAL_NODES = 320
        private const val MAX_DEPTH = 12
        private const val MAX_BROWSER_DEPTH = 22
        private const val MAX_SOCIAL_DEPTH = 26

        @Volatile
        var isConnected: Boolean = false
            private set

        @Volatile
        var eventsSeen: Long = 0L
            private set

        private val URL_BAR_HINTS = listOf(
            "url_bar", "location_bar", "omnibox", "address_bar",
            "toolbar_url", "mozac_browser_toolbar_url_view",
            "search_box_text", "url_field", "website_address"
        )

        private val SEARCH_BAR_HINTS = listOf(
            "search_src_text", "search_edit", "search_input",
            "search_bar", "query", "omnibox", "url_bar"
        )
    }
}
