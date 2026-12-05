package com.smartchanting.tab.filemanager.ui

import android.content.Context
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.smartchanting.tab.data.ActiveSession
import com.smartchanting.tab.data.database.MediaDatabase
import com.smartchanting.tab.data.repository.LocalSyncOutboxRepository
import com.smartchanting.tab.filemanager.viewmodel.FileManagerViewModel
import com.smartchanting.tab.filemanager.viewmodel.LibraryTab
import com.smartchanting.tab.media.id.UuidV4IdGenerator
import com.smartchanting.tab.media.library.Album
import com.smartchanting.tab.media.library.DuplicateAction
import com.smartchanting.tab.media.library.MediaLibraryRepository
import com.smartchanting.tab.media.library.StagedSource
import com.smartchanting.tab.media.library.Track
import com.smartchanting.tab.media.metadata.MediaMetadataReader
import com.smartchanting.tab.media.storage.HashingService
import com.smartchanting.tab.media.storage.MediaStorageManager
import com.smartchanting.tab.media.storage.MediaType
import com.smartchanting.tab.media.storage.StorageAvailability
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale
import com.smartchanting.tab.SmartChantingApp
import com.smartchanting.tab.data.sync.CloudMediaApiClient
import com.smartchanting.tab.data.sync.LyricsTransferCoordinator

