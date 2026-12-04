package com.smartchanting.tab.media.library

import java.util.Locale

sealed interface LanguageValidationResult {
    data class Valid(val normalizedTag: String) : LanguageValidationResult
    data class Invalid(val rawInput: String, val reason: String) : LanguageValidationResult
}

object Bcp47LanguageValidator {

    private val bcp47Regex = Regex(
        "^[A-Za-z]{2,3}(-[A-Za-z]{4})?(-([A-Za-z]{2}|[0-9]{3}))?(-[A-Za-z0-9]{5,8})*$"
    )

    fun validateAndNormalize(rawTag: String): LanguageValidationResult {
        val trimmed = rawTag.trim().replace('_', '-')
        if (trimmed.isEmpty()) {
            return LanguageValidationResult.Invalid(rawTag, "Language tag cannot be empty.")
        }
        if (!bcp47Regex.matches(trimmed)) {
            return LanguageValidationResult.Invalid(
                rawTag,
                "Invalid BCP-47 tag '$rawTag' (expected e.g. en, hi, ta, en-IN)."
            )
        }

        val parts = trimmed.split("-")
        val normalized = parts.mapIndexed { index, part ->
            when {
                index == 0 -> part.lowercase(Locale.ROOT)
                part.length == 4 && part.all { it.isLetter() } ->
                    part.lowercase(Locale.ROOT).replaceFirstChar { it.titlecase(Locale.ROOT) }
                (part.length == 2 && part.all { it.isLetter() }) || part.length == 3 ->
                    part.uppercase(Locale.ROOT)
                else -> part.lowercase(Locale.ROOT)
            }
        }.joinToString("-")

        return LanguageValidationResult.Valid(normalized)
    }

    /**
     * Extracts candidate language from filenames like `lyrics.en.txt` or `lyrics.hi-IN.md`.
     * Returns null if filename does not match `lyrics.<lang>.<ext>` so callers can prompt user.
     */
    fun extractCandidateFromFilename(filename: String): String? {
        val parts = filename.split(".")
        if (parts.size < 3) return null
        if (!parts.first().equals("lyrics", ignoreCase = true)) return null
        val ext = parts.last().lowercase(Locale.ROOT)
        if (ext != "txt" && ext != "md") return null
        val candidate = parts.subList(1, parts.size - 1).joinToString("-")
        return candidate.takeIf { it.isNotBlank() }
    }
}