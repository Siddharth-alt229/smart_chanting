package com.smartchanting.tab.data.sync

import com.smartchanting.tab.data.AuthRepository
import com.smartchanting.tab.data.RefreshOutcome
import com.smartchanting.tab.data.database.IncomingLyricsMetadataEntity
import com.smartchanting.tab.data.database.IncomingLyricsTransferEntity
import com.smartchanting.tab.data.database.LyricsEntity
import com.smartchanting.tab.data.database.MediaDao
import com.smartchanting.tab.media.id.IdGenerator
import com.smartchanting.tab.media.library.Bcp47LanguageValidator
import com.smartchanting.tab.media.library.LanguageValidationResult
import com.smartchanting.tab.media.storage.HashingService
import com.smartchanting.tab.media.storage.MediaStorageManager
import com.smartchanting.tab.media.storage.StorageAvailability
import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.JsonPrimitive
import java.io.File
import java.time.Instant
import kotlinx.coroutines.CancellationException
import com.smartchanting.tab.data.database.IncomingLyricsTransferMetadataEntity

@Serializable
private data class IncomingStagedLyricsFile(
    val name: String,
    val sha256: String,
    val relativePath: String
)

private data class LyricsFileReplacement(
    val target: File,
    val backup: File,
    val hadOriginal: Boolean
)

