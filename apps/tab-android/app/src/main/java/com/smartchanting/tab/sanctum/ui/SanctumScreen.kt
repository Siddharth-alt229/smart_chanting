package com.smartchanting.tab.sanctum.ui

import android.content.ComponentName
import android.content.Context
import android.net.Uri
import android.os.Handler
import android.os.Looper
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import androidx.media3.ui.PlayerView
import com.smartchanting.tab.SmartChantingApp
import com.smartchanting.tab.data.ActiveSession
import com.smartchanting.tab.media.library.*
import com.smartchanting.tab.media.id.UuidV4IdGenerator
import com.smartchanting.tab.media.metadata.MediaMetadataReader
import com.smartchanting.tab.media.storage.*
import java.io.File
import java.util.concurrent.Executor
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.launch

private enum class SanctumTab {
    TRACKS,
    ALBUMS
}

@Composable
fun SanctumScreen(
    session: ActiveSession,
    onBack: () -> Unit
) {
    val context = LocalContext.current
    val app = context.applicationContext as SmartChantingApp

    val storage = remember(context) {
        MediaStorageManager(context)
    }

    val repository = remember(session.deviceId) {
        MediaLibraryRepository(
            dao = app.mediaDao,
            storageManager = storage,
            hashingService = HashingService(),
            metadataReader = MediaMetadataReader(),
            idGenerator = UuidV4IdGenerator(),
            syncOutbox = com.smartchanting.tab.data.repository.LocalSyncOutboxRepository(
                app.mediaDao,
                UuidV4IdGenerator()
            ),
            canonicalDeviceId = session.deviceId
        )
    }

    val scope = rememberCoroutineScope()

    var tracks by remember { mutableStateOf<List<Track>>(emptyList()) }
    var albums by remember { mutableStateOf<List<Album>>(emptyList()) }

    var activeTab by remember { mutableStateOf(SanctumTab.TRACKS) }
    var controller by remember { mutableStateOf<MediaController?>(null) }

    var isPlaying by remember { mutableStateOf(false) }
    var currentTrackId by remember { mutableStateOf<String?>(null) }
    var currentIsAlbum by remember { mutableStateOf(false) }
    var loopEnabled by remember { mutableStateOf(false) }
    var externalMedia by remember { mutableStateOf(false) }

    var lyricsContent by remember { mutableStateOf<List<Pair<String, String>>>(emptyList()) }
    var playbackNotice by remember { mutableStateOf<String?>(null) }
    var loading by remember { mutableStateOf(true) }

    // Connect to the persistent MediaSession service.
    val controllerFuture = remember(context) {
        val token = SessionToken(
            context,
            ComponentName(context, com.smartchanting.tab.sanctum.playback.SanctumPlaybackService::class.java)
        )
        MediaController.Builder(context, token).buildAsync()
    }

    DisposableEffect(controllerFuture) {
        val mainExecutor = Executor { command ->
            Handler(Looper.getMainLooper()).post(command)
        }

        controllerFuture.addListener(
            {
                runCatching {
                    controller = controllerFuture.get()
                }.onFailure {
                    playbackNotice = "Unable to connect to the playback service: ${it.message}"
                }
            },
            mainExecutor
        )

        onDispose {
            MediaController.releaseFuture(controllerFuture)
        }
    }

    // Observe the existing local media library.
    LaunchedEffect(repository) {
        launch {
            repository.observeTracks().collect {
                tracks = it
                loading = false
            }
        }

        launch {
            repository.observeAlbums().collect {
                albums = it
            }
        }
    }

    // Keep the UI informed about the current media item and playback state.
    DisposableEffect(controller) {
        val activeController = controller ?: return@DisposableEffect onDispose {}

        val listener = object : Player.Listener {
            override fun onIsPlayingChanged(playing: Boolean) {
                isPlaying = playing
            }

            override fun onMediaItemTransition(
                mediaItem: MediaItem?,
                reason: Int
            ) {
                currentTrackId = mediaItem?.mediaId?.takeIf { it.isNotBlank() }
            }

            override fun onPlaybackStateChanged(playbackState: Int) {
                if (playbackState == Player.STATE_ENDED) {
                    isPlaying = false
                }
            }

            override fun onPlayerError(error: androidx.media3.common.PlaybackException) {
                playbackNotice = "Playback error: ${error.message}"
            }
        }

        activeController.addListener(listener)

        currentTrackId = activeController.currentMediaItem
            ?.mediaId
            ?.takeIf { it.isNotBlank() }

        isPlaying = activeController.isPlaying

        onDispose {
            activeController.removeListener(listener)
        }
    }

    val currentTrack = tracks.firstOrNull { it.id == currentTrackId }

    // Load all available language files for the current track.
    LaunchedEffect(currentTrack?.id, storage) {
        lyricsContent = emptyList()

        val track = currentTrack ?: return@LaunchedEffect
        if (track.mediaType != MediaType.AUDIO) return@LaunchedEffect

        val availability = storage.checkStorageAvailability()
        if (availability !is StorageAvailability.Available) {
            return@LaunchedEffect
        }

        lyricsContent = withContext(Dispatchers.IO) {
            track.lyrics.mapNotNull { entry ->
                val file = File(
                    availability.libraryRootDir.parentFile,
                    entry.localFilePath
                )

                if (!file.exists() || !file.isFile) {
                    null
                } else {
                    runCatching {
                        entry.lang to file.readText(Charsets.UTF_8)
                    }.getOrNull()
                }
            }
        }
    }

    suspend fun buildMediaItem(track: Track): MediaItem? {
        return when (val result = repository.getLocalMedia(track.id)) {
            is LocalMediaResult.Playable -> {
                MediaItem.Builder()
                    .setMediaId(track.id)
                    .setUri(Uri.fromFile(result.localFile))
                    .setMediaMetadata(
                        MediaMetadata.Builder()
                            .setTitle(track.title)
                            .setArtist("Smart Chanting")
                            .build()
                    )
                    .build()
            }

            else -> null
        }
    }

    fun startPlayback(
        items: List<MediaItem>,
        albumMode: Boolean,
        loop: Boolean
    ) {
        val activeController = controller ?: return

        if (items.isEmpty()) {
            playbackNotice = "No locally available media files to play."
            return
        }

        activeController.stop()
        activeController.clearMediaItems()
        activeController.setMediaItems(items, 0, 0L)

        currentIsAlbum = albumMode
        loopEnabled = loop

        activeController.repeatMode = when {
            !loop -> Player.REPEAT_MODE_OFF
            albumMode -> Player.REPEAT_MODE_ALL
            else -> Player.REPEAT_MODE_ONE
        }

        activeController.prepare()
        activeController.play()

        externalMedia = false
        playbackNotice = null
    }

    fun playTrack(track: Track) {
        scope.launch {
            val item = buildMediaItem(track)

            if (item == null) {
                playbackNotice = "'${track.title}' is not locally available or failed verification."
                return@launch
            }

            startPlayback(
                items = listOf(item),
                albumMode = false,
                loop = false
            )
        }
    }

    fun playAlbum(album: Album) {
        scope.launch {
            val trackMap = tracks.associateBy { it.id }
            val items = mutableListOf<MediaItem>()
            val unavailable = mutableListOf<String>()

            for (trackId in album.trackIds) {
                val track = trackMap[trackId]

                if (track == null) {
                    unavailable += trackId
                    continue
                }

                val item = buildMediaItem(track)

                if (item == null) {
                    unavailable += track.title
                } else {
                    items += item
                }
            }

            if (items.isEmpty()) {
                playbackNotice = "This album has no locally playable tracks."
                return@launch
            }

            startPlayback(
                items = items,
                albumMode = true,
                loop = false
            )

            playbackNotice = if (unavailable.isNotEmpty()) {
                "Skipped ${unavailable.size} unavailable track(s)."
            } else {
                null
            }
        }
    }

    val filePicker = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            runCatching {
                context.contentResolver.takePersistableUriPermission(
                    uri,
                    android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION
                )
            }

            controller?.let { activeController ->
                activeController.stop()
                activeController.clearMediaItems()
                activeController.setMediaItem(MediaItem.fromUri(uri))
                activeController.repeatMode = Player.REPEAT_MODE_OFF
                activeController.prepare()
                activeController.play()

                currentIsAlbum = false
                loopEnabled = false
                currentTrackId = null
                externalMedia = true
                playbackNotice = null
            }
        }
    }

    BackHandler {
        onBack()
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 24.dp, vertical = 16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Column {
                Text(
                    "Sanctum",
                    style = MaterialTheme.typography.headlineMedium,
                    fontWeight = FontWeight.Bold
                )
                Text(
                    "Local media player",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(
                    onClick = {
                        filePicker.launch(
                            arrayOf("audio/*", "video/*")
                        )
                    }
                ) {
                    Text("Open file")
                }

                OutlinedButton(onClick = onBack) {
                    Text("Back")
                }
            }
        }

        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(
                selected = activeTab == SanctumTab.TRACKS,
                onClick = { activeTab = SanctumTab.TRACKS },
                label = { Text("Tracks (${tracks.size})") }
            )

            FilterChip(
                selected = activeTab == SanctumTab.ALBUMS,
                onClick = { activeTab = SanctumTab.ALBUMS },
                label = { Text("Albums (${albums.size})") }
            )
        }

        playbackNotice?.let {
            Text(
                it,
                color = MaterialTheme.colorScheme.error,
                style = MaterialTheme.typography.bodySmall
            )
        }

        if (currentTrack?.mediaType == MediaType.VIDEO || externalMedia) {
            AndroidView(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(220.dp),
                factory = { viewContext ->
                    PlayerView(viewContext).apply {
                        useController = false
                        player = controller
                    }
                },
                update = { it.player = controller }
            )
        }

        // Playback controls.
        Card(modifier = Modifier.fillMaxWidth()) {
            Column(
                modifier = Modifier.padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    currentTrack?.title
                        ?: if (externalMedia) "External file" else "Nothing playing",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold
                )

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.Center,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    OutlinedButton(
                        enabled = controller != null,
                        onClick = {
                            controller?.let {
                                it.seekTo((it.currentPosition - 10_000L).coerceAtLeast(0L))
                            }
                        }
                    ) {
                        Text("−10s")
                    }

                    Spacer(Modifier.width(10.dp))

                    Button(
                        enabled = controller != null,
                        onClick = {
                            controller?.let {
                                if (it.isPlaying) it.pause() else it.play()
                            }
                        }
                    ) {
                        Text(if (isPlaying) "Pause" else "Play")
                    }

                    Spacer(Modifier.width(10.dp))

                    OutlinedButton(
                        enabled = controller != null,
                        onClick = {
                            controller?.let {
                                val duration = it.duration.takeIf { d -> d > 0L }
                                    ?: Long.MAX_VALUE
                                it.seekTo(
                                    (it.currentPosition + 30_000L).coerceAtMost(duration)
                                )
                            }
                        }
                    ) {
                        Text("+30s")
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        if (currentIsAlbum) "Album autoplay: ON" else "Track playback",
                        style = MaterialTheme.typography.bodySmall
                    )

                    if (currentTrackId != null || currentIsAlbum) {
                        FilterChip(
                            selected = loopEnabled,
                            onClick = {
                                val next = !loopEnabled
                                loopEnabled = next

                                controller?.repeatMode = when {
                                    !next -> Player.REPEAT_MODE_OFF
                                    currentIsAlbum -> Player.REPEAT_MODE_ALL
                                    else -> Player.REPEAT_MODE_ONE
                                }
                            },
                            label = {
                                Text(
                                    if (currentIsAlbum) "Loop album"
                                    else "Loop track"
                                )
                            }
                        )
                    }
                }
            }
        }

        // Library list and lyrics.
        Row(
            modifier = Modifier
                .fillMaxSize()
                .weight(1f),
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Card(modifier = Modifier.weight(1f).fillMaxHeight()) {
                when {
                    loading -> {
                        Box(
                            modifier = Modifier.fillMaxSize(),
                            contentAlignment = Alignment.Center
                        ) {
                            CircularProgressIndicator()
                        }
                    }

                    activeTab == SanctumTab.TRACKS -> {
                        LazyColumn(
                            modifier = Modifier.fillMaxSize(),
                            contentPadding = PaddingValues(10.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            items(tracks, key = { it.id }) { track ->
                                Card(modifier = Modifier.fillMaxWidth()) {
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(10.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.SpaceBetween
                                    ) {
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text(
                                                track.title,
                                                fontWeight = FontWeight.SemiBold
                                            )
                                            Text(
                                                "${track.mediaType.wireValue.uppercase()} · " +
                                                        "${track.lyrics.size} lyrics · " +
                                                        track.localState.wireValue,
                                                style = MaterialTheme.typography.bodySmall
                                            )
                                        }

                                        Button(onClick = { playTrack(track) }) {
                                            Text("Play")
                                        }
                                    }
                                }
                            }
                        }
                    }

                    else -> {
                        LazyColumn(
                            modifier = Modifier.fillMaxSize(),
                            contentPadding = PaddingValues(10.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            items(albums, key = { it.id }) { album ->
                                val orderedTracks = album.trackIds.mapNotNull { id ->
                                    tracks.firstOrNull { it.id == id }
                                }

                                Card(modifier = Modifier.fillMaxWidth()) {
                                    Column(
                                        modifier = Modifier.padding(12.dp),
                                        verticalArrangement = Arrangement.spacedBy(6.dp)
                                    ) {
                                        Text(
                                            album.name,
                                            fontWeight = FontWeight.SemiBold
                                        )
                                        Text(
                                            "${album.mediaType.wireValue.uppercase()} · " +
                                                    "${album.trackIds.size} tracks",
                                            style = MaterialTheme.typography.bodySmall
                                        )

                                        orderedTracks.forEachIndexed { index, track ->
                                            Text(
                                                "${index + 1}. ${track.title}",
                                                style = MaterialTheme.typography.bodySmall
                                            )
                                        }

                                        Button(
                                            onClick = { playAlbum(album) },
                                            enabled = orderedTracks.isNotEmpty()
                                        ) {
                                            Text("Play album")
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }

            Card(modifier = Modifier.weight(1f).fillMaxHeight()) {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        "Lyrics",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold
                    )

                    Text(
                        currentTrack?.title ?: "Select a library track",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )

                    if (lyricsContent.isEmpty()) {
                        Text(
                            if (currentTrack == null) {
                                "Lyrics will appear here when a library track is playing."
                            } else {
                                "No locally available lyrics for this track."
                            },
                            style = MaterialTheme.typography.bodyMedium
                        )
                    } else {
                        LazyColumn(
                            verticalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            items(lyricsContent) { (language, content) ->
                                Column(
                                    verticalArrangement = Arrangement.spacedBy(4.dp)
                                ) {
                                    Text(
                                        language,
                                        fontWeight = FontWeight.SemiBold
                                    )
                                    Text(
                                        content,
                                        style = MaterialTheme.typography.bodyMedium
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}