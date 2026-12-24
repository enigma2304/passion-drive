package com.passiondrive.app.ai

import com.passiondrive.app.core.util.CoordinateMapper
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive

/**
 * Deterministic tool invocation produced by [LocalCommandParser] for zero-API-key offline testing.
 */
data class ParsedLocalCommand(
    val toolName: String,
    val args: Map<String, String>,
    val humanSummary: String
) {
    /**
     * Converts this parsed offline command into a [GeminiFunctionCall] so it flows through
     * the exact same [com.passiondrive.app.core.contract.SafetyPolicy], confirmation gate,
     * annotation overlay, and audit pipeline as live Gemini tool calls.
     */
    fun toFunctionCall(callId: String): GeminiFunctionCall {
        val jsonArgs: Map<String, JsonElement> = args.mapValues { (key, value) ->
            when {
                key in INT_ARG_KEYS -> value.toIntOrNull()?.let(::JsonPrimitive) ?: JsonPrimitive(value)
                key in BOOLEAN_ARG_KEYS -> value.toBooleanStrictOrNull()?.let(::JsonPrimitive) ?: JsonPrimitive(value)
                else -> JsonPrimitive(value)
            }
        }
        return GeminiFunctionCall(
            id = callId,
            name = toolName,
            args = jsonArgs
        )
    }

    companion object {
        private val INT_ARG_KEYS = setOf(
            "x", "y", "start_x", "start_y", "end_x", "end_y",
            "width", "height", "duration_ms", "max_elements"
        )
        private val BOOLEAN_ARG_KEYS = setOf("submit")
    }
}

/**
 * Zero-API-key deterministic offline command parser so users can exercise native Android control,
 * UI inspection, and Skydive-style visual annotations immediately after installing Passion Drive.
 */
object LocalCommandParser {

    private val whitespaceRegex = Regex("""\s+""")
    private val tapCoordRegex = Regex("""^(?:tap|click)\s+(\d{1,4})[\s,]+(\d{1,4})$""", RegexOption.IGNORE_CASE)
    private val doubleTapCoordRegex = Regex("""^(?:double\s*tap)\s+(\d{1,4})[\s,]+(\d{1,4})$""", RegexOption.IGNORE_CASE)
    private val longPressCoordRegex = Regex("""^(?:long\s*press|hold)\s+(\d{1,4})[\s,]+(\d{1,4})(?:\s+(\d{2,5}))?$""", RegexOption.IGNORE_CASE)
    private val swipeCoordRegex = Regex("""^swipe\s+(\d{1,4})[\s,]+(\d{1,4})[\s,]+(\d{1,4})[\s,]+(\d{1,4})$""", RegexOption.IGNORE_CASE)
    private val scrollRegex = Regex("""^scroll\s+(up|down|left|right)$""", RegexOption.IGNORE_CASE)
    private val typeRegex = Regex("""^(?:type|enter)\s+(.+)$""", RegexOption.IGNORE_CASE)
    private val openAppRegex = Regex("""^(?:open|launch|start)\s+(.+)$""", RegexOption.IGNORE_CASE)
    private val waitRegex = Regex("""^wait\s+(\d{2,5})(?:\s*ms)?$""", RegexOption.IGNORE_CASE)

    private val annotateCenterRegex = Regex(
        """^(circle|highlight|box|point|arrow|ripple)\s+center(?:\s+(.+))?$""",
        RegexOption.IGNORE_CASE
    )
    private val annotateCoordRegex = Regex(
        """^(circle|highlight|box|point|arrow|ripple)\s+(\d{1,4})[\s,]+(\d{1,4})(?:\s+(.+))?$""",
        RegexOption.IGNORE_CASE
    )
    private val labelCoordRegex = Regex(
        """^label\s+(\d{1,4})[\s,]+(\d{1,4})\s+(.+)$""",
        RegexOption.IGNORE_CASE
    )