class IncomingLyricsTransferCoordinator(
    private val dao: MediaDao,
    private val storageManager: MediaStorageManager,
    private val hashingService: HashingService,
    private val api: CloudMediaApiClient,
    private val authRepository: AuthRepository,
    private val idGenerator: IdGenerator
) {
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    suspend fun onTransferReady(payload: JsonObject) {
        val transferId = (payload["transfer_id"] as? JsonPrimitive)
            ?.contentOrNull
            ?: error("transfer.ready has no transfer_id.")

        val cloudTrackId = (payload["track_id"] as? JsonPrimitive)
            ?.contentOrNull
            ?: error("transfer.ready has no track_id.")

        val purpose = (payload["purpose"] as? JsonPrimitive)
            ?.contentOrNull
            ?: error("transfer.ready has no purpose.")

        if (purpose != "lyrics_update") {
            error("Unsupported incoming transfer purpose: $purpose")
        }

        val existing = dao.getIncomingLyricsTransfer(transferId)

        if (existing?.state == STATE_SUPERSEDED) return

        val now = Instant.now().toString()

        dao.upsertIncomingLyricsTransfer(
            existing?.copy(
                cloudTrackId = cloudTrackId,
                updatedAt = now
            ) ?: IncomingLyricsTransferEntity(
                transferId = transferId,
                cloudTrackId = cloudTrackId,
                state = STATE_RECEIVED,
                createdAt = now,
                updatedAt = now
            )
        )

        try {
            processTransfer(transferId)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            // The transfer is persisted. Recovery retries it later.
        }
    }

    private suspend fun findReusableStagedFile(
        cloudTrackId: String,
        currentTransferId: String,
        fileName: String,
        sha256: String,
        stagingRoot: File
    ): File? {
        val previousTransfers =
            dao.getIncomingLyricsTransfersForTrack(cloudTrackId)

        for (previous in previousTransfers) {
            if (previous.transferId == currentTransferId) continue

            if (previous.state != STATE_SUPERSEDED) continue

            val staged = try {
                json.decodeFromString<List<IncomingStagedLyricsFile>>(
                    previous.stagedFilesJson
                )
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                continue
            }

            val candidate = staged.firstOrNull {
                it.name == fileName &&
                        it.sha256.equals(sha256, ignoreCase = true)
            } ?: continue

            val file = try {
                resolveStagingFile(
                    stagingRoot,
                    candidate.relativePath
                )
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                continue
            }

            if (!file.isFile) continue

            val actualHash = try {
                hashingService.computeSha256(file)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                continue
            }

            if (actualHash.equals(sha256, ignoreCase = true)) {
                return file
            }
        }

        return null
    }

    suspend fun onTrackDeleted(cloudTrackId: String) {
        val track = dao.getTrackByCloudId(cloudTrackId)
            ?: return

        // Persist the tombstone first. Do not return early for an existing
        // tombstone: the previous filesystem cleanup may have been deferred.
        if (track.deletedAt == null) {
            val now = Instant.now().toString()

            dao.updateTrack(
                track.copy(
                    deletedAt = now,
                    state = "pending_delete",
                    localState = "pending_delete",
                    updatedAt = now
                )
            )
        }

        dao.removeTrackFromAllAlbums(track.id)

        // A missing/unavailable SD card is not a reason to lose the deletion.
        // The pending_delete row will be retried during subsequent sync cycles.
        cleanupLocalFilesForDeletedTrack(track.id)
    }

    /**
     * Retry local filesystem cleanup for every cloud-deleted track whose
     * local_state is still pending_delete.
     *
     * The Room tombstone is deliberately retained after file deletion so that
     * the track cannot reappear as an active local item.
     */
    suspend fun recoverPendingLocalDeletions(): List<String> {
        val errors = mutableListOf<String>()

        for (track in dao.getTracksPendingLocalDeletion()) {
            try {
                cleanupLocalFilesForDeletedTrack(track.id)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                errors += "${track.id}: ${
                    error.message ?: "Local deletion cleanup failed"
                }"
            }
        }

        return errors
    }

    /**
     * Deletes the track's complete local directory (audio, lyrics and metadata).
     *
     * Returns false when removable storage is unavailable or deletion fails.
     * In either case the pending_delete state is retained for a later retry.
     */
    private suspend fun cleanupLocalFilesForDeletedTrack(
        trackId: String
    ): Boolean {
        val track = dao.getTrackById(trackId) ?: return true

        if (track.deletedAt == null) return false

        val storage = storageManager.checkStorageAvailability()

        if (storage !is StorageAvailability.Available) {
            return false
        }

        val libraryRoot = storage.libraryRootDir.canonicalFile
        val trackDirectory = storageManager
            .trackDirectory(storage.libraryRootDir, trackId)
            .canonicalFile

        // Track directories must be direct children of the library root.
        // This prevents a malformed local ID from deleting outside the library.
        require(trackDirectory.parentFile == libraryRoot) {
            "Refusing to delete a track directory outside the media library."
        }

        val deleted = !trackDirectory.exists() ||
                trackDirectory.deleteRecursively()

        if (!deleted) {
            dao.updateTrack(
                track.copy(
                    localState = "pending_delete",
                    lastError = "Could not delete local track directory."
                )
            )
            return false
        }

        // Keep the tombstone, but record that its local files are gone.
        dao.updateTrack(
            track.copy(
                localState = "not_downloaded",
                localFilePath = null,
                verifiedSha256 = null,
                verifiedSizeBytes = null,
                lastError = null
            )
        )

        return true
    }

    suspend fun onTrackUpdate(
        cloudTrackId: String,
        payload: JsonObject
    ) {
        val track = dao.getTrackByCloudId(cloudTrackId)
            ?: error("Web update refers to an unknown track: $cloudTrackId")

        val title = payload["title"]
            ?.jsonPrimitive?.contentOrNull

        val aliasesElement = payload["voice_aliases"]

        val aliasesJson = aliasesElement?.let {
            json.decodeFromString<List<String>>(it.toString())
        }

        val payloadRevision = (payload["revision"] as? JsonPrimitive)
            ?.contentOrNull
            ?.toLongOrNull()

        val revision = payloadRevision ?: track.cloudLyricsRevision

        if (title != null || aliasesJson != null || payloadRevision != null) {
            dao.updateTrack(
                track.copy(
                    title = title ?: track.title,
                    voiceAliasesJson = aliasesJson?.let {
                        json.encodeToString(it)
                    } ?: track.voiceAliasesJson,
                    revision = revision
                )
            )
        }

        val lyricsElement = payload["lyrics"] ?: return

        val transferId = (payload["transfer_id"] as? JsonPrimitive)
            ?.contentOrNull

        val incoming = json.decodeFromString<List<CloudLyricsMetadata>>(
            lyricsElement.toString()
        )

        require(incoming.size <= 3) {
            "Cloud track update contains more than three lyrics files."
        }

        val normalized = incoming.map { item ->
            val language =
                Bcp47LanguageValidator.validateAndNormalize(item.lang)

            require(language is LanguageValidationResult.Valid) {
                "Invalid lyrics language '${item.lang}'."
            }

            item.copy(lang = language.normalizedTag)
        }

        val latestKnownLyricsRevision = maxOf(
            track.cloudLyricsRevision,
            dao.getLatestIncomingLyricsRevision(cloudTrackId) ?: 0L
        )

        if (revision < latestKnownLyricsRevision) {
            return
        }

        val now = Instant.now().toString()
        val lyricsJson = json.encodeToString(normalized)

        if (transferId != null) {
            // This metadata belongs exclusively to this transfer.
            dao.upsertIncomingLyricsTransferMetadata(
                IncomingLyricsTransferMetadataEntity(
                    transferId = transferId,
                    cloudTrackId = cloudTrackId,
                    lyricsJson = lyricsJson,
                    revision = revision,
                    updatedAt = now
                )
            )
        } else {
            // Legacy and metadata-only updates use the original table.
            dao.upsertIncomingLyricsMetadata(
                IncomingLyricsMetadataEntity(
                    cloudTrackId = cloudTrackId,
                    lyricsJson = lyricsJson,
                    revision = revision,
                    updatedAt = now
                )
            )
        }

        // Retire older transfers, but preserve their staged files for reuse.
        dao.supersedeIncomingLyricsTransfers(
            cloudTrackId = cloudTrackId,
            exceptTransferId = transferId,
            updatedAt = now
        )

        dao.deleteSupersededIncomingLyricsTransferMetadata(cloudTrackId)

        try {
            if (transferId == null) {
                applyMetadataWithoutTransfer(cloudTrackId)
            } else {
                // The transfer.ready event may have arrived before or after
                // this update. Only process the exact matching transfer.
                processTransfer(transferId)
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            // Metadata is durable. Recovery retries without blocking sync.
        }
    }


    /**
     * Reconcile local lyrics against the authoritative cloud track registry.
     *
     * This is deliberately independent of sync-operation delivery: a missed
     * track.update or transfer.ready event must not leave the tablet stale.
     */
    suspend fun reconcileCloudLyrics(): List<String> {
        val deviceId = authRepository.currentSnapshot(false)?.deviceId
            ?: error("Tablet session has no device ID.")

        val response = api.getDeviceTracks(
            deviceId = deviceId,
            accessToken = obtainAccessToken()
        )

        val errors = mutableListOf<String>()

        for (cloudTrack in response.tracks) {
            try {
                val track = dao.getTrackByCloudId(cloudTrack.id)
                    ?: continue

// Keep the displayed cloud state synchronized with the authoritative
// status returned by the cloud track registry.
                if (
                    track.state != cloudTrack.state ||
                    track.revision != cloudTrack.revision
                ) {
                    dao.updateTrack(
                        track.copy(
                            state = cloudTrack.state,
                            revision = cloudTrack.revision
                        )
                    )
                }


                if (track.mediaType != "audio") continue

                val normalized = cloudTrack.lyrics.map { item ->
                    require(isSafeLyricsFilename(item.filename)) {
                        "Invalid cloud lyrics filename: ${item.filename}"
                    }
                    require(item.sha256.matches(SHA256_REGEX)) {
                        "Invalid cloud lyrics SHA-256: ${item.filename}"
                    }

                    val language =
                        Bcp47LanguageValidator.validateAndNormalize(item.lang)

                    require(language is LanguageValidationResult.Valid) {
                        "Invalid cloud lyrics language: ${item.lang}"
                    }

                    item.copy(
                        lang = language.normalizedTag,
                        sha256 = item.sha256.lowercase()
                    )
                }.sortedBy { it.lang }

                require(normalized.size <= 3) {
                    "Cloud track has more than three lyrics files."
                }

                val incomingJson = json.encodeToString(normalized)

                val baseline = json.decodeFromString<List<CloudLyricsMetadata>>(
                    track.cloudLyricsJson
                ).sortedBy { it.lang }

                val cloudMatchesBaseline = normalized == baseline

                // Do not mistake local edits for a cloud update. If the
                // cloud list is unchanged, only advance the revision when
                // the local lyrics still match the installed baseline.
                if (cloudMatchesBaseline) {
                    if (
                        !hasUnpushedLocalLyricsChanges(track.id) &&
                        cloudTrack.revision > track.cloudLyricsRevision
                    ) {
                        dao.updateCloudLyricsRevision(
                            trackId = track.id,
                            revision = cloudTrack.revision
                        )
                    }
                    continue
                }

                // Never roll back a newer cloud baseline.
                if (cloudTrack.revision < track.cloudLyricsRevision) {
                    continue
                }

                // A genuine local edit takes priority. The existing
                // outgoing sync/conflict flow must resolve it first.
                if (hasUnpushedLocalLyricsChanges(track.id)) {
                    continue
                }

                val now = Instant.now().toString()

                // Persist first. If download/install fails, the next sync
                // retries this metadata through recoverPendingTransfers().
                dao.upsertIncomingLyricsMetadata(
                    IncomingLyricsMetadataEntity(
                        cloudTrackId = cloudTrack.id,
                        lyricsJson = incomingJson,
                        revision = cloudTrack.revision,
                        updatedAt = now
                    )
                )

                applyMetadataWithoutTransfer(cloudTrack.id)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                errors +=
                    "${cloudTrack.id}: ${error.message ?: "Lyrics reconciliation failed"}"
            }
        }

        return errors
    }


    suspend fun recoverPendingTransfers() {
        // Retry legacy and metadata-only updates independently.
        for (metadata in dao.getIncomingLyricsMetadataRows()) {
            try {
                applyMetadataWithoutTransfer(metadata.cloudTrackId)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                // One metadata-only update must not block other recovery work.
            }
        }

        // Retry each active transfer independently.
        for (transfer in dao.getPendingIncomingLyricsTransfers()) {
            try {
                processTransfer(transfer.transferId)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                // One failed transfer must not block the remaining transfers.
            }
        }
    }

    private suspend fun processTransfer(transferId: String) {
        var transfer = dao.getIncomingLyricsTransfer(transferId) ?: return

        if (transfer.state == STATE_ACKNOWLEDGED ||
            transfer.state == STATE_SUPERSEDED
        ) return



        if (transfer.state == STATE_ACKNOWLEDGED) return

        val track = dao.getTrackByCloudId(transfer.cloudTrackId)
            ?: return

        require(track.mediaType == "audio") {
            "Lyrics transfer target is not an audio track."
        }

        val storage = storageManager.checkStorageAvailability()

        if (storage !is StorageAvailability.Available) {
            saveState(
                transfer,
                STATE_WAITING_FOR_STORAGE,
                transfer.stagedFilesJson,
                "Removable microSD card is unavailable."
            )
            return
        }

        if (transfer.state != STATE_STAGED &&
            transfer.state != STATE_WAITING_FOR_METADATA &&
            transfer.state != STATE_ACK_PENDING
        ) {
            try {
                transfer = downloadAndStage(transfer, storage)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (e: Exception) {
                saveState(
                    transfer,
                    STATE_FAILED,
                    transfer.stagedFilesJson,
                    e.message
                )
                throw e
            }
        }

        if (transfer.state == STATE_ACK_PENDING) {
            acknowledge(transfer)
            return
        }

        val metadata =
            dao.getIncomingLyricsTransferMetadata(transfer.transferId)
        if (metadata == null) {
            saveState(
                transfer,
                STATE_WAITING_FOR_METADATA,
                transfer.stagedFilesJson,
                null
            )
            return
        }

        val latestKnownLyricsRevision = maxOf(
            track.cloudLyricsRevision,
            dao.getLatestIncomingLyricsRevision(transfer.cloudTrackId) ?: 0L
        )

        if (metadata.revision < latestKnownLyricsRevision) {
            saveState(
                transfer,
                STATE_SUPERSEDED,
                transfer.stagedFilesJson,
                "Transfer metadata is older than the latest received cloud lyrics revision."
            )

            dao.deleteIncomingLyricsTransferMetadata(transfer.transferId)

            cleanupSupersededTransfers(transfer.cloudTrackId)
            return
        }

        if (
            convergeIfLocalLyricsMatch(
                trackId = track.id,
                cloudLyricsJson = metadata.lyricsJson,
                cloudLyricsRevision = metadata.revision
            )
        ) {
            // The tablet already has exactly the desired lyrics. The cloud
            // baseline is now advanced, so finish the transfer acknowledgement.
            saveState(
                transfer,
                STATE_ACK_PENDING,
                transfer.stagedFilesJson,
                null
            )

            acknowledge(
                dao.getIncomingLyricsTransfer(transferId) ?: transfer
            )
            return
        }

        if (hasUnpushedLocalLyricsChanges(track.id)) {
            saveState(
                transfer,
                STATE_WAITING_FOR_METADATA,
                transfer.stagedFilesJson,
                "Waiting for local lyrics changes to sync."
            )
            return
        }

        val installed = installIfComplete(
            trackId = track.id,
            transfer = transfer,
            metadataJson = metadata.lyricsJson,
            metadataRevision = metadata.revision,
            libraryRoot = storage.libraryRootDir,
            stagingRoot = storage.stagingRootDir
        )

        if (!installed) {
            saveState(
                transfer,
                STATE_WAITING_FOR_METADATA,
                transfer.stagedFilesJson,
                null
            )
            return
        }

        saveState(
            transfer,
            STATE_ACK_PENDING,
            transfer.stagedFilesJson,
            null
        )

        acknowledge(
            dao.getIncomingLyricsTransfer(transferId) ?: transfer
        )
    }

    private suspend fun downloadAndStage(
        transfer: IncomingLyricsTransferEntity,
        storage: StorageAvailability.Available
    ): IncomingLyricsTransferEntity {
        saveState(
            transfer,
            STATE_DOWNLOADING,
            transfer.stagedFilesJson,
            null
        )

        val token = obtainAccessToken()
        val downloaded = mutableListOf<IncomingStagedLyricsFile>()
        var cursor: Int? = null
        var firstPage = true

        do {
            val page = api.getTransferDownloadUrls(
                transferId = transfer.transferId,
                cursor = cursor,
                accessToken = token
            )

            require(page.transferId == transfer.transferId) {
                "Download URL response belongs to another transfer."
            }
            require(page.trackId == transfer.cloudTrackId) {
                "Download URL response belongs to another track."
            }
            require(page.purpose == "lyrics_update") {
                "Unexpected transfer purpose."
            }

            for (part in page.urls) {
                require(part.n == 0) {
                    "Lyrics transfers must contain one part per file."
                }
                require(isSafeLyricsFilename(part.fileName)) {
                    "Invalid lyrics filename '${part.fileName}'."
                }
                require(part.sizeBytes in 1..MAX_LYRICS_BYTES) {
                    "Lyrics file size is outside the permitted range."
                }
                require(part.sha256.matches(SHA256_REGEX)) {
                    "Invalid SHA-256 for ${part.fileName}."
                }
                require(downloaded.none { it.name == part.fileName }) {
                    "Duplicate file in transfer: ${part.fileName}."
                }

                val relativePath =
                    "incoming_lyrics/${transfer.transferId}/${part.fileName}"
                val destination = resolveStagingFile(
                    storage.stagingRootDir,
                    relativePath
                )

                val reusable = findReusableStagedFile(
                    cloudTrackId = transfer.cloudTrackId,
                    currentTransferId = transfer.transferId,
                    fileName = part.fileName,
                    sha256 = part.sha256,
                    stagingRoot = storage.stagingRootDir
                )

                if (reusable != null) {
                    val parent = destination.parentFile
                        ?: error("Staging destination has no parent directory.")

                    require(parent.exists() || parent.mkdirs()) {
                        "Could not create lyrics staging directory."
                    }

                    reusable.copyTo(destination, overwrite = true)
                } else {
                    api.downloadSignedFile(
                        url = part.url,
                        destination = destination
                    )
                }

                require(destination.length() == part.sizeBytes) {
                    "Downloaded size mismatch for ${part.fileName}."
                }

                val actualHash = hashingService.computeSha256(destination)
                require(actualHash.equals(part.sha256, ignoreCase = true)) {
                    "SHA-256 mismatch for ${part.fileName}."
                }

                downloaded += IncomingStagedLyricsFile(
                    name = part.fileName,
                    sha256 = actualHash,
                    relativePath = relativePath
                )
            }

            cursor = page.nextCursor
            firstPage = false
        } while (cursor != null)

        require(!firstPage && downloaded.isNotEmpty()) {
            "Lyrics transfer contained no downloadable files."
        }

        val now = Instant.now().toString()
        val updated = transfer.copy(
            state = STATE_WAITING_FOR_METADATA,
            stagedFilesJson = json.encodeToString(downloaded),
            lastError = null,
            updatedAt = now
        )

        dao.upsertIncomingLyricsTransfer(updated)
        return updated
    }


    private suspend fun hasUnpushedLocalLyricsChanges(
        trackId: String
    ): Boolean {
        val track = dao.getTrackById(trackId) ?: return false

        val localEntries = dao.getLyricsForTrack(trackId)
            .sortedBy { it.lang }
            .map {
                CloudLyricsMetadata(
                    lang = it.lang,
                    filename = it.filename,
                    sha256 = it.sha256
                )
            }

        // Compare against the last lyrics state actually installed on the tablet.
        // A pending web update must not be mistaken for a local user edit.
        val installedBaseline =
            json.decodeFromString<List<CloudLyricsMetadata>>(
                track.cloudLyricsJson
            ).sortedBy { it.lang }

        return localEntries != installedBaseline
    }

    private suspend fun convergeIfLocalLyricsMatch(
        trackId: String,
        cloudLyricsJson: String,
        cloudLyricsRevision: Long
    ): Boolean {
        val localEntries = dao.getLyricsForTrack(trackId)
            .sortedBy { it.lang }
            .map {
                CloudLyricsMetadata(
                    lang = it.lang,
                    filename = it.filename,
                    sha256 = it.sha256
                )
            }

        val incomingEntries =
            json.decodeFromString<List<CloudLyricsMetadata>>(
                cloudLyricsJson
            ).sortedBy { it.lang }

        if (localEntries != incomingEntries) {
            return false
        }

        dao.markIncomingLyricsConverged(
            trackId = trackId,
            cloudLyricsJson = json.encodeToString(incomingEntries),
            cloudLyricsRevision = cloudLyricsRevision
        )

        return true
    }

    private suspend fun installIfComplete(
        trackId: String,
        transfer: IncomingLyricsTransferEntity,
        metadataJson: String,
        metadataRevision: Long,
        libraryRoot: File,
        stagingRoot: File
    ): Boolean {
        val desired = json.decodeFromString<List<CloudLyricsMetadata>>(
            metadataJson
        )
        val staged = json.decodeFromString<List<IncomingStagedLyricsFile>>(
            transfer.stagedFilesJson
        )

        val stagedByName = staged.associateBy { it.name }
        val existing = dao.getLyricsForTrack(trackId).associateBy { it.lang }

        // Every transferred file must be part of the metadata update.
        if (staged.any { file ->
                desired.none {
                    it.filename == file.name &&
                            it.sha256.equals(file.sha256, ignoreCase = true)
                }
            }
        ) {
            error("Transfer contains a file not present in the applied lyrics metadata.")
        }

        val installedEntries = mutableListOf<LyricsEntity>()
        val retainedPaths = mutableSetOf<String>()

        val fileReplacements = mutableListOf<LyricsFileReplacement>()

        val unchangedFiles = mutableMapOf<String, File>()
        val fallbackFiles = mutableMapOf<String, File>()

        for (item in desired) {
            if (stagedByName.containsKey(item.filename)) continue

            val old = existing[item.lang]

            val candidate = old?.let {
                resolveLibraryFile(
                    libraryRoot,
                    it.localFilePath
                )
            }

            val existingFileMatches = candidate?.let { file ->
                if (!file.isFile) {
                    false
                } else {
                    hashingService.computeSha256(file)
                        .equals(item.sha256, ignoreCase = true)
                }
            } ?: false

            if (existingFileMatches) {
                unchangedFiles[item.lang] = candidate!!
                continue
            }

            // The tablet doesn't have the desired file locally.
            // Fetch it directly from the cloud using its signed URL.
            val token = obtainAccessToken()

            val download = api.getLyricsDownloadUrl(
                deviceId = dao.getTrackById(trackId)?.deviceId
                    ?: error("Track device ID is missing."),
                trackId = transfer.cloudTrackId,
                filename = item.filename,
                accessToken = token
            )

            require(download.filename == item.filename) {
                "Cloud returned an unexpected lyrics filename."
            }

            val relativePath =
                "incoming_lyrics/${transfer.transferId}/fallback_${item.lang}_${item.filename}"

            val destination = resolveStagingFile(
                stagingRoot,
                relativePath
            )

            api.downloadSignedFile(
                url = download.url,
                destination = destination
            )

            require(destination.length() in 1..MAX_LYRICS_BYTES) {
                "Downloaded lyrics file has an invalid size: ${item.filename}."
            }

            val actualHash = hashingService.computeSha256(destination)

            require(actualHash.equals(item.sha256, ignoreCase = true)) {
                "SHA-256 mismatch for fallback lyrics file: ${item.filename}."
            }

            fallbackFiles[item.lang] = destination
        }
    try {
        for (item in desired) {
            val old = existing[item.lang]
            val stagedFile = stagedByName[item.filename]
            val fallbackFile = fallbackFiles[item.lang]

            val localFile: File
            val relativePath: String

            if (stagedFile != null || fallbackFile != null) {
                if (stagedFile != null) {
                    require(stagedFile.sha256.equals(item.sha256, ignoreCase = true)) {
                        "SHA-256 mismatch for lyrics file: ${item.filename}."
                    }
                } else {
                    require(fallbackFile?.isFile == true) {
                        "Fallback lyrics file is missing: ${item.filename}."
                    }
                }

                val extension = item.filename.substringAfterLast('.').lowercase()
                require(extension == "txt" || extension == "md") {
                    "Unsupported lyrics extension."
                }

                val target = storageManager.lyricsFileForTrack(
                    libraryRootDir = libraryRoot,
                    trackId = trackId,
                    normalizedLang = item.lang,
                    ext = extension
                )

                val source = if (stagedFile != null) {
                    resolveStagingFile(
                        stagingRoot,
                        stagedFile.relativePath
                    )
                } else {
                    fallbackFile!!
                }

                fileReplacements += installAtomically(source, target)

                localFile = target
                relativePath = storageManager.relativeTrackPath(
                    trackId,
                    target.name
                )
            } else {
                val candidate = unchangedFiles[item.lang]
                    ?: error("Unchanged lyrics file was not prevalidated.")

                localFile = candidate
                relativePath = existing[item.lang]!!.localFilePath
            }

            val actualHash = hashingService.computeSha256(localFile)
            require(actualHash.equals(item.sha256, ignoreCase = true)) {
                "Installed lyrics file failed verification: ${item.filename}."
            }

            retainedPaths += relativePath

            installedEntries += LyricsEntity(
                id = old?.id ?: idGenerator.newId(),
                trackId = trackId,
                lang = item.lang,
                filename = item.filename,
                sha256 = actualHash,
                localFilePath = relativePath,
                createdAt = old?.createdAt ?: Instant.now().toString(),
                updatedAt = Instant.now().toString(),
                cloudSha256 = actualHash,
                cloudFilename = item.filename
            )
        }

// All files have been installed and verified.
// Commit the database changes as one Room transaction.on
        dao.applyIncomingLyricsUpdate(
            trackId = trackId,
            entries = installedEntries,
            cloudLyricsJson = json.encodeToString(desired),
            cloudLyricsRevision = metadataRevision
        )
        } catch (failure: Throwable) {
            try {
                rollbackFileReplacements(fileReplacements)
            } catch (rollbackFailure: Throwable) {
                failure.addSuppressed(rollbackFailure)
            }

            throw failure
        }

// The database commit succeeded. Original files are no longer needed.
        cleanupFileBackups(fileReplacements)

        // Remove obsolete local lyrics files only after the database update.
        for (old in existing.values) {
            if (old.localFilePath !in retainedPaths) {
                runCatching {
                    resolveLibraryFile(libraryRoot, old.localFilePath).delete()
                }
            }
        }

        return true
    }

    private suspend fun applyMetadataWithoutTransfer(
        cloudTrackId: String
    ) {
        val track = dao.getTrackByCloudId(cloudTrackId) ?: return
        if (track.mediaType != "audio") return

        val metadata = dao.getIncomingLyricsMetadata(cloudTrackId) ?: return

        // Compare against lyrics revisions, not the general track revision.
        val latestLyricsRevision = maxOf(
            track.cloudLyricsRevision,
            dao.getLatestIncomingLyricsRevision(cloudTrackId) ?: 0L
        )

        if (metadata.revision < latestLyricsRevision) {
            dao.deleteIncomingLyricsMetadata(cloudTrackId)
            return
        }

        val desired = json.decodeFromString<List<CloudLyricsMetadata>>(
            metadata.lyricsJson
        )

        require(desired.size <= 3) {
            "Cloud track update contains more than three lyrics files."
        }

        if (
            convergeIfLocalLyricsMatch(
                trackId = track.id,
                cloudLyricsJson = metadata.lyricsJson,
                cloudLyricsRevision = metadata.revision
            )
        ) {
            dao.deleteIncomingLyricsMetadata(cloudTrackId)
            return
        }

        if (hasUnpushedLocalLyricsChanges(track.id)) {
            return
        }

        val storage = storageManager.checkStorageAvailability()
        if (storage !is StorageAvailability.Available) return

        val existing = dao.getLyricsForTrack(track.id).associateBy { it.lang }

        // This folder is temporary and is not registered as a server transfer.
        val temporaryTransferId = "metadata-${idGenerator.newId()}"
        val stagedFiles = mutableListOf<IncomingStagedLyricsFile>()

        try {
            var accessToken: String? = null

            for ((index, item) in desired.withIndex()) {
                val old = existing[item.lang]

                val currentFile = old?.let {
                    try {
                        resolveLibraryFile(
                            storage.libraryRootDir,
                            it.localFilePath
                        )
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                        null
                    }
                }

                val currentFileMatches = currentFile?.let { file ->
                    file.isFile &&
                            hashingService.computeSha256(file)
                                .equals(item.sha256, ignoreCase = true)
                } ?: false

                // installIfComplete() can retain this file without downloading it.
                if (currentFileMatches) continue

                if (accessToken == null) {
                    accessToken = obtainAccessToken()
                }

                val download = api.getLyricsDownloadUrl(
                    deviceId = track.deviceId,
                    trackId = cloudTrackId,
                    filename = item.filename,
                    accessToken = accessToken!!
                )

                require(download.filename == item.filename) {
                    "Cloud returned an unexpected lyrics filename."
                }

                val extension = item.filename
                    .substringAfterLast('.', "")
                    .lowercase()

                require(extension == "txt" || extension == "md") {
                    "Unsupported lyrics extension: ${item.filename}"
                }

                // Do not use the remote filename as a local path.
                val relativePath =
                    "incoming_lyrics/$temporaryTransferId/fallback_$index.$extension"

                val destination = resolveStagingFile(
                    storage.stagingRootDir,
                    relativePath
                )

                api.downloadSignedFile(
                    url = download.url,
                    destination = destination
                )

                require(destination.length() in 1..MAX_LYRICS_BYTES) {
                    "Downloaded lyrics file has an invalid size: ${item.filename}."
                }

                val actualHash = hashingService.computeSha256(destination)

                require(actualHash.equals(item.sha256, ignoreCase = true)) {
                    "SHA-256 mismatch for downloaded lyrics file: ${item.filename}."
                }

                stagedFiles += IncomingStagedLyricsFile(
                    name = item.filename,
                    sha256 = actualHash,
                    relativePath = relativePath
                )
            }

            // installIfComplete() only needs the transfer ID and staged manifest.
            // This synthetic object is never inserted into the transfer table.
            val temporaryTransfer = IncomingLyricsTransferEntity(
                transferId = temporaryTransferId,
                cloudTrackId = cloudTrackId,
                state = STATE_STAGED,
                stagedFilesJson = json.encodeToString(stagedFiles),
                lastError = null,
                createdAt = Instant.now().toString(),
                updatedAt = Instant.now().toString()
            )

            val installed = installIfComplete(
                trackId = track.id,
                transfer = temporaryTransfer,
                metadataJson = metadata.lyricsJson,
                metadataRevision = metadata.revision,
                libraryRoot = storage.libraryRootDir,
                stagingRoot = storage.stagingRootDir
            )

            if (installed) {
                dao.deleteIncomingLyricsMetadata(cloudTrackId)
            }
        } finally {
            // The installed files have already been copied into the library.
            // If installation failed, the durable metadata row remains and the
            // next recovery pass can download the missing files again.
            resolveStagingFile(
                storage.stagingRootDir,
                "incoming_lyrics/$temporaryTransferId"
            ).deleteRecursively()
        }
    }

    private suspend fun cleanupSupersededTransfers(
        cloudTrackId: String
    ) {
        val storage = storageManager.checkStorageAvailability()

        if (storage !is StorageAvailability.Available) return

        for (transfer in dao.getSupersededIncomingLyricsTransfers(cloudTrackId)) {
            try {
                resolveStagingFile(
                    storage.stagingRootDir,
                    "incoming_lyrics/${transfer.transferId}"
                ).deleteRecursively()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                // Leave the record so a later successful acknowledgement can retry.
                continue
            }

            dao.deleteIncomingLyricsTransferMetadata(transfer.transferId)
            dao.deleteIncomingLyricsTransfer(transfer.transferId)
        }
    }

    private suspend fun acknowledge(
        transfer: IncomingLyricsTransferEntity
    ) {
        val staged = json.decodeFromString<List<IncomingStagedLyricsFile>>(
            transfer.stagedFilesJson
        )

        val response = api.acknowledgeTransfer(
            transferId = transfer.transferId,
            files = staged.map {
                TransferAckFile(
                    name = it.name,
                    sha256 = it.sha256
                )
            },
            accessToken = obtainAccessToken()
        )

        require(response.status == "delivered") {
            "Cloud service did not mark the lyrics transfer delivered."
        }

        saveState(
            transfer,
            STATE_ACKNOWLEDGED,
            transfer.stagedFilesJson,
            null
        )

        dao.deleteIncomingLyricsTransferMetadata(
            transfer.transferId
        )

        val storage = storageManager.checkStorageAvailability()
        if (storage is StorageAvailability.Available) {
            runCatching {
                resolveStagingFile(
                    storage.stagingRootDir,
                    "incoming_lyrics/${transfer.transferId}"
                ).deleteRecursively()
            }
            cleanupSupersededTransfers(transfer.cloudTrackId)
        }
    }

    private suspend fun obtainAccessToken(): String {
        return when (val result = authRepository.refreshAccessToken()) {
            is RefreshOutcome.Refreshed -> result.accessToken
            is RefreshOutcome.TransientFailure -> throw result.error
            RefreshOutcome.SessionDead ->
                throw IllegalStateException("Tablet session has expired.")
            RefreshOutcome.DeviceDeleted ->
                throw IllegalStateException("This tablet has been removed.")
        }
    }

    private suspend fun saveState(
        transfer: IncomingLyricsTransferEntity,
        state: String,
        stagedFilesJson: String,
        error: String?
    ) {
        dao.updateIncomingLyricsTransfer(
            transferId = transfer.transferId,
            state = state,
            stagedFilesJson = stagedFilesJson,
            lastError = error,
            updatedAt = Instant.now().toString()
        )
    }

    private fun resolveStagingFile(
        stagingRoot: File,
        relativePath: String
    ): File {
        val root = stagingRoot.canonicalFile
        val file = File(root, relativePath).canonicalFile
        require(file.toPath().startsWith(root.toPath())) {
            "Staging path escapes its root."
        }
        return file
    }

    private fun resolveLibraryFile(
        libraryRoot: File,
        relativePath: String
    ): File {
        require(relativePath.startsWith("library/")) {
            "Invalid local lyrics path."
        }

        val root = libraryRoot.canonicalFile
        val file = File(
            root,
            relativePath.removePrefix("library/")
        ).canonicalFile

        require(file.toPath().startsWith(root.toPath())) {
            "Lyrics path escapes the library."
        }
        return file
    }

    private fun installAtomically(
        source: File,
        target: File
    ): LyricsFileReplacement {
        require(source.isFile) {
            "Staged lyrics file is missing."
        }

        val parent = target.parentFile
            ?: error("Lyrics target has no parent directory.")

        require(parent.exists() || parent.mkdirs()) {
            "Could not create lyrics directory."
        }

        val replacement = File(parent, "${target.name}.incoming")
        val backup = File(parent, "${target.name}.backup")

        require(!backup.exists()) {
            "An unfinished lyrics backup already exists: ${backup.name}"
        }

        source.copyTo(replacement, overwrite = true)

        if (!hashingService.computeSha256(replacement)
                .equals(hashingService.computeSha256(source), ignoreCase = true)
        ) {
            replacement.delete()
            error("Staged lyrics copy verification failed.")
        }

        val hadOriginal = target.exists()

        if (hadOriginal && !target.renameTo(backup)) {
            replacement.delete()
            error("Could not preserve the previous lyrics file.")
        }

        if (!replacement.renameTo(target)) {
            if (hadOriginal && !backup.renameTo(target)) {
                error("Installation failed and the previous lyrics file could not be restored.")
            }

            replacement.delete()
            error("Could not install the new lyrics file.")
        }

        return LyricsFileReplacement(
            target = target,
            backup = backup,
            hadOriginal = hadOriginal
        )
    }

    private fun rollbackFileReplacements(
        replacements: List<LyricsFileReplacement>
    ) {
        for (replacement in replacements.asReversed()) {
            if (replacement.target.exists()) {
                check(replacement.target.delete()) {
                    "Could not remove failed replacement: ${replacement.target.name}"
                }
            }

            if (replacement.hadOriginal) {
                check(
                    replacement.backup.exists() &&
                            replacement.backup.renameTo(replacement.target)
                ) {
                    "Could not restore original lyrics file: ${replacement.target.name}"
                }
            }
        }
    }



    private fun cleanupFileBackups(
        replacements: List<LyricsFileReplacement>
    ) {
        for (replacement in replacements) {
            if (replacement.backup.exists()) {
                replacement.backup.delete()
            }
        }
    }

    private fun isSafeLyricsFilename(name: String): Boolean {
        return name.length <= 120 &&
                name.matches(Regex("[A-Za-z0-9][A-Za-z0-9 _.-]*\\.(txt|md)", RegexOption.IGNORE_CASE)) &&
                !name.contains("..")
    }

    companion object {
        private const val STATE_RECEIVED = "RECEIVED"
        private const val STATE_DOWNLOADING = "DOWNLOADING"
        private const val STATE_STAGED = "STAGED"
        private const val STATE_WAITING_FOR_METADATA = "WAITING_FOR_METADATA"
        private const val STATE_ACK_PENDING = "ACK_PENDING"
        private const val STATE_ACKNOWLEDGED = "ACKNOWLEDGED"
        private const val STATE_FAILED = "FAILED"
        private const val STATE_WAITING_FOR_STORAGE = "WAITING_FOR_STORAGE"
        private const val STATE_SUPERSEDED = "SUPERSEDED"

        private const val MAX_LYRICS_BYTES = 9L * 1024L * 1024L
        private val SHA256_REGEX = Regex("^[a-fA-F0-9]{64}$")
    }
}