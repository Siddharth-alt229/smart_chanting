package com.smartchanting.tab.data.database

import android.content.Context
import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.Transaction
import androidx.room.Update
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import kotlinx.coroutines.flow.Flow

@Entity(
    tableName = "tracks",
    indices = [
        Index(value = ["device_id"]),
        Index(value = ["media_type"]),
        Index(value = ["sha256"]),
        Index(value = ["cloud_track_id"], unique = true)
    ]
)
data class TrackEntity(
    @PrimaryKey
    @ColumnInfo(name = "_id") val id: String,
    @ColumnInfo(name = "cloud_lyrics_revision")
    val cloudLyricsRevision: Long = 0L,
    @ColumnInfo(name = "device_id") val deviceId: String,
    @ColumnInfo(name = "media_type") val mediaType: String, // "audio" | "video"
    @ColumnInfo(name = "title") val title: String,
    @ColumnInfo(name = "voice_aliases_json") val voiceAliasesJson: String, // JSON array of String
    @ColumnInfo(name = "format") val format: String, // "mp3" | "wav" | "mp4"
    @ColumnInfo(name = "size_bytes") val sizeBytes: Long,
    @ColumnInfo(name = "duration_ms") val durationMs: Long,
    @ColumnInfo(name = "sha256") val sha256: String,
    @ColumnInfo(name = "state") val state: String, // pending_transfer | available | missing | pending_delete | failed
    @ColumnInfo(name = "revision") val revision: Long,
    @ColumnInfo(name = "created_by") val createdBy: String,
    @ColumnInfo(name = "deleted_at") val deletedAt: String?,
    @ColumnInfo(name = "created_at") val createdAt: String,
    @ColumnInfo(name = "updated_at") val updatedAt: String,
    // Local operational metadata (never conflated with cloud state)
    @ColumnInfo(name = "local_file_path") val localFilePath: String?,
    @ColumnInfo(name = "local_state") val localState: String, // not_downloaded | importing | available | missing | verification_failed | pending_delete
    @ColumnInfo(name = "verified_sha256") val verifiedSha256: String?,
    @ColumnInfo(name = "verified_size_bytes") val verifiedSizeBytes: Long?,
    @ColumnInfo(name = "local_imported_at") val localImportedAt: String?,
    @ColumnInfo(name = "last_verified_at") val lastVerifiedAt: String?,
    @ColumnInfo(name = "last_error") val lastError: String? = null,
    @ColumnInfo(name = "cloud_track_id")
    val cloudTrackId: String? = null,
    @ColumnInfo(name = "cloud_lyrics_json") val cloudLyricsJson: String = "[]"
)

@Entity(
    tableName = "albums",
    indices = [
        Index(value = ["device_id"]),
        Index(value = ["media_type"])
    ]
)
data class AlbumEntity(
    @PrimaryKey
    @ColumnInfo(name = "_id") val id: String,
    @ColumnInfo(name = "device_id") val deviceId: String,
    @ColumnInfo(name = "name") val name: String,
    @ColumnInfo(name = "description") val description: String,
    @ColumnInfo(name = "media_type") val mediaType: String, // "audio" | "video"
    @ColumnInfo(name = "revision") val revision: Long,
    @ColumnInfo(name = "created_by") val createdBy: String,
    @ColumnInfo(name = "deleted_at") val deletedAt: String?,
    @ColumnInfo(name = "created_at") val createdAt: String,
    @ColumnInfo(name = "updated_at") val updatedAt: String,
    @ColumnInfo(name = "cloud_album_id") val cloudAlbumId: String? = null
)

@Entity(
    tableName = "album_tracks",
    primaryKeys = ["album_id", "track_id"],
    foreignKeys = [
        ForeignKey(
            entity = AlbumEntity::class,
            parentColumns = ["_id"],
            childColumns = ["album_id"],
            onDelete = ForeignKey.CASCADE
        ),
        ForeignKey(
            entity = TrackEntity::class,
            parentColumns = ["_id"],
            childColumns = ["track_id"],
            onDelete = ForeignKey.RESTRICT
        )
    ],
    indices = [
        Index(value = ["album_id", "position"], unique = true),
        Index(value = ["track_id"])
    ]
)
data class AlbumTrackEntity(
    @ColumnInfo(name = "album_id") val albumId: String,
    @ColumnInfo(name = "track_id") val trackId: String,
    @ColumnInfo(name = "position") val position: Int
)

