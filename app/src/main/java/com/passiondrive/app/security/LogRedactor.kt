package com.passiondrive.app.security

/**
 * Pure-Kotlin credential masking and log-redaction utility.
 *
 * Ensures raw Gemini API keys, bearer tokens, and sensitive query parameters
 * are never written to Android Logcat, crash reports, or audit trails.
 */
object LogRedactor {

    private val SENSITIVE_QUERY_PARAM_REGEX = Regex(
        pattern = """([?&](?:key|api_key|apikey|token|access_token|secret|auth)=)[^&#\s]+""",
        option = RegexOption.IGNORE_CASE
    )

    private val GOOGLE_API_KEY_REGEX = Regex(
        pattern = """\bAIza[0-9A-Za-z_-]{20,}\b"""
    )

    private val SENSITIVE_HEADER_REGEX = Regex(
        pattern = """((?:authorization\s*:\s*bearer|x-goog-api-key\s*:)\s*)[^\s,;]+""",
        option = RegexOption.IGNORE_CASE
    )

    /**
     * Masks an API key for safe display in UI settings (e.g., `AIza••••••9xQ`).
     * Returns an empty string for null/blank values and a fully masked placeholder for short values.
     */
    fun maskApiKey(key: String?): String {
        val trimmed = key?.trim().orEmpty()
        if (trimmed.isEmpty()) return ""
        if (trimmed.length <= 7) return "••••••"
        return "${trimmed.take(4)}••••••${trimmed.takeLast(3)}"
    }

    /**
     * Redacts sensitive query parameters (`?key=...`, `&api_key=...`, etc.) and embedded
     * API key tokens from a URL before logging.
     */
    fun redactUrl(url: String): String = redactSensitiveText(url)

    /**
     * Redacts API keys, bearer tokens, and secret query parameters from arbitrary diagnostic text.
     */
    fun redactSensitiveText(input: String): String {
        if (input.isEmpty()) return input
        var sanitized = SENSITIVE_QUERY_PARAM_REGEX.replace(input, "$1[REDACTED]")
        sanitized = SENSITIVE_HEADER_REGEX.replace(sanitized, "$1[REDACTED]")
        sanitized = GOOGLE_API_KEY_REGEX.replace(sanitized, "[REDACTED_API_KEY]")
        return sanitized
    }
}
