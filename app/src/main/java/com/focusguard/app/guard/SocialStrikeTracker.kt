package com.focusguard.app.guard

/**
 * Rolling-window strike counter for social apps (Reddit, X, Discord, etc.).
 * First hits bounce the user back out of the NSFW post/profile; repeated hits within
 * the window escalate to a 24-hour app lock.
 */
class SocialStrikeTracker(
    private val windowMs: Long = DEFAULT_WINDOW_MS,
    private val lockThreshold: Int = DEFAULT_LOCK_THRESHOLD
) {
    private val strikesByPkg = HashMap<String, ArrayDeque<Long>>()

    @Synchronized
    fun recordAndShouldLock(pkg: String, nowMs: Long = System.currentTimeMillis()): Pair<Int, Boolean> {
        val deque = strikesByPkg.getOrPut(pkg) { ArrayDeque() }
        val cutoff = nowMs - windowMs
        while (deque.isNotEmpty() && deque.first() <= cutoff) {
            deque.removeFirst()
        }
        deque.addLast(nowMs)
        val count = deque.size
        return count to (count >= lockThreshold)
    }

    @Synchronized
    fun reset(pkg: String) {
        strikesByPkg.remove(pkg)
    }

    companion object {
        const val DEFAULT_WINDOW_MS = 10L * 60L * 1000L // 10 minutes
        const val DEFAULT_LOCK_THRESHOLD = 3
    }
}
