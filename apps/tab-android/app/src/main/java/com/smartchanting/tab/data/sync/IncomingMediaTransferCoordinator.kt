package com.smartchanting.tab.data.sync

import com.smartchanting.tab.data.AuthRepository
import com.smartchanting.tab.data.RefreshOutcome
import com.smartchanting.tab.data.database.LyricsEntity
import com.smartchanting.tab.data.database.MediaDao
import com.smartchanting.tab.data.database.TrackEntity
import com.smartchanting.tab.media.id.IdGenerator
import com.smartchanting.tab.media.storage.CloudTrackState
import com.smartchanting.tab.media.storage.HashingService
import com.smartchanting.tab.media.storage.LocalFileState
import com.smartchanting.tab.media.storage.MediaFormat
import com.smartchanting.tab.media.storage.MediaStorageManager
import com.smartchanting.tab.media.storage.StorageAvailability
import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import java.io.File
import java.io.FileOutputStream
import java.time.Instant

@Serializable
private data class IncomingMediaLyrics(
    val lang: String,
    val filename: String,
    val sha256: String
)

private data class DownloadedPart(
    val n: Int,
    val file: File,
    val sizeBytes: Long,
    val sha256: String
)

private data class DownloadedCloudFile(
    val name: String,
    val file: File,
    val sizeBytes: Long,
    val sha256: String
)

