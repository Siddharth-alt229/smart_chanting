package com.smartchanting.tab.filemanager.viewmodel

import android.content.Context
import android.net.Uri
import android.os.Environment
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.smartchanting.tab.data.ActiveSession
import com.smartchanting.tab.data.isAllowedTabRole
import com.smartchanting.tab.media.library.Album
import com.smartchanting.tab.media.library.Bcp47LanguageValidator
import com.smartchanting.tab.media.library.DuplicateAction
import com.smartchanting.tab.media.library.ImportOutcome
import com.smartchanting.tab.media.library.LanguageValidationResult
import com.smartchanting.tab.media.library.LyricsEntry
import com.smartchanting.tab.media.library.MediaLibrary
import com.smartchanting.tab.media.library.MediaLibraryRepository
import com.smartchanting.tab.media.library.Track
import com.smartchanting.tab.media.storage.MediaError
import com.smartchanting.tab.media.storage.MediaStorageManager
import com.smartchanting.tab.media.storage.MediaType
import com.smartchanting.tab.media.library.StagedSource
import com.smartchanting.tab.media.storage.StorageAvailability
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.io.File
import java.util.Locale
import com.smartchanting.tab.data.sync.LyricsTransferCoordinator
import com.smartchanting.tab.data.sync.SyncRunResult

enum class LibraryTab {
    ALL_TRACKS,
    AUDIO_TRACKS,
    VIDEO_TRACKS,
    ALBUMS
}

data class PendingDuplicatePrompt(
    val source: StagedSource,
    val customTitle: String?,
    val existingTrackTitle: String,
    val candidateSha256: String,
    val displayName: String
)

data class PendingLyricsPrompt(
    val trackId: String,
    val filename: String,
    val suggestedTag: String,
    val contentBytes: ByteArray,
    val errorDetail: String? = null
)

data class FileManagerUiState(
    val activeTab: LibraryTab = LibraryTab.ALL_TRACKS,
    val tracks: List<Track> = emptyList(),
    val albums: List<Album> = emptyList(),
    val storageStatus: StorageAvailability = StorageAvailability.Unavailable(
        reason = "STORAGE_UNAVAILABLE",
        detail = "Checking removable microSD card..."
    ),
    val downloadsEntries: List<File> = emptyList(),
    val canMutate: Boolean = false,
    val isRefreshing: Boolean = false,
    val selectedTrackId: String? = null,
    val selectedAlbumId: String? = null,
    val noticeMessage: String? = null,
    val errorMessage: String? = null,
    val duplicatePrompt: PendingDuplicatePrompt? = null,
    val lyricsPrompt: PendingLyricsPrompt? = null
)

