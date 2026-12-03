package com.ai.codex.phone.a11y

import com.ai.codex.phone.Json
import java.util.ArrayDeque
import java.util.UUID
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

/** Process-local metadata only. No node text, screenshots, coordinates, tokens or filesystem IO. */
object PhoneVisualDiagnostics {
    private val buffer = VisualDiagnosticBuffer()
    @Volatile private var logSink: ((String) -> Unit)? = null
    private val logWorker = ThreadPoolExecutor(0, 1, 30, TimeUnit.SECONDS,
        ArrayBlockingQueue(64), { work -> Thread(work, "codex-visual-log").apply { isDaemon = true } },
        ThreadPoolExecutor.DiscardOldestPolicy())

    internal fun attachLog(sink: (String) -> Unit) { logSink = sink }
    internal fun state(fields: Map<String, Any?>) = emit("receipt", fields)
    internal fun window(fields: Map<String, Any?>) = emit("window", fields)
    internal fun rejected(reason: String, fields: Map<String, Any?>) = emit("rejected", fields + ("reason" to reason))

    internal fun overlay(action: String, windows: Map<String, Int>, captureHidden: Boolean, passThrough: Boolean) {
        emit("overlay", mapOf("action" to action, "overlayWindows" to windows,
            "captureHidden" to captureHidden, "passThrough" to passThrough))
    }
    internal fun overlayWindow(action: String, component: String, windowId: Int, hidden: Boolean) {
        emit("overlay", mapOf("action" to action, "component" to component,
            "eventWindowId" to windowId, "captureHidden" to hidden))
    }
    private fun emit(kind: String, fields: Map<String, Any?>) {
        // Diagnostics cannot change authorization or cause a callback failure.
        runCatching {
            val line = buffer.append(kind, fields) ?: return
            val sink = logSink ?: return
            logWorker.execute { runCatching { sink(line) } }
        }
    }
    @JvmStatic fun snapshot(): String = buffer.snapshot()
}

/** Bounded by both rows and UTF-8 bytes. All exported keys and string shapes are allowlisted. */
internal class VisualDiagnosticBuffer(
    private val maxRows: Int = 1024,
    private val maxBytes: Int = 511 * 1024,
    private val wallMs: () -> Long = System::currentTimeMillis,
    private val monotonicMs: () -> Long = { System.nanoTime() / 1_000_000 },
) {
    private data class Row(val text: String, val bytes: Int)
    private val rows = ArrayDeque<Row>()
    private val processRun = UUID.randomUUID().toString()
    private var bytes = 0
    private var sequence = 0L
    private var dropped = 0L

    @Synchronized fun append(kind: String, fields: Map<String, Any?>): String? {
        if (kind !in KINDS) return null
        val record = linkedMapOf<String, Any?>("seq" to ++sequence, "timeMs" to wallMs(),
            "monotonicMs" to monotonicMs(), "kind" to kind)
        fields.forEach { (key, value) ->
            when {
                key in NUMBERS && value is Number -> record[key] = value.toLong()
                key in FLAGS && value is Boolean -> record[key] = value
                key in CODES && value is String && CODE.matches(value) -> record[key] = value
                key in PACKAGES && value is String && PACKAGE.matches(value) -> record[key] = value
                key in SCREENS && value is String && SCREEN.matches(value) -> record[key] = value
                key == "overlayWindows" && value is Map<*, *> -> record[key] = value.entries
                    .filter { it.key in COMPONENTS && it.value is Int }
                    .associate { it.key as String to (it.value as Int) }
            }
        }
        val line = Json.write(record)
        val size = line.toByteArray(Charsets.UTF_8).size + 1
        if (size > maxBytes || maxRows <= 0) { dropped++; return null }
        while (rows.isNotEmpty() && (rows.size >= maxRows || bytes + size > maxBytes)) {
            bytes -= rows.removeFirst().bytes
            dropped++
        }
        rows.addLast(Row(line, size)); bytes += size
        return line
    }
    @Synchronized fun snapshot(): String {
        val header = Json.write(mapOf("schema" to "codex.phone-visual-events.v1", "processRun" to processRun,
            "scope" to "current_process_metadata_only", "rows" to rows.size, "dropped" to dropped,
            "lastSeq" to sequence, "maxRows" to maxRows, "maxBytes" to maxBytes))
        return buildString { append(header).append('\n'); rows.forEach { append(it.text).append('\n') } }
    }
    companion object {
        private val KINDS = setOf("receipt", "window", "rejected", "overlay")
        private val NUMBERS = setOf("driverId", "windowId", "publishedWindowId", "eventWindowId", "eventType",
            "windowChanges", "eventUptimeMs", "transitions", "capturedTransitions")
        private val FLAGS = setOf("accepted", "wasAccepted", "success", "invalidates", "ownOverlay",
            "imagePresent", "ocrEpochCurrent", "captureHidden", "passThrough")
        private val CODES = setOf("action", "reason", "component", "eventName", "ownership")
        private val PACKAGES = setOf("packageName", "eventPackageName")
        private val SCREENS = setOf("screenId", "requestedScreenId", "imageId")
        private val COMPONENTS = setOf("capsule", "ball", "confirm", "handoff", "preview", "glow")
        private val CODE = Regex("[a-z_]{1,48}")
        private val PACKAGE = Regex("[A-Za-z0-9_][A-Za-z0-9_.]{0,254}")
        private val SCREEN = Regex("[sb][0-9]{1,19}")
    }
}