    /**
     * Parses a user-entered natural command into a [ParsedLocalCommand], or returns `null` if
     * the input does not match a known offline command.
     */
    fun parse(rawInput: String): ParsedLocalCommand? {
        val trimmed = rawInput.trim()
        if (trimmed.isEmpty()) return null

        val normalizedSpaces = trimmed.replace(whitespaceRegex, " ")
        val lower = normalizedSpaces.lowercase()

        // 1. System navigation & panel keys (checked before generic "open <app>" so "open notifications" works)
        when (lower) {
            "home", "go home", "press home" -> return systemKey("home", "Go Home")
            "back", "go back", "press back" -> return systemKey("back", "Go Back")
            "recents", "recent", "recent apps", "open recents", "open recent apps", "overview", "app switcher" ->
                return systemKey("recents", "Open Recent Apps")
            "notifications", "open notifications", "show notifications", "notification shade" ->
                return systemKey("notifications", "Open Notifications")
            "quick settings", "open quick settings", "show quick settings" ->
                return systemKey("quick_settings", "Open Quick Settings")
        }

        // 2. Clear visual annotations
        if (lower == "clear" || lower == "clear annotations" || lower == "clear screen") {
            return ParsedLocalCommand(
                toolName = PassionToolRegistry.TOOL_CLEAR_ANNOTATIONS,
                args = emptyMap(),
                humanSummary = "Clear on-screen annotations"
            )
        }

        // 3. Inspect UI tree
        if (lower == "inspect" || lower == "scan screen" || lower == "scan" || lower == "screen elements" || lower == "elements") {
            return ParsedLocalCommand(
                toolName = PassionToolRegistry.TOOL_GET_SCREEN_ELEMENTS,
                args = emptyMap(),
                humanSummary = "Inspect active screen elements"
            )
        }

        // 4. Scroll
        scrollRegex.matchEntire(normalizedSpaces)?.let { match ->
            val direction = match.groupValues[1].lowercase()
            return ParsedLocalCommand(
                toolName = PassionToolRegistry.TOOL_SCROLL,
                args = mapOf("direction" to direction),
                humanSummary = "Scroll $direction"
            )
        }

        // 5. Tap / Double Tap / Long Press / Swipe
        if (lower == "tap center" || lower == "click center") {
            return ParsedLocalCommand(
                toolName = PassionToolRegistry.TOOL_TAP,
                args = mapOf("x" to "500", "y" to "500", "target_label" to "Center"),
                humanSummary = "Tap (500, 500)"
            )
        }

        tapCoordRegex.matchEntire(normalizedSpaces)?.let { match ->
            val x = clampCoord(match.groupValues[1])
            val y = clampCoord(match.groupValues[2])
            return ParsedLocalCommand(
                toolName = PassionToolRegistry.TOOL_TAP,
                args = mapOf("x" to x.toString(), "y" to y.toString()),
                humanSummary = "Tap ($x, $y)"
            )
        }

        doubleTapCoordRegex.matchEntire(normalizedSpaces)?.let { match ->
            val x = clampCoord(match.groupValues[1])
            val y = clampCoord(match.groupValues[2])
            return ParsedLocalCommand(
                toolName = PassionToolRegistry.TOOL_DOUBLE_TAP,
                args = mapOf("x" to x.toString(), "y" to y.toString()),
                humanSummary = "Double-tap ($x, $y)"
            )
        }

        longPressCoordRegex.matchEntire(normalizedSpaces)?.let { match ->
            val x = clampCoord(match.groupValues[1])
            val y = clampCoord(match.groupValues[2])
            val duration = match.groupValues[3].toIntOrNull()?.coerceIn(250, 5000) ?: 600
            return ParsedLocalCommand(
                toolName = PassionToolRegistry.TOOL_LONG_PRESS,
                args = mapOf(
                    "x" to x.toString(),
                    "y" to y.toString(),
                    "duration_ms" to duration.toString()
                ),
                humanSummary = "Long-press ($x, $y)"
            )
        }

        swipeCoordRegex.matchEntire(normalizedSpaces)?.let { match ->
            val sx = clampCoord(match.groupValues[1])
            val sy = clampCoord(match.groupValues[2])
            val ex = clampCoord(match.groupValues[3])
            val ey = clampCoord(match.groupValues[4])
            return ParsedLocalCommand(
                toolName = PassionToolRegistry.TOOL_SWIPE,
                args = mapOf(
                    "start_x" to sx.toString(),
                    "start_y" to sy.toString(),
                    "end_x" to ex.toString(),
                    "end_y" to ey.toString()
                ),
                humanSummary = "Swipe ($sx, $sy) -> ($ex, $ey)"
            )
        }

        // 6. Type text (preserve original casing and inner spacing from trimmed input!)
        typeRegex.matchEntire(trimmed)?.let { match ->
            val textToType = match.groupValues[1]
            if (textToType.isNotEmpty()) {
                return ParsedLocalCommand(
                    toolName = PassionToolRegistry.TOOL_TYPE_TEXT,
                    args = mapOf("text" to textToType, "submit" to "false"),
                    humanSummary = "Type \"$textToType\""
                )
            }
        }

        // 7. Visual annotations (center & coordinates)
        annotateCenterRegex.matchEntire(normalizedSpaces)?.let { match ->
            val keyword = match.groupValues[1].lowercase()
            val label = match.groupValues[2].trim().ifEmpty { null }
            return buildAnnotationCommand(keyword, 500, 500, label)
        }

        annotateCoordRegex.matchEntire(normalizedSpaces)?.let { match ->
            val keyword = match.groupValues[1].lowercase()
            val x = clampCoord(match.groupValues[2])
            val y = clampCoord(match.groupValues[3])
            val label = match.groupValues[4].trim().ifEmpty { null }
            return buildAnnotationCommand(keyword, x, y, label)
        }

        labelCoordRegex.matchEntire(normalizedSpaces)?.let { match ->
            val x = clampCoord(match.groupValues[1])
            val y = clampCoord(match.groupValues[2])
            val label = match.groupValues[3].trim()
            return ParsedLocalCommand(
                toolName = PassionToolRegistry.TOOL_ANNOTATE_SCREEN,
                args = mapOf(
                    "shape" to "label",
                    "x" to x.toString(),
                    "y" to y.toString(),
                    "label" to label
                ),
                humanSummary = "Label ($x, $y): $label"
            )
        }

        // 8. Wait
        waitRegex.matchEntire(normalizedSpaces)?.let { match ->
            val durationMs = match.groupValues[1].toIntOrNull()?.coerceIn(100, 5000) ?: 1000
            return ParsedLocalCommand(
                toolName = PassionToolRegistry.TOOL_WAIT,
                args = mapOf("duration_ms" to durationMs.toString()),
                humanSummary = "Wait ${durationMs}ms"
            )
        }

        // 9. Open / Launch app
        openAppRegex.matchEntire(normalizedSpaces)?.let { match ->
            val appName = match.groupValues[1].trim()
            if (appName.isNotEmpty()) {
                return ParsedLocalCommand(
                    toolName = PassionToolRegistry.TOOL_OPEN_APP,
                    args = mapOf("app_name" to appName),
                    humanSummary = "Open $appName"
                )
            }
        }

        return null
    }

