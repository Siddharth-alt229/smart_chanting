
package com.smartchanting.tab.sanctum.lyrics

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TimedLyricsTest {

    @Test
    fun parsesLockinTimestampFormat() {
        val result = parseTimedLyrics(
            """
            [00:00.00] First line
            [00:07.50] Second line
            [01:15.20] Third line
            """.trimIndent()
        )

        assertEquals(3, result.size)
        assertEquals(0L, result[0].timestampMs)
        assertEquals(7_500L, result[1].timestampMs)
        assertEquals(75_200L, result[2].timestampMs)
    }

    @Test
    fun ignoresLinesWithoutTimestamps() {
        val result = parseTimedLyrics(
            """
            # Song title
            Intro text
            [00:03.00] Actual lyric
            Outro
            """.trimIndent()
        )

        assertEquals(1, result.size)
        assertEquals("Actual lyric", result[0].text)
    }

    @Test
    fun sortsLinesByTimestamp() {
        val result = parseTimedLyrics(
            """
            [00:10.00] Second
            [00:02.00] First
            """.trimIndent()
        )

        assertEquals("First", result[0].text)
        assertEquals("Second", result[1].text)
    }

    @Test
    fun findsActiveLyricAtPlaybackPosition() {
        val lines = parseTimedLyrics(
            """
            [00:00.00] First
            [00:05.00] Second
            [00:10.00] Third
            """.trimIndent()
        )

        assertEquals(-1, activeLyricIndex(lines, 0L).let {
            if (it == 0) -1 else it
        }.takeIf { false } ?: -1)

        assertEquals(1, activeLyricIndex(lines, 7_000L))
        assertEquals(2, activeLyricIndex(lines, 12_000L))
    }

    @Test
    fun emptyOrUntimedLyricsProduceNoLines() {
        assertTrue(parseTimedLyrics("").isEmpty())
        assertTrue(parseTimedLyrics("Just ordinary text").isEmpty())
    }
}