@Composable
fun FileManagerScreen(
    context: Context,
    session: ActiveSession,
    onBackToLauncher: () -> Unit
) {
    val viewModel = remember(session.deviceId, session.role) {
        val db = MediaDatabase.build(context)
        val idGen = UuidV4IdGenerator()
        val storage = MediaStorageManager(context)
        val outbox = LocalSyncOutboxRepository(db.mediaDao(), idGen)
        val repo = MediaLibraryRepository(
            dao = db.mediaDao(),
            storageManager = storage,
            hashingService = HashingService(),
            metadataReader = MediaMetadataReader(),
            idGenerator = idGen,
            syncOutbox = outbox,
            canonicalDeviceId = session.deviceId
        )
        val app = context.applicationContext as SmartChantingApp

        val lyricsCoordinator = LyricsTransferCoordinator(
            dao = db.mediaDao(),
            storageManager = storage,
            hashingService = HashingService(),
            api = CloudMediaApiClient(),
            authRepository = app.authRepository,
            outbox = outbox,
            idGenerator = idGen
        )
        FileManagerViewModel(
            mediaLibrary = repo,
            storageManager = storage,
            session = session,
            lyricsTransferCoordinator = lyricsCoordinator,
            syncNow = { app.syncEngine.syncNow() },
            hasNetwork = app::hasActiveNetwork
        )
    }

    val state by viewModel.uiState.collectAsState()

    val mediaPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            viewModel.importFromUri(context, uri)
        }
    }

    var lyricsTargetTrack by remember { mutableStateOf<Track?>(null) }
    val lyricsPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        val target = lyricsTargetTrack
        lyricsTargetTrack = null
        if (uri != null && target != null) {
            val resolver = context.contentResolver
            var displayName = uri.lastPathSegment ?: "lyrics.txt"
            var sizeBytes = 0L
            resolver.query(uri, null, null, null, null)?.use { cursor ->
                val nameIdx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                val sizeIdx = cursor.getColumnIndex(OpenableColumns.SIZE)
                if (cursor.moveToFirst()) {
                    if (nameIdx >= 0 && !cursor.isNull(nameIdx)) {
                        displayName = cursor.getString(nameIdx)
                    }
                    if (sizeIdx >= 0 && !cursor.isNull(sizeIdx)) {
                        sizeBytes = cursor.getLong(sizeIdx)
                    }
                }
            }
            val staged = StagedSource(
                displayName = displayName,
                sizeBytes = sizeBytes,
                mimeType = resolver.getType(uri),
                openStream = { resolver.openInputStream(uri) }
            )
            val bytes = staged.openStream()?.use { it.readBytes() }
            if (bytes != null) {
                viewModel.beginLyricsAttach(target, staged.displayName, bytes)
            }
        }
    }

    var renameTargetTrack by remember { mutableStateOf<Track?>(null) }
    var renameDraft by remember { mutableStateOf("") }

    var newAlbumName by remember { mutableStateOf("") }
    var newAlbumDesc by remember { mutableStateOf("") }
    var newAlbumType by remember { mutableStateOf(MediaType.AUDIO) }

    renameTargetTrack?.let { target ->
        AlertDialog(
            onDismissRequest = { renameTargetTrack = null },
            title = { Text("Rename Track") },
            text = {
                OutlinedTextField(
                    value = renameDraft,
                    onValueChange = { renameDraft = it },
                    label = { Text("Track title") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        viewModel.renameTrack(target.id, renameDraft)
                        renameTargetTrack = null
                    },
                    enabled = renameDraft.isNotBlank() && renameDraft.trim() != target.title
                ) {
                    Text("Save")
                }
            },
            dismissButton = {
                OutlinedButton(onClick = { renameTargetTrack = null }) {
                    Text("Cancel")
                }
            }
        )
    }

    state.duplicatePrompt?.let { dup ->
        AlertDialog(
            onDismissRequest = { viewModel.dismissDuplicatePrompt() },
            title = { Text("Duplicate media detected") },
            text = {
                Text(
                    "File '${dup.displayName}' matches SHA-256 of existing track '${dup.existingTrackTitle}'. " +
                            "Choose whether to skip or import as a separate track."
                )
            },
            confirmButton = {
                Button(onClick = { viewModel.resolveDuplicate(DuplicateAction.IMPORT_AS_NEW) }) {
                    Text("Import as separate track")
                }
            },
            dismissButton = {
                OutlinedButton(onClick = { viewModel.resolveDuplicate(DuplicateAction.SKIP) }) {
                    Text("Skip")
                }
            }
        )
    }

    state.lyricsPrompt?.let { lPrompt ->
        AlertDialog(
            onDismissRequest = { viewModel.dismissLyricsPrompt() },
            title = { Text("Lyrics language (BCP-47)") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("File: ${lPrompt.filename}")
                    OutlinedTextField(
                        value = lPrompt.suggestedTag,
                        onValueChange = { viewModel.updateLyricsTagSuggestion(it) },
                        label = { Text("BCP-47 tag (e.g. en, hi, ta)") },
                        singleLine = true
                    )
                    if (lPrompt.errorDetail != null) {
                        Text(
                            text = lPrompt.errorDetail,
                            color = MaterialTheme.colorScheme.error,
                            style = MaterialTheme.typography.bodySmall
                        )
                    }
                }
            },
            confirmButton = {
                Button(onClick = { viewModel.confirmLyricsAttach() }) {
                    Text("Attach lyrics")
                }
            },
            dismissButton = {
                OutlinedButton(onClick = { viewModel.dismissLyricsPrompt() }) {
                    Text("Cancel")
                }
            }
        )
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(24.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                OutlinedButton(onClick = onBackToLauncher) {
                    Text("Launcher")
                }
                Spacer(modifier = Modifier.width(12.dp))
                Text(
                    text = "Local Media & File Manager",
                    style = MaterialTheme.typography.headlineSmall,
                    fontWeight = FontWeight.SemiBold
                )
            }

            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedButton(
                    enabled = !state.isRefreshing,
                    onClick = { viewModel.refreshAll() }
                ) {
                    Text(if (state.isRefreshing) "Refreshing..." else "Refresh")
                }
                if (state.canMutate) {
                    Button(
                        onClick = {
                            mediaPickerLauncher.launch(
                                arrayOf("audio/mpeg", "audio/wav", "audio/x-wav", "video/mp4", "*/*")
                            )
                        }
                    ) {
                        Text("Import Media")
                    }
                }
            }
        }

        Surface(
            color = when (val s = state.storageStatus) {
                is StorageAvailability.Available -> MaterialTheme.colorScheme.secondaryContainer
                is StorageAvailability.Unavailable -> MaterialTheme.colorScheme.errorContainer
            },
            shape = MaterialTheme.shapes.medium,
            modifier = Modifier.fillMaxWidth()
        ) {
            Text(
                text = when (val s = state.storageStatus) {
                    is StorageAvailability.Available ->
                        "microSD Ready (${formatMbFallback(s.freeBytes)} free) · Library: ${s.libraryRootDir.absolutePath}"
                    is StorageAvailability.Unavailable ->
                        "STORAGE_UNAVAILABLE: ${s.detail} Metadata preserved; media writes disabled."
                },
                modifier = Modifier.padding(12.dp),
                style = MaterialTheme.typography.bodyMedium
            )
        }

        if (!state.canMutate) {
            Text(
                text = "Read-only browse mode: only admin or root_admin can import, edit, or delete.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }

        state.noticeMessage?.let { msg ->
            Text(text = msg, color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.bodyMedium)
        }
        state.errorMessage?.let { err ->
            Text(text = err, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium)
        }

        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            LibraryTab.entries.forEach { tab ->
                FilterChip(
                    selected = state.activeTab == tab,
                    onClick = { viewModel.selectTab(tab) },
                    label = {
                        Text(
                            when (tab) {
                                LibraryTab.ALL_TRACKS -> "All (${state.tracks.size})"
                                LibraryTab.AUDIO_TRACKS -> "Audio (${state.tracks.count { it.mediaType == MediaType.AUDIO }})"
                                LibraryTab.VIDEO_TRACKS -> "Video (${state.tracks.count { it.mediaType == MediaType.VIDEO }})"
                                LibraryTab.ALBUMS -> "Albums (${state.albums.size})"
                            }
                        )
                    }
                )
            }
        }

        val selectedTrack = state.selectedTrackId?.let { id -> state.tracks.firstOrNull { it.id == id } }
        val selectedAlbum = state.selectedAlbumId?.let { id -> state.albums.firstOrNull { it.id == id } }

        when {
            selectedTrack != null -> {
                TrackDetailCard(
                    track = selectedTrack,
                    canMutate = state.canMutate,
                    onBack = { viewModel.openTrackDetail(null) },
                    onRename = { newTitle -> viewModel.renameTrack(selectedTrack.id, newTitle) },
                    onPickLyrics = {
                        lyricsTargetTrack = selectedTrack
                        lyricsPickerLauncher.launch(arrayOf("text/plain", "text/markdown", "*/*"))
                    },
                    onDelete = { viewModel.deleteTrack(selectedTrack.id) }
                )
            }
            selectedAlbum != null -> {
                AlbumDetailCard(
                    album = selectedAlbum,
                    allTracks = state.tracks,
                    canMutate = state.canMutate,
                    onBack = { viewModel.openAlbumDetail(null) },
                    onSaveMeta = { n, d -> viewModel.updateAlbum(selectedAlbum.id, n, d) },
                    onMove = { tid, dir -> viewModel.moveTrackInAlbum(selectedAlbum, tid, dir) },
                    onRemove = { tid -> viewModel.removeTrackFromAlbum(selectedAlbum, tid) },
                    onAdd = { tid -> viewModel.addTrackToAlbum(selectedAlbum, tid) },
                    onDelete = { viewModel.deleteAlbum(selectedAlbum.id) }
                )
            }
            state.activeTab == LibraryTab.ALBUMS -> {
                LazyColumn(verticalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxSize()) {
                    if (state.canMutate) {
                        item {
                            Card(modifier = Modifier.fillMaxWidth()) {
                                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                    Text("Create Album", fontWeight = FontWeight.SemiBold)
                                    OutlinedTextField(
                                        value = newAlbumName,
                                        onValueChange = { newAlbumName = it },
                                        label = { Text("Album name") },
                                        singleLine = true,
                                        modifier = Modifier.fillMaxWidth()
                                    )
                                    OutlinedTextField(
                                        value = newAlbumDesc,
                                        onValueChange = { newAlbumDesc = it },
                                        label = { Text("Description") },
                                        singleLine = true,
                                        modifier = Modifier.fillMaxWidth()
                                    )
                                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                                        FilterChip(
                                            selected = newAlbumType == MediaType.AUDIO,
                                            onClick = { newAlbumType = MediaType.AUDIO },
                                            label = { Text("Audio only") }
                                        )
                                        FilterChip(
                                            selected = newAlbumType == MediaType.VIDEO,
                                            onClick = { newAlbumType = MediaType.VIDEO },
                                            label = { Text("Video only") }
                                        )
                                        Button(
                                            onClick = {
                                                viewModel.createAlbum(newAlbumName, newAlbumDesc, newAlbumType, emptyList())
                                                newAlbumName = ""
                                                newAlbumDesc = ""
                                            }
                                        ) {
                                            Text("Create")
                                        }
                                    }
                                }
                            }
                        }
                    }

                    items(state.albums, key = { it.id }) { album ->
                        Card(
                            onClick = { viewModel.openAlbumDetail(album.id) },
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth().padding(14.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column {
                                    Text(album.name, fontWeight = FontWeight.SemiBold)
                                    Text(
                                        "${album.mediaType.wireValue.uppercase()} · ${album.trackIds.size} items",
                                        style = MaterialTheme.typography.bodySmall
                                    )
                                }
                                Text("Details", style = MaterialTheme.typography.labelLarge)
                            }
                        }
                    }
                }
            }
            else -> {
                val filteredTracks = when (state.activeTab) {
                    LibraryTab.ALL_TRACKS -> state.tracks
                    LibraryTab.AUDIO_TRACKS -> state.tracks.filter { it.mediaType == MediaType.AUDIO }
                    LibraryTab.VIDEO_TRACKS -> state.tracks.filter { it.mediaType == MediaType.VIDEO }
                    LibraryTab.ALBUMS -> emptyList()
                }

                LazyColumn(verticalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxSize()) {
                    if (state.canMutate && state.downloadsEntries.isNotEmpty()) {
                        item {
                            Text(
                                "Downloads folder (${state.downloadsEntries.size} files)",
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.SemiBold
                            )
                        }
                        items(state.downloadsEntries.take(8), key = { it.absolutePath }) { file ->
                            Card(modifier = Modifier.fillMaxWidth()) {
                                Row(
                                    modifier = Modifier.fillMaxWidth().padding(12.dp),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(file.name, fontWeight = FontWeight.Medium)
                                        Text(formatMbFallback(file.length()), style = MaterialTheme.typography.bodySmall)
                                    }
                                    Button(onClick = { viewModel.importFromDownloadsFile(file) }) {
                                        Text("Import")
                                    }
                                }
                            }
                        }
                    }

                    item {
                        Text(
                            "Library items (${filteredTracks.size})",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold
                        )
                    }

                    items(filteredTracks, key = { it.id }) { track ->
                        Card(
                            onClick = { viewModel.openTrackDetail(track.id) },
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth().padding(14.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(track.title, fontWeight = FontWeight.SemiBold)
                                    Text(
                                        "${track.mediaType.wireValue} · ${track.format.extension.uppercase()} · " +
                                                "${formatMbFallback(track.sizeBytes)} · local=${track.localState.wireValue} · cloud=${track.state.wireValue}",
                                        style = MaterialTheme.typography.bodySmall
                                    )
                                }
                                Row(
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    if (state.canMutate) {
                                        OutlinedButton(
                                            onClick = {
                                                renameTargetTrack = track
                                                renameDraft = track.title
                                            }
                                        ) {
                                            Text("Rename")
                                        }
                                    }
                                    Text("Inspect", style = MaterialTheme.typography.labelLarge)
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun TrackDetailCard(
    track: Track,
    canMutate: Boolean,
    onBack: () -> Unit,
    onRename: (String) -> Unit,
    onPickLyrics: () -> Unit,
    onDelete: () -> Unit
) {
    var titleInput by remember(track.id, track.title) { mutableStateOf(track.title) }

    Card(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(track.title, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
            if (canMutate) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    OutlinedTextField(
                        value = titleInput,
                        onValueChange = { titleInput = it },
                        label = { Text("Track title") },
                        singleLine = true,
                        modifier = Modifier.weight(1f)
                    )
                    Button(
                        onClick = { onRename(titleInput) },
                        enabled = titleInput.isNotBlank() && titleInput.trim() != track.title
                    ) {
                        Text("Rename")
                    }
                }
            }
            Text("ID: ${track.id}", style = MaterialTheme.typography.bodySmall)
            Text("Type: ${track.mediaType.wireValue} | Format: ${track.format.extension} | Size: ${formatMbFallback(track.sizeBytes)}")
            Text("Duration: ${track.durationMs} ms | Local state: ${track.localState.wireValue} | Cloud state: ${track.state.wireValue}")
            Text("SHA-256: ${track.sha256}", style = MaterialTheme.typography.bodySmall)
            Text("Lyrics (${track.lyrics.size}/3): ${track.lyrics.joinToString { "${it.lang} (${it.filename})" }.ifEmpty { "None" }}")
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedButton(onClick = onBack) { Text("Back") }
                if (canMutate && track.mediaType == MediaType.AUDIO) {
                    Button(onClick = onPickLyrics) { Text("Add Lyrics") }
                }
                if (canMutate) {
                    OutlinedButton(onClick = onDelete) { Text("Delete Track") }
                }
            }
        }
    }
}

@Composable
private fun AlbumDetailCard(
    album: Album,
    allTracks: List<Track>,
    canMutate: Boolean,
    onBack: () -> Unit,
    onSaveMeta: (String, String) -> Unit,
    onMove: (String, Int) -> Unit,
    onRemove: (String) -> Unit,
    onAdd: (String) -> Unit,
    onDelete: () -> Unit
) {
    var name by remember(album.id) { mutableStateOf(album.name) }
    var desc by remember(album.id) { mutableStateOf(album.description) }
    val trackById = remember(allTracks) { allTracks.associateBy { it.id } }
    val compatibleAvailable = remember(allTracks, album.mediaType, album.trackIds) {
        allTracks.filter { it.mediaType == album.mediaType && !album.trackIds.contains(it.id) }
    }

    Card(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("Album (${album.mediaType.wireValue})", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
            if (canMutate) {
                OutlinedTextField(value = name, onValueChange = { name = it }, label = { Text("Name") }, singleLine = true)
                OutlinedTextField(value = desc, onValueChange = { desc = it }, label = { Text("Description") }, singleLine = true)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = { onSaveMeta(name, desc) }) { Text("Save") }
                    OutlinedButton(onClick = onDelete) { Text("Delete Album") }
                    OutlinedButton(onClick = onBack) { Text("Back") }
                }
            } else {
                Text("${album.name} — ${album.description}")
                OutlinedButton(onClick = onBack) { Text("Back") }
            }

            Text("Ordered items (${album.trackIds.size}):", fontWeight = FontWeight.SemiBold)
            album.trackIds.forEachIndexed { index, tid ->
                val title = trackById[tid]?.title ?: tid
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("${index + 1}. $title")
                    if (canMutate) {
                        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                            OutlinedButton(onClick = { onMove(tid, -1) }, enabled = index > 0) { Text("Up") }
                            OutlinedButton(onClick = { onMove(tid, 1) }, enabled = index < album.trackIds.lastIndex) { Text("Down") }
                            OutlinedButton(onClick = { onRemove(tid) }) { Text("Remove") }
                        }
                    }
                }
            }

            if (canMutate && compatibleAvailable.isNotEmpty()) {
                Text("Add ${album.mediaType.wireValue} tracks:", fontWeight = FontWeight.SemiBold)
                compatibleAvailable.take(6).forEach { cand ->
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(cand.title)
                        Button(onClick = { onAdd(cand.id) }) { Text("Add") }
                    }
                }
            }
        }
    }
}

internal fun formatIsoUtcNow(): String =
    DateTimeFormatter.ISO_INSTANT.format(Instant.now().atZone(ZoneOffset.UTC))

fun formatMbFallback(bytes: Long): String {
    val mb = bytes.coerceAtLeast(0L).toDouble() / (1024.0 * 1024.0)
    return String.format(Locale.US, "%.1f MiB", mb)
}