@Entity(
    tableName = "lyrics",
    foreignKeys = [
        ForeignKey(
            entity = TrackEntity::class,
            parentColumns = ["_id"],
            childColumns = ["track_id"],
            onDelete = ForeignKey.CASCADE
        )
    ],
    indices = [
        Index(value = ["track_id"]),
        Index(value = ["track_id", "lang"], unique = true)
    ]
)
data class LyricsEntity(
    @PrimaryKey
    @ColumnInfo(name = "id") val id: String,
    @ColumnInfo(name = "track_id") val trackId: String,
    @ColumnInfo(name = "lang") val lang: String,
    @ColumnInfo(name = "filename") val filename: String,
    @ColumnInfo(name = "sha256") val sha256: String,
    @ColumnInfo(name = "local_file_path") val localFilePath: String,
    @ColumnInfo(name = "created_at") val createdAt: String,
    @ColumnInfo(name = "updated_at") val updatedAt: String,
    @ColumnInfo(name = "cloud_sha256")
    val cloudSha256: String? = null,

    @ColumnInfo(name = "cloud_filename")
    val cloudFilename: String? = null
)

@Entity(tableName = "sync_state")
data class SyncStateEntity(
    @PrimaryKey
    @ColumnInfo(name = "id") val id: String = "default",
    @ColumnInfo(name = "last_committed_sync_seq") val lastCommittedSyncSeq: Long = 0L,
    @ColumnInfo(name = "updated_at") val updatedAt: String = ""
)

@Entity(
    tableName = "sync_operations",
    indices = [
        Index(value = ["status"]),
        Index(value = ["created_at"])
    ]
)
data class SyncOperationEntity(
    @PrimaryKey
    @ColumnInfo(name = "op_id") val opId: String,
    @ColumnInfo(name = "op_type") val opType: String, // TRACK_IMPORT | TRACK_DELETE | LYRICS_UPSERT | ALBUM_UPSERT | ALBUM_DELETE
    @ColumnInfo(name = "entity_type") val entityType: String, // track | album | lyrics
    @ColumnInfo(name = "entity_id") val entityId: String,
    @ColumnInfo(name = "payload_json") val payloadJson: String,
    @ColumnInfo(name = "status") val status: String = "PENDING", // PENDING | CONFIRMED
    @ColumnInfo(name = "created_at") val createdAt: String
)

@Entity(
    tableName = "lyrics_transfer_jobs",
    indices = [
        Index(value = ["track_id"]),
        Index(value = ["state"]),
        Index(value = ["created_at"])
    ]
)
data class LyricsTransferJobEntity(
    @PrimaryKey
    @ColumnInfo(name = "job_id")
    val jobId: String,

    @ColumnInfo(name = "track_id")
    val trackId: String,

    @ColumnInfo(name = "cloud_track_id")
    val cloudTrackId: String,

    @ColumnInfo(name = "op_id")
    val opId: String,

    @ColumnInfo(name = "desired_lyrics_json")
    val desiredLyricsJson: String,

    @ColumnInfo(name = "upload_files_json")
    val uploadFilesJson: String,

    @ColumnInfo(name = "transfer_id")
    val transferId: String? = null,

    @ColumnInfo(name = "expires_at")
    val expiresAt: String? = null,

    @ColumnInfo(name = "state")
    val state: String,

    @ColumnInfo(name = "created_at")
    val createdAt: String,

    @ColumnInfo(name = "updated_at")
    val updatedAt: String,

    @ColumnInfo(name = "rebuild_attempts")
    val rebuildAttempts: Int = 0
)

@Entity(
    tableName = "incoming_lyrics_metadata",
    indices = [Index(value = ["updated_at"])]
)
data class IncomingLyricsMetadataEntity(
    @PrimaryKey
    @ColumnInfo(name = "cloud_track_id")
    val cloudTrackId: String,

    @ColumnInfo(name = "lyrics_json")
    val lyricsJson: String,

    @ColumnInfo(name = "revision")
    val revision: Long,

    @ColumnInfo(name = "updated_at")
    val updatedAt: String
)

@Entity(
    tableName = "incoming_lyrics_transfer_metadata",
    indices = [
        Index(value = ["cloud_track_id"]),
        Index(value = ["updated_at"])
    ]
)
data class IncomingLyricsTransferMetadataEntity(
    @PrimaryKey
    @ColumnInfo(name = "transfer_id")
    val transferId: String,

    @ColumnInfo(name = "cloud_track_id")
    val cloudTrackId: String,

    @ColumnInfo(name = "lyrics_json")
    val lyricsJson: String,

    @ColumnInfo(name = "revision")
    val revision: Long,

    @ColumnInfo(name = "updated_at")
    val updatedAt: String
)

@Entity(
    tableName = "incoming_lyrics_transfers",
    indices = [
        Index(value = ["cloud_track_id"]),
        Index(value = ["state"])
    ]
)
data class IncomingLyricsTransferEntity(
    @PrimaryKey
    @ColumnInfo(name = "transfer_id")
    val transferId: String,

    @ColumnInfo(name = "cloud_track_id")
    val cloudTrackId: String,

    @ColumnInfo(name = "state")
    val state: String,

    @ColumnInfo(name = "staged_files_json")
    val stagedFilesJson: String = "[]",

    @ColumnInfo(name = "last_error")
    val lastError: String? = null,

    @ColumnInfo(name = "created_at")
    val createdAt: String,

    @ColumnInfo(name = "updated_at")
    val updatedAt: String
)

