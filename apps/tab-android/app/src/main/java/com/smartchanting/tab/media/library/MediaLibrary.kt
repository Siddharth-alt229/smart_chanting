package com.smartchanting.tab.media.library

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import com.smartchanting.tab.data.database.AlbumEntity
import com.smartchanting.tab.data.database.LyricsEntity
import com.smartchanting.tab.data.database.MediaDao
import com.smartchanting.tab.data.database.TrackEntity
import com.smartchanting.tab.data.isAllowedTabRole
import com.smartchanting.tab.data.repository.SyncOutboxSink
import com.smartchanting.tab.data.repository.formatIsoUtcNow
import com.smartchanting.tab.media.id.IdGenerator
import com.smartchanting.tab.media.metadata.MediaMetadataInfo
import com.smartchanting.tab.media.metadata.MediaMetadataReader
import com.smartchanting.tab.media.storage.CloudTrackState
import com.smartchanting.tab.media.storage.HashingService
import com.smartchanting.tab.media.storage.LocalFileState
import com.smartchanting.tab.media.storage.MAX_MEDIA_FILE_BYTES
import com.smartchanting.tab.media.storage.MediaError
import com.smartchanting.tab.media.storage.MediaFormat
import com.smartchanting.tab.media.storage.MediaStorageManager
import com.smartchanting.tab.media.storage.MediaType
import com.smartchanting.tab.media.library.StagedSource
import com.smartchanting.tab.media.storage.StorageAvailability
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.util.Locale
import java.io.InputStream
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.put

data class StagedSource(
    val displayName: String,
    val sizeBytes: Long,
    val mimeType: String?,
    val openStream: () -> InputStream?
)

data class LyricsEntry(
    val id: String,
    val trackId: String,
    val lang: String,
    val filename: String,
    val sha256: String,
    val localFilePath: String
)

data class Track(
    val id: String,
    val deviceId: String,
    val mediaType: MediaType,
    val title: String,
    val voiceAliases: List<String>,
    val format: MediaFormat,
    val sizeBytes: Long,
    val durationMs: Long,
    val sha256: String,
    val lyrics: List<LyricsEntry>,
    val state: CloudTrackState,
    val revision: Long,
    val createdBy: String,
    val deletedAt: String?,
    val createdAt: String,
    val updatedAt: String,
    val localFilePath: String?,
    val localState: LocalFileState,
    val verifiedSha256: String?,
    val verifiedSizeBytes: Long?,
    val localImportedAt: String?,
    val lastVerifiedAt: String?,
    val lastError: String?
)

data class Album(
    val id: String,
    val deviceId: String,
    val name: String,
    val description: String,
    val mediaType: MediaType,
    val trackIds: List<String>,
    val revision: Long,
    val createdBy: String,
    val deletedAt: String?,
    val createdAt: String,
    val updatedAt: String
)

sealed interface LocalMediaResult {
    data class Playable(
        val trackId: String,
        val mediaType: MediaType,
        val localFile: File,
        val sha256: String
    ) : LocalMediaResult

    data class StorageUnavailable(val detail: String) : LocalMediaResult
    data class NotDownloaded(val trackId: String) : LocalMediaResult
    data class FileMissing(val trackId: String) : LocalMediaResult
    data class VerificationFailed(val trackId: String, val reason: String) : LocalMediaResult
    data class NotFound(val trackId: String) : LocalMediaResult
}

enum class DuplicateAction {
    SKIP,
    IMPORT_AS_NEW
}

sealed interface ImportOutcome {
    data class Imported(val track: Track, val opId: String) : ImportOutcome
    data class DuplicateFound(
        val existingTrack: Track,
        val candidateSha256: String,
        val displayName: String,
        val sizeBytes: Long
    ) : ImportOutcome
    data class Skipped(val reason: String) : ImportOutcome
    data class Failed(val error: MediaError) : ImportOutcome
}

interface MediaLibrary {
    fun observeTracks(mediaType: MediaType? = null): Flow<List<Track>>
    fun observeAlbums(mediaType: MediaType? = null): Flow<List<Album>>

