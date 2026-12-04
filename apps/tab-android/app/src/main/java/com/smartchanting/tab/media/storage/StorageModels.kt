package com.smartchanting.tab.media.storage

import java.io.File

const val MAX_MEDIA_FILE_BYTES: Long = 2L * 1024L * 1024L * 1024L // 2 GiB
const val STORAGE_RESERVE_BYTES: Long = 1L * 1024L * 1024L * 1024L // 1 GiB

enum class MediaType(val wireValue: String) {
    AUDIO("audio"),
    VIDEO("video");

    companion object {
        fun fromWire(value: String): MediaType? =
            entries.firstOrNull { it.wireValue.equals(value, ignoreCase = true) }
    }
}

enum class MediaFormat(val extension: String, val mediaType: MediaType) {
    MP3("mp3", MediaType.AUDIO),
    WAV("wav", MediaType.AUDIO),
    MP4("mp4", MediaType.VIDEO);

    companion object {
        fun fromExtensionOrMime(extension: String?, mimeType: String?): MediaFormat? {
            val cleanExt = extension?.trim()?.lowercase()?.removePrefix(".")
            if (cleanExt != null) {
                entries.firstOrNull { it.extension == cleanExt }?.let { return it }
            }
            return when (mimeType?.trim()?.lowercase()) {
                "audio/mpeg", "audio/mp3" -> MP3
                "audio/wav", "audio/x-wav", "audio/wave" -> WAV
                "video/mp4" -> MP4
                else -> null
            }
        }
    }
}

enum class CloudTrackState(val wireValue: String) {
    PENDING_TRANSFER("pending_transfer"),
    AVAILABLE("available"),
    MISSING("missing"),
    PENDING_DELETE("pending_delete"),
    FAILED("failed");

    companion object {
        fun fromWire(value: String): CloudTrackState =
            entries.firstOrNull { it.wireValue == value } ?: PENDING_TRANSFER
    }
}

enum class LocalFileState(val wireValue: String) {
    NOT_DOWNLOADED("not_downloaded"),
    IMPORTING("importing"),
    AVAILABLE("available"),
    MISSING("missing"),
    VERIFICATION_FAILED("verification_failed"),
    PENDING_DELETE("pending_delete");

    companion object {
        fun fromWire(value: String): LocalFileState =
            entries.firstOrNull { it.wireValue == value } ?: NOT_DOWNLOADED
    }
}

sealed interface StorageAvailability {
    data class Available(
        val libraryRootDir: File,
        val stagingRootDir: File,
        val freeBytes: Long
    ) : StorageAvailability

    data class Unavailable(
        val reason: String,
        val detail: String
    ) : StorageAvailability
}

sealed interface MediaError {
    data class StorageUnavailable(val detail: String = "Removable microSD card is not mounted.") : MediaError {
        val code: String = "STORAGE_UNAVAILABLE"
    }

    data class InsufficientStorage(
        val requiredBytes: Long,
        val availableBytes: Long
    ) : MediaError {
        val code: String = "INSUFFICIENT_STORAGE"
    }

    data class UnsupportedFile(val detail: String) : MediaError {
        val code: String = "UNSUPPORTED_FILE"
    }

    data class FileTooLarge(val sizeBytes: Long, val maxBytes: Long = MAX_MEDIA_FILE_BYTES) : MediaError {
        val code: String = "FILE_TOO_LARGE"
    }

    data class InvalidLyricsLanguage(val rawTag: String, val detail: String) : MediaError {
        val code: String = "INVALID_LYRICS_LANGUAGE"
    }

    data class TooManyLyrics(val maxAllowed: Int = 3) : MediaError {
        val code: String = "MAX_LYRICS_EXCEEDED"
    }

    data class LyricsNotAllowedForVideo(val detail: String = "Video tracks cannot have lyrics.") : MediaError {
        val code: String = "LYRICS_NOT_ALLOWED_FOR_VIDEO"
    }

    data class HashMismatch(val expectedSha256: String, val actualSha256: String) : MediaError {
        val code: String = "HASH_MISMATCH"
    }

    data class CopyInterrupted(val detail: String) : MediaError {
        val code: String = "COPY_INTERRUPTED"
    }

    data class PermissionDenied(
        val detail: String = "Only admin or root_admin can perform this action."
    ) : MediaError {
        val code: String = "PERMISSION_DENIED"
    }

    data class InvalidAlbumOperation(val detail: String) : MediaError {
        val code: String = "INVALID_ALBUM_OPERATION"
    }

    data class NotFound(val detail: String) : MediaError {
        val code: String = "NOT_FOUND"
    }
}