data class CloudLyricsStateRow(
    val lang: String,
    val filename: String,
    val sha256: String
)
@Dao
interface MediaDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertIncomingLyricsTransferMetadata(
        metadata: IncomingLyricsTransferMetadataEntity
    )

    @Query(
        """
    SELECT * FROM incoming_lyrics_transfer_metadata
    WHERE transfer_id = :transferId
    LIMIT 1
    """
    )
    suspend fun getIncomingLyricsTransferMetadata(
        transferId: String
    ): IncomingLyricsTransferMetadataEntity?

    @Query(
        """
    DELETE FROM incoming_lyrics_transfer_metadata
    WHERE transfer_id = :transferId
    """
    )
    suspend fun deleteIncomingLyricsTransferMetadata(
        transferId: String
    )

    @Query(
        """
    DELETE FROM incoming_lyrics_transfer_metadata
    WHERE cloud_track_id = :cloudTrackId
      AND (:exceptTransferId IS NULL OR transfer_id != :exceptTransferId)
    """
    )
    suspend fun deleteOtherIncomingLyricsTransferMetadata(
        cloudTrackId: String,
        exceptTransferId: String?
    )

    @Query(
        """
    DELETE FROM incoming_lyrics_transfer_metadata
    WHERE cloud_track_id = :cloudTrackId
      AND transfer_id IN (
          SELECT transfer_id
          FROM incoming_lyrics_transfers
          WHERE cloud_track_id = :cloudTrackId
            AND state = 'SUPERSEDED'
      )
    """
    )
    suspend fun deleteSupersededIncomingLyricsTransferMetadata(
        cloudTrackId: String
    )

    @Query(
        """
    UPDATE sync_operations
    SET op_id = :newOpId,
        payload_json = :payloadJson
    WHERE op_id = :oldOpId
      AND status = 'PENDING'
    """
    )
    suspend fun replacePendingSyncOperation(
        oldOpId: String,
        newOpId: String,
        payloadJson: String
    ): Int

    @Query(
        """
        UPDATE sync_operations
        SET payload_json = :payloadJson
        WHERE op_id = :opId
          AND status = 'PENDING'
        """
    )
    suspend fun updatePendingSyncOperationPayload(
        opId: String,
        payloadJson: String
    ): Int

    @Query(
        """
    UPDATE lyrics_transfer_jobs
    SET op_id = :newOpId,
        desired_lyrics_json = :desiredLyricsJson,
        upload_files_json = :uploadFilesJson,
        transfer_id = :transferId,
        expires_at = :expiresAt,
        rebuild_attempts = :rebuildAttempts,
        state = 'QUEUED',
        updated_at = :updatedAt
    WHERE job_id = :jobId
      AND op_id = :oldOpId
      AND state = 'QUEUED'
    """
    )
    suspend fun replaceQueuedLyricsTransferJob(
        jobId: String,
        oldOpId: String,
        newOpId: String,
        desiredLyricsJson: String,
        uploadFilesJson: String,
        transferId: String?,
        expiresAt: String?,
        rebuildAttempts: Int,
        updatedAt: String
    ): Int

    @Transaction
    suspend fun replaceQueuedLyricsOperationAtomically(
        jobId: String,
        oldOpId: String,
        newOpId: String,
        payloadJson: String,
        desiredLyricsJson: String,
        uploadFilesJson: String,
        transferId: String?,
        expiresAt: String?,
        rebuildAttempts: Int,
        updatedAt: String
    ) {
        val operationUpdated = replacePendingSyncOperation(
            oldOpId = oldOpId,
            newOpId = newOpId,
            payloadJson = payloadJson
        )

        check(operationUpdated == 1) {
            "The stale lyrics outbox operation is no longer pending."
        }

        val jobUpdated = replaceQueuedLyricsTransferJob(
            jobId = jobId,
            oldOpId = oldOpId,
            newOpId = newOpId,
            desiredLyricsJson = desiredLyricsJson,
            uploadFilesJson = uploadFilesJson,
            transferId = transferId,
            expiresAt = expiresAt,
            rebuildAttempts = rebuildAttempts,
            updatedAt = updatedAt
        )

        check(jobUpdated == 1) {
            "The stale lyrics transfer job could not be replaced."
        }
    }

    @Query(
        """
    UPDATE incoming_lyrics_transfers
    SET state = 'SUPERSEDED',
        last_error = 'Superseded by a newer lyrics update.',
        updated_at = :updatedAt
    WHERE cloud_track_id = :cloudTrackId
      AND (:exceptTransferId IS NULL OR transfer_id != :exceptTransferId)
      AND state NOT IN ('ACKNOWLEDGED', 'SUPERSEDED')
      AND EXISTS (
          SELECT 1
          FROM incoming_lyrics_transfer_metadata m
          WHERE m.transfer_id = incoming_lyrics_transfers.transfer_id
            AND m.cloud_track_id = :cloudTrackId
      )
    """
    )
    suspend fun supersedeIncomingLyricsTransfers(
        cloudTrackId: String,
        exceptTransferId: String?,
        updatedAt: String
    )
    @Query(
        """
    SELECT * FROM incoming_lyrics_transfers
    WHERE cloud_track_id = :cloudTrackId
    ORDER BY created_at ASC
    """
    )
    suspend fun getIncomingLyricsTransfersForTrack(
        cloudTrackId: String
    ): List<IncomingLyricsTransferEntity>

    @Query(
        """
    SELECT * FROM incoming_lyrics_metadata
    ORDER BY updated_at ASC
    """
    )
    suspend fun getIncomingLyricsMetadataRows():
            List<IncomingLyricsMetadataEntity>
    @Query(
        """
    SELECT * FROM tracks
    WHERE cloud_track_id = :cloudTrackId
    LIMIT 1
    """
    )
    suspend fun getTrackByCloudId(cloudTrackId: String): TrackEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertIncomingLyricsMetadata(
        metadata: IncomingLyricsMetadataEntity
    )

    @Query(
        """
    SELECT * FROM incoming_lyrics_metadata
    WHERE cloud_track_id = :cloudTrackId
    LIMIT 1
    """
    )
    suspend fun getIncomingLyricsMetadata(
        cloudTrackId: String
    ): IncomingLyricsMetadataEntity?

    @Query("DELETE FROM album_tracks WHERE track_id = :trackId")
    suspend fun removeTrackFromAllAlbums(trackId: String)

    @Query(
        """
    DELETE FROM incoming_lyrics_metadata
    WHERE cloud_track_id = :cloudTrackId
    """
    )
    suspend fun deleteIncomingLyricsMetadata(cloudTrackId: String)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertIncomingLyricsTransfer(
        transfer: IncomingLyricsTransferEntity
    )

    @Query(
        """
    SELECT * FROM incoming_lyrics_transfers
    WHERE transfer_id = :transferId
    LIMIT 1
    """
    )
    suspend fun getIncomingLyricsTransfer(
        transferId: String
    ): IncomingLyricsTransferEntity?

    @Query(
        """
    SELECT * FROM incoming_lyrics_transfers
    WHERE state NOT IN ('ACKNOWLEDGED', 'SUPERSEDED')
    ORDER BY created_at ASC
    """
    )
    suspend fun getPendingIncomingLyricsTransfers():
            List<IncomingLyricsTransferEntity>

    @Query(
        """
    UPDATE incoming_lyrics_transfers
    SET state = :state,
        staged_files_json = :stagedFilesJson,
        last_error = :lastError,
        updated_at = :updatedAt
    WHERE transfer_id = :transferId
    """
    )
    suspend fun updateIncomingLyricsTransfer(
        transferId: String,
        state: String,
        stagedFilesJson: String,
        lastError: String?,
        updatedAt: String
    )

    @Query(
        """
    DELETE FROM incoming_lyrics_transfers
    WHERE transfer_id = :transferId
    """
    )
    suspend fun deleteIncomingLyricsTransfer(transferId: String)
    @Query(
        """
    SELECT tracks.*
    FROM tracks
    WHERE tracks.deleted_at IS NULL
      AND (
          SELECT COUNT(*)
          FROM lyrics
          WHERE lyrics.track_id = tracks._id
      ) >= 0
    ORDER BY tracks.created_at DESC
    """
    )
    fun observeActiveTracks(): Flow<List<TrackEntity>>

    @Query(
        """
    SELECT tracks.*
    FROM tracks
    WHERE tracks.deleted_at IS NULL
      AND tracks.media_type = :mediaType
      AND (
          SELECT COUNT(*)
          FROM lyrics
          WHERE lyrics.track_id = tracks._id
      ) >= 0
    ORDER BY tracks.created_at DESC
    """
    )
    fun observeActiveTracksByType(mediaType: String): Flow<List<TrackEntity>>

    @Query("SELECT * FROM tracks WHERE _id = :trackId LIMIT 1")
    suspend fun getTrackById(trackId: String): TrackEntity?

    @Query(
        """
    SELECT * FROM tracks
    WHERE deleted_at IS NOT NULL
      AND local_state = 'pending_delete'
    ORDER BY updated_at ASC
    """
    )
    suspend fun getTracksPendingLocalDeletion(): List<TrackEntity>

    @Query("SELECT * FROM tracks WHERE sha256 = :sha256 AND deleted_at IS NULL")
    suspend fun findActiveTracksBySha256(sha256: String): List<TrackEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertTrack(track: TrackEntity)

    @Update
    suspend fun updateTrack(track: TrackEntity)

    @Query("SELECT * FROM albums WHERE deleted_at IS NULL ORDER BY name ASC")
    fun observeActiveAlbums(): Flow<List<AlbumEntity>>

    @Query("SELECT * FROM albums WHERE deleted_at IS NULL AND media_type = :mediaType ORDER BY name ASC")
    fun observeActiveAlbumsByType(mediaType: String): Flow<List<AlbumEntity>>

    @Query("SELECT * FROM albums WHERE _id = :albumId LIMIT 1")
    suspend fun getAlbumById(albumId: String): AlbumEntity?

    @Query(
        """
    SELECT * FROM albums
    WHERE cloud_album_id = :cloudAlbumId
    LIMIT 1
    """
    )
    suspend fun getAlbumByCloudId(cloudAlbumId: String): AlbumEntity?

    @Query(
        """
    SELECT device_id FROM tracks
    UNION
    SELECT device_id FROM albums
    LIMIT 1
    """
    )
    suspend fun getAnyDeviceId(): String?

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertAlbumIfAbsent(album: AlbumEntity): Long

    @Update
    suspend fun updateAlbumRow(album: AlbumEntity)

    @Transaction
    suspend fun upsertAlbum(album: AlbumEntity) {
        val insertedRowId = insertAlbumIfAbsent(album)

        if (insertedRowId == -1L) {
            updateAlbumRow(album)
        }
    }

    @Query(
        """
        UPDATE albums
        SET cloud_album_id = :cloudAlbumId
        WHERE _id = :albumId
          AND (cloud_album_id IS NULL OR cloud_album_id = :cloudAlbumId)
        """
    )
    suspend fun setAlbumCloudId(
        albumId: String,
        cloudAlbumId: String
    ): Int

    @Query("SELECT * FROM album_tracks WHERE album_id = :albumId ORDER BY position ASC")
    suspend fun getAlbumTracksOrdered(albumId: String): List<AlbumTrackEntity>

    @Query("SELECT * FROM album_tracks WHERE album_id = :albumId ORDER BY position ASC")
    fun observeAlbumTracksOrdered(albumId: String): Flow<List<AlbumTrackEntity>>

    @Query("SELECT COALESCE(MAX(position), -1) FROM album_tracks WHERE album_id = :albumId")
    suspend fun maxPositionInAlbum(albumId: String): Int

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertAlbumTrackIgnoreConflict(item: AlbumTrackEntity): Long

    @Query("DELETE FROM album_tracks WHERE album_id = :albumId AND track_id = :trackId")
    suspend fun removeTrackFromAlbum(albumId: String, trackId: String)

    @Query("DELETE FROM album_tracks WHERE album_id = :albumId")
    suspend fun clearAlbumTracks(albumId: String)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertAllAlbumTracks(items: List<AlbumTrackEntity>)

    @Transaction
    suspend fun replaceAlbumOrder(albumId: String, orderedTrackIds: List<String>) {
        clearAlbumTracks(albumId)
        val rows = orderedTrackIds.distinct().mapIndexed { index, trackId ->
            AlbumTrackEntity(albumId = albumId, trackId = trackId, position = index)
        }
        insertAllAlbumTracks(rows)
    }

    @Query("SELECT * FROM lyrics WHERE track_id = :trackId ORDER BY lang ASC")
    suspend fun getLyricsForTrack(trackId: String): List<LyricsEntity>

    @Query("SELECT * FROM lyrics WHERE track_id = :trackId AND lang = :lang LIMIT 1")
    suspend fun getLyricsForTrackAndLang(trackId: String, lang: String): LyricsEntity?

    @Query("SELECT COUNT(*) FROM lyrics WHERE track_id = :trackId")
    suspend fun countLyricsForTrack(trackId: String): Int

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertLyrics(entry: LyricsEntity)

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertSyncOperationIgnoreDuplicate(op: SyncOperationEntity): Long

    @Query("SELECT * FROM sync_operations WHERE status = 'PENDING' ORDER BY created_at ASC")
    suspend fun getPendingSyncOperations(): List<SyncOperationEntity>

    @Query("UPDATE sync_operations SET status = 'CONFIRMED' WHERE op_id = :opId")
    suspend fun markSyncOperationConfirmed(opId: String)

    @Query("SELECT * FROM sync_state WHERE id = 'default' LIMIT 1")
    suspend fun getSyncState(): SyncStateEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertSyncState(state: SyncStateEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertLyricsTransferJob(job: LyricsTransferJobEntity)

    @Query("SELECT * FROM lyrics_transfer_jobs WHERE job_id = :jobId LIMIT 1")
    suspend fun getLyricsTransferJob(jobId: String): LyricsTransferJobEntity?



    @Query(
        """
    SELECT * FROM tracks
    WHERE cloud_track_id IS NOT NULL
      AND media_type = 'audio'
      AND deleted_at IS NULL
    ORDER BY created_at ASC
    """
    )
    suspend fun getRegisteredAudioTracks(): List<TrackEntity>
    @Query("DELETE FROM lyrics WHERE track_id = :trackId")
    suspend fun deleteLyricsForTrack(trackId: String)

    @Transaction
    suspend fun replaceLyricsForTrack(
        trackId: String,
        entries: List<LyricsEntity>
    ) {
        deleteLyricsForTrack(trackId)

        for (entry in entries) {
            upsertLyrics(entry)
        }
    }
    @Transaction
    suspend fun applyIncomingLyricsUpdate(
        trackId: String,
        entries: List<LyricsEntity>,
        cloudLyricsJson: String,
        cloudLyricsRevision: Long
    ) {
        replaceLyricsForTrack(trackId, entries)

        val track = getTrackById(trackId)
            ?: error("Track disappeared during lyrics installation.")

        updateTrack(
            track.copy(
                cloudLyricsJson = cloudLyricsJson,
                cloudLyricsRevision = cloudLyricsRevision
            )
        )
    }

    @Transaction
    suspend fun markIncomingLyricsConverged(
        trackId: String,
        cloudLyricsJson: String,
        cloudLyricsRevision: Long
    ) {
        val track = getTrackById(trackId)
            ?: error("Track disappeared during lyrics convergence.")

        // Preserve the existing local rows and file paths. Only mark their
        // current contents as matching the newly received cloud state.
        for (entry in getLyricsForTrack(trackId)) {
            upsertLyrics(
                entry.copy(
                    cloudSha256 = entry.sha256,
                    cloudFilename = entry.filename
                )
            )
        }

        updateTrack(
            track.copy(
                cloudLyricsJson = cloudLyricsJson,
                cloudLyricsRevision = cloudLyricsRevision
            )
        )
    }

    @Query(
        """
    UPDATE tracks
    SET cloud_lyrics_revision =
        CASE
            WHEN :revision IS NULL THEN cloud_lyrics_revision
            ELSE :revision
        END
    WHERE _id = :trackId
    """
    )
    suspend fun updateCloudLyricsRevision(
        trackId: String,
        revision: Long?
    )
    @Query(
        """
UPDATE tracks
SET cloud_track_id = :cloudTrackId,
    state = 'available'
WHERE _id = :localTrackId
  AND (cloud_track_id IS NULL OR cloud_track_id = :cloudTrackId)
"""
    )
    suspend fun setTrackCloudId(
        localTrackId: String,
        cloudTrackId: String
    ): Int

    @Query(
        """
    SELECT * FROM sync_operations
    WHERE status = 'PENDING'
    ORDER BY created_at ASC
    """
    )
    fun observePendingSyncOperations(): Flow<List<SyncOperationEntity>>

    @Query(
        """
        SELECT * FROM lyrics_transfer_jobs
        WHERE track_id = :trackId
        ORDER BY created_at DESC
        LIMIT 1
        """
    )

    suspend fun getLatestLyricsTransferJob(
        trackId: String
    ): LyricsTransferJobEntity?

    @Query(
        """
        SELECT * FROM lyrics_transfer_jobs
        WHERE op_id = :opId
        LIMIT 1
        """
    )
    suspend fun getLyricsTransferJobByOpId(
        opId: String
    ): LyricsTransferJobEntity?

    @Query(
        """
    UPDATE tracks
    SET cloud_lyrics_json = :snapshotJson
    WHERE _id = :trackId
    """
    )
    suspend fun updateTrackCloudLyricsSnapshot(
        trackId: String,
        snapshotJson: String
    )

    @Query(
        """
    UPDATE lyrics
    SET cloud_sha256 = NULL,
        cloud_filename = NULL
    WHERE track_id = :trackId
    """
    )
    suspend fun clearLyricsCloudMetadata(trackId: String)

    @Query(
        """
    UPDATE lyrics
    SET cloud_sha256 = :sha256,
        cloud_filename = :filename
    WHERE track_id = :trackId
      AND lang = :lang
      AND filename = :filename
      AND sha256 = :sha256
    """
    )
    suspend fun markLyricsCloudBacked(
        trackId: String,
        lang: String,
        filename: String,
        sha256: String
    )

    @Query(
        """
    SELECT * FROM incoming_lyrics_transfers
    WHERE state = 'SUPERSEDED'
      AND cloud_track_id = :cloudTrackId
    ORDER BY created_at ASC
    """
    )
    suspend fun getSupersededIncomingLyricsTransfers(
        cloudTrackId: String
    ): List<IncomingLyricsTransferEntity>

    @Query(
        """
    UPDATE lyrics_transfer_jobs
    SET state = :state,
        transfer_id = :transferId,
        expires_at = :expiresAt,
        updated_at = :updatedAt
    WHERE job_id = :jobId
    """
    )
    suspend fun updateLyricsTransferJob(
        jobId: String,
        state: String,
        transferId: String?,
        expiresAt: String?,
        updatedAt: String
    )

    @Query("DELETE FROM lyrics_transfer_jobs WHERE job_id = :jobId")
    suspend fun deleteLyricsTransferJob(jobId: String)
    @Transaction
    suspend fun acknowledgeLyricsTransferJob(
        jobId: String,
        trackId: String,
        opId: String,
        snapshotJson: String,
        entries: List<CloudLyricsStateRow>,
        updatedAt: String,
        cloudLyricsRevision: Long?
    ) {
        updateTrackCloudLyricsSnapshot(trackId, snapshotJson)

        clearLyricsCloudMetadata(trackId)

        updateCloudLyricsRevision(
            trackId = trackId,
            revision = cloudLyricsRevision
        )
        for (entry in entries) {
            markLyricsCloudBacked(
                trackId = trackId,
                lang = entry.lang,
                filename = entry.filename,
                sha256 = entry.sha256
            )
        }

        updateLyricsTransferJob(
            jobId = jobId,
            state = "COMPLETE",
            transferId = null,
            expiresAt = null,
            updatedAt = updatedAt
        )

        markSyncOperationConfirmed(opId)
    }

    @Query(
        """
    SELECT MAX(revision) FROM (
        SELECT revision
        FROM incoming_lyrics_metadata
        WHERE cloud_track_id = :cloudTrackId

        UNION ALL

        SELECT revision
        FROM incoming_lyrics_transfer_metadata
        WHERE cloud_track_id = :cloudTrackId
    )
    """
    )
    suspend fun getLatestIncomingLyricsRevision(
        cloudTrackId: String
    ): Long?

    @Query(
        """
    SELECT lyrics_json, revision
    FROM (
        SELECT lyrics_json, revision
        FROM incoming_lyrics_metadata
        WHERE cloud_track_id = :cloudTrackId

        UNION ALL

        SELECT lyrics_json, revision
        FROM incoming_lyrics_transfer_metadata
        WHERE cloud_track_id = :cloudTrackId
    )
    ORDER BY revision DESC
    LIMIT 1
    """
    )
    suspend fun getLatestIncomingLyricsBaseline(
        cloudTrackId: String
    ): IncomingLyricsBaselineRow?

    @Transaction
    suspend fun ignoreLyricsTransferJob(
        jobId: String,
        opId: String,
        updatedAt: String
    ) {
        updateLyricsTransferJob(
            jobId = jobId,
            state = "IGNORED",
            transferId = null,
            expiresAt = null,
            updatedAt = updatedAt
        )

        markSyncOperationConfirmed(opId)
    }
}

