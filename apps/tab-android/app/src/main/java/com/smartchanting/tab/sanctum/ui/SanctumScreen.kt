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
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Forward30
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Replay10
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.SkipPrevious
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import kotlinx.coroutines.delay
import androidx.compose.foundation.lazy.rememberLazyListState
import com.smartchanting.tab.sanctum.lyrics.LanguageLyrics
import com.smartchanting.tab.sanctum.lyrics.TimedLyricLine
import com.smartchanting.tab.sanctum.lyrics.parseTimedLyrics
import com.smartchanting.tab.sanctum.lyrics.activeLyricIndex
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import com.smartchanting.tab.R
import java.util.Locale
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.foundation.background
import com.smartchanting.tab.sanctum.playback.SanctumPlaybackRegistry
import android.content.Intent
import android.provider.Settings
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.smartchanting.tab.remote.ExternalMediaSessionMonitor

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

    val lifecycleOwner = LocalLifecycleOwner.current

    var notificationAccessGranted by remember {
        mutableStateOf(
            ExternalMediaSessionMonitor.hasNotificationAccess(context)
        )
    }

    DisposableEffect(lifecycleOwner, context) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                notificationAccessGranted =
                    ExternalMediaSessionMonitor.hasNotificationAccess(context)
            }
        }

        lifecycleOwner.lifecycle.addObserver(observer)

        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
        }
    }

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
    var currentAlbumId by remember { mutableStateOf<String?>(null) }
    var currentAlbumName by remember { mutableStateOf<String?>(null) }
    var loopEnabled by remember { mutableStateOf(false) }
    var externalMedia by remember { mutableStateOf(false) }
    var externalMediaIsVideo by remember {
        mutableStateOf(false)
    }

    // Album queue is maintained explicitly so autoplay can be disabled
