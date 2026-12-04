package com.smartchanting.tab.media.metadata

import android.media.MediaMetadataRetriever
import java.io.File

data class MediaMetadataInfo(
    val durationMs: Long,
    val extractedTitle: String?
)

class MediaMetadataReader {

    fun readMetadata(file: File): MediaMetadataInfo {
        val retriever = MediaMetadataRetriever()
        return try {
            retriever.setDataSource(file.absolutePath)
            val durationMs = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
                ?.toLongOrNull()
                ?.coerceAtLeast(0L)
                ?: 0L
            val title = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_TITLE)
                ?.trim()
                ?.takeIf { it.isNotEmpty() }
            MediaMetadataInfo(
                durationMs = durationMs,
                extractedTitle = title
            )
        } catch (_: Throwable) {
            MediaMetadataInfo(durationMs = 0L, extractedTitle = null)
        } finally {
            runCatching { retriever.release() }
        }
    }
}