data class IncomingLyricsBaselineRow(
    @ColumnInfo(name = "lyrics_json")
    val lyricsJson: String,

    val revision: Long
)

@Database(
    entities = [
        TrackEntity::class,
        AlbumEntity::class,
        AlbumTrackEntity::class,
        LyricsEntity::class,
        SyncStateEntity::class,
        SyncOperationEntity::class,
        LyricsTransferJobEntity::class,
        IncomingLyricsMetadataEntity::class,
        IncomingLyricsTransferEntity::class,
        IncomingLyricsTransferMetadataEntity::class
    ],
    version = 8,
    exportSchema = true
)
abstract class MediaDatabase : RoomDatabase() {
    abstract fun mediaDao(): MediaDao

    companion object {
        const val DATABASE_NAME = "smart_chanting_media.db"

        fun build(context: Context): MediaDatabase {
            return Room.databaseBuilder(
                context.applicationContext,
                MediaDatabase::class.java,
                DATABASE_NAME
            )
                .addMigrations(*ALL_MIGRATIONS)
                .build()
        }

        val ALL_MIGRATIONS: Array<Migration> = arrayOf(
            object : Migration(1, 2) {
                override fun migrate(db: SupportSQLiteDatabase) {
                    db.execSQL(
                        "ALTER TABLE tracks ADD COLUMN cloud_track_id TEXT"
                    )

                    db.execSQL(
                        """
            CREATE UNIQUE INDEX IF NOT EXISTS
            index_tracks_cloud_track_id
            ON tracks(cloud_track_id)
            """.trimIndent()
                    )

                    db.execSQL(
                        "ALTER TABLE lyrics ADD COLUMN cloud_sha256 TEXT"
                    )

                    db.execSQL(
                        "ALTER TABLE lyrics ADD COLUMN cloud_filename TEXT"
                    )

                    db.execSQL(
                        """
            CREATE TABLE IF NOT EXISTS lyrics_transfer_jobs (
                job_id TEXT NOT NULL PRIMARY KEY,
                track_id TEXT NOT NULL,
                cloud_track_id TEXT NOT NULL,
                op_id TEXT NOT NULL,
                desired_lyrics_json TEXT NOT NULL,
                upload_files_json TEXT NOT NULL,
                transfer_id TEXT,
                expires_at TEXT,
                state TEXT NOT NULL,
                created_at TEXT NOT NULL,
                updated_at TEXT NOT NULL
            )
            """.trimIndent()
                    )

                    db.execSQL(
                        """
            CREATE INDEX IF NOT EXISTS
            index_lyrics_transfer_jobs_track_id
            ON lyrics_transfer_jobs(track_id)
            """.trimIndent()
                    )

                    db.execSQL(
                        """
            CREATE INDEX IF NOT EXISTS
            index_lyrics_transfer_jobs_state
            ON lyrics_transfer_jobs(state)
            """.trimIndent()
                    )

                    db.execSQL(
                        """
            CREATE INDEX IF NOT EXISTS
            index_lyrics_transfer_jobs_created_at
            ON lyrics_transfer_jobs(created_at)
            """.trimIndent()
                    )
                }

            },
            object : Migration(2, 3) {
                override fun migrate(db: SupportSQLiteDatabase) {
                    db.execSQL(
                        """
            ALTER TABLE tracks
            ADD COLUMN cloud_lyrics_json TEXT NOT NULL DEFAULT '[]'
            """.trimIndent()
                    )
                }
            },
            object : Migration(3, 4) {
                override fun migrate(db: SupportSQLiteDatabase) {
                    db.execSQL(
                        """
            CREATE TABLE IF NOT EXISTS incoming_lyrics_metadata (
                cloud_track_id TEXT NOT NULL PRIMARY KEY,
                lyrics_json TEXT NOT NULL,
                revision INTEGER NOT NULL,
                updated_at TEXT NOT NULL
            )
            """.trimIndent()
                    )

                    db.execSQL(
                        """
            CREATE INDEX IF NOT EXISTS
            index_incoming_lyrics_metadata_updated_at
            ON incoming_lyrics_metadata(updated_at)
            """.trimIndent()
                    )

                    db.execSQL(
                        """
            CREATE TABLE IF NOT EXISTS incoming_lyrics_transfers (
                transfer_id TEXT NOT NULL PRIMARY KEY,
                cloud_track_id TEXT NOT NULL,
                state TEXT NOT NULL,
                staged_files_json TEXT NOT NULL,
                last_error TEXT,
                created_at TEXT NOT NULL,
                updated_at TEXT NOT NULL
            )
            """.trimIndent()
                    )

                    db.execSQL(
                        """
            CREATE INDEX IF NOT EXISTS
            index_incoming_lyrics_transfers_cloud_track_id
            ON incoming_lyrics_transfers(cloud_track_id)
            """.trimIndent()
                    )

                    db.execSQL(
                        """
            CREATE INDEX IF NOT EXISTS
            index_incoming_lyrics_transfers_state
            ON incoming_lyrics_transfers(state)
            """.trimIndent()
                    )
                }
            },
            object : Migration(4, 5) {
                override fun migrate(db: SupportSQLiteDatabase) {
                    db.execSQL(
                        """
            CREATE TABLE IF NOT EXISTS incoming_lyrics_transfer_metadata (
                transfer_id TEXT NOT NULL PRIMARY KEY,
                cloud_track_id TEXT NOT NULL,
                lyrics_json TEXT NOT NULL,
                revision INTEGER NOT NULL,
                updated_at TEXT NOT NULL
            )
            """.trimIndent()
                    )

                    db.execSQL(
                        """
            CREATE INDEX IF NOT EXISTS
            index_incoming_lyrics_transfer_metadata_cloud_track_id
            ON incoming_lyrics_transfer_metadata(cloud_track_id)
            """.trimIndent()
                    )

                    db.execSQL(
                        """
            CREATE INDEX IF NOT EXISTS
            index_incoming_lyrics_transfer_metadata_updated_at
            ON incoming_lyrics_transfer_metadata(updated_at)
            """.trimIndent()
                    )
                }
            },
            object : Migration(5, 6) {
                override fun migrate(db: SupportSQLiteDatabase) {
                    db.execSQL(
                        """
            ALTER TABLE tracks
            ADD COLUMN cloud_lyrics_revision INTEGER NOT NULL DEFAULT 0
            """.trimIndent()
                    )
                }
            },
            object : Migration(6, 7) {
                override fun migrate(db: SupportSQLiteDatabase) {
                    db.execSQL(
                        """
            ALTER TABLE lyrics_transfer_jobs
            ADD COLUMN rebuild_attempts INTEGER NOT NULL DEFAULT 0
            """.trimIndent()
                    )
                }
            },
            object : Migration(7, 8) {
                override fun migrate(db: SupportSQLiteDatabase) {
                    db.execSQL(
                        """
                        ALTER TABLE albums
                        ADD COLUMN cloud_album_id TEXT
                        """.trimIndent()
                    )
                }
            }
        )
    }
}