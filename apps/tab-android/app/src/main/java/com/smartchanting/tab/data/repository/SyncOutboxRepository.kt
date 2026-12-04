package com.smartchanting.tab.data.repository

import com.smartchanting.tab.data.database.MediaDao
import com.smartchanting.tab.data.database.SyncOperationEntity
import com.smartchanting.tab.data.database.SyncStateEntity
import com.smartchanting.tab.media.id.IdGenerator
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter

interface SyncOutboxSink {
    suspend fun enqueueOperation(
        opType: String,
        entityType: String,
        entityId: String,
        payloadJson: String,
        opId: String? = null
    ): String

    suspend fun pendingOperations(): List<SyncOperationEntity>

    suspend fun confirmOperation(opId: String)

    suspend fun applyCloudSyncSequence(newSeq: Long)
}

class LocalSyncOutboxRepository(
    private val dao: MediaDao,
    private val idGenerator: IdGenerator
) : SyncOutboxSink {

    override suspend fun enqueueOperation(
        opType: String,
        entityType: String,
        entityId: String,
        payloadJson: String,
        opId: String?
    ): String {
        val resolvedOpId = opId?.takeIf { it.isNotBlank() } ?: idGenerator.newId()
        val now = formatIsoUtcNow()
        dao.insertSyncOperationIgnoreDuplicate(
            SyncOperationEntity(
                opId = resolvedOpId,
                opType = opType,
                entityType = entityType,
                entityId = entityId,
                payloadJson = payloadJson,
                status = "PENDING",
                createdAt = now
            )
        )
        return resolvedOpId
    }

    override suspend fun pendingOperations(): List<SyncOperationEntity> =
        dao.getPendingSyncOperations()

    override suspend fun confirmOperation(opId: String) {
        dao.markSyncOperationConfirmed(opId)
    }

    override suspend fun applyCloudSyncSequence(newSeq: Long) {
        val existing = dao.getSyncState()
        if (existing == null || newSeq > existing.lastCommittedSyncSeq) {
            dao.upsertSyncState(
                SyncStateEntity(
                    id = "default",
                    lastCommittedSyncSeq = newSeq,
                    updatedAt = formatIsoUtcNow()
                )
            )
        }
    }
}

internal fun formatIsoUtcNow(): String =
    DateTimeFormatter.ISO_INSTANT.format(Instant.now().atZone(ZoneOffset.UTC))