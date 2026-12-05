
package com.smartchanting.tab.data.sync

import com.smartchanting.tab.data.AuthRepository
import com.smartchanting.tab.data.RefreshOutcome
import com.smartchanting.tab.data.database.MediaDao
import com.smartchanting.tab.data.database.SyncOperationEntity
import com.smartchanting.tab.data.repository.SyncOutboxSink
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.coroutines.CancellationException

data class SyncRunResult(
    val pushedOperations: Int,
    val deferredOperations: Int,
    val lyricsPreparationErrors: List<String>
)

class TabletSyncEngine(
    private val dao: MediaDao,
    private val outbox: SyncOutboxSink,
    private val api: CloudMediaApiClient,
    private val authRepository: AuthRepository,
    private val lyricsCoordinator: LyricsTransferCoordinator,
    private val incomingLyricsCoordinator: IncomingLyricsTransferCoordinator
) {
    private val mutex = Mutex()

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    private data class RecoverableLyricsFailure(
        val reason: String,
        val opId: String,
        val trackId: String
    )

    private fun parseRecoverableLyricsFailure(
        error: CloudApiException
    ): RecoverableLyricsFailure? {

        return try {
            val root = json.parseToJsonElement(error.responseBody).jsonObject
            val details = root["error"]
                ?.jsonObject
                ?.get("details")
                ?.jsonObject
                ?: return null

            val reason = details["reason"]
                ?.jsonPrimitive
                ?.contentOrNull
                ?: return null

            val eligibleFailure =
                (error.statusCode == 400 &&
                        reason == "LYRICS_BASE_STALE") ||
                        (error.statusCode == 409 &&
                                reason == "LYRICS_TRANSFER_UNAVAILABLE")

            if (!eligibleFailure) {
                return null
            }

            val opId = details["op_id"]
                ?.jsonPrimitive
                ?.contentOrNull
                ?.takeIf { it.isNotBlank() }
                ?: return null

            val trackId = details["track_id"]
                ?.jsonPrimitive
                ?.contentOrNull
                ?.takeIf { it.isNotBlank() }
                ?: return null

            RecoverableLyricsFailure(
                reason = reason,
                opId = opId,
                trackId = trackId
            )
        } catch (_: Exception) {
            null
        }
    }

    private suspend fun pullCloudOperations() {
        var cursor = dao.getSyncState()?.lastCommittedSyncSeq ?: 0L

        while (true) {
            val response = pullWithAuthRetry(cursor)

            for (operation in response.operations.sortedBy { it.seq }) {
                // Ignore anything already committed locally.
                if (operation.seq <= cursor) continue

                when {
                    // These operations originated on this tablet. Their local
                    // changes have already been applied; only checkpoint the
                    // sequence so that they are not replayed indefinitely.
                    operation.origin == "tab" -> {
                        // Intentionally no local action.
                    }

                    operation.type == "track.update" -> {
                        val cloudTrackId = operation.targetId
                            ?: error("track.update has no target_id.")

                        incomingLyricsCoordinator.onTrackUpdate(
                            cloudTrackId = cloudTrackId,
                            payload = operation.payload
                        )
                    }

                    operation.type == "track.delete" -> {
                        val cloudTrackId = operation.targetId
                            ?: error("track.delete has no target_id.")

                        incomingLyricsCoordinator.onTrackDeleted(cloudTrackId)
                    }

                    operation.type == "transfer.ready" -> {
                        incomingLyricsCoordinator.onTransferReady(
                            operation.payload
                        )
                    }

                    else -> {
                        // Do not checkpoint an operation we have not implemented.
                        // It must remain eligible for replay after its handler
                        // is added.
                        error(
                            "Unsupported incoming cloud operation " +
                                    "'${operation.type}' from origin " +
                                    "'${operation.origin}' at sequence " +
                                    "${operation.seq}. Cursor has not advanced."
                        )
                    }
                }

                // Persist the checkpoint only after this operation has been
                // handled (or identified as our own tablet-originated echo).
                outbox.applyCloudSyncSequence(operation.seq)
                cursor = operation.seq
            }

            if (!response.hasMore) {
                break
            }

            if (response.operations.isEmpty()) {
                error(
                    "Cloud sync reported more operations " +
                            "but returned an empty page."
                )
            }
        }

        // Retry transfers that were previously waiting for metadata/storage,
        // or failed during an earlier run.
        incomingLyricsCoordinator.recoverPendingTransfers()
    }

    suspend fun syncNow(): SyncRunResult =
        withContext(Dispatchers.IO) {
            mutex.withLock {
                val preparationErrors = mutableListOf<String>()

                try {
                    pullCloudOperations()
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (e: Exception) {
                    preparationErrors +=
                        "Cloud pull: ${e.message ?: "Incoming sync failed"}"
                }
                // Recover unfinished lyrics jobs and detect local lyrics
                // changes on tracks already registered in the cloud.

                for (track in dao.getRegisteredAudioTracks()) {
                    try {
                        lyricsCoordinator.syncTrack(track.id)
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (e: Exception) {
                        preparationErrors +=
                            "${track.id}: ${e.message ?: "Lyrics preparation failed"}"
                    }
                }

                var pushedCount = 0
                var deferredCount = 0
                var batchCount = 0

                while (batchCount < MAX_BATCHES_PER_RUN) {
                    val pending = outbox.pendingOperations()

                    if (pending.isEmpty()) {
                        deferredCount = 0
                        break
                    }

                    val mapped = pending.mapNotNull { local ->
                        toWireOperation(local)?.let { wire ->
                            local to wire
                        }
                    }

                    deferredCount = pending.size - mapped.size

                    if (mapped.isEmpty()) break

                    val batch = mapped.take(MAX_OPERATIONS_PER_REQUEST)
                    val response = try {
                        pushWithAuthRetry(
                            batch.map { it.second }
                        )
                    } catch (error: CloudApiException) {
                        val failure = parseRecoverableLyricsFailure(error)

                        if (failure == null) {
                            preparationErrors +=
                                "Cloud push failed (${error.statusCode}): " +
                                        "the error is not an eligible lyrics-recovery case."
                            break
                        }

                        // The failed op_id must belong to this batch. Never rebuild a different
                        // pending operation based only on a server-provided track_id.
                        val failedOperationInBatch = batch.any {
                            it.second.opId == failure.opId &&
                                    it.first.opType == "TRACK_LYRICS_UPDATE"
                        }

                        if (!failedOperationInBatch) {
                            preparationErrors +=
                                "Cloud reported a recoverable lyrics error for an operation " +
                                        "that is not in the submitted batch."
                            break
                        }

                        try {
                            when (
                                lyricsCoordinator.rebuildFailedQueuedOperation(
                                    failedOpId = failure.opId,
                                    cloudTrackId = failure.trackId
                                )
                            ) {
                                LyricsRebuildResult.REBUILT -> {
                                    // Reload the pending queue on the next iteration. The
                                    // replacement occupies the same queue position, while
                                    // all other operations retain their original op_ids.
                                    batchCount++
                                    continue
                                }

                                LyricsRebuildResult.LIMIT_REACHED -> {
                                    preparationErrors +=
                                        "Lyrics sync stopped: automatic recovery reached " +
                                                "the limit of 3 rebuilds. Please review this track's " +
                                                "lyrics and retry sync."
                                    break
                                }

                                LyricsRebuildResult.NOT_FOUND -> {
                                    preparationErrors +=
                                        "Lyrics sync recovery could not find the matching " +
                                                "pending operation or cloud track."
                                    break
                                }
                            }
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (rebuildError: Exception) {
                            preparationErrors +=
                                "Lyrics sync recovery failed: " +
                                        (rebuildError.message ?: "unknown error")
                            break
                        }

                        // This line is unreachable after the when branches' break/continue.
                        error("Unexpected lyrics recovery state.")
                    }

                    val resultsById = response.results.associateBy { it.opId }
                    var missingResult = false

                    for ((local, wire) in batch) {
                        val result = resultsById[wire.opId]

                        if (result == null) {
                            missingResult = true
                            continue
                        }

                        acknowledge(local, result)
                        pushedCount++
                    }

                    batchCount++

                    // Do not repeatedly resend a malformed or incomplete
                    // response in the same run. Unacknowledged operations
                    // remain pending for the next attempt.
                    if (missingResult) break
                }

                SyncRunResult(
                    pushedOperations = pushedCount,
                    deferredOperations = deferredCount,
                    lyricsPreparationErrors = preparationErrors
                )
            }
        }

    private suspend fun toWireOperation(
        local: SyncOperationEntity
    ): SyncPushOperation? {
        return when (local.opType) {
            "TRACK_IMPORT" -> {
                val track = dao.getTrackById(local.entityId) ?: return null

                val aliases = runCatching {
                    json.decodeFromString<List<String>>(
                        track.voiceAliasesJson
                    )
                }.getOrDefault(emptyList())

                val payload = buildJsonObject {
                    put("tab_local_id", track.id)
                    put("media_type", track.mediaType)
                    put("title", track.title)
                    put("voice_aliases", buildJsonArray {
                        aliases.forEach { add(kotlinx.serialization.json.JsonPrimitive(it)) }
                    })
                    put("format", track.format)
                    put("size_bytes", track.sizeBytes)
                    put("duration_ms", track.durationMs)
                    put("sha256", track.sha256)

                    // Lyrics are registered separately through the
                    // signed lyrics-transfer workflow.
                    put("lyrics", JsonArray(emptyList()))
                }

                SyncPushOperation(
                    opId = local.opId,
                    type = "track.register",
                    payload = payload
                )
            }

            "TRACK_RENAME" -> {
                val payload = json.parseToJsonElement(
                    local.payloadJson
                ).jsonObject

                val title = payload["title"]
                    ?.jsonPrimitive
                    ?.contentOrNull
                    ?: dao.getTrackById(local.entityId)?.title
                    ?: return null

                SyncPushOperation(
                    opId = local.opId,
                    type = "track.rename",
                    payload = buildJsonObject {
                        put("tab_local_id", local.entityId)
                        put("title", title)
                    }
                )
            }

            "TRACK_DELETE" -> {
                SyncPushOperation(
                    opId = local.opId,
                    type = "track.delete",
                    payload = buildJsonObject {
                        put("tab_local_id", local.entityId)
                    }
                )
            }

            "TRACK_LYRICS_UPDATE" -> {
                val payload = json.parseToJsonElement(
                    local.payloadJson
                ).jsonObject

                SyncPushOperation(
                    opId = local.opId,
                    type = "track.lyrics.update",
                    payload = payload
                )
            }

            // These are not supported by the tablet sync-push contract
            // currently documented in docs/openapi.yaml.
            "ALBUM_UPSERT",
            "ALBUM_DELETE",
            "LYRICS_UPSERT" -> null

            else -> null
        }
    }

    private suspend fun acknowledge(
        local: SyncOperationEntity,
        result: SyncPushResult
    ) {
        when (local.opType) {
            "TRACK_IMPORT" -> {
                if (result.ignored != null) {
                    outbox.confirmOperation(result.opId)
                    return
                }

                val cloudTrackId = result.trackId
                    ?: error(
                        "Registration result ${result.opId} has no track_id."
                    )

                val localTrackId = result.tabLocalId ?: local.entityId

                require(localTrackId == local.entityId) {
                    "Registration result returned an unexpected tab_local_id."
                }

                val updated = dao.setTrackCloudId(
                    localTrackId = localTrackId,
                    cloudTrackId = cloudTrackId
                )

                check(updated == 1) {
                    "Could not persist cloud track ID for $localTrackId."
                }

                // Persist registration acknowledgement before beginning
                // lyrics work. A later sync run can recover if upload fails.
                outbox.confirmOperation(result.opId)

                try {
                    lyricsCoordinator.onTrackRegistered(localTrackId)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    // Registration is already acknowledged. The next sync run
                    // can retry lyrics preparation.
                }
            }

            "TRACK_LYRICS_UPDATE" -> {
                lyricsCoordinator.onPushResult(result)

                // Also covers legacy operations without a transfer-job row.
                outbox.confirmOperation(result.opId)
            }

            else -> {
                outbox.confirmOperation(result.opId)
            }
        }
    }

    private suspend fun pullWithAuthRetry(
        since: Long
    ): SyncPullResponse {
        val token = obtainAccessToken(force = false)

        return try {
            api.pullOperations(since, token)
        } catch (error: CloudApiException) {
            if (error.statusCode != 401) throw error

            val refreshedToken = obtainAccessToken(force = true)
            api.pullOperations(since, refreshedToken)
        }
    }

    private suspend fun pushWithAuthRetry(
        operations: List<SyncPushOperation>
    ): SyncPushResponse {
        val token = obtainAccessToken(force = false)

        return try {
            api.pushOperations(operations, token)
        } catch (error: CloudApiException) {
            if (error.statusCode != 401) throw error

            val refreshedToken = obtainAccessToken(force = true)
            api.pushOperations(operations, refreshedToken)
        }
    }

    private suspend fun obtainAccessToken(
        force: Boolean
    ): String {
        return when (
            val result = authRepository.refreshAccessToken(force)
        ) {
            is RefreshOutcome.Refreshed -> result.accessToken

            is RefreshOutcome.TransientFailure -> throw result.error

            RefreshOutcome.SessionDead ->
                throw IllegalStateException("Tablet session has expired.")

            RefreshOutcome.DeviceDeleted ->
                throw IllegalStateException("This tablet has been removed.")
        }
    }

    companion object {
        private const val MAX_OPERATIONS_PER_REQUEST = 100
        private const val MAX_BATCHES_PER_RUN = 10
    }
}