// without losing manual next/previous navigation.
    var albumTrackIds by remember { mutableStateOf<List<String>>(emptyList()) }
    var albumIndex by remember { mutableStateOf(0) }
    var albumAutoplayEnabled by remember { mutableStateOf(true) }

    var playbackState by remember { mutableIntStateOf(Player.STATE_IDLE) }
    var currentPosition by remember { mutableStateOf(0L) }
    var duration by remember { mutableStateOf(0L) }
    var endedHandledForTrackId by remember { mutableStateOf<String?>(null) }

    var lyricsContent by remember {
        mutableStateOf<List<LanguageLyrics>>(emptyList())
    }
    var selectedLyricsLanguage by remember {
        mutableStateOf<String?>(null)
    }

    var lyricsLanguageMenuExpanded by remember {
        mutableStateOf(false)
    }

    var videoFullscreen by remember {
        mutableStateOf(false)
    }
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
                currentPosition = 0L
                endedHandledForTrackId = null
            }

            override fun onPlaybackStateChanged(playbackStateValue: Int) {
                playbackState = playbackStateValue

                if (playbackStateValue == Player.STATE_ENDED) {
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
    val showVideo = currentTrack?.mediaType == MediaType.VIDEO ||
            (externalMedia && externalMediaIsVideo)


    val lyricsListState = rememberLazyListState()

    val activeLyricsIndices = remember(
        lyricsContent,
        currentPosition
    ) {
        lyricsContent.associate { languageLyrics ->
            languageLyrics.language to activeLyricIndex(
                languageLyrics.lines,
                currentPosition
            )
        }
    }

    val selectedLyrics = lyricsContent.firstOrNull {
        it.language == selectedLyricsLanguage
    } ?: lyricsContent.firstOrNull()

    val activeLyricsScrollIndex = remember(
        selectedLyrics,
        activeLyricsIndices
    ) {
        val language = selectedLyrics?.language ?: return@remember -1
        val activeIndex = activeLyricsIndices[language] ?: -1

        if (activeIndex >= 0) activeIndex + 1 else -1
    }

    LaunchedEffect(currentTrack?.id, lyricsContent) {
        if (lyricsContent.none {
                it.language == selectedLyricsLanguage
            }
        ) {
            selectedLyricsLanguage = lyricsContent.firstOrNull()?.language
        }
    }

    LaunchedEffect(currentTrack?.id, selectedLyricsLanguage) {
        lyricsListState.scrollToItem(0)
    }

    LaunchedEffect(activeLyricsScrollIndex) {
        if (activeLyricsScrollIndex >= 0) {
            lyricsListState.animateScrollToItem(activeLyricsScrollIndex)
        }
    }


    // Load all available language files for the current track.


    LaunchedEffect(currentTrack?.id, storage) {
        lyricsContent = emptyList()

        val track = currentTrack ?: return@LaunchedEffect

        if (track.mediaType != MediaType.AUDIO) {
            return@LaunchedEffect
        }

        val availability = storage.checkStorageAvailability()

        if (availability !is StorageAvailability.Available) {
            return@LaunchedEffect
        }

        lyricsContent = withContext(Dispatchers.IO) {
            track.lyrics
                .take(3)
                .mapNotNull { entry ->
                    val file = File(
                        availability.libraryRootDir.parentFile,
                        entry.localFilePath
                    )

                    if (!file.exists() || !file.isFile) {
                        return@mapNotNull null
                    }

                    runCatching {
                        val content = file.readText(Charsets.UTF_8)
                        val parsed = parseTimedLyrics(content)

                        if (parsed.isEmpty()) {
                            null
                        } else {
                            LanguageLyrics(
                                language = entry.lang,
                                lines = parsed
                            )
                        }
                    }.getOrNull()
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

        if (!albumMode) {
            currentAlbumId = null
            currentAlbumName = null
            albumTrackIds = emptyList()
            albumIndex = 0
            albumAutoplayEnabled = false
        }

        activeController.repeatMode = when {
            albumMode -> Player.REPEAT_MODE_OFF
            loop -> Player.REPEAT_MODE_ONE
            else -> Player.REPEAT_MODE_OFF
        }

        activeController.prepare()
        activeController.play()

        externalMedia = false
        externalMediaIsVideo = false
        playbackNotice = null
    }

    fun playTrack(track: Track) {
        scope.launch {
            val item = buildMediaItem(track)

            if (item == null) {
                playbackNotice =
                    "'${track.title}' is not locally available or failed verification."
                return@launch
            }

            startPlayback(
                items = listOf(item),
                albumMode = false,
                loop = false
            )
        }
    }

    suspend fun playAlbumIndex(index: Int) {
        if (index !in albumTrackIds.indices) return

        val trackId = albumTrackIds[index]
        val track = tracks.firstOrNull { it.id == trackId }

        if (track == null) {
            playbackNotice = "The selected album track is no longer available."
            return
        }

        val item = buildMediaItem(track)

        if (item == null) {
            playbackNotice = "'${track.title}' is not locally available."
            return
        }

        val activeController = controller ?: return

        albumIndex = index
        endedHandledForTrackId = null

        activeController.stop()
        activeController.clearMediaItems()
        activeController.setMediaItem(item)
        activeController.repeatMode = Player.REPEAT_MODE_OFF
        activeController.prepare()
        activeController.play()

        currentIsAlbum = true
        externalMedia = false
        playbackNotice = null
    }

    fun skipAlbumTrack(offset: Int) {
        if (!currentIsAlbum || albumTrackIds.isEmpty()) return

        val nextIndex = Math.floorMod(
            albumIndex + offset,
            albumTrackIds.size
        )

        scope.launch {
            playAlbumIndex(nextIndex)
        }
    }

    fun playAlbum(album: Album) {
        scope.launch {
            val trackMap = tracks.associateBy { it.id }
            val playableItems = mutableListOf<Pair<String, MediaItem>>()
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
                    playableItems += trackId to item
                }
            }

            if (playableItems.isEmpty()) {
                playbackNotice = "This album has no locally playable tracks."
                return@launch
            }

            albumTrackIds = playableItems.map { it.first }
            currentAlbumId = album.id
            currentAlbumName = album.name
            albumIndex = 0
            albumAutoplayEnabled = true
            loopEnabled = false

            val activeController = controller ?: return@launch

            activeController.stop()
            activeController.clearMediaItems()
            activeController.setMediaItem(playableItems.first().second)
            activeController.repeatMode = Player.REPEAT_MODE_OFF
            activeController.prepare()
            activeController.play()

            currentIsAlbum = true
            externalMedia = false

            playbackNotice = if (unavailable.isNotEmpty()) {
                "Skipped ${unavailable.size} unavailable track(s)."
            } else {
                null
            }
        }
    }

    LaunchedEffect(
        playbackState,
        currentIsAlbum,
        albumAutoplayEnabled,
        loopEnabled,
        albumIndex,
        albumTrackIds,
        currentTrackId
    ) {
        if (
            playbackState != Player.STATE_ENDED ||
            !currentIsAlbum ||
            !albumAutoplayEnabled ||
            currentTrackId == null ||
            endedHandledForTrackId == currentTrackId
        ) {
            return@LaunchedEffect
        }

        endedHandledForTrackId = currentTrackId

        val nextIndex = albumIndex + 1

        when {
            nextIndex < albumTrackIds.size -> {
                playAlbumIndex(nextIndex)
            }

            loopEnabled -> {
                playAlbumIndex(0)
            }

            else -> {
                // Album has finished and album looping is disabled.
                // Leave the player at the end.
            }
        }
    }

    LaunchedEffect(controller, isPlaying) {
        val activeController = controller ?: return@LaunchedEffect

        while (true) {
            currentPosition = activeController.currentPosition.coerceAtLeast(0L)

            duration = activeController.duration
                .takeIf { it > 0L }
                ?: 0L

            delay(500L)
        }
    }

    LaunchedEffect(
        controller,
        currentTrackId,
        currentIsAlbum,
        currentAlbumId,
        currentAlbumName,
        loopEnabled,
        albumAutoplayEnabled,
        tracks
    ) {
        val activeController = controller ?: return@LaunchedEffect
        val item = activeController.currentMediaItem
            ?: return@LaunchedEffect

        val track = tracks.firstOrNull { it.id == currentTrackId }

        SanctumPlaybackRegistry.updateMetadata(
            trackId = currentTrackId,
            trackTitle = track?.title
                ?: item.mediaMetadata.title?.toString()
                ?: "External file",
            isAlbum = currentIsAlbum,
            albumId = currentAlbumId,
            albumName = currentAlbumName,
            loop = loopEnabled,
            autoplay = currentIsAlbum && albumAutoplayEnabled
        )
    }

    val filePicker = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            externalMediaIsVideo = context.contentResolver
                .getType(uri)
                ?.startsWith("video/") == true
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
                currentAlbumId = null
                currentAlbumName = null
                loopEnabled = false
                albumTrackIds = emptyList()
                albumIndex = 0
                albumAutoplayEnabled = false
                currentTrackId = null
                currentPosition = 0L
                duration = 0L
                externalMedia = true
                playbackNotice = null
            }
        }
    }

    BackHandler(enabled = !videoFullscreen) {
        onBack()
    }

    BackHandler(enabled = videoFullscreen) {
        videoFullscreen = false
    }

    if (videoFullscreen && showVideo) {
        Dialog(
            onDismissRequest = {
                videoFullscreen = false
            },
            properties = DialogProperties(
                usePlatformDefaultWidth = false
            )
        ) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color.Black)
            ) {
                AndroidView(
                    modifier = Modifier.fillMaxSize(),
                    factory = { viewContext ->
                        PlayerView(viewContext).apply {
                            useController = true
                            controllerShowTimeoutMs = 3000
                            player = controller
                        }
                    },
                    update = {
                        it.player = controller
                    }
                )

                TextButton(
                    onClick = {
                        videoFullscreen = false
                    },
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(12.dp)
                ) {
                    Text(
                        "Close",
                        color = Color.White
                    )
                }
            }
        }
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

            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                if (!notificationAccessGranted) {
                    OutlinedButton(
                        onClick = {
                            runCatching {
                                context.startActivity(
                                    Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)
                                )
                            }
                        }
                    ) {
                        Text("Enable external detection")
                    }
                }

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

        if (showVideo && !videoFullscreen) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                AndroidView(
                    modifier = Modifier
                        .width(180.dp)
                        .height(102.dp),
                    factory = { viewContext ->
                        PlayerView(viewContext).apply {
                            useController = false
                            player = controller
                        }
                    },
                    update = {
                        it.player = controller
                    }
                )

                Column(
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Text(
                        "Video playing",
                        style = MaterialTheme.typography.bodyMedium
                    )

                    TextButton(
                        onClick = { videoFullscreen = true }
                    ) {
                        Text("Fullscreen")
                    }
                }
            }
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

