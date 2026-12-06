package com.smartchanting.tab.sanctum.lyrics

data class TimedLyricLine(
    val timestampMs: Long,
    val text: String
)

data class LanguageLyrics(
    val language: String,
    val lines: List<TimedLyricLine>
)

private val TIMED_LYRIC_PATTERN = Regex(
    """^\s*\[(\d+):([0-5]\d)(?:\.(\d{1,3}))?\]\s*(.*?)\s*$"""
)

/**
 * Parses LOCKIN timestamped lyrics.
 *
 * Example:
 * [00:00.00] First line
 * [00:07.50] Second line
 *
 * Lines without timestamps are ignored.
 */
fun parseTimedLyrics(content: String): List<TimedLyricLine> {
    return content.lineSequence()
        .mapNotNull { rawLine ->
            val match = TIMED_LYRIC_PATTERN.matchEntire(rawLine)
                ?: return@mapNotNull null

            val minutes = match.groupValues[1].toLongOrNull()
                ?: return@mapNotNull null

            val seconds = match.groupValues[2].toLongOrNull()
                ?: return@mapNotNull null

            val fraction = match.groupValues[3]
                .ifBlank { "0" }
                .padEnd(3, '0')
                .toLongOrNull()
                ?: 0L

            val text = match.groupValues[4].trim()

            if (text.isEmpty()) {
                return@mapNotNull null
            }

            TimedLyricLine(
                timestampMs = minutes * 60_000L +
                        seconds * 1_000L +
                        fraction,
                text = text
            )
        }
        .sortedBy { it.timestampMs }
        .toList()
}

/**
 * Returns the index of the line currently active at a playback position.
 * Returns -1 if playback has not reached the first lyric timestamp.
 */
fun activeLyricIndex(
    lines: List<TimedLyricLine>,
    positionMs: Long
): Int {
    return lines.indexOfLast {
        it.timestampMs <= positionMs
    }
}
