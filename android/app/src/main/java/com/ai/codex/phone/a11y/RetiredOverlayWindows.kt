package com.ai.codex.phone.a11y

/**
 * Short-lived evidence for a control window which we have just removed. Call [remember] only
 * with the ID read from our attached root, before asking WindowManager to remove that root.
 *
 * This does not grant permission over an app or preserve a screenshot across arbitrary events:
 * only a fresh, exact WINDOWS_CHANGED/REMOVED event can match. The service must pass every
 * relevant window event through [matchesRemoval], including events for currently owned roots,
 * so an ADDED event can revoke old evidence before an ID is reused.
 */
internal class RetiredOverlayWindows(
    private val clock: () -> Long,
    private val ttlMs: Long = 5_000,
    private val capacity: Int = 32,
) {
    private val retired = LinkedHashMap<Int, Long>()
    private var lastClock: Long? = null

    init {
        require(ttlMs > 0)
        require(capacity > 0)
    }

    @Synchronized fun remember(windowId: Int) {
        val now = sampleClock()
        if (windowId < 0 || now < 0) return
        // A newly verified removal renews this ID and its FIFO position. Event matches never do.
        retired.remove(windowId)
        while (retired.size >= capacity) retired.remove(retired.keys.first())
        retired[windowId] = now
    }

    @Synchronized fun matchesRemoval(windowId: Int, eventType: Int, windowChanges: Int, eventTimeMs: Long): Boolean {
        val now = sampleClock()
        if (windowId < 0 || now < 0) return false
        if (eventType == WINDOWS_CHANGED && windowChanges and ADDED != 0) {
            // Even a late/backdated ADDED is ambiguous. Prefer another read to trusting a reused ID.
            retired.remove(windowId)
            return false
        }
        if (eventType != WINDOWS_CHANGED || windowChanges != REMOVED) return false
        val removedAt = retired[windowId] ?: return false
        return eventTimeMs >= removedAt && eventTimeMs <= now
    }

    @Synchronized fun clear() {
        retired.clear()
        lastClock = null
    }

    private fun sampleClock(): Long {
        val now = clock()
        if (now < 0 || lastClock?.let { now < it } == true) retired.clear()
        lastClock = now
        val expired = retired.entries.iterator()
        while (expired.hasNext()) {
            val at = expired.next().value
            // Nonnegative uptime values make this subtraction safe, including near Long.MAX_VALUE.
            if (now < at || now - at >= ttlMs) expired.remove()
        }
        return now
    }

    companion object {
        const val WINDOWS_CHANGED = 4_194_304
        const val ADDED = 1
        const val REMOVED = 2
    }
}