    suspend fun getTrack(trackId: String): Track?
    suspend fun getAlbum(albumId: String): Album?
    suspend fun getTrackByCloudId(cloudTrackId: String): Track?
    suspend fun getAlbumByCloudId(cloudAlbumId: String): Album?
    suspend fun listTracks(mediaType: MediaType? = null): List<Track>
    suspend fun listAlbums(mediaType: MediaType? = null): List<Album>
    suspend fun getLyrics(trackId: String, language: String): LyricsEntry?
    suspend fun getLocalMedia(trackId: String): LocalMediaResult

    suspend fun stageAndImportMedia(
        source: StagedSource,
        actorRole: String?,
        actorUserId: String,
        customTitle: String? = null,
        duplicateAction: DuplicateAction? = null
    ): ImportOutcome

    suspend fun attachLyrics(
        trackId: String,
        rawFilename: String,
        rawLanguageTag: String,
        contentBytes: ByteArray,
        actorRole: String?,
        actorUserId: String
    ): Result<LyricsEntry>

    suspend fun createAlbum(
        name: String,
        description: String,
        mediaType: MediaType,
        initialTrackIds: List<String>,
        actorRole: String?,
        actorUserId: String
    ): Result<Album>

    suspend fun updateAlbum(
        albumId: String,
        name: String,
        description: String,
        actorRole: String?
    ): Result<Album>

    suspend fun setAlbumTracks(
        albumId: String,
        orderedTrackIds: List<String>,
        actorRole: String?
    ): Result<Album>

    suspend fun deleteAlbum(
        albumId: String,
        actorRole: String?,
        actorUserId: String
    ): Result<Unit>

    suspend fun deleteTrack(
        trackId: String,
        actorRole: String?,
        actorUserId: String
    ): Result<Unit>

    suspend fun renameTrack(
        trackId: String,
        newTitle: String,
        actorRole: String?,
        actorUserId: String
    ): Result<Track>
}