// Seek bar
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(2.dp)
                ) {
                    Slider(
                        value = currentPosition
                            .toFloat()
                            .coerceIn(0f, duration.coerceAtLeast(1L).toFloat()),
                        onValueChange = {
                            currentPosition = it.toLong()
                        },
                        onValueChangeFinished = {
                            controller?.seekTo(currentPosition)
                        },
                        valueRange = 0f..duration.coerceAtLeast(1L).toFloat(),
                        enabled = controller != null && duration > 0L
                    )

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            formatPlaybackTime(currentPosition),
                            style = MaterialTheme.typography.labelSmall
                        )

                        Text(
                            formatPlaybackTime(duration),
                            style = MaterialTheme.typography.labelSmall
                        )
                    }
                }

// Playback buttons
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.Center,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    IconButton(
                        enabled = controller != null && currentIsAlbum &&
                                albumTrackIds.isNotEmpty(),
                        onClick = { skipAlbumTrack(-1) }
                    ) {
                        Icon(
                            Icons.Filled.SkipPrevious,
                            contentDescription = "Previous track"
                        )
                    }

                    IconButton(
                        enabled = controller != null,
                        onClick = {
                            controller?.seekTo(
                                (controller!!.currentPosition - 10_000L).coerceAtLeast(0L)
                            )
                        }
                    ) {
                        Icon(
                            Icons.Filled.Replay10,
                            contentDescription = "Rewind 10 seconds"
                        )
                    }

                    IconButton(
                        enabled = controller != null,
                        onClick = {
                            controller?.let {
                                if (it.isPlaying) it.pause() else it.play()
                            }
                        }
                    ) {
                        Icon(
                            if (isPlaying) Icons.Filled.Pause else Icons.Filled.PlayArrow,
                            contentDescription = if (isPlaying) "Pause" else "Play"
                        )
                    }

                    IconButton(
                        enabled = controller != null,
                        onClick = {
                            controller?.let {
                                val maxPosition = it.duration.takeIf { d -> d > 0L }
                                    ?: Long.MAX_VALUE

                                it.seekTo(
                                    (it.currentPosition + 30_000L).coerceAtMost(maxPosition)
                                )
                            }
                        }
                    ) {
                        Icon(
                            Icons.Filled.Forward30,
                            contentDescription = "Forward 30 seconds"
                        )
                    }

                    IconButton(
                        enabled = controller != null && currentIsAlbum &&
                                albumTrackIds.isNotEmpty(),
                        onClick = { skipAlbumTrack(1) }
                    ) {
                        Icon(
                            Icons.Filled.SkipNext,
                            contentDescription = "Next track"
                        )
                    }
                }

