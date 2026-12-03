package com.ai.codex.phone.a11y

import com.ai.codex.phone.runtime.LocalDismissCandidates
import com.ai.codex.phone.runtime.RuntimeFrame

/** Admission shared by the node, ancestor and coordinate exits of a numbered tap. */
internal class MainTapAdmission<N : Any>(
    private val localDismiss: Boolean,
    private val target: ScreenElement,
    private val nativeTarget: N,
    private val originalSources: Set<String>,
    private val withCapture: ((RuntimeFrame, N?) -> Boolean) -> Boolean,
    private val allowed: (Set<String>) -> Boolean,
) {
    fun permits(dispatchNode: N?): Boolean {
        if (!localDismiss) return allowed(originalSources)
        return withCapture { frame, native ->
            val current = LocalDismissCandidates.find(frame)
            current != null && current.fingerprint == target.fingerprint && current.packageName == target.packageName &&
                native != null && native == nativeTarget && (dispatchNode == null || dispatchNode == native) &&
                allowed(frame.snapshot.readPackages + listOfNotNull(frame.snapshot.packageName))
        }
    }
}