class IncomingMediaTransferCoordinator(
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

    suspend fun onTrackCreated(
        cloudTrackId: String,
        payload: JsonObject
    ) {
        require(cloudTrackId.isNotBlank()) {
            "track.create has no target_id."
        }

        val mediaType = payload.string("media_type")
        val format = payload.string("format")
        val title = payload.string("title")
        val sizeBytes = payload.long("size_bytes")
        val durationMs = payload.long("duration_ms")
        val sha256 = payload.string("sha256").lowercase()
        val revision = payload.longOrDefault("revision", 1L)

        require(mediaType == "audio" || mediaType == "video") {
            "Unsupported incoming media type: $mediaType"
        }

        require(
            (mediaType == "audio" && format in listOf("mp3", "wav")) ||
                    (mediaType == "video" && format == "mp4")
        ) {
            "Incoming track format does not match its media type."
        }

        require(sizeBytes in 1..2L * 1024L * 1024L * 1024L) {
            "Incoming media size is invalid."
        }

        require(sha256.matches(SHA256_REGEX)) {
            "Incoming track SHA-256 is invalid."
        }

        val aliases = payload["voice_aliases"]?.let {
            json.decodeFromString<List<String>>(it.toString())
        } ?: emptyList()

        val lyrics = payload["lyrics"]?.let {
            json.decodeFromString<List<IncomingMediaLyrics>>(it.toString())
        } ?: emptyList()

        require(lyrics.size <= 3) {
            "Incoming track has more than three lyrics files."
        }

        require(lyrics.map { it.lang.lowercase() }.distinct().size == lyrics.size) {
            "Incoming track has duplicate lyrics languages."
        }

        require(lyrics.all {
            it.filename.isNotBlank() &&
                    it.sha256.matches(SHA256_REGEX) &&
                    isSafeLyricsFilename(it.filename)
        }) {
            "Incoming track contains invalid lyrics metadata."
        }

        val deviceId = authRepository.currentSnapshot(false)?.deviceId
            ?: error("Tablet session has no device ID.")

        val now = Instant.now().toString()
        val existing = dao.getTrackByCloudId(cloudTrackId)

        val entity = TrackEntity(
            id = existing?.id ?: idGenerator.newId(),
            deviceId = deviceId,
            mediaType = mediaType,
            title = title,
            voiceAliasesJson = json.encodeToString(aliases),
            format = format,
            sizeBytes = sizeBytes,
            durationMs = durationMs,
            sha256 = sha256,
            state = payload.stringOrDefault("state", CloudTrackState.PENDING_TRANSFER.wireValue),
            revision = revision,
            createdBy = existing?.createdBy ?: "cloud",
            deletedAt = null,
            createdAt = existing?.createdAt ?: now,
            updatedAt = now,
            localFilePath = existing?.localFilePath,
            localState = existing?.localState
                ?: LocalFileState.NOT_DOWNLOADED.wireValue,
            verifiedSha256 = existing?.verifiedSha256,
            verifiedSizeBytes = existing?.verifiedSizeBytes,
            localImportedAt = existing?.localImportedAt,
            lastVerifiedAt = existing?.lastVerifiedAt,
            lastError = null,
            cloudTrackId = cloudTrackId,
            cloudLyricsJson = json.encodeToString(lyrics),
            cloudLyricsRevision = revision
        )

        dao.upsertTrack(entity)
    }

    suspend fun onMediaTransferReady(payload: JsonObject) {
        val transferId = payload.string("transfer_id")
        val cloudTrackId = payload.string("track_id")

        val track = dao.getTrackByCloudId(cloudTrackId)
            ?: error(
                "Media transfer $transferId arrived before track.create " +
                        "was installed for $cloudTrackId."
            )

        val format = MediaFormat.fromExtensionOrMime(track.format, null)
            ?: error("Unsupported incoming media format.")

        val storage = storageManager.checkStorageAvailability()
        if (storage !is StorageAvailability.Available) {
            error("Incoming media requires the removable microSD card.")
        }

        val lyricsMetadata =
            json.decodeFromString<List<IncomingMediaLyrics>>(
                track.cloudLyricsJson
            )

        val mainName = if (track.mediaType == "video") {
            "video.mp4"
        } else {
            "audio.${track.format}"
        }

        val expectedHashes = buildMap {
            put(mainName, track.sha256.lowercase())
            lyricsMetadata.forEach {
                put(it.filename, it.sha256.lowercase())
            }
        }

        val stagingDir = File(
            storage.stagingRootDir,
            "incoming_media_$transferId"
        )

        require(stagingDir.exists() || stagingDir.mkdirs()) {
            "Could not create incoming media staging directory."
        }

        try {
            val partsByName = mutableMapOf<String, MutableList<DownloadedPart>>()
            var cursor: Int? = null
            var receivedAny = false

            do {
                val page = api.getTransferDownloadUrls(
                    transferId = transferId,
                    cursor = cursor,
                    accessToken = obtainAccessToken()
                )

                require(page.transferId == transferId) {
                    "Download URL response belongs to another transfer."
                }
                require(page.trackId == cloudTrackId) {
                    "Download URL response belongs to another track."
                }
                require(page.purpose == "media") {
                    "Expected a media transfer, received ${page.purpose}."
                }

                for (part in page.urls) {
                    receivedAny = true

                    require(part.fileName in expectedHashes) {
                        "Unexpected file in media transfer: ${part.fileName}."
                    }
                    require(part.n >= 0 && part.sizeBytes > 0) {
                        "Invalid media transfer part metadata."
                    }
                    require(part.sha256.matches(SHA256_REGEX)) {
                        "Invalid part checksum for ${part.fileName}."
                    }

                    val destination = File(
                        stagingDir,
                        "${part.fileName.hashCode()}_${part.n}.part"
                    )

                    api.downloadSignedFile(
                        url = part.url,
                        destination = destination
                    )

                    require(destination.length() == part.sizeBytes) {
                        "Downloaded part size mismatch: ${part.fileName}, part ${part.n}."
                    }

                    val actualPartHash = hashingService.computeSha256(destination)
                    require(actualPartHash.equals(part.sha256, ignoreCase = true)) {
                        "Downloaded part checksum mismatch: ${part.fileName}, part ${part.n}."
                    }

                    val list = partsByName.getOrPut(part.fileName) {
                        mutableListOf()
                    }

                    require(list.none { it.n == part.n }) {
                        "Duplicate transfer part: ${part.fileName}, part ${part.n}."
                    }

                    list += DownloadedPart(
                        n = part.n,
                        file = destination,
                        sizeBytes = part.sizeBytes,
                        sha256 = actualPartHash
                    )
                }

                cursor = page.nextCursor
            } while (cursor != null)

            require(receivedAny) {
                "Media transfer returned no downloadable files."
            }

            require(partsByName.keys == expectedHashes.keys) {
                "Media transfer file list does not match track metadata."
            }

            val assembled = mutableMapOf<String, DownloadedCloudFile>()

            for ((name, parts) in partsByName) {
                val ordered = parts.sortedBy { it.n }

                require(ordered.map { it.n } == ordered.indices.toList()) {
                    "Media transfer parts are incomplete for $name."
                }

                val assembledFile = File(
                    stagingDir,
                    "assembled_${name.hashCode()}"
                )

                FileOutputStream(assembledFile).use { output ->
                    ordered.forEach { part ->
                        part.file.inputStream().use { input ->
                            input.copyTo(output)
                        }
                    }
                    output.fd.sync()
                }

                val actualHash = hashingService.computeSha256(assembledFile)
                val expectedHash = expectedHashes.getValue(name)

                require(actualHash.equals(expectedHash, ignoreCase = true)) {
                    "Assembled file checksum mismatch: $name."
                }

                assembled[name] = DownloadedCloudFile(
                    name = name,
                    file = assembledFile,
                    sizeBytes = assembledFile.length(),
                    sha256 = actualHash
                )
            }

            val mainFile = assembled[mainName]
                ?: error("Media transfer did not contain $mainName.")

            require(mainFile.sizeBytes == track.sizeBytes) {
                "Assembled media size does not match track metadata."
            }

            val totalIncomingBytes = assembled.values.sumOf { it.sizeBytes }
            require(
                storageManager.hasSufficientReserve(
                    storage.freeBytes,
                    totalIncomingBytes
                )
            ) {
                "Insufficient microSD storage for incoming media."
            }

            val trackDir = storageManager.trackDirectory(
                storage.libraryRootDir,
                track.id
            )

            require(trackDir.exists() || trackDir.mkdirs()) {
                "Could not create local track directory."
            }

            val installedMedia = storageManager.mediaFileForTrack(
                storage.libraryRootDir,
                track.id,
                format
            )

            mainFile.file.copyTo(installedMedia, overwrite = true)

            require(
                installedMedia.length() == track.sizeBytes &&
                        hashingService.computeSha256(installedMedia)
                            .equals(track.sha256, ignoreCase = true)
            ) {
                "Installed media failed final verification."
            }

            val now = Instant.now().toString()
            val installedLyrics = mutableListOf<LyricsEntity>()

            for (item in lyricsMetadata) {
                val cloudFile = assembled[item.filename]
                    ?: error("Transfer did not contain lyrics file ${item.filename}.")

                require(
                    cloudFile.sha256.equals(item.sha256, ignoreCase = true)
                ) {
                    "Lyrics checksum mismatch: ${item.filename}."
                }

                val extension = item.filename
                    .substringAfterLast('.', "")
                    .lowercase()

                require(extension == "txt" || extension == "md") {
                    "Unsupported lyrics extension: ${item.filename}."
                }

                val target = storageManager.lyricsFileForTrack(
                    libraryRootDir = storage.libraryRootDir,
                    trackId = track.id,
                    normalizedLang = item.lang,
                    ext = extension
                )

                cloudFile.file.copyTo(target, overwrite = true)

                require(
                    hashingService.computeSha256(target)
                        .equals(item.sha256, ignoreCase = true)
                ) {
                    "Installed lyrics failed verification: ${item.filename}."
                }

                installedLyrics += LyricsEntity(
                    id = idGenerator.newId(),
                    trackId = track.id,
                    lang = item.lang,
                    filename = item.filename,
                    sha256 = item.sha256.lowercase(),
                    localFilePath = storageManager.relativeTrackPath(
                        track.id,
                        target.name
                    ),
                    createdAt = now,
                    updatedAt = now,
                    cloudSha256 = item.sha256.lowercase(),
                    cloudFilename = item.filename
                )
            }

            // Install the lyrics rows and their cloud baseline together.
            dao.applyIncomingLyricsUpdate(
                trackId = track.id,
                entries = installedLyrics,
                cloudLyricsJson = json.encodeToString(lyricsMetadata),
                cloudLyricsRevision = track.cloudLyricsRevision
            )

            val updatedTrack = dao.getTrackById(track.id)
                ?: error("Track disappeared during media installation.")

            dao.updateTrack(
                updatedTrack.copy(
                    state = CloudTrackState.AVAILABLE.wireValue,
                    localFilePath = storageManager.relativeTrackPath(
                        track.id,
                        installedMedia.name
                    ),
                    localState = LocalFileState.AVAILABLE.wireValue,
                    verifiedSha256 = track.sha256,
                    verifiedSizeBytes = track.sizeBytes,
                    localImportedAt = now,
                    lastVerifiedAt = now,
                    lastError = null,
                    updatedAt = now
                )
            )

            val ackFiles = assembled.values.map {
                TransferAckFile(
                    name = it.name,
                    sha256 = it.sha256
                )
            }

            val ack = api.acknowledgeTransfer(
                transferId = transferId,
                files = ackFiles,
                accessToken = obtainAccessToken()
            )

            require(ack.status == "delivered") {
                "Cloud did not acknowledge the media transfer."
            }
        } finally {
            stagingDir.deleteRecursively()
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

    private fun JsonObject.string(key: String): String =
        this[key]?.jsonPrimitive?.contentOrNull
            ?: error("Missing '$key' in cloud operation.")

    private fun JsonObject.long(key: String): Long =
        this[key]?.jsonPrimitive?.contentOrNull?.toLongOrNull()
            ?: error("Missing or invalid '$key' in cloud operation.")

    private fun JsonObject.longOrDefault(
        key: String,
        default: Long
    ): Long =
        this[key]?.jsonPrimitive?.contentOrNull?.toLongOrNull() ?: default

    private fun JsonObject.stringOrDefault(
        key: String,
        default: String
    ): String =
        this[key]?.jsonPrimitive?.contentOrNull ?: default

    private fun isSafeLyricsFilename(filename: String): Boolean {
        return filename.matches(Regex("[A-Za-z0-9._ -]{1,180}")) &&
                !filename.contains("..") &&
                filename.substringAfterLast('.', "").lowercase() in setOf("txt", "md")
    }

    companion object {
        private val SHA256_REGEX = Regex("^[a-fA-F0-9]{64}$")
    }
}