class FileManagerViewModel(
    private val mediaLibrary: MediaLibrary,
    private val storageManager: MediaStorageManager,
    private val session: ActiveSession,
    private val lyricsTransferCoordinator: LyricsTransferCoordinator,
    private val syncNow: suspend () -> SyncRunResult,
    private val hasNetwork: () -> Boolean
) : ViewModel() {

    private val _uiState = MutableStateFlow(
        FileManagerUiState(
            canMutate = isAllowedTabRole(session.role),
            storageStatus = storageManager.checkStorageAvailability()
        )
    )
    val uiState: StateFlow<FileManagerUiState> = _uiState.asStateFlow()

    init {
        refreshStorageAndDownloads()
        viewModelScope.launch {
            mediaLibrary.observeTracks().collect { list ->
                _uiState.update { it.copy(tracks = list) }
            }
        }
        viewModelScope.launch {
            mediaLibrary.observeAlbums().collect { list ->
                _uiState.update { it.copy(albums = list) }
            }
        }
    }

    fun refreshStorageAndDownloads() {
        val status = storageManager.checkStorageAvailability()
        val downloadsDir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
        val files = if (downloadsDir != null && downloadsDir.exists() && downloadsDir.isDirectory) {
            downloadsDir.listFiles()?.filter { it.isFile }?.sortedBy { it.name.lowercase(Locale.ROOT) }.orEmpty()
        } else {
            emptyList()
        }
        _uiState.update {
            it.copy(
                storageStatus = status,
                downloadsEntries = files
            )
        }
    }

    fun refreshAll() {
        if (_uiState.value.isRefreshing) return

        viewModelScope.launch {
            _uiState.update {
                it.copy(
                    isRefreshing = true,
                    errorMessage = null,
                    noticeMessage = null
                )
            }

            try {
                if (!hasNetwork()) {
                    refreshStorageAndDownloads()
                    _uiState.update {
                        it.copy(errorMessage = "No network connection. Local storage was refreshed only.")
                    }
                    return@launch
                }

                val result = syncNow()
                refreshStorageAndDownloads()

                if (result.lyricsPreparationErrors.isNotEmpty()) {
                    _uiState.update {
                        it.copy(
                            errorMessage = result.lyricsPreparationErrors.joinToString("\n"),
                            noticeMessage = "Sync finished with errors."
                        )
                    }
                } else {
                    _uiState.update {
                        it.copy(
                            noticeMessage = "Refresh complete. Pushed ${result.pushedOperations} operation(s)."
                        )
                    }
                }
            } catch (error: Exception) {
                refreshStorageAndDownloads()
                _uiState.update {
                    it.copy(
                        errorMessage = error.message ?: "Cloud refresh failed."
                    )
                }
            } finally {
                _uiState.update { it.copy(isRefreshing = false) }
            }
        }
    }

    fun selectTab(tab: LibraryTab) {
        _uiState.update { it.copy(activeTab = tab, errorMessage = null) }
    }

    fun openTrackDetail(trackId: String?) {
        _uiState.update { it.copy(selectedTrackId = trackId, selectedAlbumId = null) }
    }

    fun openAlbumDetail(albumId: String?) {
        _uiState.update { it.copy(selectedAlbumId = albumId, selectedTrackId = null) }
    }

    fun importFromUri(context: Context, uri: Uri, customTitle: String? = null) {
        val staged = MediaLibraryRepository.buildStagedSourceFromUri(context, uri)
        if (staged == null) {
            _uiState.update { it.copy(errorMessage = "Unable to read selected file.") }
            return
        }
        importStagedSource(staged, customTitle = customTitle, duplicateAction = null)
    }

    fun importFromDownloadsFile(file: File, customTitle: String? = null) {
        val staged = StagedSource(
            displayName = file.name,
            sizeBytes = file.length(),
            mimeType = null,
            openStream = { file.inputStream() }
        )
        importStagedSource(staged, customTitle = customTitle, duplicateAction = null)
    }

    fun renameTrack(trackId: String, newTitle: String) {
        viewModelScope.launch {
            val actorId = session.user.id ?: session.user.username
            mediaLibrary.renameTrack(
                trackId = trackId,
                newTitle = newTitle,
                actorRole = session.role,
                actorUserId = actorId
            ).fold(
                onSuccess = { updated ->
                    _uiState.update {
                        it.copy(
                            errorMessage = null,
                            noticeMessage = "Renamed track to '${updated.title}'."
                        )
                    }
                },
                onFailure = { err ->
                    _uiState.update {
                        it.copy(errorMessage = err.message ?: "Failed to rename track.")
                    }
                }
            )
        }
    }

    private fun importStagedSource(
        source: StagedSource,
        customTitle: String?,
        duplicateAction: DuplicateAction?
    ) {
        viewModelScope.launch {
            val actorId = session.user.id ?: session.user.username
            when (
                val outcome = mediaLibrary.stageAndImportMedia(
                    source = source,
                    actorRole = session.role,
                    actorUserId = actorId,
                    customTitle = customTitle,
                    duplicateAction = duplicateAction
                )
            ) {
                is ImportOutcome.Imported -> {
                    refreshStorageAndDownloads()
                    _uiState.update {
                        it.copy(
                            duplicatePrompt = null,
                            errorMessage = null,
                            noticeMessage = "Imported '${outcome.track.title}' (queued op ${outcome.opId})."
                        )
                    }
                }
                is ImportOutcome.DuplicateFound -> {
                    _uiState.update {
                        it.copy(
                            duplicatePrompt = PendingDuplicatePrompt(
                                source = source,
                                customTitle = customTitle,
                                existingTrackTitle = outcome.existingTrack.title,
                                candidateSha256 = outcome.candidateSha256,
                                displayName = outcome.displayName
                            )
                        )
                    }
                }
                is ImportOutcome.Skipped -> {
                    _uiState.update {
                        it.copy(duplicatePrompt = null, noticeMessage = outcome.reason)
                    }
                }
                is ImportOutcome.Failed -> {
                    _uiState.update {
                        it.copy(
                            duplicatePrompt = null,
                            errorMessage = formatMediaError(outcome.error)
                        )
                    }
                }
            }
        }
    }

    fun resolveDuplicate(action: DuplicateAction) {
        val prompt = _uiState.value.duplicatePrompt ?: return
        _uiState.update { it.copy(duplicatePrompt = null) }
        importStagedSource(
            source = prompt.source,
            customTitle = prompt.customTitle,
            duplicateAction = action
        )
    }

    fun dismissDuplicatePrompt() {
        _uiState.update { it.copy(duplicatePrompt = null) }
    }

    fun beginLyricsAttach(track: Track, filename: String, bytes: ByteArray) {
        if (track.mediaType != MediaType.AUDIO) {
            _uiState.update { it.copy(errorMessage = "Video tracks cannot have lyrics.") }
            return
        }
        val suggested = Bcp47LanguageValidator.extractCandidateFromFilename(filename) ?: "en"
        _uiState.update {
            it.copy(
                lyricsPrompt = PendingLyricsPrompt(
                    trackId = track.id,
                    filename = filename,
                    suggestedTag = suggested,
                    contentBytes = bytes
                )
            )
        }
    }

    fun updateLyricsTagSuggestion(tag: String) {
        _uiState.update { state ->
            val current = state.lyricsPrompt ?: return@update state
            state.copy(lyricsPrompt = current.copy(suggestedTag = tag, errorDetail = null))
        }
    }

    fun confirmLyricsAttach(tagOverride: String? = null) {
        val prompt = _uiState.value.lyricsPrompt ?: return
        val candidateTag = tagOverride ?: prompt.suggestedTag
        when (val validation = Bcp47LanguageValidator.validateAndNormalize(candidateTag)) {
            is LanguageValidationResult.Invalid -> {
                _uiState.update {
                    it.copy(lyricsPrompt = prompt.copy(errorDetail = validation.reason))
                }
            }
            is LanguageValidationResult.Valid -> {
                viewModelScope.launch {
                    val actorId = session.user.id ?: session.user.username
                    val res = mediaLibrary.attachLyrics(
                        trackId = prompt.trackId,
                        rawFilename = prompt.filename,
                        rawLanguageTag = validation.normalizedTag,
                        contentBytes = prompt.contentBytes,
                        actorRole = session.role,
                        actorUserId = actorId
                    )
                    res.fold(
                        onSuccess = { entry: LyricsEntry ->
                            val cloudSyncError = runCatching {
                                lyricsTransferCoordinator.syncTrack(prompt.trackId)
                            }.exceptionOrNull()

                            _uiState.update {
                                it.copy(
                                    lyricsPrompt = null,
                                    errorMessage = cloudSyncError?.let {
                                        "Lyrics saved locally, but cloud sync is pending: ${it.message}"
                                    },
                                    noticeMessage = "Attached lyrics (${entry.lang}) -> ${entry.filename}"
                                )
                            }
                        },
                        onFailure = { err ->
                            _uiState.update {
                                it.copy(
                                    lyricsPrompt = prompt.copy(errorDetail = err.message ?: "Failed to attach lyrics")
                                )
                            }
                        }
                    )
                }
            }
        }
    }

    fun dismissLyricsPrompt() {
        _uiState.update { it.copy(lyricsPrompt = null) }
    }

    fun createAlbum(name: String, description: String, mediaType: MediaType, trackIds: List<String>) {
        viewModelScope.launch {
            val actorId = session.user.id ?: session.user.username
            val res = mediaLibrary.createAlbum(
                name = name,
                description = description,
                mediaType = mediaType,
                initialTrackIds = trackIds,
                actorRole = session.role,
                actorUserId = actorId
            )
            res.fold(
                onSuccess = { album ->
                    _uiState.update {
                        it.copy(errorMessage = null, noticeMessage = "Created album '${album.name}'.")
                    }
                },
                onFailure = { err ->
                    _uiState.update { it.copy(errorMessage = err.message ?: "Failed to create album.") }
                }
            )
        }
    }

    fun updateAlbum(albumId: String, name: String, description: String) {
        viewModelScope.launch {
            val res = mediaLibrary.updateAlbum(
                albumId = albumId,
                name = name,
                description = description,
                actorRole = session.role
            )
            res.fold(
                onSuccess = { album ->
                    _uiState.update {
                        it.copy(errorMessage = null, noticeMessage = "Updated album '${album.name}'.")
                    }
                },
                onFailure = { err ->
                    _uiState.update { it.copy(errorMessage = err.message ?: "Failed to update album.") }
                }
            )
        }
    }

    fun moveTrackInAlbum(album: Album, trackId: String, direction: Int) {
        val current = album.trackIds.toMutableList()
        val idx = current.indexOf(trackId)
        if (idx < 0) return
        val targetIdx = idx + direction
        if (targetIdx !in current.indices) return
        current.removeAt(idx)
        current.add(targetIdx, trackId)

        viewModelScope.launch {
            mediaLibrary.setAlbumTracks(album.id, current, session.role).onFailure { err ->
                _uiState.update { it.copy(errorMessage = err.message ?: "Failed to reorder tracks.") }
            }
        }
    }

    fun addTrackToAlbum(album: Album, trackId: String) {
        if (album.trackIds.contains(trackId)) return
        val updated = album.trackIds + trackId
        viewModelScope.launch {
            mediaLibrary.setAlbumTracks(album.id, updated, session.role).onFailure { err ->
                _uiState.update { it.copy(errorMessage = err.message ?: "Failed to add track to album.") }
            }
        }
    }

    fun removeTrackFromAlbum(album: Album, trackId: String) {
        val updated = album.trackIds.filterNot { it == trackId }
        viewModelScope.launch {
            mediaLibrary.setAlbumTracks(album.id, updated, session.role).onFailure { err ->
                _uiState.update { it.copy(errorMessage = err.message ?: "Failed to remove track.") }
            }
        }
    }

    fun deleteAlbum(albumId: String) {
        viewModelScope.launch {
            val actorId = session.user.id ?: session.user.username
            mediaLibrary.deleteAlbum(albumId, session.role, actorId).fold(
                onSuccess = {
                    _uiState.update {
                        it.copy(
                            selectedAlbumId = null,
                            errorMessage = null,
                            noticeMessage = "Album removed (tracks preserved)."
                        )
                    }
                },
                onFailure = { err ->
                    _uiState.update { it.copy(errorMessage = err.message ?: "Failed to delete album.") }
                }
            )
        }
    }

    fun deleteTrack(trackId: String) {
        viewModelScope.launch {
            val actorId = session.user.id ?: session.user.username
            mediaLibrary.deleteTrack(trackId, session.role, actorId).fold(
                onSuccess = {
                    refreshStorageAndDownloads()
                    _uiState.update {
                        it.copy(
                            selectedTrackId = null,
                            errorMessage = null,
                            noticeMessage = "Track queued for deletion."
                        )
                    }
                },
                onFailure = { err ->
                    _uiState.update { it.copy(errorMessage = err.message ?: "Failed to delete track.") }
                }
            )
        }
    }

    private fun formatMediaError(error: MediaError): String {
        return when (error) {
            is MediaError.StorageUnavailable ->
                "STORAGE_UNAVAILABLE: ${error.detail}"
            is MediaError.InsufficientStorage ->
                "INSUFFICIENT_STORAGE: Required ${formatMb(error.requiredBytes)} (includes 1 GiB reserve), available ${formatMb(error.availableBytes)}."
            is MediaError.UnsupportedFile ->
                "UNSUPPORTED_FILE: ${error.detail}"
            is MediaError.FileTooLarge ->
                "FILE_TOO_LARGE: Size ${formatMb(error.sizeBytes)} exceeds 2 GiB limit."
            is MediaError.InvalidLyricsLanguage ->
                "INVALID_LYRICS_LANGUAGE: ${error.detail}"
            is MediaError.TooManyLyrics ->
                "MAX_LYRICS_EXCEEDED: At most ${error.maxAllowed} lyrics files allowed per track."
            is MediaError.LyricsNotAllowedForVideo ->
                "LYRICS_NOT_ALLOWED_FOR_VIDEO: ${error.detail}"
            is MediaError.HashMismatch ->
                "HASH_MISMATCH: Expected ${error.expectedSha256.take(12)}…, got ${error.actualSha256.take(12)}…."
            is MediaError.CopyInterrupted ->
                "COPY_INTERRUPTED: ${error.detail}"
            is MediaError.PermissionDenied ->
                "PERMISSION_DENIED: ${error.detail}"
            is MediaError.InvalidAlbumOperation ->
                "INVALID_ALBUM_OPERATION: ${error.detail}"
            is MediaError.NotFound ->
                "NOT_FOUND: ${error.detail}"
        }
    }

    private fun formatMb(bytes: Long): String {
        val mb = bytes.toDouble() / (1024.0 * 1024.0)
        return String.format(Locale.US, "%.1f MiB", mb)
    }
}