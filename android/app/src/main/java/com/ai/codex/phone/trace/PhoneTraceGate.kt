package com.ai.codex.phone.trace

import com.ai.codex.phone.ConfirmRequest
import com.ai.codex.phone.Decision
import com.ai.codex.phone.HandoffCause
import com.ai.codex.phone.HandoffResult
import com.ai.codex.phone.PhoneTasks
import com.ai.codex.phone.UserGate

/** Observes blocking native gates without changing any approval or handoff behavior. */
class PhoneTraceGate(private val trace: PhoneTrace, private val tasks: PhoneTasks, private val gate: UserGate) : UserGate by gate {
    override fun confirm(request: ConfirmRequest): Decision =
        trace.wait(tasks, "confirm", { it == Decision.DENY }) { gate.confirm(request) }

    override fun handoff(reason: String, timeoutMs: Long): HandoffResult =
        trace.wait(tasks, "handoff") { gate.handoff(reason, timeoutMs) }

    override fun handoff(reason: String, timeoutMs: Long, cause: HandoffCause?): HandoffResult =
        trace.wait(tasks, "handoff") { gate.handoff(reason, timeoutMs, cause) }

    override fun handoff(reason: String, timeoutMs: Long, cause: HandoffCause?, owner: PhoneTasks.Owner): HandoffResult =
        trace.wait(tasks, "handoff") { gate.handoff(reason, timeoutMs, cause, owner) }
}
