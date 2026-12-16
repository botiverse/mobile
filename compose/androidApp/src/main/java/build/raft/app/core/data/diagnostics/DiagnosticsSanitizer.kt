package build.raft.app.core.data.diagnostics

object DiagnosticsSanitizer {
    fun sanitize(value: String): String {
        var sanitized = value
        if (sanitized.contains("bearer", ignoreCase = true)) {
            sanitized = replacePreservingPrefix(sanitized, AuthorizationBearerPattern)
            sanitized = replacePreservingPrefix(sanitized, BearerPattern)
        }
        if (sanitized.contains("token", ignoreCase = true)) {
            sanitized = replacePreservingPrefix(sanitized, AccessTokenPattern)
            sanitized = replacePreservingPrefix(sanitized, RefreshTokenPattern)
        }
        if (sanitized.contains("password", ignoreCase = true)) {
            sanitized = replacePreservingPrefix(sanitized, PasswordPattern)
        }
        if (sanitized.contains("raw", ignoreCase = true)) {
            sanitized = replacePreservingPrefix(sanitized, RawPayloadPattern)
        }
        if (sanitized.contains("eyJ")) {
            sanitized = replacePreservingPrefix(sanitized, JwtPattern)
        }
        if (sanitized.indexOf('@') >= 0) {
            sanitized = replacePreservingPrefix(sanitized, EmailPattern)
        }
        if (
            sanitized.contains("draft", ignoreCase = true) ||
            sanitized.contains("contact", ignoreCase = true) ||
            sanitized.contains("conversation", ignoreCase = true)
        ) {
            sanitized = replacePreservingPrefix(sanitized, VoiceContextFieldPattern)
            sanitized = replacePreservingPrefix(sanitized, VoiceContextKeyPattern)
        }
        return sanitized
    }

    private fun replacePreservingPrefix(value: String, pattern: Regex): String =
        pattern.replace(value) { match ->
            val prefix = match.groupValues.getOrNull(1).orEmpty()
            "$prefix[redacted]"
        }

    private val AuthorizationBearerPattern = Regex("""(?i)\b(authorization\s*[:=]\s*bearer\s+)[^\s,;]+""")
    private val BearerPattern = Regex("""(?i)\b(bearer\s+)[^\s,;]+""")
    private val AccessTokenPattern = Regex("""(?i)\b(access[_-]?token\s*[:=]\s*)[^\s,;]+""")
    private val RefreshTokenPattern = Regex("""(?i)\b(refresh[_-]?token\s*[:=]\s*)[^\s,;]+""")
    private val PasswordPattern = Regex("""(?i)\b(password\s*[:=]\s*)[^\s,;]+""")
    private val RawPayloadPattern = Regex("""(?i)\b(raw\s+(?:response|body)\s*[:=]\s*).+""")
    private val JwtPattern = Regex("""\b((?:eyJ)[A-Za-z0-9_-]+\.[A-Za-z0-9_-]+\.)[A-Za-z0-9_-]+\b""")
    private val EmailPattern = Regex("""\b([A-Za-z0-9._%+-]{2})[A-Za-z0-9._%+-]*(@[A-Za-z0-9.-]+\.[A-Za-z]{2,})\b""")
    private val VoiceContextFieldPattern =
        Regex("""(?:"?(?:draft_?(?:before|after)|contact_?hints|conversation_?text)"?\s*[:=]\s*(?:\[[^\]]*\]|"(?:\\.|[^"\\])*"|[^\s,;}]+))""", RegexOption.IGNORE_CASE)
    private val VoiceContextKeyPattern =
        Regex("""\b(?:draft_?(?:before|after)|contact_?hints|conversation_?text)\b""", RegexOption.IGNORE_CASE)
}
