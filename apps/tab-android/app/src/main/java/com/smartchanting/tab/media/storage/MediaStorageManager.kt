package com.smartchanting.tab.media.storage

import android.content.Context
import android.os.Environment
import android.os.StatFs
import java.io.File

class MediaStorageManager(
    private val context: Context
) {
    /**
     * Resolves the removable microSD app-external directory using Context.getExternalFilesDirs(null).
     * Excludes primary emulated storage, avoids hardcoded paths, and never falls back to internal storage.
     */
    fun findRemovableSdExternalFilesDir(): File? {
        val candidates = context.getExternalFilesDirs(null).orEmpty()
        for (dir in candidates) {
            if (dir == null) continue
            val isEmulated = runCatching { Environment.isExternalStorageEmulated(dir) }.getOrDefault(false)
            val isRemovable = runCatching { Environment.isExternalStorageRemovable(dir) }.getOrDefault(false)
            val state = runCatching { Environment.getExternalStorageState(dir) }.getOrNull()
            if (!isEmulated && isRemovable && state == Environment.MEDIA_MOUNTED) {
                return dir
            }
        }
        return null
    }

    fun checkStorageAvailability(): StorageAvailability {
        val sdRoot = findRemovableSdExternalFilesDir()
            ?: return StorageAvailability.Unavailable(
                reason = "STORAGE_UNAVAILABLE",
                detail = "Removable microSD card is not mounted."
            )

        val libraryDir = File(sdRoot, "library")
        val stagingDir = File(sdRoot, "library_staging")

        val ensureDirsOk = runCatching {
            if (!libraryDir.exists() && !libraryDir.mkdirs()) {
                error("Cannot create library directory")
            }
            if (!stagingDir.exists() && !stagingDir.mkdirs()) {
                error("Cannot create staging directory")
            }
        }.isSuccess

        if (!ensureDirsOk) {
            return StorageAvailability.Unavailable(
                reason = "STORAGE_UNAVAILABLE",
                detail = "Removable microSD card is read-only or inaccessible."
            )
        }

        val freeBytes = computeFreeBytes(sdRoot)
        return StorageAvailability.Available(
            libraryRootDir = libraryDir,
            stagingRootDir = stagingDir,
            freeBytes = freeBytes
        )
    }

    fun hasSufficientReserve(freeBytes: Long, incomingFileBytes: Long): Boolean {
        val safeFileBytes = incomingFileBytes.coerceAtLeast(0L)
        return freeBytes > (safeFileBytes + STORAGE_RESERVE_BYTES)
    }

    fun requiredBytesForImport(incomingFileBytes: Long): Long {
        return incomingFileBytes.coerceAtLeast(0L) + STORAGE_RESERVE_BYTES
    }

    fun trackDirectory(libraryRootDir: File, trackId: String): File =
        File(libraryRootDir, trackId)

    fun mediaFileForTrack(libraryRootDir: File, trackId: String, format: MediaFormat): File {
        val dir = trackDirectory(libraryRootDir, trackId)
        val fileName = when (format) {
            MediaFormat.MP3 -> "audio.mp3"
            MediaFormat.WAV -> "audio.wav"
            MediaFormat.MP4 -> "video.mp4"
        }
        return File(dir, fileName)
    }

    fun lyricsFileForTrack(libraryRootDir: File, trackId: String, normalizedLang: String, ext: String): File {
        val cleanExt = ext.trim().lowercase().removePrefix(".")
        return File(trackDirectory(libraryRootDir, trackId), "lyrics.$normalizedLang.$cleanExt")
    }

    fun metaJsonFileForTrack(libraryRootDir: File, trackId: String): File =
        File(trackDirectory(libraryRootDir, trackId), "meta.json")

    fun relativeTrackPath(trackId: String, fileName: String): String =
        "library/$trackId/$fileName"

    fun computeFreeBytes(directory: File): Long {
        return runCatching {
            val target = if (directory.exists()) directory else directory.parentFile ?: directory
            val stat = StatFs(target.absolutePath)
            stat.availableBytes.coerceAtLeast(0L)
        }.getOrDefault(0L)
    }
}