// Album autoplay and looping / track looping
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        when {
                            currentIsAlbum -> "Album playback"
                            currentTrackId != null -> "Track playback"
                            else -> "External playback"
                        },
                        style = MaterialTheme.typography.bodySmall
                    )

                    Row(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        if (currentIsAlbum) {
                            FilterChip(
                                selected = albumAutoplayEnabled,
                                onClick = {
                                    albumAutoplayEnabled = !albumAutoplayEnabled
                                },
                                label = {
                                    Text(
                                        if (albumAutoplayEnabled) "Autoplay ON"
                                        else "Autoplay OFF"
                                    )
                                }
                            )
                        }

                        if (currentTrackId != null || currentIsAlbum) {
                            FilterChip(
                                selected = loopEnabled,
                                onClick = {
                                    val next = !loopEnabled
                                    loopEnabled = next

                                    if (!currentIsAlbum) {
                                        controller?.repeatMode = if (next) {
                                            Player.REPEAT_MODE_ONE
                                        } else {
                                            Player.REPEAT_MODE_OFF
                                        }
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
        }

        // Library list and lyrics.
        Row(
            modifier = Modifier
                .fillMaxSize()
                .weight(1f),
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Card(
                modifier = if (lyricsContent.isNotEmpty()) {
                    Modifier.weight(1f).fillMaxHeight()
                } else {
                    Modifier.fillMaxWidth().fillMaxHeight()
                }
            ) {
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



            if (lyricsContent.isNotEmpty()) {
                Card(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight()
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                "Lyrics",
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.SemiBold
                            )

                            Box {
                                OutlinedButton(
                                    enabled = lyricsContent.size > 1,
                                    onClick = {
                                        lyricsLanguageMenuExpanded = true
                                    }
                                ) {
                                    Text(
                                        selectedLyrics?.language?.let {
                                            languageDisplayName(it)
                                        } ?: "Language"
                                    )
                                }

                                DropdownMenu(
                                    expanded = lyricsLanguageMenuExpanded,
                                    onDismissRequest = {
                                        lyricsLanguageMenuExpanded = false
                                    }
                                ) {
                                    lyricsContent.forEach { languageLyrics ->
                                        DropdownMenuItem(
                                            text = {
                                                Text(
                                                    languageDisplayName(
                                                        languageLyrics.language
                                                    )
                                                )
                                            },
                                            onClick = {
                                                selectedLyricsLanguage =
                                                    languageLyrics.language
                                                lyricsLanguageMenuExpanded = false
                                            }
                                        )
                                    }
                                }
                            }
                        }

                        Text(
                            currentTrack?.title ?: "",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )

                        selectedLyrics?.let { languageLyrics ->
                            val activeIndex =
                                activeLyricsIndices[languageLyrics.language] ?: -1

                            LazyColumn(
                                state = lyricsListState,
                                modifier = Modifier.fillMaxSize(),
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                item(key = "language-${languageLyrics.language}") {
                                    Text(
                                        languageDisplayName(languageLyrics.language),
                                        fontWeight = FontWeight.SemiBold,
                                        style = MaterialTheme.typography.titleSmall
                                    )
                                }

                                items(
                                    languageLyrics.lines.size,
                                    key = { index ->
                                        "${languageLyrics.language}-line-$index"
                                    }
                                ) { index ->
                                    val line = languageLyrics.lines[index]
                                    val isActive = index == activeIndex

                                    Text(
                                        text = line.text,
                                        modifier = Modifier.fillMaxWidth(),
                                        style = MaterialTheme.typography.bodyLarge,
                                        fontFamily = lyricFontFamily(
                                            languageLyrics.language
                                        ),
                                        fontWeight = if (isActive) {
                                            FontWeight.Bold
                                        } else {
                                            FontWeight.Normal
                                        },
                                        color = if (isActive) {
                                            MaterialTheme.colorScheme.primary
                                        } else {
                                            MaterialTheme.colorScheme.onSurface
                                        }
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

private fun formatPlaybackTime(milliseconds: Long): String {
    val totalSeconds = (milliseconds / 1000L).coerceAtLeast(0L)
    val minutes = totalSeconds / 60L
    val seconds = totalSeconds % 60L

    return "%d:%02d".format(minutes, seconds)
}

private val devanagariFontFamily = FontFamily(
    Font(R.font.noto_sans_devanagari)
)

private val tamilFontFamily = FontFamily(
    Font(R.font.noto_sans_tamil)
)

private fun lyricFontFamily(languageTag: String): FontFamily {
    val locale = Locale.forLanguageTag(languageTag)

    return when {
        locale.script == "Deva" ||
                locale.language in setOf("hi", "mr", "ne", "sa", "mai", "kok") ->
            devanagariFontFamily

        locale.script == "Taml" ||
                locale.language == "ta" ->
            tamilFontFamily

        else -> FontFamily.Default
    }
}

private fun languageDisplayName(languageTag: String): String {
    val locale = Locale.forLanguageTag(languageTag)

    return locale.getDisplayName(Locale.ENGLISH)
        .replaceFirstChar {
            if (it.isLowerCase()) it.titlecase(Locale.ENGLISH)
            else it.toString()
        }
}