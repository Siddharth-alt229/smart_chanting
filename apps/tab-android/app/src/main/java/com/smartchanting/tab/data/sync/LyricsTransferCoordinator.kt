package com.smartchanting.tab.data.sync

import com.smartchanting.tab.data.AuthRepository
import com.smartchanting.tab.data.RefreshOutcome
import com.smartchanting.tab.data.database.CloudLyricsStateRow
import com.smartchanting.tab.data.database.LyricsTransferJobEntity
import com.smartchanting.tab.data.database.MediaDao
import com.smartchanting.tab.data.repository.SyncOutboxSink
import com.smartchanting.tab.media.id.IdGenerator
import com.smartchanting.tab.media.storage.HashingService
import com.smartchanting.tab.media.storage.MediaStorageManager
import com.smartchanting.tab.media.storage.StorageAvailability
import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.time.Instant

@Serializable
data class CloudLyricsMetadata(
    val lang: String,
    val filename: String,
    val sha256: String
)

enum class LyricsRebuildResult {
    REBUILT,
    LIMIT_REACHED,
    NOT_FOUND
}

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

    val normalizedPath = relativePath.replace('\\', '/')

    require(normalizedPath.startsWith("library/")) {
        "Invalid lyrics file path."
    }

    val file = File(
        root,
        normalizedPath.removePrefix("library/")
    ).canonicalFile

    require(
        file != root &&
                file.toPath().startsWith(root.toPath())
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
     * Call after a local lyrics change, or after a track receives its
     * cloudTrackId. Unregistered tracks are deliberately left untouched.
     */

    suspend fun rebuildFailedQueuedOperation(
        failedOpId: String,
        cloudTrackId: String
    ): LyricsRebuildResult {
        val job = dao.getLyricsTransferJobByOpId(failedOpId)
            ?: return LyricsRebuildResult.NOT_FOUND

        if (
            job.state != STATE_QUEUED ||
            job.cloudTrackId != cloudTrackId
        ) {
            return LyricsRebuildResult.NOT_FOUND
        }

        if (job.rebuildAttempts >= MAX_AUTOMATIC_REBUILDS) {
            return LyricsRebuildResult.LIMIT_REACHED
        }

        val track = dao.getTrackById(job.trackId)
            ?: return LyricsRebuildResult.NOT_FOUND

        val accessToken = obtainAccessToken()

        val cloudTrack = api.getDeviceTracks(
            deviceId = track.deviceId,
            accessToken = accessToken
        ).tracks.firstOrNull { it.id == cloudTrackId }
            ?: return LyricsRebuildResult.NOT_FOUND

        // Use the latest server state, not tracks.cloudLyricsJson.
        val cloudBaseline = cloudTrack.lyrics.sortedBy { it.lang }

        val localEntries = dao.getLyricsForTrack(job.trackId)
            .sortedBy { it.lang }

        val desired = localEntries.map {
            CloudLyricsMetadata(
                lang = it.lang,
                filename = it.filename,
                sha256 = it.sha256
            )
        }

        val desiredJson = json.encodeToString(desired)
        val baselineByLang = cloudBaseline.associateBy { it.lang }

        // Upload only local files that differ from the current cloud state.
        // Removals are represented by their absence from the complete desired list.
        val entriesToUpload = localEntries.filter { entry ->
            val current = CloudLyricsMetadata(
                lang = entry.lang,
                filename = entry.filename,
                sha256 = entry.sha256
            )

            baselineByLang[entry.lang] != current
        }

        val uploadFiles = if (entriesToUpload.isEmpty()) {
            emptyList()
        } else {
            val storage = storageManager.checkStorageAvailability()

            if (storage !is StorageAvailability.Available) {
                throw IllegalStateException(
                    "Removable microSD card is unavailable."
                )
            }

            entriesToUpload.map { entry ->
                val file = resolveLyricsFile(
                    storage.libraryRootDir,
                    entry.localFilePath
                )

                require(file.isFile) {
                    "Local lyrics file is missing: ${entry.filename}"
                }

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
        }

        require(uploadFiles.size <= 3)

        val uploadFilesJson = json.encodeToString(uploadFiles)

        var newTransferId: String? = null
        var newExpiresAt: String? = null

        // An empty upload list means this is a removal-only update.
        if (uploadFiles.isNotEmpty()) {
            val storage = storageManager.checkStorageAvailability()

            if (storage !is StorageAvailability.Available) {
                throw IllegalStateException(
                    "Removable microSD card is unavailable."
                )
            }

            val transfer = api.createLyricsTransfer(
                trackId = cloudTrackId,
                files = uploadFiles.map { item ->
                    val file = resolveLyricsFile(
                        storage.libraryRootDir,
                        item.relativePath
                    )

                    require(file.isFile) {
                        "Lyrics file not found: ${item.filename}"
                    }

                    val actualSha = hashingService.computeSha256(file)

                    require(actualSha.equals(item.sha256, ignoreCase = true)) {
                        "Lyrics file changed unexpectedly: ${item.filename}"
                    }

                    LyricsTransferFileRequest(
                        lang = item.lang,
                        filename = item.filename,
                        sizeBytes = file.length(),
                        sha256 = actualSha
                    )
                },
                accessToken = accessToken
            )

            val signatures = transfer.uploads.associateBy {
                it.lang to it.filename
            }

            require(signatures.size == uploadFiles.size) {
                "Cloud service returned an incomplete lyrics upload signature list."
            }

            for (item in uploadFiles) {
                val signature = signatures[item.lang to item.filename]
                    ?: error("Missing upload signature for ${item.filename}")

                val file = resolveLyricsFile(
                    storage.libraryRootDir,
                    item.relativePath
                )

                require(file.isFile) {
                    "Local lyrics file is missing: ${item.filename}"
                }

                val actualSha = hashingService.computeSha256(file)

                require(actualSha.equals(item.sha256, ignoreCase = true)) {
                    "Lyrics file changed unexpectedly: ${item.filename}"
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

            newTransferId = transfer.transferId
            newExpiresAt = transfer.expiresAt
        }

        val newOpId = idGenerator.newId()

        val payload = buildString {
            append("{")
            append("\"track_id\":")
            append(json.encodeToString(cloudTrackId))
            append(",\"lyrics\":")
            append(json.encodeToString(desired))

            if (newTransferId != null) {
                append(",\"transfer_id\":")
                append(json.encodeToString(newTransferId))
            }

            append("}")
        }

        // This is the commit point: the pending operation and its job are
        // replaced together, with the old operation's created_at unchanged.
        dao.replaceQueuedLyricsOperationAtomically(
            jobId = job.jobId,
            oldOpId = failedOpId,
            newOpId = newOpId,
            payloadJson = payload,
            desiredLyricsJson = desiredJson,
            uploadFilesJson = uploadFilesJson,
            transferId = newTransferId,
            expiresAt = newExpiresAt,
            rebuildAttempts = job.rebuildAttempts + 1,
            updatedAt = Instant.now().toString()
        )

        return LyricsRebuildResult.REBUILT
    }

    suspend fun syncTrack(trackId: String) {
        val track = dao.getTrackById(trackId) ?: return

        val cloudTrackId = track.cloudTrackId ?: return

        if (track.deletedAt != null || track.mediaType != "audio") {
            return
        }

        val existingJob = dao.getLatestLyricsTransferJob(trackId)

        // A queued operation must be acknowledged before a newer desired
        // state can be submitted for this track.
        if (existingJob?.state == STATE_QUEUED) {
            return
        }

        // A ready transfer already has a durable operation snapshot.
        // Always enqueue that exact operation before considering newer edits.
        if (existingJob?.state == STATE_TRANSFER_READY) {
            enqueueLyricsUpdate(
                existingJob,
                existingJob.transferId
            )
            return
        }

        val localEntries = dao.getLyricsForTrack(trackId)
            .sortedBy { it.lang }

        val desired = localEntries.map {
            CloudLyricsMetadata(
                lang = it.lang,
                filename = it.filename,
                sha256 = it.sha256
            )
        }

        val desiredJson = json.encodeToString(desired)

        // First determine whether the user actually changed the tablet's
// installed lyrics. A pending web update must not look like a local edit.
        val installedBaseline =
            json.decodeFromString<List<CloudLyricsMetadata>>(
                track.cloudLyricsJson
            ).sortedBy { it.lang }

        if (desired == installedBaseline) {
            if (
                existingJob != null &&
                existingJob.state != STATE_QUEUED &&
                existingJob.state != STATE_TRANSFER_READY &&
                existingJob.state != STATE_COMPLETE &&
                existingJob.state != STATE_IGNORED
            ) {
                dao.deleteLyricsTransferJob(existingJob.jobId)
            }
            return
        }

        val latestIncomingBaseline =
            dao.getLatestIncomingLyricsBaseline(cloudTrackId)

        val baselineJson =
            if (
                latestIncomingBaseline != null &&
                latestIncomingBaseline.revision >= track.cloudLyricsRevision
            ) {
                latestIncomingBaseline.lyricsJson
            } else {
                track.cloudLyricsJson
            }

        val cloudBaseline =
            json.decodeFromString<List<CloudLyricsMetadata>>(
                baselineJson
            ).sortedBy { it.lang }

        // If local state has returned to the last cloud-accepted state,
        // there is nothing to send.
        if (desired == cloudBaseline) {
            if (
                existingJob != null &&
                existingJob.state != STATE_QUEUED &&
                existingJob.state != STATE_TRANSFER_READY &&
                existingJob.state != STATE_COMPLETE &&
                existingJob.state != STATE_IGNORED
            ) {
                dao.deleteLyricsTransferJob(existingJob.jobId)
            }
            return
        }

        val baselineByLang = cloudBaseline.associateBy { it.lang }

        // Upload only new or changed entries. Removed entries are represented
        // by their absence from the complete desired metadata array.
        val entriesToUpload = localEntries.filter { entry ->
            val current = CloudLyricsMetadata(
                lang = entry.lang,
                filename = entry.filename,
                sha256 = entry.sha256
            )

            baselineByLang[entry.lang] != current
        }

        val uploadFiles = if (entriesToUpload.isEmpty()) {
            emptyList()
        } else {
            val storage = storageManager.checkStorageAvailability()

            if (storage !is StorageAvailability.Available) {
                throw IllegalStateException(
                    "Removable microSD card is unavailable."
                )
            }

            entriesToUpload.map { entry ->
                val file = resolveLyricsFile(
                    storage.libraryRootDir,
                    entry.localFilePath
                )

                require(file.isFile) {
                    "Local lyrics file is missing: ${entry.filename}"
                }

                val actualSha = hashingService.computeSha256(file)

                require(
                    actualSha.equals(entry.sha256, ignoreCase = true)
                ) {
                    "Lyrics file changed unexpectedly: ${entry.filename}"
                }

                LyricsUploadFile(
                    lang = entry.lang,
                    filename = entry.filename,
                    sha256 = actualSha,
                    relativePath = entry.localFilePath
                )
            }
        }

        val uploadFilesJson = json.encodeToString(uploadFiles)

        // PREPARING / UPLOADING jobs may be restarted because no metadata
        // operation has been queued yet. Keep the same op ID only when the
        // logical desired state is unchanged.
        val job = if (
            existingJob != null &&
            existingJob.state in setOf(STATE_PREPARING, STATE_UPLOADING) &&
            existingJob.desiredLyricsJson == desiredJson &&
            existingJob.uploadFilesJson == uploadFilesJson
        ) {
            existingJob
        } else {
            if (
                existingJob != null &&
                existingJob.state != STATE_COMPLETE &&
                existingJob.state != STATE_IGNORED
            ) {
                dao.deleteLyricsTransferJob(existingJob.jobId)
            }

            val now = Instant.now().toString()

            LyricsTransferJobEntity(
                jobId = idGenerator.newId(),
                trackId = trackId,
                cloudTrackId = cloudTrackId,
                opId = idGenerator.newId(),
                desiredLyricsJson = desiredJson,
                uploadFilesJson = uploadFilesJson,
                transferId = null,
                expiresAt = null,
                state = STATE_PREPARING,
                createdAt = now,
                updatedAt = now
            ).also {
                // Persist before any network operation.
                dao.upsertLyricsTransferJob(it)
            }
        }

        val files = json.decodeFromString<List<LyricsUploadFile>>(
            job.uploadFilesJson
        )

        require(files.size <= 3)

        // Removal-only updates have no Cloudinary transfer.
        if (files.isEmpty()) {
            val readyJob = job.copy(
                state = STATE_TRANSFER_READY,
                transferId = null,
                expiresAt = null
            )

            dao.updateLyricsTransferJob(
                jobId = job.jobId,
                state = STATE_TRANSFER_READY,
                transferId = null,
                expiresAt = null,
                updatedAt = Instant.now().toString()
            )

            enqueueLyricsUpdate(
                readyJob,
                transferId = null
            )
            return
        }

        val storage = storageManager.checkStorageAvailability()

        if (storage !is StorageAvailability.Available) {
            throw IllegalStateException(
                "Removable microSD card is unavailable."
            )
        }

        val accessToken = obtainAccessToken()

        // A retry creates a fresh transfer and fresh signatures. The logical
        // operation ID remains stable because the desired state is unchanged.
        val transfer = api.createLyricsTransfer(
            trackId = job.cloudTrackId,
            files = files.map { item ->
                val localFile = resolveLyricsFile(
                    storage.libraryRootDir,
                    item.relativePath
                )

                require(localFile.isFile) {
                    "Lyrics file not found: ${item.filename}"
                }

                val actualSha = hashingService.computeSha256(localFile)

                require(
                    actualSha.equals(item.sha256, ignoreCase = true)
                ) {
                    "Lyrics file changed unexpectedly: ${item.filename}"
                }

                LyricsTransferFileRequest(
                    lang = item.lang,
                    filename = item.filename,
                    sizeBytes = localFile.length(),
                    sha256 = item.sha256
                )
            },
            accessToken = accessToken
        )

        dao.updateLyricsTransferJob(
            jobId = job.jobId,
            state = STATE_UPLOADING,
            transferId = transfer.transferId,
            expiresAt = transfer.expiresAt,
            updatedAt = Instant.now().toString()
        )

        val signatures = transfer.uploads.associateBy {
            it.lang to it.filename
        }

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

            val actualSha = hashingService.computeSha256(file)

            require(
                actualSha.equals(item.sha256, ignoreCase = true)
            ) {
                "Lyrics file changed unexpectedly: ${item.filename}"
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

        val readyJob = job.copy(
            state = STATE_TRANSFER_READY,
            transferId = transfer.transferId,
            expiresAt = transfer.expiresAt
        )

        dao.updateLyricsTransferJob(
            jobId = job.jobId,
            state = STATE_TRANSFER_READY,
            transferId = transfer.transferId,
            expiresAt = transfer.expiresAt,
            updatedAt = Instant.now().toString()
        )

        enqueueLyricsUpdate(
            readyJob,
            transferId = transfer.transferId
        )
    }

    /**
     * Call this only after the backend returns a successful result for this
     * exact operation. It commits the cloud baseline and then reconciles any
     * local edits made while the operation was in flight.
     */
    suspend fun onPushResult(result: SyncPushResult) {
        val job = dao.getLyricsTransferJobByOpId(result.opId)
            ?: return

        if (job.state != STATE_QUEUED &&
            job.state != STATE_TRANSFER_READY
        ) {
            return
        }

        val now = Instant.now().toString()

        if (result.ignored != null) {
            dao.ignoreLyricsTransferJob(
                jobId = job.jobId,
                opId = job.opId,
                updatedAt = now
            )
            return
        }

        val desired = json.decodeFromString<List<CloudLyricsMetadata>>(
            job.desiredLyricsJson
        )

        val cloudRows = desired.map {
            CloudLyricsStateRow(
                lang = it.lang,
                filename = it.filename,
                sha256 = it.sha256
            )
        }

        dao.acknowledgeLyricsTransferJob(
            jobId = job.jobId,
            trackId = job.trackId,
            opId = job.opId,
            snapshotJson = job.desiredLyricsJson,
            entries = cloudRows,
            updatedAt = now,
            cloudLyricsRevision = result.revision
        )

        // If the user changed lyrics while this operation was queued,
        // this starts a second logical operation against the new baseline.
        syncTrack(job.trackId)
    }

    /**
     * The track-registration success handler must call this after saving
     * the returned cloudTrackId onto the local TrackEntity.
     */
    suspend fun onTrackRegistered(trackId: String) {
        syncTrack(trackId)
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
            updatedAt = Instant.now().toString()
        )
    }

    private suspend fun obtainAccessToken(): String {
        return when (val result = authRepository.refreshAccessToken()) {
            is RefreshOutcome.Refreshed -> result.accessToken

            is RefreshOutcome.TransientFailure ->
                throw result.error

            RefreshOutcome.SessionDead ->
                throw IllegalStateException(
                    "Tablet session has expired."
                )

            RefreshOutcome.DeviceDeleted ->
                throw IllegalStateException(
                    "This tablet has been removed from the account."
                )
        }
    }

    companion object {
        private const val STATE_PREPARING = "PREPARING"
        private const val STATE_UPLOADING = "UPLOADING"
        private const val STATE_TRANSFER_READY = "TRANSFER_READY"
        private const val STATE_QUEUED = "QUEUED"
        private const val STATE_COMPLETE = "COMPLETE"
        private const val STATE_IGNORED = "IGNORED"
        private const val MAX_AUTOMATIC_REBUILDS = 3
    }
}