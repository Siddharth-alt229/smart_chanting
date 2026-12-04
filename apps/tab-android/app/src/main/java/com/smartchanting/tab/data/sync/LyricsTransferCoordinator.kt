package com.smartchanting.tab.data.sync

import com.smartchanting.tab.data.AuthRepository
import com.smartchanting.tab.data.RefreshOutcome
import com.smartchanting.tab.data.database.LyricsTransferJobEntity
import com.smartchanting.tab.data.database.MediaDao
import com.smartchanting.tab.data.repository.SyncOutboxSink
import com.smartchanting.tab.media.id.IdGenerator
import com.smartchanting.tab.media.storage.HashingService
import com.smartchanting.tab.media.storage.MediaStorageManager
import com.smartchanting.tab.media.storage.StorageAvailability
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import java.io.File
import kotlinx.serialization.decodeFromString

@Serializable
data class CloudLyricsMetadata(
    val lang: String,
    val filename: String,
    val sha256: String
)

@Serializable
private data class LyricsUploadFile(
    val lang: String,
    val filename: String,
    val sha256: String,
    val relativePath: String
)

private fun resolveLyricsFile(
    libraryRootDir: File,
    relativePath: String
): File {
    val root = libraryRootDir.canonicalFile

    val normalizedPath = relativePath
        .replace('\\', '/')
        .removePrefix("library/")

    val file = File(root, normalizedPath).canonicalFile

    require(
        file.toPath().startsWith(root.toPath()) &&
                file != root
    ) {
        "Lyrics path escapes the library directory."
    }

    return file
}
class LyricsTransferCoordinator(
    private val dao: MediaDao,
    private val storageManager: MediaStorageManager,
    private val hashingService: HashingService,
    private val api: CloudMediaApiClient,
    private val authRepository: AuthRepository,
    private val outbox: SyncOutboxSink,
    private val idGenerator: IdGenerator
) {
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    /**
     * Synchronizes the current complete local lyrics state for a registered
     * audio track. If the track has not registered yet, it is deliberately
     * left untouched; the sync engine must call this again after registration.
     */
    suspend fun syncTrack(trackId: String) {
        val track = dao.getTrackById(trackId) ?: return
        val cloudTrackId = track.cloudTrackId ?: return
        if (track.deletedAt != null || track.mediaType != "audio") return

        val existingJob = dao.getLatestLyricsTransferJob(trackId)
        if (existingJob?.state == STATE_QUEUED) return

        val desired = dao.getLyricsForTrack(trackId)
            .sortedBy { it.lang }
            .map {
                CloudLyricsMetadata(
                    lang = it.lang,
                    filename = it.filename,
                    sha256 = it.sha256
                )
            }

        val changed = dao.getLyricsForTrack(trackId)
            .filter { it.cloudSha256 != it.sha256 || it.cloudFilename != it.filename }

        // No upload is necessary when every current entry is already cloud-backed.
        if (changed.isEmpty()) return

        val storage = storageManager.checkStorageAvailability()
        if (storage !is StorageAvailability.Available) {
            throw IllegalStateException("Removable microSD card is unavailable.")
        }

        val uploadFiles = changed.map { entry ->
            val file = resolveLyricsFile(storage.libraryRootDir, entry.localFilePath)
            require(file.isFile) { "Local lyrics file is missing: ${entry.filename}" }

            val actualSha = hashingService.computeSha256(file)
            require(actualSha.equals(entry.sha256, ignoreCase = true)) {
                "Lyrics file changed unexpectedly: ${entry.filename}"
            }

            LyricsUploadFile(
                lang = entry.lang,
                filename = entry.filename,
                sha256 = actualSha,
                relativePath = entry.localFilePath
            )
        }

        // Reuse the existing logical operation ID if recovering an interrupted job.
        val job = existingJob ?: run {
            val now = java.time.Instant.now().toString()
            LyricsTransferJobEntity(
                jobId = idGenerator.newId(),
                trackId = trackId,
                cloudTrackId = cloudTrackId,
                opId = idGenerator.newId(),
                desiredLyricsJson = json.encodeToString(desired),
                uploadFilesJson = json.encodeToString(uploadFiles),
                state = STATE_PREPARING,
                createdAt = now,
                updatedAt = now
            ).also { dao.upsertLyricsTransferJob(it) }
        }

        // If complete already succeeded, do not upload again; enqueue the same op.
        if (job.state == STATE_TRANSFER_READY) {
            enqueueLyricsUpdate(job, transferId = job.transferId)
            return
        }

        val files = json.decodeFromString<List<LyricsUploadFile>>(job.uploadFilesJson)
        require(files.isNotEmpty() && files.size <= 3)

        val accessToken = obtainAccessToken()
        val transfer = api.createLyricsTransfer(
            trackId = job.cloudTrackId,
            files = files.map { file ->
                val localFile = resolveLyricsFile(
                    storage.libraryRootDir,
                    file.relativePath
                )

                require(localFile.exists() && localFile.isFile) {
                    "Lyrics file not found: ${file.filename}"
                }

                LyricsTransferFileRequest(
                    lang = file.lang,
                    filename = file.filename,
                    sizeBytes = localFile.length(),
                    sha256 = file.sha256
                )
            },
            accessToken = accessToken
        )

        val now = java.time.Instant.now().toString()
        dao.updateLyricsTransferJob(
            jobId = job.jobId,
            state = STATE_UPLOADING,
            transferId = transfer.transferId,
            expiresAt = transfer.expiresAt,
            updatedAt = now
        )

        val signatures = transfer.uploads.associateBy { it.lang to it.filename }
        require(signatures.size == files.size) {
            "Cloud service returned an incomplete lyrics upload signature list."
        }

        for (item in files) {
            val signature = signatures[item.lang to item.filename]
                ?: error("Missing upload signature for ${item.filename}")

        val file = resolveLyricsFile(
            storage.libraryRootDir,
            item.relativePath
        )

        require(file.isFile) {
            "Local lyrics file is missing: ${item.filename}"
        }

        api.uploadLyricsFile(signature, file)
        }

        val completion = api.completeLyricsTransfer(
            transferId = transfer.transferId,
            accessToken = accessToken
        )
        require(completion.status == "ready") {
            "Cloud lyrics transfer did not become ready."
        }

        dao.updateLyricsTransferJob(
            jobId = job.jobId,
            state = STATE_TRANSFER_READY,
            transferId = transfer.transferId,
            expiresAt = transfer.expiresAt,
            updatedAt = java.time.Instant.now().toString()
        )

        enqueueLyricsUpdate(
            job.copy(
                state = STATE_TRANSFER_READY,
                transferId = transfer.transferId,
                expiresAt = transfer.expiresAt
            ),
            transferId = transfer.transferId
        )
    }

    private suspend fun enqueueLyricsUpdate(
        job: LyricsTransferJobEntity,
        transferId: String?
    ) {
        val lyrics = json.decodeFromString<List<CloudLyricsMetadata>>(
            job.desiredLyricsJson
        )

        val payload = buildString {
            append("{")
            append("\"track_id\":")
            append(json.encodeToString(job.cloudTrackId))
            append(",\"lyrics\":")
            append(json.encodeToString(lyrics))
            if (transferId != null) {
                append(",\"transfer_id\":")
                append(json.encodeToString(transferId))
            }
            append("}")
        }

        // The outbox preserves this op_id across retries.
        outbox.enqueueOperation(
            opType = "TRACK_LYRICS_UPDATE",
            entityType = "track",
            entityId = job.trackId,
            payloadJson = payload,
            opId = job.opId
        )

        dao.updateLyricsTransferJob(
            jobId = job.jobId,
            state = STATE_QUEUED,
            transferId = transferId,
            expiresAt = job.expiresAt,
            updatedAt = java.time.Instant.now().toString()
        )
    }

    private suspend fun obtainAccessToken(): String {
        return when (val result = authRepository.refreshAccessToken()) {
            is RefreshOutcome.Refreshed -> result.accessToken
            is RefreshOutcome.TransientFailure ->
                throw result.error
            RefreshOutcome.SessionDead ->
                throw IllegalStateException("Tablet session has expired.")
            RefreshOutcome.DeviceDeleted ->
                throw IllegalStateException("This tablet has been removed from the account.")
        }
    }

    companion object {
        private const val STATE_PREPARING = "PREPARING"
        private const val STATE_UPLOADING = "UPLOADING"
        private const val STATE_TRANSFER_READY = "TRANSFER_READY"
        private const val STATE_QUEUED = "QUEUED"
    }
}