class MediaLibraryRepository(
    private val dao: MediaDao,
    private val storageManager: MediaStorageManager,
    private val hashingService: HashingService,
    private val metadataReader: MediaMetadataReader,
    private val idGenerator: IdGenerator,
    private val syncOutbox: SyncOutboxSink,
    private val canonicalDeviceId: String
) : MediaLibrary {

    private val json = Json { prettyPrint = true }
    private fun albumSnapshotPayload(
        album: AlbumEntity,
        trackIds: List<String>
    ) = buildJsonObject {
        put("name", album.name)
        put("description", album.description)
        put("media_type", album.mediaType)

        put("track_ids", buildJsonArray {
            trackIds.forEach { add(JsonPrimitive(it)) }
        })
    }

    override suspend fun renameTrack(
        trackId: String,
        newTitle: String,
        actorRole: String?,
        actorUserId: String
    ): Result<Track> = withContext(Dispatchers.IO) {
        if (!isAllowedTabRole(actorRole)) {
            return@withContext Result.failure(IllegalAccessException(MediaError.PermissionDenied().detail))
        }

        val cleanTitle = newTitle.trim()
        if (cleanTitle.isEmpty()) {
            return@withContext Result.failure(IllegalArgumentException("Track title cannot be empty."))
        }

        val existing = dao.getTrackById(trackId)
            ?: return@withContext Result.failure(NoSuchElementException("Track not found"))

        if (existing.deletedAt != null) {
            return@withContext Result.failure(IllegalStateException("Cannot rename a deleted track."))
        }

        val now = formatIsoUtcNow()
        val updatedEntity = existing.copy(
            title = cleanTitle,
            revision = existing.revision + 1L,
            updatedAt = now
        )

        dao.updateTrack(updatedEntity)

        val storage = storageManager.checkStorageAvailability()
        if (storage is StorageAvailability.Available) {
            writeLocalMetaJson(storageManager.metaJsonFileForTrack(storage.libraryRootDir, trackId), updatedEntity)
        }

        syncOutbox.enqueueOperation(
            opType = "TRACK_RENAME",
            entityType = "track",
            entityId = trackId,
            payloadJson = json.encodeToString(
                mapOf(
                    "trackId" to trackId,
                    "deviceId" to canonicalDeviceId,
                    "title" to cleanTitle,
                    "revision" to updatedEntity.revision.toString(),
                    "renamedBy" to actorUserId
                )
            )
        )

        val mapped = getTrack(trackId) ?: mapTrack(updatedEntity)
        Result.success(mapped)
    }

    override fun observeTracks(mediaType: MediaType?): Flow<List<Track>> {
        val sourceFlow = if (mediaType == null) {
            dao.observeActiveTracks()
        } else {
            dao.observeActiveTracksByType(mediaType.wireValue)
        }
        return sourceFlow.map { entities -> entities.map { mapTrack(it) } }
    }

    override fun observeAlbums(mediaType: MediaType?): Flow<List<Album>> {
        val sourceFlow = if (mediaType == null) {
            dao.observeActiveAlbums()
        } else {
            dao.observeActiveAlbumsByType(mediaType.wireValue)
        }
        return sourceFlow.map { entities -> entities.map { mapAlbum(it) } }
    }

    override suspend fun getTrack(trackId: String): Track? = withContext(Dispatchers.IO) {
        dao.getTrackById(trackId)?.let { mapTrack(it) }
    }

    override suspend fun getAlbum(albumId: String): Album? = withContext(Dispatchers.IO) {
        dao.getAlbumById(albumId)?.let { mapAlbum(it) }
    }

    override suspend fun getTrackByCloudId(cloudTrackId: String): Track? =
        withContext(Dispatchers.IO) {
            dao.getTrackByCloudId(cloudTrackId)
                ?.takeIf { it.deletedAt == null }
                ?.let { mapTrack(it) }
        }

    override suspend fun getAlbumByCloudId(cloudAlbumId: String): Album? =
        withContext(Dispatchers.IO) {
            dao.getAlbumByCloudId(cloudAlbumId)
                ?.takeIf { it.deletedAt == null }
                ?.let { mapAlbum(it) }
        }

    override suspend fun listTracks(mediaType: MediaType?): List<Track> = withContext(Dispatchers.IO) {
        val entities = if (mediaType == null) {
            dao.observeActiveTracks().first()
        } else {
            dao.observeActiveTracksByType(mediaType.wireValue).first()
        }
        entities.map { mapTrack(it) }
    }

    override suspend fun listAlbums(mediaType: MediaType?): List<Album> = withContext(Dispatchers.IO) {
        val entities = if (mediaType == null) {
            dao.observeActiveAlbums().first()
        } else {
            dao.observeActiveAlbumsByType(mediaType.wireValue).first()
        }
        entities.map { mapAlbum(it) }
    }

    override suspend fun getLyrics(trackId: String, language: String): LyricsEntry? = withContext(Dispatchers.IO) {
        val normalized = when (val res = Bcp47LanguageValidator.validateAndNormalize(language)) {
            is LanguageValidationResult.Valid -> res.normalizedTag
            is LanguageValidationResult.Invalid -> language.trim().lowercase(Locale.ROOT)
        }
        dao.getLyricsForTrackAndLang(trackId, normalized)?.let { mapLyrics(it) }
    }

    override suspend fun getLocalMedia(trackId: String): LocalMediaResult = withContext(Dispatchers.IO) {
        val entity = dao.getTrackById(trackId)
            ?: return@withContext LocalMediaResult.NotFound(trackId)

        if (entity.deletedAt != null || entity.localState == LocalFileState.PENDING_DELETE.wireValue) {
            return@withContext LocalMediaResult.NotFound(trackId)
        }

        if (entity.localState == LocalFileState.NOT_DOWNLOADED.wireValue) {
            return@withContext LocalMediaResult.NotDownloaded(trackId)
        }

        val availability = storageManager.checkStorageAvailability()
        if (availability !is StorageAvailability.Available) {
            return@withContext LocalMediaResult.StorageUnavailable(
                (availability as StorageAvailability.Unavailable).detail
            )
        }

        val format = MediaFormat.fromExtensionOrMime(entity.format, null)
            ?: return@withContext LocalMediaResult.VerificationFailed(trackId, "Unsupported format")

        val expectedFile = storageManager.mediaFileForTrack(availability.libraryRootDir, trackId, format)
        if (!expectedFile.exists() || !expectedFile.isFile) {
            return@withContext LocalMediaResult.FileMissing(trackId)
        }

        val actualSha = hashingService.computeSha256(expectedFile)
        val expectedHash = entity.verifiedSha256 ?: entity.sha256
        if (!actualSha.equals(expectedHash, ignoreCase = true) || expectedFile.length() != entity.sizeBytes) {
            return@withContext LocalMediaResult.VerificationFailed(
                trackId = trackId,
                reason = "SHA-256 or file size mismatch on local media"
            )
        }

        LocalMediaResult.Playable(
            trackId = trackId,
            mediaType = format.mediaType,
            localFile = expectedFile,
            sha256 = actualSha
        )
    }

    override suspend fun stageAndImportMedia(
        source: StagedSource,
        actorRole: String?,
        actorUserId: String,
        customTitle: String?,
        duplicateAction: DuplicateAction?
    ): ImportOutcome = withContext(Dispatchers.IO) {
        if (!isAllowedTabRole(actorRole)) {
            return@withContext ImportOutcome.Failed(MediaError.PermissionDenied())
        }

        val ext = source.displayName.substringAfterLast('.', missingDelimiterValue = "")
        val format = MediaFormat.fromExtensionOrMime(ext, source.mimeType)
            ?: return@withContext ImportOutcome.Failed(
                MediaError.UnsupportedFile("Accepted formats: .mp3, .wav, .mp4")
            )

        if (source.sizeBytes > MAX_MEDIA_FILE_BYTES) {
            return@withContext ImportOutcome.Failed(
                MediaError.FileTooLarge(sizeBytes = source.sizeBytes)
            )
        }

        val storage = storageManager.checkStorageAvailability()
        if (storage !is StorageAvailability.Available) {
            return@withContext ImportOutcome.Failed(
                MediaError.StorageUnavailable((storage as StorageAvailability.Unavailable).detail)
            )
        }

        if (!storageManager.hasSufficientReserve(storage.freeBytes, source.sizeBytes)) {
            return@withContext ImportOutcome.Failed(
                MediaError.InsufficientStorage(
                    requiredBytes = storageManager.requiredBytesForImport(source.sizeBytes),
                    availableBytes = storage.freeBytes
                )
            )
        }

        val tempDir = File(storage.stagingRootDir, "import_${idGenerator.newId()}")
        val tempFile = File(tempDir, "staged.${format.extension}")

        try {
            if (!tempDir.mkdirs() && !tempDir.exists()) {
                return@withContext ImportOutcome.Failed(
                    MediaError.CopyInterrupted("Failed to create temporary staging directory.")
                )
            }

            val input = source.openStream()
                ?: return@withContext ImportOutcome.Failed(
                    MediaError.CopyInterrupted("Unable to open selected content stream.")
                )

            input.use { stream ->
                tempFile.outputStream().use { out ->
                    val buffer = ByteArray(64 * 1024)
                    var totalCopied = 0L
                    var read = stream.read(buffer)
                    while (read >= 0) {
                        if (read > 0) {
                            totalCopied += read
                            if (totalCopied > MAX_MEDIA_FILE_BYTES) {
                                return@withContext ImportOutcome.Failed(
                                    MediaError.FileTooLarge(sizeBytes = totalCopied)
                                )
                            }
                            out.write(buffer, 0, read)
                        }
                        read = stream.read(buffer)
                    }
                    out.flush()
                }
            }

            val actualSize = tempFile.length()
            val sha256 = hashingService.computeSha256(tempFile)

            val existingMatches = dao.findActiveTracksBySha256(sha256)
            if (existingMatches.isNotEmpty()) {
                val existingMapped = mapTrack(existingMatches.first())
                when (duplicateAction) {
                    null -> {
                        return@withContext ImportOutcome.DuplicateFound(
                            existingTrack = existingMapped,
                            candidateSha256 = sha256,
                            displayName = source.displayName,
                            sizeBytes = actualSize
                        )
                    }
                    DuplicateAction.SKIP -> {
                        return@withContext ImportOutcome.Skipped(
                            "Skipped duplicate file matching track '${existingMapped.title}'."
                        )
                    }
                    DuplicateAction.IMPORT_AS_NEW -> Unit
                }
            }

            val metaInfo: MediaMetadataInfo = metadataReader.readMetadata(tempFile)
            val resolvedTitle = customTitle?.trim()?.takeIf { it.isNotEmpty() }
                ?: metaInfo.extractedTitle
                ?: source.displayName.substringBeforeLast('.').ifBlank { "Untitled Media" }

            val trackId = idGenerator.newId()
            val finalTrackDir = storageManager.trackDirectory(storage.libraryRootDir, trackId)
            val finalMediaFile = storageManager.mediaFileForTrack(storage.libraryRootDir, trackId, format)

            if (!finalTrackDir.mkdirs() && !finalTrackDir.exists()) {
                return@withContext ImportOutcome.Failed(
                    MediaError.CopyInterrupted("Failed to create track directory on microSD.")
                )
            }

            if (!tempFile.renameTo(finalMediaFile)) {
                tempFile.copyTo(finalMediaFile, overwrite = true)
            }

            val verifiedSha = hashingService.computeSha256(finalMediaFile)
            if (!verifiedSha.equals(sha256, ignoreCase = true) || finalMediaFile.length() != actualSize) {
                runCatching { finalTrackDir.deleteRecursively() }
                return@withContext ImportOutcome.Failed(
                    MediaError.HashMismatch(expectedSha256 = sha256, actualSha256 = verifiedSha)
                )
            }

            val now = formatIsoUtcNow()
            val relPath = storageManager.relativeTrackPath(trackId, finalMediaFile.name)

            val entity = TrackEntity(
                id = trackId,
                deviceId = canonicalDeviceId,
                mediaType = format.mediaType.wireValue,
                title = resolvedTitle,
                voiceAliasesJson = "[]",
                format = format.extension,
                sizeBytes = actualSize,
                durationMs = metaInfo.durationMs,
                sha256 = verifiedSha,
                state = CloudTrackState.PENDING_TRANSFER.wireValue,
                revision = 1L,
                createdBy = actorUserId,
                deletedAt = null,
                createdAt = now,
                updatedAt = now,
                localFilePath = relPath,
                localState = LocalFileState.AVAILABLE.wireValue,
                verifiedSha256 = verifiedSha,
                verifiedSizeBytes = actualSize,
                localImportedAt = now,
                lastVerifiedAt = now,
                lastError = null
            )

            dao.upsertTrack(entity)
            writeLocalMetaJson(storageManager.metaJsonFileForTrack(storage.libraryRootDir, trackId), entity)

            val opId = syncOutbox.enqueueOperation(
                opType = "TRACK_IMPORT",
                entityType = "track",
                entityId = trackId,
                payloadJson = json.encodeToString(
                    mapOf(
                        "trackId" to trackId,
                        "deviceId" to canonicalDeviceId,
                        "mediaType" to format.mediaType.wireValue,
                        "format" to format.extension,
                        "sha256" to verifiedSha,
                        "sizeBytes" to actualSize.toString()
                    )
                )
            )

            val created = getTrack(trackId) ?: mapTrack(entity)
            ImportOutcome.Imported(track = created, opId = opId)
        } catch (t: Throwable) {
            ImportOutcome.Failed(
                MediaError.CopyInterrupted(t.message ?: "Interrupted while importing media.")
            )
        } finally {
            runCatching {
                if (tempDir.exists()) tempDir.deleteRecursively()
            }
        }
    }

    override suspend fun attachLyrics(
        trackId: String,
        rawFilename: String,
        rawLanguageTag: String,
        contentBytes: ByteArray,
        actorRole: String?,
        actorUserId: String
    ): Result<LyricsEntry> = withContext(Dispatchers.IO) {
        if (!isAllowedTabRole(actorRole)) {
            return@withContext Result.failure(IllegalAccessException(MediaError.PermissionDenied().detail))
        }

        val track = dao.getTrackById(trackId)
            ?: return@withContext Result.failure(NoSuchElementException("Track not found"))

        if (track.mediaType != MediaType.AUDIO.wireValue) {
            return@withContext Result.failure(IllegalArgumentException(MediaError.LyricsNotAllowedForVideo().detail))
        }

        val langRes = Bcp47LanguageValidator.validateAndNormalize(rawLanguageTag)
        if (langRes !is LanguageValidationResult.Valid) {
            val message = when (langRes) {
                is LanguageValidationResult.Invalid -> langRes.reason
                is LanguageValidationResult.Valid -> "Invalid language tag"
            }
            return@withContext Result.failure(IllegalArgumentException(message))
        }

        val existingForTrack = dao.getLyricsForTrack(trackId)
        val replacingSameLang = existingForTrack.any { it.lang == langRes.normalizedTag }
        if (!replacingSameLang && existingForTrack.size >= 3) {
            return@withContext Result.failure(IllegalStateException("A track may have at most 3 lyrics files."))
        }

        val storage = storageManager.checkStorageAvailability()
        if (storage !is StorageAvailability.Available) {
            return@withContext Result.failure(IllegalStateException("STORAGE_UNAVAILABLE"))
        }

        val ext = rawFilename.substringAfterLast('.', missingDelimiterValue = "txt")
            .lowercase(Locale.ROOT)
            .let { if (it == "md") "md" else "txt" }

        val targetFile = storageManager.lyricsFileForTrack(
            libraryRootDir = storage.libraryRootDir,
            trackId = trackId,
            normalizedLang = langRes.normalizedTag,
            ext = ext
        )
        targetFile.parentFile?.mkdirs()
        targetFile.writeBytes(contentBytes)
        val sha = hashingService.computeSha256(targetFile)
        val now = formatIsoUtcNow()

        val lyricsId = existingForTrack.firstOrNull { it.lang == langRes.normalizedTag }?.id ?: idGenerator.newId()
        val relPath = storageManager.relativeTrackPath(trackId, targetFile.name)

        val lyricsEntity = LyricsEntity(
            id = lyricsId,
            trackId = trackId,
            lang = langRes.normalizedTag,
            filename = targetFile.name,
            sha256 = sha,
            localFilePath = relPath,
            createdAt = now,
            updatedAt = now
        )
        dao.upsertLyrics(lyricsEntity)

        Result.success(mapLyrics(lyricsEntity))
    }

    override suspend fun createAlbum(
        name: String,
        description: String,
        mediaType: MediaType,
        initialTrackIds: List<String>,
        actorRole: String?,
        actorUserId: String
    ): Result<Album> = withContext(Dispatchers.IO) {
        if (!isAllowedTabRole(actorRole)) {
            return@withContext Result.failure(IllegalAccessException(MediaError.PermissionDenied().detail))
        }
        val cleanName = name.trim()
        if (cleanName.isEmpty()) {
            return@withContext Result.failure(IllegalArgumentException("Album name is required."))
        }

        val distinctTrackIds = initialTrackIds.distinct()
        for (tid in distinctTrackIds) {
            val track = dao.getTrackById(tid)
                ?: return@withContext Result.failure(NoSuchElementException("Track $tid not found"))
            if (track.mediaType != mediaType.wireValue) {
                return@withContext Result.failure(
                    IllegalArgumentException("Cannot mix ${track.mediaType} track into ${mediaType.wireValue} album.")
                )
            }
        }

        val now = formatIsoUtcNow()
        val albumId = idGenerator.newId()
        val albumEntity = AlbumEntity(
            id = albumId,
            deviceId = canonicalDeviceId,
            name = cleanName,
            description = description.trim(),
            mediaType = mediaType.wireValue,
            revision = 1L,
            createdBy = actorUserId,
            deletedAt = null,
            createdAt = now,
            updatedAt = now
        )
        dao.upsertAlbum(albumEntity)
        dao.replaceAlbumOrder(albumId, distinctTrackIds)

        syncOutbox.enqueueOperation(
            opType = "ALBUM_CREATE",
            entityType = "album",
            entityId = albumId,
            payloadJson = json.encodeToString(
                albumSnapshotPayload(
                    album = albumEntity,
                    trackIds = distinctTrackIds
                )
            )
        )

        Result.success(mapAlbum(albumEntity))
    }

    override suspend fun updateAlbum(
        albumId: String,
        name: String,
        description: String,
        actorRole: String?
    ): Result<Album> = withContext(Dispatchers.IO) {
        if (!isAllowedTabRole(actorRole)) {
            return@withContext Result.failure(IllegalAccessException(MediaError.PermissionDenied().detail))
        }
        val existing = dao.getAlbumById(albumId)
            ?: return@withContext Result.failure(NoSuchElementException("Album not found"))
        val cleanName = name.trim().ifEmpty { existing.name }
        val updated = existing.copy(
            name = cleanName,
            description = description.trim(),
            revision = existing.revision + 1L,
            updatedAt = formatIsoUtcNow()
        )
        dao.upsertAlbum(updated)
        syncOutbox.enqueueOperation(
            opType = "ALBUM_UPSERT",
            entityType = "album",
            entityId = albumId,
            payloadJson = json.encodeToString(
                albumSnapshotPayload(
                    album = updated,
                    trackIds = dao.getAlbumTracksOrdered(albumId)
                        .map { it.trackId }
                )
            )
        )
        Result.success(mapAlbum(updated))
    }

    override suspend fun setAlbumTracks(
        albumId: String,
        orderedTrackIds: List<String>,
        actorRole: String?
    ): Result<Album> = withContext(Dispatchers.IO) {
        if (!isAllowedTabRole(actorRole)) {
            return@withContext Result.failure(IllegalAccessException(MediaError.PermissionDenied().detail))
        }
        val album = dao.getAlbumById(albumId)
            ?: return@withContext Result.failure(NoSuchElementException("Album not found"))

        val distinctIds = orderedTrackIds.distinct()
        for (tid in distinctIds) {
            val track = dao.getTrackById(tid)
                ?: return@withContext Result.failure(NoSuchElementException("Track $tid not found"))
            if (track.mediaType != album.mediaType) {
                return@withContext Result.failure(
                    IllegalArgumentException("Audio and video tracks cannot be mixed in an album.")
                )
            }
        }

        dao.replaceAlbumOrder(albumId, distinctIds)
        val updated = album.copy(
            revision = album.revision + 1L,
            updatedAt = formatIsoUtcNow()
        )
        dao.upsertAlbum(updated)

        syncOutbox.enqueueOperation(
            opType = "ALBUM_UPSERT",
            entityType = "album",
            entityId = albumId,
            payloadJson = json.encodeToString(
                albumSnapshotPayload(
                    album = updated,
                    trackIds = distinctIds
                )
            )
        )

        Result.success(mapAlbum(updated))
    }

    override suspend fun deleteAlbum(
        albumId: String,
        actorRole: String?,
        actorUserId: String
    ): Result<Unit> = withContext(Dispatchers.IO) {
        if (!isAllowedTabRole(actorRole)) {
            return@withContext Result.failure(IllegalAccessException(MediaError.PermissionDenied().detail))
        }
        val existing = dao.getAlbumById(albumId)
            ?: return@withContext Result.failure(NoSuchElementException("Album not found"))

        val now = formatIsoUtcNow()
        dao.upsertAlbum(
            existing.copy(
                deletedAt = now,
                updatedAt = now
            )
        )
        dao.clearAlbumTracks(albumId)

        syncOutbox.enqueueOperation(
            opType = "ALBUM_DELETE",
            entityType = "album",
            entityId = albumId,
            payloadJson = json.encodeToString(mapOf("albumId" to albumId, "deletedBy" to actorUserId))
        )
        Result.success(Unit)
    }

    override suspend fun deleteTrack(
        trackId: String,
        actorRole: String?,
        actorUserId: String
    ): Result<Unit> = withContext(Dispatchers.IO) {
        if (!isAllowedTabRole(actorRole)) {
            return@withContext Result.failure(IllegalAccessException(MediaError.PermissionDenied().detail))
        }
        val existing = dao.getTrackById(trackId)
            ?: return@withContext Result.failure(NoSuchElementException("Track not found"))

        val now = formatIsoUtcNow()
        dao.updateTrack(
            existing.copy(
                state = CloudTrackState.PENDING_DELETE.wireValue,
                localState = LocalFileState.PENDING_DELETE.wireValue,
                deletedAt = now,
                updatedAt = now
            )
        )

        val storage = storageManager.checkStorageAvailability()
        if (storage is StorageAvailability.Available) {
            runCatching {
                storageManager.trackDirectory(storage.libraryRootDir, trackId).deleteRecursively()
            }
        }

        syncOutbox.enqueueOperation(
            opType = "TRACK_DELETE",
            entityType = "track",
            entityId = trackId,
            payloadJson = json.encodeToString(mapOf("trackId" to trackId, "deletedBy" to actorUserId))
        )
        Result.success(Unit)
    }

    private fun writeLocalMetaJson(target: File, entity: TrackEntity) {
        runCatching {
            val payload = mapOf(
                "schemaVersion" to "1",
                "trackId" to entity.id,
                "deviceId" to entity.deviceId,
                "mediaType" to entity.mediaType,
                "format" to entity.format,
                "sha256" to entity.sha256,
                "sizeBytes" to entity.sizeBytes.toString(),
                "durationMs" to entity.durationMs.toString(),
                "updatedAt" to entity.updatedAt
            )
            target.writeText(json.encodeToString(payload))
        }
    }

    private suspend fun mapTrack(entity: TrackEntity): Track {
        val lyrics = dao.getLyricsForTrack(entity.id).map { mapLyrics(it) }
        val aliases = runCatching {
            json.decodeFromString<List<String>>(entity.voiceAliasesJson)
        }.getOrDefault(emptyList())

        return Track(
            id = entity.id,
            deviceId = entity.deviceId,
            mediaType = MediaType.fromWire(entity.mediaType) ?: MediaType.AUDIO,
            title = entity.title,
            voiceAliases = aliases,
            format = MediaFormat.fromExtensionOrMime(entity.format, null) ?: MediaFormat.MP3,
            sizeBytes = entity.sizeBytes,
            durationMs = entity.durationMs,
            sha256 = entity.sha256,
            lyrics = lyrics,
            state = CloudTrackState.fromWire(entity.state),
            revision = entity.revision,
            createdBy = entity.createdBy,
            deletedAt = entity.deletedAt,
            createdAt = entity.createdAt,
            updatedAt = entity.updatedAt,
            localFilePath = entity.localFilePath,
            localState = LocalFileState.fromWire(entity.localState),
            verifiedSha256 = entity.verifiedSha256,
            verifiedSizeBytes = entity.verifiedSizeBytes,
            localImportedAt = entity.localImportedAt,
            lastVerifiedAt = entity.lastVerifiedAt,
            lastError = entity.lastError
        )
    }

    private suspend fun mapAlbum(entity: AlbumEntity): Album {
        val orderedIds = dao.getAlbumTracksOrdered(entity.id).map { it.trackId }
        return Album(
            id = entity.id,
            deviceId = entity.deviceId,
            name = entity.name,
            description = entity.description,
            mediaType = MediaType.fromWire(entity.mediaType) ?: MediaType.AUDIO,
            trackIds = orderedIds,
            revision = entity.revision,
            createdBy = entity.createdBy,
            deletedAt = entity.deletedAt,
            createdAt = entity.createdAt,
            updatedAt = entity.updatedAt
        )
    }

    private fun mapLyrics(entity: LyricsEntity): LyricsEntry {
        return LyricsEntry(
            id = entity.id,
            trackId = entity.trackId,
            lang = entity.lang,
            filename = entity.filename,
            sha256 = entity.sha256,
            localFilePath = entity.localFilePath
        )
    }

    companion object {
        fun buildStagedSourceFromUri(context: Context, uri: Uri): StagedSource? {
            val resolver = context.contentResolver
            var name = uri.lastPathSegment ?: "media_file"
            var size = 0L

            resolver.query(uri, null, null, null, null)?.use { cursor ->
                val nameIdx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                val sizeIdx = cursor.getColumnIndex(OpenableColumns.SIZE)
                if (cursor.moveToFirst()) {
                    if (nameIdx >= 0 && !cursor.isNull(nameIdx)) {
                        name = cursor.getString(nameIdx)
                    }
                    if (sizeIdx >= 0 && !cursor.isNull(sizeIdx)) {
                        size = cursor.getLong(sizeIdx)
                    }
                }
            }

            if (size <= 0L) {
                size = resolver.openFileDescriptor(uri, "r")?.use { pfd ->
                    pfd.statSize.coerceAtLeast(0L)
                } ?: 0L
            }

            val mimeType = resolver.getType(uri)
            return StagedSource(
                displayName = name,
                sizeBytes = size,
                mimeType = mimeType,
                openStream = { resolver.openInputStream(uri) }
            )
        }
    }
}