package com.ai.codex.phone.a11y

import com.ai.codex.phone.VisualScope

/** Short memory only: neither this monitor nor its callers invoke Driver/Tasks/UI under it. */
internal class MainVisualState(private val driverEpoch: Any,
    private val diagnostics: (Map<String, Any?>) -> Unit = PhoneVisualDiagnostics::state) {
    private var current: VisualScope.Main? = null
    private var published: Pair<String, VisualScope.Main?>? = null
    private var imageId: String? = null
    private var accepted = false
    /** Window transitions reported by accessibility events; no capture needed, known scope or not. */
    private var transitions = 0L

    @Synchronized fun observed(windowId: Int?, packageName: String?): VisualScope.Main? {
        val previous = current
        if (windowId == null || windowId < 0 || packageName.isNullOrBlank()) current = null
        else if (current?.windowId != windowId || current?.packageName != packageName)
            current = VisualScope.Main(driverEpoch, Any(), windowId, packageName)
        if (previous !== current && published != null) trace("observed")
        return current
    }
    @Synchronized fun publish(id: String) {
        published = id to current
        imageId = null
        accepted = false
        trace("publish")
    }
    @Synchronized fun scope(id: String): VisualScope.Main? =
        published?.takeIf { it.first == id && it.second === current }?.second
    @Synchronized fun isCurrent(scope: VisualScope.Main?, transitions: Long): Boolean =
        current === scope && this.transitions == transitions
    @Synchronized fun transitions(): Long = transitions
    /**
     * Any window shown after a screenshot retires its coordinates: the agent must look again. The
     * scope (and so the per-app visual permission) survives; only a different observed window renews it.
     */
    @Synchronized fun windowChanged() {
        val wasAccepted = accepted
        val hadCandidate = imageId != null
        transitions++; imageId = null; accepted = false
        if (published != null && (wasAccepted || hadCandidate)) trace("window_changed", mapOf("wasAccepted" to wasAccepted))
    }
    @Synchronized fun candidate(id: String, capturedTransitions: Long): Boolean {
        if (published?.first != id || transitions != capturedTransitions) {
            trace("candidate", mapOf("requestedScreenId" to id, "capturedTransitions" to capturedTransitions, "success" to false))
            return false
        }
        imageId = id
        accepted = false
        trace("candidate", mapOf("capturedTransitions" to capturedTransitions, "success" to true))
        return true
    }
    @Synchronized fun accept(id: String) {
        val matches = imageId == id && published?.first == id
        if (matches) accepted = true
        trace("accept", mapOf("requestedScreenId" to id, "success" to matches))
    }
    @Synchronized fun imageAccepted(id: String): Boolean = accepted && imageId == id && published?.first == id
    @Synchronized fun consume(id: String): Boolean {
        if (!imageAccepted(id)) {
            trace("consume", mapOf("requestedScreenId" to id, "success" to false))
            return false
        }
        imageId = null; accepted = false
        trace("consume", mapOf("requestedScreenId" to id, "success" to true))
        return true
    }
    @Synchronized fun invalidate() {
        val id = published?.first
        val wasAccepted = accepted
        current = null; published = null; imageId = null; accepted = false
        if (id != null) trace("invalidate", mapOf("requestedScreenId" to id, "wasAccepted" to wasAccepted))
    }

    @Synchronized fun diagnosticState(): Map<String, Any?> = mapOf(
        "driverId" to System.identityHashCode(driverEpoch), "screenId" to published?.first,
        "windowId" to current?.windowId, "publishedWindowId" to published?.second?.windowId,
        "packageName" to current?.packageName, "imageId" to imageId,
        "accepted" to accepted, "transitions" to transitions)

    private fun trace(action: String, extra: Map<String, Any?> = emptyMap()) {
        runCatching { diagnostics(diagnosticState() + ("action" to action) + extra) }
    }
}
