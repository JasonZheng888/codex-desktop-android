package com.ai.codex.phone.benchmark

import com.ai.codex.phone.PhoneToolCatalog
import com.ai.codex.phone.ToolOutput

internal data class ModelStep(
    val tool: String,
    val label: String? = null,
    val occurrence: Int? = null,
    val args: Map<String, Any?> = emptyMap(),
    val expect: String? = null,
    val thinkMs: Long = 200,
    val expectError: Boolean = false,
    val expectInOrder: List<String> = emptyList(),
    /** This response must expose a transient state before a later request observes completion. */
    val intermediateResponse: Boolean = false,
)

/** Only receives the text returned to the model. It cannot inspect the device's next frame. */
internal class ScriptedPhoneModel {
    private var screenId: String? = null
    private val visible = sortedMapOf<Int, String>()
    var calls = 0
        private set
    var outputChars = 0L
        private set

    fun request(step: ModelStep): Map<String, Any?> {
        calls++
        val args = step.args.toMutableMap()
        if (step.tool in setOf(PhoneToolCatalog.TAP, PhoneToolCatalog.TYPE, PhoneToolCatalog.SCROLL,
                PhoneToolCatalog.KEY, PhoneToolCatalog.COLLECT)) {
            args["screen"] = checkNotNull(screenId) { "Model has not read a screen" }
        }
        step.label?.let { label ->
            val matches = visible.filterValues { it.contains(label) }.keys.toList()
            val id = if (step.occurrence == null) {
                check(matches.size == 1) { "Expected one visible '$label', got $matches" }
                matches.single()
            } else matches.getOrNull(step.occurrence) ?: error("Missing occurrence ${step.occurrence} of '$label'")
            args[if (step.tool == PhoneToolCatalog.COLLECT) "list" else "id"] = id
        }
        return args
    }

    fun receive(output: ToolOutput, step: ModelStep) {
        check(output.isError == step.expectError) { "${step.tool}: ${output.text}" }
        step.expect?.let { check(it in output.text) { "Expected '$it' after ${step.tool}: ${output.text}" } }
        var after = 0
        for (text in step.expectInOrder) {
            val found = output.text.indexOf(text, after)
            check(found >= 0) { "Expected '$text' in order after ${step.tool}: ${output.text}" }
            after = found + text.length
        }
        outputChars += output.text.length
        val id = Regex("屏幕 ([sb][0-9]+)").find(output.text)?.groupValues?.get(1) ?: return
        val delta = "编号不变）" in output.text
        if (!delta) visible.clear()
        screenId = id
        for (line in output.text.lines()) {
            if (!Regex("^\\s*(?:列表\\s+|[+⚠]*)\\[[0-9]+]").containsMatchIn(line)) continue
            for (element in Regex("[+⚠]*\\[([0-9]+)]\\s*([^\\[]*)").findAll(line)) {
                visible[element.groupValues[1].toInt()] = element.groupValues[2].trim()
            }
        }
    }
}
