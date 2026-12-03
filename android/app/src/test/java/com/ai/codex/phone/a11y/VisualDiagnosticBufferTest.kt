package com.ai.codex.phone.a11y

import com.ai.codex.phone.Json
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import org.junit.Assert.*
import org.junit.Test

class VisualDiagnosticBufferTest {
    private fun rows(buffer: VisualDiagnosticBuffer) = buffer.snapshot().trim().lines().map { Json.parse(it) as Map<*, *> }

    @Test fun onlyTypedWindowMetadataCanEnterTheExport() {
        val b = VisualDiagnosticBuffer(wallMs = { 123L }, monotonicMs = { 456L })
        b.append("window", mapOf("eventType" to 4194304, "eventWindowId" to 41,
            "eventPackageName" to "com.tencent.mm", "screenId" to "s9", "ownOverlay" to false,
            "text" to "PRIVATE_MESSAGE", "image" to "PRIVATE_IMAGE", "token" to "PRIVATE_TOKEN",
            "action" to "PRIVATE ACTION\n", "packageName" to "PRIVATE MESSAGE\n",
            "overlayWindows" to mapOf("glow" to 42, "PRIVATE_TITLE" to 43, "ball" to "PRIVATE_TEXT")))
        val text = b.snapshot()
        assertFalse(text.contains("PRIVATE"))
        val row = rows(b)[1]
        assertEquals("com.tencent.mm", row["eventPackageName"])
        assertEquals(41L, row["eventWindowId"])
        assertEquals(mapOf("glow" to 42L), row["overlayWindows"])
        assertEquals(123L, row["timeMs"])
    }

    @Test fun retentionReportsDiscardedRowsAndPreservesSequenceOrder() {
        val b = VisualDiagnosticBuffer(maxRows = 2, maxBytes = 4096)
        repeat(3) { b.append("receipt", mapOf("action" to "publish", "screenId" to "s${it + 1}")) }
        val rows = rows(b)
        assertEquals(2L, rows[0]["rows"])
        assertEquals(1L, rows[0]["dropped"])
        assertEquals(listOf(2L, 3L), rows.drop(1).map { it["seq"] })
    }

    @Test fun theByteBudgetAlsoBoundsFrequentEvents() {
        val b = VisualDiagnosticBuffer(maxRows = 1024, maxBytes = 400)
        repeat(100) { b.append("window", mapOf("eventWindowId" to it, "eventPackageName" to "example.app")) }
        val text = b.snapshot().trim().lines()
        assertTrue(text.drop(1).sumOf { it.toByteArray(Charsets.UTF_8).size + 1 } <= 400)
        assertTrue((rows(b)[0]["dropped"] as Long) > 0)
    }

    @Test fun concurrentMainAndWorkerEventsHaveOneMonotonicSequence() {
        val b = VisualDiagnosticBuffer(maxRows = 256)
        val pool = Executors.newFixedThreadPool(4)
        try {
            repeat(4) { pool.submit { repeat(50) { b.append("window", mapOf("eventType" to 32)) } } }
            pool.shutdown()
            assertTrue(pool.awaitTermination(5, TimeUnit.SECONDS))
            assertEquals((1L..200L).toList(), rows(b).drop(1).map { it["seq"] })
        } finally { pool.shutdownNow() }
    }
}
