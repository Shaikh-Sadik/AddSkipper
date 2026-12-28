package com.focusguard.app.guard

import android.accessibilityservice.AccessibilityService
import android.content.Intent
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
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

    private var lastScanTimeMs = 0L
    private var lastLockOverlayMs = 0L
    private var lastLockedPkg = ""

    override fun onServiceConnected() {
        super.onServiceConnected()
        val app = application as FocusGuardApp
        prefs = app.prefs
        blocklist = app.blocklist
        lockManager = app.appLockManager
        eventLogs = app.eventLogs
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event == null) return
        val pkg = event.packageName?.toString() ?: return
        if (SystemSafety.isCriticalSystemOrSelf(this, pkg)) return

        // 1. Always enforce active 24h locks right away
        val activeLock = lockManager.getActiveLock(pkg)
        if (activeLock != null) {
            showLockOverlay(activeLock)
            return
        }

        // 2. Skip scanning if adult shield / auto-lock is off or app is payment/messaging
        if (!prefs.adultBlockEnabled || !prefs.lockBrowsersOnAdultSearch) return
        if (SystemSafety.isPaymentOrMessagingApp(pkg)) return

        // Direct text-change events catch typed search queries immediately
        if (event.eventType == AccessibilityEvent.TYPE_VIEW_TEXT_CHANGED) {
            val isPassword = event.isPassword
            if (!isPassword) {
                val joined = event.text.joinToString(" ")
                if (joined.length >= 3) {
                    val result = if (SystemSafety.isBrowser(pkg)) {
                        ContentDetector.inspectAddressOrQuery(joined) { blocklist.isAdultDomain(it) }
                    } else {
                        ContentDetector.inspectSearchText(joined)
                    }
                    if (result != null) {
                        triggerLock(pkg, result)
                        return
                    }
                }
            }
        }

        // Throttled visible-window inspection for URL bars & active search queries
        val now = System.currentTimeMillis()
        if (now - lastScanTimeMs < SCAN_INTERVAL_MS) return
        lastScanTimeMs = now

        val root = rootInActiveWindow ?: return
        val rootPkg = root.packageName?.toString() ?: pkg
        if (SystemSafety.isCriticalSystemOrSelf(this, rootPkg)) return
        if (SystemSafety.isPaymentOrMessagingApp(rootPkg)) return

        val detection = scanWindow(root, SystemSafety.isBrowser(rootPkg))
        if (detection != null) {
            triggerLock(rootPkg, detection)
        }
    }

    private fun scanWindow(root: AccessibilityNodeInfo, isBrowser: Boolean): DetectionResult? {
        val queue = ArrayDeque<Pair<AccessibilityNodeInfo, Int>>()
        queue.add(root to 0)
        var visited = 0

        while (queue.isNotEmpty() && visited < MAX_NODES) {
            val (node, depth) = queue.removeFirst()
            visited++
            if (depth > MAX_DEPTH || node.isPassword) continue

            val viewId = node.viewIdResourceName?.lowercase().orEmpty()
            val text = node.text?.toString().orEmpty()

            if (text.length >= 3 && text.length <= 600) {
                val isUrlBar = URL_BAR_HINTS.any { viewId.contains(it) }
                val isSearchField = node.isEditable || SEARCH_BAR_HINTS.any { viewId.contains(it) }

                val hit = when {
                    isBrowser && isUrlBar -> ContentDetector.inspectAddressOrQuery(text) { blocklist.isAdultDomain(it) }
                    isBrowser && isSearchField -> ContentDetector.inspectAddressOrQuery(text) { blocklist.isAdultDomain(it) }
                    !isBrowser && isSearchField -> ContentDetector.inspectSearchText(text)
                    else -> null
                }
                if (hit != null) return hit
            }

            val childCount = node.childCount
            for (i in 0 until childCount) {
                val child = node.getChild(i) ?: continue
                queue.add(child to (depth + 1))
            }
        }
        return null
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
        val now = System.currentTimeMillis()
        if (entry.packageName == lastLockedPkg && now - lastLockOverlayMs < 1200L) return
        lastLockedPkg = entry.packageName
        lastLockOverlayMs = now

        // First push the offending app out of view
        performGlobalAction(GLOBAL_ACTION_HOME)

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
        runCatching { startActivity(intent) }
    }

    override fun onInterrupt() {
        // No persistent resources to release
    }

    companion object {
        private const val SCAN_INTERVAL_MS = 280L
        private const val MAX_NODES = 70
        private const val MAX_DEPTH = 10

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