    /**
     * Concise usage hint shown when a user enters an unrecognized offline command.
     */
    fun helpText(): String =
        "Try: 'open settings', 'go home', 'go back', 'scroll down', 'tap 500 500', " +
            "'type hello', 'circle center', 'point 500 500', 'inspect', or 'clear'."

    private fun systemKey(key: String, summary: String): ParsedLocalCommand =
        ParsedLocalCommand(
            toolName = PassionToolRegistry.TOOL_PRESS_SYSTEM_KEY,
            args = mapOf("key" to key),
            humanSummary = summary
        )

    private fun buildAnnotationCommand(
        keyword: String,
        x: Int,
        y: Int,
        label: String?
    ): ParsedLocalCommand {
        val shape = when (keyword) {
            "circle", "highlight" -> "circle"
            "box" -> "box"
            "point", "arrow" -> "arrow"
            "ripple" -> "ripple"
            else -> "circle"
        }

        val args = mutableMapOf(
            "shape" to shape,
            "x" to x.toString(),
            "y" to y.toString()
        )

        if (shape == "arrow") {
            val startX = CoordinateMapper.clampNormalized(if (x >= 200) x - 140 else x + 140)
            val startY = CoordinateMapper.clampNormalized(if (y >= 200) y - 140 else y + 140)
            args["x"] = startX.toString()
            args["y"] = startY.toString()
            args["end_x"] = x.toString()
            args["end_y"] = y.toString()
        }

        if (!label.isNullOrBlank()) {
            args["label"] = label
        }

        val summary = buildString {
            append("Annotate $shape at ($x, $y)")
            if (!label.isNullOrBlank()) append(" \"$label\"")
        }

        return ParsedLocalCommand(
            toolName = PassionToolRegistry.TOOL_ANNOTATE_SCREEN,
            args = args,
            humanSummary = summary
        )
    }

    private fun clampCoord(raw: String): Int =
        CoordinateMapper.clampNormalized(raw.toIntOrNull() ?: 500)
}
