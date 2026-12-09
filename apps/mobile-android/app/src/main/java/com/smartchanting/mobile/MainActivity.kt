package com.smartchanting.mobile

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.smartchanting.mobile.data.DeviceDetail
import com.smartchanting.mobile.data.RegisterRequest
import com.smartchanting.mobile.data.SessionItem
import com.smartchanting.mobile.ui.CompanionViewModel
import com.smartchanting.mobile.data.MediaTrack
import com.smartchanting.mobile.data.MediaAlbum
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.ui.platform.LocalContext
import android.provider.OpenableColumns
import com.smartchanting.mobile.data.LyricsDraft
import kotlinx.coroutines.delay
import com.smartchanting.mobile.data.PlaybackSnapshot
import com.smartchanting.mobile.data.ServiceTokenItem
import com.smartchanting.mobile.data.CreatedServiceToken
import android.net.Uri

private enum class Screen {
    HOME, ACCOUNT, DEVICES, SESSIONS, DEVICE_DETAIL, DEVICE_LIBRARY, INVITATIONS
}

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        setContent {
            MaterialTheme {
                val controller = remember {
                    CompanionViewModel(applicationContext)
                }

                DisposableEffect(controller) {
                    onDispose { controller.close() }
                }

                val state by controller.state.collectAsState()
                var screen by remember { mutableStateOf(Screen.HOME) }
                var selectedDeviceId by remember { mutableStateOf<String?>(null) }

                LaunchedEffect(state.user?.id) {
                    if (state.user != null) {
                        screen = Screen.HOME
                        selectedDeviceId = null
                    }
                }

                LaunchedEffect(screen, selectedDeviceId) {
                    if (screen == Screen.DEVICE_DETAIL) {
                        val deviceId = selectedDeviceId ?: return@LaunchedEffect

                        controller.refreshPlayback(deviceId)

                        while (true) {
                            delay(3000)
                            controller.refreshPlayback(deviceId)
                        }
                    }
                }

                Surface(
                    modifier = Modifier.fillMaxSize(),
                    color = MaterialTheme.colorScheme.background
                ) {
                    when {
                        state.restoring -> CenterLoading()

                        state.user == null -> AuthScreen(
                            busy = state.busy,
                            error = state.error,
                            message = state.message,
                            onClearMessages = controller::clearMessages,
                            onLogin = controller::login,
                            onRegister = controller::register
                        )

                        else -> {
                            when (screen) {
                                Screen.HOME -> HomeScreen(
                                    firstName = state.user!!.firstName,
                                    username = state.user!!.username,
                                    busy = state.busy,
                                    error = state.error,
                                    message = state.message,
                                    onAccount = { screen = Screen.ACCOUNT },
                                    onDevices = {
                                        controller.loadDevices()
                                        screen = Screen.DEVICES
                                    },
                                    onSessions = {
                                        controller.loadSessions()
                                        screen = Screen.SESSIONS
                                    },
                                    onInvitations = {
                                        controller.loadIncomingInvites()
                                        screen = Screen.INVITATIONS
                                    },
                                    onRefresh = controller::refreshOverview,
                                    onLogout = controller::logout
                                )

                                Screen.DEVICE_LIBRARY -> LibraryScreen(
                                    device = state.selectedDevice,
                                    tracks = state.tracks,
                                    albums = state.albums,
                                    loading = state.loadingLibrary,
                                    busy = state.busy,
                                    error = state.error,
                                    message = state.message,
                                    onBack = { screen = Screen.DEVICE_DETAIL },
                                    onRefresh = {
                                        selectedDeviceId?.let(controller::loadLibrary)
                                    },
                                    onUploadTrack = { uri, title ->
                                        selectedDeviceId?.let {
                                            controller.uploadTrack(
                                                it,
                                                this@MainActivity.applicationContext,
                                                uri,
                                                title
                                            )
                                        }
                                    },
                                    onUpdateLyrics = { trackId, entries ->
                                        selectedDeviceId?.let {
                                            controller.updateTrackLyrics(it, trackId, entries)
                                        }
                                    },
                                    onRenameTrack = { trackId, title ->
                                        selectedDeviceId?.let {
                                            controller.renameTrack(it, trackId, title)
                                        }
                                    },
                                    onDeleteTrack = { trackId ->
                                        selectedDeviceId?.let {
                                            controller.deleteTrack(it, trackId)
                                        }
                                    },
                                    onCreateAlbum = { name, description, mediaType, trackIds ->
                                        selectedDeviceId?.let {
                                            controller.createAlbum(it, name, description, mediaType, trackIds)
                                        }
                                    },
                                    onUpdateAlbum = { albumId, name, description, trackIds ->
                                        selectedDeviceId?.let {
                                            controller.updateAlbum(it, albumId, name, description, trackIds)
                                        }
                                    },
                                    onDeleteAlbum = { albumId ->
                                        selectedDeviceId?.let {
                                            controller.deleteAlbum(it, albumId)
                                        }
                                    },
                                    onPlayTrack = { trackId ->
                                        selectedDeviceId?.let {
                                            controller.playTrack(it, trackId)
                                        }
                                    },
                                    onPlayAlbum = { albumId ->
                                        selectedDeviceId?.let {
                                            controller.playAlbum(it, albumId)
                                        }
                                    }
                                )

                                Screen.INVITATIONS -> IncomingInvitationsScreen(
                                    invites = state.incomingInvites,
                                    loading = state.loadingInvites,
                                    busy = state.busy,
                                    error = state.error,
                                    message = state.message,
                                    onBack = { screen = Screen.HOME },
                                    onRefresh = controller::loadIncomingInvites,
                                    onRespond = controller::respondToInvite
                                )

                                Screen.ACCOUNT -> AccountScreen(
                                    user = state.user!!,
                                    busy = state.busy,
                                    error = state.error,
                                    message = state.message,
                                    onBack = { screen = Screen.HOME },
                                    onClearMessages = controller::clearMessages,
                                    onSave = controller::updateProfile,
                                    onChangePassword = controller::changePassword,
                                    onDeleteAccount = controller::deleteAccount
                                )

                                Screen.DEVICES -> DevicesScreen(
                                    devices = state.devices,
                                    loading = state.loadingDevices,
                                    error = state.error,
                                    onBack = { screen = Screen.HOME },
                                    onRefresh = controller::loadDevices,
                                    onOpen = { id ->
                                        selectedDeviceId = id
                                        controller.loadDevice(id)
                                        screen = Screen.DEVICE_DETAIL
                                    }
                                )

                                Screen.SESSIONS -> SessionsScreen(
                                    sessions = state.sessions,
                                    loading = state.loadingSessions,
                                    error = state.error,
                                    onBack = { screen = Screen.HOME },
                                    onRefresh = controller::loadSessions,
                                    onRevoke = controller::revokeSession
                                )

                                Screen.DEVICE_DETAIL -> DeviceDetailScreen(
                                    device = state.selectedDevice,
                                    currentUserId = state.user!!.id,
                                    members = state.deviceMembers,
                                    invites = state.deviceInvites,
                                    loadingAccess = state.loadingMembers,
                                    loadingDevice = state.loadingDevice,
                                    busy = state.busy,
                                    playbackCommandInFlight = state.playbackCommandInFlight,
                                    error = state.error,
                                    message = state.message,
                                    onBack = {
                                        screen = Screen.DEVICES
                                    },
                                    onRename = { name ->
                                        selectedDeviceId?.let {
                                            controller.renameDevice(it, name)
                                        }
                                    },
                                    onRetryDevice = {
                                        selectedDeviceId?.let(controller::loadDevice)
                                    },
                                    onLibrary = {
                                        selectedDeviceId?.let {
                                            controller.loadLibrary(it)
                                            screen = Screen.DEVICE_LIBRARY
                                        }
                                    },
                                    onDelete = { password ->
                                        selectedDeviceId?.let {
                                            controller.deleteDevice(it, password)
                                        }
                                    },
                                    playbackStatus = state.playbackStatus,
                                    loadingPlayback = state.loadingPlayback,
                                    serviceTokens = state.serviceTokens,
                                    revealedServiceToken = state.revealedServiceToken,

                                    onRefreshPlayback = {
                                        selectedDeviceId?.let(controller::refreshPlayback)
                                    },
                                    onPlaybackCommand = { type ->
                                        selectedDeviceId?.let {
                                            controller.sendPlaybackCommand(it, type)
                                        }
                                    },
                                    onSetPlaybackLoop = { enabled ->
                                        selectedDeviceId?.let {
                                            controller.setPlaybackLoop(it, enabled)
                                        }
                                    },
                                    onSetPlaybackAutoplay = { enabled ->
                                        selectedDeviceId?.let {
                                            controller.setPlaybackAutoplay(it, enabled)
                                        }
                                    },
                                    onSeekPlayback = { seconds ->
                                        selectedDeviceId?.let {
                                            controller.seekPlayback(it, seconds)
                                        }
                                    },
                                    onSetVolume = { level ->
                                        selectedDeviceId?.let {
                                            controller.setDeviceVolume(it, level)
                                        }
                                    },
                                    onCreateServiceToken = { name, scopes, expiry ->
                                        selectedDeviceId?.let {
                                            controller.createServiceToken(it, name, scopes, expiry)
                                        }
                                    },
                                    onRevokeServiceToken = { tokenId ->
                                        selectedDeviceId?.let {
                                            controller.revokeServiceToken(it, tokenId)
                                        }
                                    },
                                    onDismissRevealedToken = controller::dismissRevealedServiceToken,
                                    onRefreshAccess = {
                                        selectedDeviceId?.let(controller::loadDeviceAccess)
                                    },
                                    onInvite = { username, role ->
                                        selectedDeviceId?.let {
                                            controller.createInvite(it, username, role)
                                        }
                                    },
                                    onCancelInvite = { inviteId ->
                                        selectedDeviceId?.let {
                                            controller.cancelInvite(it, inviteId)
                                        }
                                    },
                                    onChangeRole = { userId, role ->
                                        selectedDeviceId?.let {
                                            controller.changeMemberRole(it, userId, role)
                                        }
                                    },
                                    onRemoveMember = { userId ->
                                        selectedDeviceId?.let {
                                            controller.removeMember(it, userId)
                                        }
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

private fun formatPlaybackTime(milliseconds: Long): String {
    val totalSeconds = (milliseconds / 1000).coerceAtLeast(0)
    val hours = totalSeconds / 3600
    val minutes = (totalSeconds % 3600) / 60
    val seconds = totalSeconds % 60

    return if (hours > 0) {
        "$hours:${minutes.toString().padStart(2, '0')}:" +
                seconds.toString().padStart(2, '0')
    } else {
        "$minutes:${seconds.toString().padStart(2, '0')}"
    }
}

@Composable
private fun CenterLoading() {
    Box(
        modifier = Modifier.fillMaxSize(),
        contentAlignment = Alignment.Center
    ) {
        CircularProgressIndicator()
    }
}

@Composable
private fun IncomingInvitationsScreen(
    invites: List<com.smartchanting.mobile.data.IncomingInvite>,
    loading: Boolean,
    busy: Boolean,
    error: String?,
    message: String?,
    onBack: () -> Unit,
    onRefresh: () -> Unit,
    onRespond: (String, Boolean) -> Unit
) {
    Page("Invitations", onBack) {
        if (error != null) ErrorText(error)
        if (message != null) SuccessText(message)

        OutlinedButton(
            onClick = onRefresh,
            enabled = !loading,
            modifier = Modifier.fillMaxWidth()
        ) {
            Text(if (loading) "Loading…" else "Refresh invitations")
        }

        val pending = invites.filter { it.status == "pending" }

        if (loading && invites.isEmpty()) {
            CircularProgressIndicator()
        } else if (pending.isEmpty()) {
            Text("You have no pending invitations.")
        } else {
            pending.forEach { invite ->
                Card(Modifier.fillMaxWidth()) {
                    Column(
                        Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text(
                            "Device invitation",
                            style = MaterialTheme.typography.titleMedium
                        )
                        Text("Device ID: ${invite.deviceId}")
                        Text("Invited by: ${invite.invitedBy}")
                        Text("Proposed role: ${invite.role}")
                        Text("Expires: ${invite.expiresAt}")

                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button(
                                onClick = { onRespond(invite.id, true) },
                                enabled = !busy
                            ) {
                                Text("Accept")
                            }

                            OutlinedButton(
                                onClick = { onRespond(invite.id, false) },
                                enabled = !busy
                            ) {
                                Text("Decline")
                            }
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun Page(
    title: String,
    onBack: (() -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit
) {
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(title) },
                navigationIcon = {
                    if (onBack != null) {
                        TextButton(onClick = onBack) {
                            Text("Back")
                        }
                    }
                }
            )
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
            content = content
        )
    }
}

@Composable
private fun HomeScreen(
    firstName: String,
    username: String,
    busy: Boolean,
    error: String?,
    message: String?,
    onAccount: () -> Unit,
    onDevices: () -> Unit,
    onSessions: () -> Unit,
    onRefresh: () -> Unit,
    onLogout: () -> Unit,
    onInvitations: () -> Unit
) {
    Page("SmartChant") {
        Text(
            "Welcome, $firstName",
            style = MaterialTheme.typography.headlineMedium,
            fontWeight = FontWeight.Bold
        )
        Text(
            "@$username",
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )

        if (error != null) ErrorText(error)
        if (message != null) SuccessText(message)

        DashboardCard(
            title = "Account",
            description = "Profile, password and account settings.",
            onClick = onAccount
        )
        DashboardCard(
            title = "Devices",
            description = "View and manage your linked chanting devices.",
            onClick = onDevices
        )
        DashboardCard(
            title = "Invitations",
            description = "View and respond to invitations to join devices.",
            onClick = onInvitations
        )
        DashboardCard(
            title = "Security",
            description = "Review active sessions and revoke access.",
            onClick = onSessions
        )

        OutlinedButton(
            onClick = onRefresh,
            enabled = !busy,
            modifier = Modifier.fillMaxWidth()
        ) {
            Text("Refresh")
        }

        OutlinedButton(
            onClick = onLogout,
            enabled = !busy,
            modifier = Modifier.fillMaxWidth()
        ) {
            Text("Sign out")
        }
    }
}

@Composable
private fun DashboardCard(
    title: String,
    description: String,
    onClick: () -> Unit
) {
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
    ) {
        Column(Modifier.padding(18.dp)) {
            Text(title, style = MaterialTheme.typography.titleLarge)
            Spacer(Modifier.height(5.dp))
            Text(
                description,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
private fun AccountScreen(
    user: com.smartchanting.mobile.data.UserProfile,
    busy: Boolean,
    error: String?,
    message: String?,
    onBack: () -> Unit,
    onClearMessages: () -> Unit,
    onSave: (String, String, String) -> Unit,
    onChangePassword: (String, String) -> Unit,
    onDeleteAccount: (String) -> Unit
) {
    var firstName by remember(user.id) { mutableStateOf(user.firstName) }
    var lastName by remember(user.id) { mutableStateOf(user.lastName) }
    var email by remember(user.id) { mutableStateOf(user.email) }

    var currentPassword by remember { mutableStateOf("") }
    var newPassword by remember { mutableStateOf("") }
    var confirmNewPassword by remember { mutableStateOf("") }

    var deleteDialog by remember { mutableStateOf(false) }
    var deletePassword by remember { mutableStateOf("") }
    var localError by remember { mutableStateOf<String?>(null) }

    Page("Account", onBack) {
        if (error != null) ErrorText(error)
        if (message != null) SuccessText(message)
        if (localError != null) ErrorText(localError!!)

        Text("Profile", style = MaterialTheme.typography.titleLarge)

        ReadOnlyField("Username", user.username)

        OutlinedTextField(
            value = firstName,
            onValueChange = { firstName = it; onClearMessages() },
            label = { Text("First name") },
            modifier = Modifier.fillMaxWidth(),
            singleLine = true
        )
        OutlinedTextField(
            value = lastName,
            onValueChange = { lastName = it; onClearMessages() },
            label = { Text("Last name") },
            modifier = Modifier.fillMaxWidth(),
            singleLine = true
        )
        OutlinedTextField(
            value = email,
            onValueChange = { email = it; onClearMessages() },
            label = { Text("Email") },
            modifier = Modifier.fillMaxWidth(),
            singleLine = true
        )

        Text(
            if (user.emailVerified) "Email verified" else "Email not verified",
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )

        Button(
            onClick = {
                localError = null
                if (firstName.isBlank() || lastName.isBlank() || email.isBlank()) {
                    localError = "Please fill in all profile fields."
                } else {
                    onSave(firstName, lastName, email)
                }
            },
            enabled = !busy,
            modifier = Modifier.fillMaxWidth()
        ) {
            Text("Save profile")
        }

        HorizontalDivider()

        Text("Change password", style = MaterialTheme.typography.titleLarge)

        OutlinedTextField(
            value = currentPassword,
            onValueChange = { currentPassword = it },
            label = { Text("Current password") },
            visualTransformation = PasswordVisualTransformation(),
            modifier = Modifier.fillMaxWidth(),
            singleLine = true
        )
        OutlinedTextField(
            value = newPassword,
            onValueChange = { newPassword = it },
            label = { Text("New password (at least 10 characters)") },
            visualTransformation = PasswordVisualTransformation(),
            modifier = Modifier.fillMaxWidth(),
            singleLine = true
        )
        OutlinedTextField(
            value = confirmNewPassword,
            onValueChange = { confirmNewPassword = it },
            label = { Text("Confirm new password") },
            visualTransformation = PasswordVisualTransformation(),
            modifier = Modifier.fillMaxWidth(),
            singleLine = true
        )

        Button(
            onClick = {
                localError = when {
                    currentPassword.isBlank() -> "Enter your current password."
                    newPassword.length < 10 -> "New password must be at least 10 characters."
                    newPassword != confirmNewPassword -> "The new passwords do not match."
                    else -> null
                }

                if (localError == null) {
                    onChangePassword(currentPassword, newPassword)
                    currentPassword = ""
                    newPassword = ""
                    confirmNewPassword = ""
                }
            },
            enabled = !busy,
            modifier = Modifier.fillMaxWidth()
        ) {
            Text("Update password")
        }

        HorizontalDivider()

        Text(
            "Delete account",
            style = MaterialTheme.typography.titleLarge,
            color = MaterialTheme.colorScheme.error
        )
        Text(
            "This permanently deletes your account and its associated access. This cannot be undone.",
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        OutlinedButton(
            onClick = { deleteDialog = true },
            enabled = !busy,
            modifier = Modifier.fillMaxWidth()
        ) {
            Text("Delete account", color = MaterialTheme.colorScheme.error)
        }
    }

    if (deleteDialog) {
        AlertDialog(
            onDismissRequest = { deleteDialog = false },
            title = { Text("Delete account?") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Enter your password to confirm permanent account deletion.")
                    OutlinedTextField(
                        value = deletePassword,
                        onValueChange = { deletePassword = it },
                        label = { Text("Password") },
                        visualTransformation = PasswordVisualTransformation()
                    )
                }
            },
            confirmButton = {
                TextButton(
                    enabled = !busy && deletePassword.isNotBlank(),
                    onClick = {
                        onDeleteAccount(deletePassword)
                        deleteDialog = false
                        deletePassword = ""
                    }
                ) {
                    Text("Delete permanently")
                }
            },
            dismissButton = {
                TextButton(onClick = { deleteDialog = false }) {
                    Text("Cancel")
                }
            }
        )
    }
}

@Composable
private fun DevicesScreen(
    devices: List<com.smartchanting.mobile.data.LinkedDevice>,
    loading: Boolean,
    error: String?,
    onBack: () -> Unit,
    onRefresh: () -> Unit,
    onOpen: (String) -> Unit
) {
    Page("Linked devices", onBack) {
        if (error != null) ErrorText(error)

        OutlinedButton(
            onClick = onRefresh,
            enabled = !loading,
            modifier = Modifier.fillMaxWidth()
        ) {
            Text(if (loading) "Loading…" else "Refresh devices")
        }

        if (loading && devices.isEmpty()) {
            CircularProgressIndicator()
        } else if (devices.isEmpty()) {
            Text("No linked devices.")
        } else {
            devices.forEach { device ->
                Card(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable(enabled = !loading) {
                            onOpen(device.deviceId)
                        }
                ) {
                    Column(Modifier.padding(16.dp)) {
                        Text(
                            device.deviceName ?: "Unnamed device",
                            style = MaterialTheme.typography.titleMedium
                        )
                        Text("Role: ${device.role}")
                        Text(
                            "Membership version: ${device.membershipVersion}",
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Text(
                            "View details →",
                            color = MaterialTheme.colorScheme.primary
                        )
                    }
                }
            }
        }
    }
}


@Composable
private fun LibraryScreen(
    device: DeviceDetail?,
    tracks: List<MediaTrack>,
    albums: List<MediaAlbum>,
    loading: Boolean,
    busy: Boolean,
    error: String?,
    message: String?,
    onBack: () -> Unit,
    onRefresh: () -> Unit,
    onUploadTrack: (Uri, String) -> Unit,
    onPlayTrack: (String) -> Unit,
    onPlayAlbum: (String) -> Unit,
    onRenameTrack: (String, String) -> Unit,
    onDeleteTrack: (String) -> Unit,
    onCreateAlbum: (String, String, String, List<String>) -> Unit,
    onUpdateAlbum: (String, String, String, List<String>) -> Unit,
    onDeleteAlbum: (String) -> Unit,
    onUpdateLyrics: (String, List<LyricsDraft>) -> Unit
) {
    val canManage = device?.role == "admin" ||
            device?.role == "root_admin"
    val context = LocalContext.current

    var pendingUploadUri by remember {
        mutableStateOf<Uri?>(null)
    }
    var uploadTitle by remember {
        mutableStateOf("")
    }

    val mediaPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            pendingUploadUri = uri

            val filename = context.contentResolver.query(
                uri,
                arrayOf(OpenableColumns.DISPLAY_NAME),
                null,
                null,
                null
            )?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val index = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    if (index >= 0) cursor.getString(index) else null
                } else {
                    null
                }
            }.orEmpty()

            uploadTitle = filename.substringBeforeLast('.', filename)
        }
    }

    var renameTarget by remember { mutableStateOf<MediaTrack?>(null) }
    var deleteTrackTarget by remember { mutableStateOf<MediaTrack?>(null) }
    var deleteAlbumTarget by remember { mutableStateOf<MediaAlbum?>(null) }
    var editingAlbum by remember { mutableStateOf<MediaAlbum?>(null) }
    var showAlbumEditor by remember { mutableStateOf(false) }

    var editingLyricsTrack by remember {
        mutableStateOf<MediaTrack?>(null)
    }

    var renameTitle by remember(renameTarget?.id) {
        mutableStateOf(renameTarget?.title.orEmpty())
    }

    val trackById = remember(tracks) {
        tracks.associateBy { it.id }
    }

    Page(
        title = "Cloud library",
        onBack = onBack
    ) {
        if (error != null) ErrorText(error)
        if (message != null) SuccessText(message)

        if (device == null) {
            CircularProgressIndicator()
            return@Page
        }

        Text(
            device.deviceName,
            style = MaterialTheme.typography.titleLarge
        )
        Text(
            if (canManage) {
                "You can manage this device's cloud library."
            } else {
                "Read-only library access."
            },
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )

        OutlinedButton(
            onClick = onRefresh,
            enabled = !loading && !busy,
            modifier = Modifier.fillMaxWidth()
        ) {
            Text(if (loading) "Refreshing…" else "Refresh library")
        }

        if (loading && tracks.isEmpty() && albums.isEmpty()) {
            CircularProgressIndicator()
            return@Page
        }

        HorizontalDivider()

        // ---------- Tracks ----------

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                "Tracks (${tracks.size})",
                style = MaterialTheme.typography.titleLarge
            )

            if (canManage) {
                TextButton(
                    onClick = {
                        mediaPicker.launch(
                            arrayOf("audio/*", "video/mp4")
                        )
                    },
                    enabled = !busy && !loading
                ) {
                    Text("＋ Add track")
                }
            }
        }

        if (tracks.isEmpty()) {
            Text("No tracks in this device's cloud library.")
        } else {
            tracks.forEach { track ->
                Card(Modifier.fillMaxWidth()) {
                    Column(
                        Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(5.dp)
                    ) {
                        Text(
                            track.title,
                            style = MaterialTheme.typography.titleMedium
                        )
                        Text(
                            "${track.mediaType} • ${track.format.uppercase()} • " +
                                    "${track.state}"
                        )
                        Text(
                            "${track.sizeBytes} bytes • " +
                                    "${track.durationMs / 1000}s • " +
                                    "Revision ${track.revision}",
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            style = MaterialTheme.typography.bodySmall
                        )

                        if (track.lyrics.isNotEmpty()) {
                            Text(
                                "Lyrics: " + track.lyrics.joinToString {
                                    "${it.lang} (${it.filename})"
                                },
                                style = MaterialTheme.typography.bodySmall
                            )
                        }

                        Row(
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            TextButton(
                                onClick = { onPlayTrack(track.id) },
                                enabled = !busy
                            ) {
                                Text("▶ Play")
                            }

                            if (canManage) {
                                if (track.mediaType == "audio") {
                                    TextButton(
                                        onClick = { editingLyricsTrack = track },
                                        enabled = !busy
                                    ) {
                                        Text("Lyrics (${track.lyrics.size}/3)")
                                    }
                                }

                                TextButton(
                                    onClick = {
                                        renameTitle = track.title
                                        renameTarget = track
                                    },
                                    enabled = !busy
                                ) {
                                    Text("Rename")
                                }

                                TextButton(
                                    onClick = {
                                        deleteTrackTarget = track
                                    },
                                    enabled = !busy
                                ) {
                                    Text(
                                        "\uD83D\uDDD1",
                                        color = MaterialTheme.colorScheme.error
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }

        HorizontalDivider()

        // ---------- Albums ----------

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                "Albums (${albums.size})",
                style = MaterialTheme.typography.titleLarge
            )

            if (canManage) {
                TextButton(
                    onClick = {
                        editingAlbum = null
                        showAlbumEditor = true
                    },
                    enabled = !busy
                ) {
                    Text("Create")
                }
            }
        }

        if (albums.isEmpty()) {
            Text("No albums in this device's cloud library.")
        } else {
            albums.forEach { album ->
                val orderedTitles = album.trackIds.mapIndexed { index, id ->
                    val title = trackById[id]?.title ?: "Unknown track"
                    "${index + 1}. $title"
                }

                Card(Modifier.fillMaxWidth()) {
                    Column(
                        Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Text(
                            album.name,
                            style = MaterialTheme.typography.titleMedium
                        )

                        if (album.description.isNotBlank()) {
                            Text(album.description)
                        }

                        Text(
                            "${album.mediaType} • ${album.trackIds.size} tracks • " +
                                    "Revision ${album.revision}",
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            style = MaterialTheme.typography.bodySmall
                        )

                        if (orderedTitles.isEmpty()) {
                            Text("This album is empty.")
                        } else {
                            orderedTitles.forEach {
                                Text(it)
                            }
                        }

                        Row(
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            TextButton(
                                onClick = { onPlayAlbum(album.id) },
                                enabled = !busy && album.trackIds.isNotEmpty()
                            ) {
                                Text("▶ Play")
                            }

                            if (canManage) {
                                TextButton(
                                    onClick = {
                                        editingAlbum = album
                                        showAlbumEditor = true
                                    },
                                    enabled = !busy
                                ) {
                                    Text("Edit")
                                }

                                TextButton(
                                    onClick = {
                                        deleteAlbumTarget = album
                                    },
                                    enabled = !busy
                                ) {
                                    Text(
                                        "\uD83D\uDDD1",
                                        color = MaterialTheme.colorScheme.error
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    // ---------- Rename track ----------

    renameTarget?.let { track ->
        AlertDialog(
            onDismissRequest = { renameTarget = null },
            title = { Text("Rename track") },
            text = {
                OutlinedTextField(
                    value = renameTitle,
                    onValueChange = { renameTitle = it },
                    label = { Text("Track title") },
                    singleLine = true
                )
            },
            confirmButton = {
                TextButton(
                    enabled = !busy && renameTitle.isNotBlank() &&
                            renameTitle.trim() != track.title,
                    onClick = {
                        onRenameTrack(track.id, renameTitle.trim())
                        renameTarget = null
                    }
                ) {
                    Text("Save")
                }
            },
            dismissButton = {
                TextButton(onClick = { renameTarget = null }) {
                    Text("Cancel")
                }
            }
        )
    }

    // ---------- Delete track ----------

    deleteTrackTarget?.let { track ->
        AlertDialog(
            onDismissRequest = { deleteTrackTarget = null },
            title = { Text("Delete track?") },
            text = {
                Text(
                    "Delete '${track.title}' from this device's cloud library? " +
                            "It will also be removed from every album containing it."
                )
            },
            confirmButton = {
                TextButton(
                    enabled = !busy,
                    onClick = {
                        onDeleteTrack(track.id)
                        deleteTrackTarget = null
                    }
                ) {
                    Text("Delete")
                }
            },
            dismissButton = {
                TextButton(onClick = { deleteTrackTarget = null }) {
                    Text("Cancel")
                }
            }
        )
    }

    // ---------- Create / edit album ----------

    if (showAlbumEditor) {
        AlbumEditorDialog(
            tracks = tracks,
            album = editingAlbum,
            busy = busy,
            onDismiss = {
                showAlbumEditor = false
                editingAlbum = null
            },
            onSave = { name, description, mediaType, trackIds ->
                val existing = editingAlbum

                if (existing == null) {
                    onCreateAlbum(name, description, mediaType, trackIds)
                } else {
                    onUpdateAlbum(
                        existing.id,
                        name,
                        description,
                        trackIds
                    )
                }

                showAlbumEditor = false
                editingAlbum = null
            }
        )
    }

    // ---------- Delete album ----------

    deleteAlbumTarget?.let { album ->
        AlertDialog(
            onDismissRequest = { deleteAlbumTarget = null },
            title = { Text("Delete album?") },
            text = {
                Text(
                    "Delete '${album.name}'? The tracks themselves will remain " +
                            "in the cloud library."
                )
            },
            confirmButton = {
                TextButton(
                    enabled = !busy,
                    onClick = {
                        onDeleteAlbum(album.id)
                        deleteAlbumTarget = null
                    }
                ) {
                    Text("Delete")
                }
            },
            dismissButton = {
                TextButton(onClick = { deleteAlbumTarget = null }) {
                    Text("Cancel")
                }
            }
        )
    }
    editingLyricsTrack?.let { track ->
        LyricsEditorDialog(
            track = track,
            busy = busy,
            onDismiss = {
                editingLyricsTrack = null
            },
            onSave = { entries ->
                onUpdateLyrics(track.id, entries)
                editingLyricsTrack = null
            }
        )
    }
    pendingUploadUri?.let { uri ->
        AlertDialog(
            onDismissRequest = {
                if (!busy) {
                    pendingUploadUri = null
                    uploadTitle = ""
                }
            },
            title = {
                Text("Add track to cloud library")
            },
            text = {
                Column(
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Text("Enter a title for the selected media file.")

                    OutlinedTextField(
                        value = uploadTitle,
                        onValueChange = { uploadTitle = it },
                        label = { Text("Track title") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )

                    Text(
                        "Supported formats: MP3, WAV and MP4. " +
                                "Large files may take some time to upload.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            },
            confirmButton = {
                TextButton(
                    enabled = !busy && uploadTitle.isNotBlank(),
                    onClick = {
                        onUploadTrack(uri, uploadTitle.trim())
                        pendingUploadUri = null
                        uploadTitle = ""
                    }
                ) {
                    Text("Upload")
                }
            },
            dismissButton = {
                TextButton(
                    enabled = !busy,
                    onClick = {
                        pendingUploadUri = null
                        uploadTitle = ""
                    }
                ) {
                    Text("Cancel")
                }
            }
        )
    }
}

@Composable
private fun AlbumEditorDialog(
    tracks: List<MediaTrack>,
    album: MediaAlbum?,
    busy: Boolean,
    onDismiss: () -> Unit,
    onSave: (String, String, String, List<String>) -> Unit
) {
    var name by remember(album?.id) {
        mutableStateOf(album?.name.orEmpty())
    }
    var description by remember(album?.id) {
        mutableStateOf(album?.description.orEmpty())
    }
    var mediaType by remember(album?.id) {
        mutableStateOf(album?.mediaType ?: "audio")
    }
    var typeMenuExpanded by remember { mutableStateOf(false) }

    var selectedTrackIds by remember(album?.id) {
        mutableStateOf(album?.trackIds ?: emptyList())
    }

    val compatibleTracks = tracks.filter {
        it.mediaType == mediaType
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(if (album == null) "Create album" else "Edit album")
        },
        text = {
            Column(
                modifier = Modifier
                    .heightIn(max = 520.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text("Album name") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )

                OutlinedTextField(
                    value = description,
                    onValueChange = { description = it },
                    label = { Text("Description") },
                    modifier = Modifier.fillMaxWidth()
                )

                if (album == null) {
                    Text("Media type")

                    Box {
                        OutlinedButton(
                            onClick = { typeMenuExpanded = true }
                        ) {
                            Text(mediaType)
                        }

                        DropdownMenu(
                            expanded = typeMenuExpanded,
                            onDismissRequest = {
                                typeMenuExpanded = false
                            }
                        ) {
                            DropdownMenuItem(
                                text = { Text("audio") },
                                onClick = {
                                    mediaType = "audio"
                                    selectedTrackIds = emptyList()
                                    typeMenuExpanded = false
                                }
                            )
                            DropdownMenuItem(
                                text = { Text("video") },
                                onClick = {
                                    mediaType = "video"
                                    selectedTrackIds = emptyList()
                                    typeMenuExpanded = false
                                }
                            )
                        }
                    }
                } else {
                    Text("Media type: $mediaType")
                }

                HorizontalDivider()

                Text(
                    "Track order",
                    style = MaterialTheme.typography.titleSmall
                )

                if (selectedTrackIds.isEmpty()) {
                    Text("No tracks selected.")
                } else {
                    selectedTrackIds.forEachIndexed { index, id ->
                        val title = tracks.firstOrNull {
                            it.id == id
                        }?.title ?: id

                        Row(
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                "${index + 1}. $title",
                                modifier = Modifier.weight(1f)
                            )

                            TextButton(
                                enabled = index > 0,
                                onClick = {
                                    selectedTrackIds =
                                        selectedTrackIds.toMutableList().apply {
                                            val item = removeAt(index)
                                            add(index - 1, item)
                                        }
                                }
                            ) {
                                Text("↑")
                            }

                            TextButton(
                                enabled = index < selectedTrackIds.lastIndex,
                                onClick = {
                                    selectedTrackIds =
                                        selectedTrackIds.toMutableList().apply {
                                            val item = removeAt(index)
                                            add(index + 1, item)
                                        }
                                }
                            ) {
                                Text("↓")
                            }
                        }
                    }
                }

                HorizontalDivider()

                Text(
                    "Add or remove tracks",
                    style = MaterialTheme.typography.titleSmall
                )

                if (compatibleTracks.isEmpty()) {
                    Text("No compatible tracks available.")
                } else {
                    compatibleTracks.forEach { track ->
                        Row(
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Checkbox(
                                checked = track.id in selectedTrackIds,
                                onCheckedChange = { checked ->
                                    selectedTrackIds =
                                        if (checked) {
                                            selectedTrackIds + track.id
                                        } else {
                                            selectedTrackIds.filterNot {
                                                it == track.id
                                            }
                                        }
                                }
                            )

                            Column(Modifier.weight(1f)) {
                                Text(track.title)
                                Text(
                                    "${track.format.uppercase()} • ${track.state}",
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    style = MaterialTheme.typography.bodySmall
                                )
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(
                enabled = !busy && name.isNotBlank(),
                onClick = {
                    onSave(
                        name.trim(),
                        description.trim(),
                        mediaType,
                        selectedTrackIds
                    )
                }
            ) {
                Text("Save")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Cancel")
            }
        }
    )
}


@Composable
private fun LyricsEditorDialog(
    track: MediaTrack,
    busy: Boolean,
    onDismiss: () -> Unit,
    onSave: (List<LyricsDraft>) -> Unit
) {
    val context = LocalContext.current

    var entries by remember(track.id) {
        mutableStateOf(
            track.lyrics.map {
                LyricsDraft(it.lang, it.filename, it.sha256)
            }
        )
    }

    var language by remember(track.id) {
        mutableStateOf("en")
    }

    var pickerError by remember {
        mutableStateOf<String?>(null)
    }

    val picker = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            try {
                val filename = context.contentResolver.query(
                    uri,
                    arrayOf(OpenableColumns.DISPLAY_NAME),
                    null,
                    null,
                    null
                )?.use { cursor ->
                    if (cursor.moveToFirst()) {
                        cursor.getString(0)
                    } else null
                } ?: uri.lastPathSegment ?: "lyrics.txt"

                val bytes = context.contentResolver
                    .openInputStream(uri)
                    ?.use { it.readBytes() }
                    ?: error("Unable to read the selected file.")

                require(bytes.isNotEmpty()) { "The selected file is empty." }
                require(bytes.size <= 9 * 1024 * 1024) {
                    "Each lyrics file must be at most 9 MiB."
                }

                val cleanName = filename.replace(' ', '_')

                require(
                    Regex(
                        "^[A-Za-z0-9][A-Za-z0-9_.-]*\\.(txt|md)$",
                        RegexOption.IGNORE_CASE
                    ).matches(cleanName) && !cleanName.contains("..")
                ) {
                    "Choose a .txt or .md file with a valid filename."
                }

                require(
                    Regex("^[A-Za-z]{2,8}(?:-[A-Za-z0-9]{1,8})*$")
                        .matches(language.trim())
                ) {
                    "Enter a valid language code, such as en or hi."
                }

                val updated = entries.filterNot {
                    it.lang.equals(language.trim(), ignoreCase = true)
                }

                require(updated.size < 3) {
                    "A track can have at most three languages."
                }

                require(updated.none {
                    it.filename.equals(cleanName, ignoreCase = true)
                }) {
                    "Another language already uses this filename."
                }

                entries = updated + LyricsDraft(
                    lang = language.trim(),
                    filename = cleanName,
                    sha256 = "",
                    content = bytes
                )

                pickerError = null
            } catch (error: Exception) {
                pickerError = error.message ?: "Unable to add lyrics file."
            }
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Lyrics — ${track.title}") },
        text = {
            Column(
                modifier = Modifier
                    .heightIn(max = 480.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Text(
                    "Manage up to three language files. Adding a file for an " +
                            "existing language replaces that language's current file."
                )

                if (entries.isEmpty()) {
                    Text("No lyrics files attached.")
                }

                entries.forEach { entry ->
                    Card(Modifier.fillMaxWidth()) {
                        Row(
                            Modifier.padding(12.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(Modifier.weight(1f)) {
                                Text(
                                    entry.lang,
                                    style = MaterialTheme.typography.titleSmall
                                )
                                Text(
                                    entry.filename,
                                    style = MaterialTheme.typography.bodySmall
                                )
                                Text(
                                    if (entry.content == null) "Stored in cloud"
                                    else "New file — pending upload",
                                    style = MaterialTheme.typography.labelSmall
                                )
                            }

                            TextButton(
                                enabled = !busy,
                                onClick = {
                                    entries = entries.filterNot { it == entry }
                                }
                            ) {
                                Text(
                                    "Remove",
                                    color = MaterialTheme.colorScheme.error
                                )
                            }
                        }
                    }
                }

                HorizontalDivider()

                OutlinedTextField(
                    value = language,
                    onValueChange = { language = it },
                    label = { Text("Language code") },
                    placeholder = { Text("en, hi, ta, etc.") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )

                OutlinedButton(
                    onClick = {
                        picker.launch(arrayOf("*/*"))
                    },
                    enabled = !busy && entries.size < 3 ||
                            (!busy && entries.any {
                                it.lang.equals(language.trim(), true)
                            }),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text("Choose lyrics file (.txt / .md)")
                }

                if (pickerError != null) {
                    Text(
                        pickerError!!,
                        color = MaterialTheme.colorScheme.error
                    )
                }
            }
        },
        confirmButton = {
            TextButton(
                enabled = !busy && entries.size <= 3 &&
                        entries.map { it.lang.lowercase() }.distinct().size == entries.size,
                onClick = { onSave(entries) }
            ) {
                Text(if (busy) "Saving…" else "Save lyrics")
            }
        },
        dismissButton = {
            TextButton(
                enabled = !busy,
                onClick = onDismiss
            ) {
                Text("Cancel")
            }
        }
    )
}




@Composable
private fun DeviceDetailScreen(
    device: DeviceDetail?,
    currentUserId: String,
    members: List<com.smartchanting.mobile.data.DeviceMember>,
    invites: List<com.smartchanting.mobile.data.DeviceInvite>,
    loadingAccess: Boolean,
    loadingDevice: Boolean,
    busy: Boolean,
    playbackCommandInFlight: Boolean,
    error: String?,
    message: String?,
    onBack: () -> Unit,
    onRename: (String) -> Unit,
    onDelete: (String) -> Unit,
    onRefreshAccess: () -> Unit,
    onLibrary: () -> Unit,
    onInvite: (String, String) -> Unit,
    onCancelInvite: (String) -> Unit,
    onChangeRole: (String, String) -> Unit,
    onRemoveMember: (String) -> Unit,
    playbackStatus: PlaybackSnapshot?,
    loadingPlayback: Boolean,
    onRetryDevice: () -> Unit,
    serviceTokens: List<ServiceTokenItem>,
    revealedServiceToken: CreatedServiceToken?,

    onRefreshPlayback: () -> Unit,
    onPlaybackCommand: (String) -> Unit,
    onSetPlaybackLoop: (Boolean) -> Unit,
    onSetPlaybackAutoplay: (Boolean) -> Unit,
    onSeekPlayback: (Double) -> Unit,
    onSetVolume: (Int) -> Unit,
    onCreateServiceToken: (String, List<String>, String?) -> Unit,
    onRevokeServiceToken: (String) -> Unit,
    onDismissRevealedToken: () -> Unit
) {
    var name by remember(device?.id) {
        mutableStateOf(device?.deviceName.orEmpty())
    }
    var deleteDialog by remember { mutableStateOf(false) }
    var password by remember { mutableStateOf("") }

    var inviteUsername by remember { mutableStateOf("") }
    var inviteRole by remember { mutableStateOf("regular") }
    var roleTarget by remember {
        mutableStateOf<com.smartchanting.mobile.data.DeviceMember?>(null)
    }
    var removeTarget by remember {
        mutableStateOf<com.smartchanting.mobile.data.DeviceMember?>(null)
    }
    var volumeDraft by remember(device?.id) {
        mutableFloatStateOf(playbackStatus?.volume?.toFloat() ?: 0f)
    }

    LaunchedEffect(playbackStatus?.volume) {
        playbackStatus?.volume?.let {
            volumeDraft = it.toFloat()
        }
    }

    var serviceName by remember(device?.id) { mutableStateOf("") }
    var tokenScopes by remember(device?.id) {
        mutableStateOf(setOf("status:read"))
    }
    var tokenExpiry by remember(device?.id) { mutableStateOf("") }

    LaunchedEffect(message) {
        if (message == "Service token created.") {
            serviceName = ""
            tokenExpiry = ""
            tokenScopes = setOf("status:read")
        }
    }

    var tokenFormError by remember { mutableStateOf<String?>(null) }

    var tokenToRevoke by remember {
        mutableStateOf<ServiceTokenItem?>(null)
    }

    var tokenAcknowledged by remember(revealedServiceToken?.tokenId) {
        mutableStateOf(false)
    }
    var copiedToken by remember(revealedServiceToken?.tokenId) {
        mutableStateOf(false)
    }

    val context = LocalContext.current

    Page("Device details", onBack) {
        if (error != null) ErrorText(error)
        if (message != null) SuccessText(message)

        if (device == null) {
            if (loadingDevice) {
                CircularProgressIndicator()
            } else {
                Button(onClick = onRetryDevice) {
                    Text("Retry loading device")
                }
            }
        } else {
            Text(
                device.deviceName,
                style = MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.Bold
            )
            Text("Device ID: ${device.id}")
            Text("Your role: ${device.role}")
            Text("Membership version: ${device.membershipVersion}")
            Text("Library revision: ${device.libraryRevision}")
            Text("Created: ${device.createdAt}")
            Text("Updated: ${device.updatedAt}")

            Button(
                onClick = onLibrary,
                enabled = !busy,
                modifier = Modifier.fillMaxWidth()
            ) {
                Text("Open cloud library")
            }

            // ---------- Tablet volume and media player ----------

            val tabletOnline = playbackStatus?.online == true &&
                    playbackStatus.locked == false

            val currentPlayback = playbackStatus?.playback

            val canControlPlayback = tabletOnline &&
                    playbackStatus?.player == "sanctum" &&
                    currentPlayback != null

            val canControlAlbum = canControlPlayback &&
                    currentPlayback?.isAlbum == true

            Card(Modifier.fillMaxWidth()) {
                Column(
                    Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            "Tablet",
                            style = MaterialTheme.typography.titleLarge
                        )

                        Text(
                            when {
                                playbackStatus == null -> "Loading"
                                playbackStatus.locked -> "Locked"
                                !playbackStatus.online -> "Offline"
                                else -> "Online"
                            },
                            color = if (tabletOnline) {
                                MaterialTheme.colorScheme.primary
                            } else {
                                MaterialTheme.colorScheme.error
                            }
                        )
                    }

                    OutlinedButton(
                        onClick = onRefreshPlayback,
                        enabled = !loadingPlayback,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(if (loadingPlayback) "Refreshing…" else "Refresh status")
                    }

                    Text(
                        "Volume",
                        style = MaterialTheme.typography.titleMedium
                    )

                    if (playbackStatus?.volume != null) {
                        Text(
                            "${volumeDraft.toInt()}%",
                            style = MaterialTheme.typography.headlineSmall
                        )

                        Slider(
                            value = volumeDraft.coerceIn(0f, 100f),
                            onValueChange = { volumeDraft = it },
                            onValueChangeFinished = {
                                onSetVolume(volumeDraft.toInt().coerceIn(0, 100))
                            },
                            enabled = tabletOnline,
                            valueRange = 0f..100f
                        )

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            OutlinedButton(
                                onClick = {
                                    onSetVolume(
                                        (volumeDraft.toInt() - 10).coerceAtLeast(0)
                                    )
                                },
                                enabled = tabletOnline
                            ) {
                                Text("−10")
                            }

                            OutlinedButton(
                                onClick = {
                                    onSetVolume(
                                        (volumeDraft.toInt() + 10).coerceAtMost(100)
                                    )
                                },
                                enabled = tabletOnline
                            ) {
                                Text("+10")
                            }
                        }

                        if (playbackStatus.volumeSteps != null) {
                            Text(
                                "Hardware volume steps: ${playbackStatus.volumeSteps}",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    } else {
                        Text(
                            "Volume unavailable",
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }

                    HorizontalDivider()

                    Text(
                        "Media Player",
                        style = MaterialTheme.typography.titleLarge
                    )

                    Text(
                        "Player: " + when (playbackStatus?.player) {
                            "sanctum" -> "Sanctum"
                            "external" -> "External application"
                            else -> "None"
                        }
                    )

                    Text(
                        "Playback: " + when (currentPlayback?.state) {
                            "playing" -> "Playing"
                            "paused" -> "Paused"
                            else -> "Not playing"
                        }
                    )

                    Text("Current media: ${currentPlayback?.trackTitle ?: "—"}")

                    Text(
                        "Album: " + if (currentPlayback?.isAlbum == true) {
                            currentPlayback.albumName ?: "Unknown album"
                        } else {
                            "No album"
                        }
                    )

                    Text("Loop: ${currentPlayback?.loop?.let { if (it) "On" else "Off" } ?: "—"}")

                    Text(
                        "Autoplay: " + if (currentPlayback?.isAlbum == true) {
                            if (currentPlayback.autoplay) "On" else "Off"
                        } else {
                            "—"
                        }
                    )

                    if (currentPlayback != null) {
                        Text(
                            "Position: ${formatPlaybackTime(currentPlayback.positionMs)} / " +
                                    formatPlaybackTime(currentPlayback.durationMs)
                        )
                    }

                    if (!tabletOnline) {
                        Text(
                            "The tablet must be online and logged in to receive playback commands.",
                            color = MaterialTheme.colorScheme.error,
                            style = MaterialTheme.typography.bodySmall
                        )
                    } else if (playbackStatus?.player == "external") {
                        Text(
                            "External playback is active. Volume remains controllable, " +
                                    "but Sanctum transport controls are unavailable.",
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            style = MaterialTheme.typography.bodySmall
                        )
                    } else if (currentPlayback == null) {
                        Text(
                            "Nothing is currently playing.",
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }

                    HorizontalDivider()

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceEvenly,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        TextButton(
                            enabled = canControlPlayback && !playbackCommandInFlight,
                            onClick = { onSeekPlayback(-10.0) }
                        ) {
                            Text("↶10")
                        }

                        TextButton(
                            enabled = canControlAlbum && !playbackCommandInFlight,
                            onClick = { onPlaybackCommand("skipPrevious") }
                        ) {
                            Text("|◀")
                        }

                        Button(
                            enabled = canControlPlayback && !playbackCommandInFlight,
                            onClick = {
                                onPlaybackCommand(
                                    if (currentPlayback?.state == "playing") "pause"
                                    else "play"
                                )
                            }
                        ) {
                            Text(if (currentPlayback?.state == "playing") "Ⅱ" else "▶")
                        }

                        TextButton(
                            enabled = canControlAlbum && !playbackCommandInFlight,
                            onClick = { onPlaybackCommand("skipNext") }
                        ) {
                            Text("▶|")
                        }

                        TextButton(
                            enabled = canControlPlayback && !playbackCommandInFlight,
                            onClick = { onSeekPlayback(10.0) }
                        ) {
                            Text("10↷")
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceEvenly
                    ) {
                        OutlinedButton(
                            enabled = canControlPlayback && !playbackCommandInFlight,
                            onClick = {
                                onSetPlaybackLoop(!currentPlayback!!.loop)
                            }
                        ) {
                            Text(
                                if (currentPlayback?.loop == true) "↻ Loop: ON"
                                else "↻ Loop: OFF"
                            )
                        }

                        OutlinedButton(
                            enabled = canControlAlbum && !playbackCommandInFlight,
                            onClick = {
                                onSetPlaybackAutoplay(!currentPlayback!!.autoplay)
                            }
                        ) {
                            Text(
                                if (currentPlayback?.autoplay == true) "⤳ Autoplay: ON"
                                else "⤳ Autoplay: OFF"
                            )
                        }
                    }
                }
            }

            HorizontalDivider()

            HorizontalDivider()

            Text("Rename device", style = MaterialTheme.typography.titleLarge)

            OutlinedTextField(
                value = name,
                onValueChange = { name = it },
                label = { Text("Device name") },
                modifier = Modifier.fillMaxWidth(),
                singleLine = true
            )

            Button(
                onClick = { onRename(name.trim()) },
                enabled = !busy &&
                        device.role == "root_admin" &&
                        name.isNotBlank() &&
                        name.trim() != device.deviceName,
                modifier = Modifier.fillMaxWidth()
            ) {
                Text("Save device name")
            }

            HorizontalDivider()

            // ---------- Members ----------

            Text("Members", style = MaterialTheme.typography.titleLarge)

            OutlinedButton(
                onClick = onRefreshAccess,
                enabled = !loadingAccess,
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(if (loadingAccess) "Loading…" else "Refresh members")
            }

            if (loadingAccess && members.isEmpty()) {
                CircularProgressIndicator()
            } else if (members.isEmpty()) {
                Text("No member information available.")
            } else {
                members.forEach { member ->
                    val isSelf = member.userId == currentUserId
                    val canChangeRole = !isSelf &&
                            member.role != "root_admin" &&
                            (
                                    device.role == "root_admin" ||
                                            (device.role == "admin" && member.role == "regular")
                                    )

                    val canRemove = !isSelf &&
                            member.role != "root_admin" &&
                            (
                                    device.role == "root_admin" ||
                                            (device.role == "admin" && member.role == "regular")
                                    )

                    Card(Modifier.fillMaxWidth()) {
                        Column(
                            Modifier.padding(16.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Text(
                                member.username?.let { "@$it" }
                                    ?: member.userId,
                                style = MaterialTheme.typography.titleMedium
                            )

                            if (member.firstName != null || member.lastName != null) {
                                Text(
                                    listOfNotNull(
                                        member.firstName,
                                        member.lastName
                                    ).joinToString(" ")
                                )
                            }

                            Text("Role: ${member.role}")
                            if (isSelf) {
                                Text(
                                    "You",
                                    color = MaterialTheme.colorScheme.primary
                                )
                            }

                            if (canChangeRole) {
                                TextButton(
                                    onClick = { roleTarget = member },
                                    enabled = !busy
                                ) {
                                    Text("Change role")
                                }
                            }

                            if (canRemove) {
                                TextButton(
                                    onClick = { removeTarget = member },
                                    enabled = !busy
                                ) {
                                    Text(
                                        "Remove member",
                                        color = MaterialTheme.colorScheme.error
                                    )
                                }
                            }
                        }
                    }
                }
            }

            // ---------- Invite users ----------

            if (device.role == "admin" || device.role == "root_admin") {
                HorizontalDivider()

                Text("Invite user", style = MaterialTheme.typography.titleLarge)

                OutlinedTextField(
                    value = inviteUsername,
                    onValueChange = { inviteUsername = it },
                    label = { Text("Username") },
                    supportingText = {
                        Text("Enter the existing SmartChant username.")
                    },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true
                )

                var roleMenuExpanded by remember {
                    mutableStateOf(false)
                }

                Box {
                    OutlinedButton(
                        onClick = { roleMenuExpanded = true },
                        enabled = !busy
                    ) {
                        Text("Invite as: $inviteRole")
                    }

                    DropdownMenu(
                        expanded = roleMenuExpanded,
                        onDismissRequest = { roleMenuExpanded = false }
                    ) {
                        DropdownMenuItem(
                            text = { Text("regular") },
                            onClick = {
                                inviteRole = "regular"
                                roleMenuExpanded = false
                            }
                        )
                        DropdownMenuItem(
                            text = { Text("admin") },
                            onClick = {
                                inviteRole = "admin"
                                roleMenuExpanded = false
                            }
                        )
                        if (device.role == "root_admin") {
                            DropdownMenuItem(
                                text = { Text("root_admin") },
                                onClick = {
                                    inviteRole = "root_admin"
                                    roleMenuExpanded = false
                                }
                            )
                        }
                    }
                }

                Button(
                    onClick = {
                        onInvite(inviteUsername.trim(), inviteRole)
                        inviteUsername = ""
                    },
                    enabled = !busy && inviteUsername.isNotBlank(),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text("Send invitation")
                }

                HorizontalDivider()

                Text(
                    "Outgoing invitations",
                    style = MaterialTheme.typography.titleLarge
                )

                val pendingInvites = invites.filter {
                    it.status == "pending"
                }

                if (pendingInvites.isEmpty()) {
                    Text("No pending invitations.")
                } else {
                    pendingInvites.forEach { invite ->
                        Card(Modifier.fillMaxWidth()) {
                            Column(
                                Modifier.padding(16.dp),
                                verticalArrangement = Arrangement.spacedBy(5.dp)
                            ) {
                                Text(
                                    "Invite to user ${invite.inviteeUserId}",
                                    style = MaterialTheme.typography.titleMedium
                                )
                                Text("Role: ${invite.role}")
                                Text("Status: ${invite.status}")
                                Text("Expires: ${invite.expiresAt}")

                                val canCancel =
                                    device.role == "root_admin" ||
                                            invite.invitedBy == currentUserId

                                if (canCancel) {
                                    TextButton(
                                        onClick = {
                                            onCancelInvite(invite.id)
                                        },
                                        enabled = !busy
                                    ) {
                                        Text(
                                            "Cancel invitation",
                                            color = MaterialTheme.colorScheme.error
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            } else {
                HorizontalDivider()
                Text(
                    "Only device administrators can invite users or view outgoing invitations.",
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            // ---------- Root-admin service tokens ----------

            if (device.role == "root_admin") {
                HorizontalDivider()

                Text(
                    "Service Tokens",
                    style = MaterialTheme.typography.titleLarge
                )

                Text(
                    "Create API tokens for external services. You can select one or more " +
                            "scopes. A token secret is displayed only once. Up to 20 active " +
                            "tokens are allowed per device.",
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    style = MaterialTheme.typography.bodySmall
                )

                OutlinedTextField(
                    value = serviceName,
                    onValueChange = {
                        serviceName = it.take(80)
                        tokenFormError = null
                    },
                    label = { Text("Service name") },
                    placeholder = { Text("Alexa") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )

                Text("Scopes", style = MaterialTheme.typography.titleMedium)

                val availableScopes = listOf(
                    "status:read",
                    "playback:control",
                    "library:read"
                )

                availableScopes.forEach { scope ->
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Checkbox(
                            checked = scope in tokenScopes,
                            onCheckedChange = { checked ->
                                tokenScopes = if (checked) {
                                    tokenScopes + scope
                                } else {
                                    tokenScopes - scope
                                }
                                tokenFormError = null
                            },
                            enabled = !busy
                        )

                        Text(scope)
                    }
                }

                OutlinedTextField(
                    value = tokenExpiry,
                    onValueChange = {
                        tokenExpiry = it
                        tokenFormError = null
                    },
                    label = { Text("Expiration (optional)") },
                    placeholder = { Text("2027-01-01T00:00:00Z") },
                    supportingText = {
                        Text("Enter an ISO 8601 timestamp. Leave blank for no expiry.")
                    },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )

                if (tokenFormError != null) {
                    ErrorText(tokenFormError!!)
                }

                Button(
                    onClick = {
                        val name = serviceName.trim()
                        val expiry = tokenExpiry.trim().ifBlank { null }

                        when {
                            name.isBlank() -> {
                                tokenFormError = "Service name is required."
                            }

                            tokenScopes.isEmpty() -> {
                                tokenFormError = "Select at least one scope."
                            }

                            expiry != null && !runCatching {
                                java.time.Instant.parse(expiry)
                            }.isSuccess -> {
                                tokenFormError =
                                    "Enter a valid ISO 8601 timestamp, or leave expiration blank."
                            }

                            else -> {
                                tokenFormError = null
                                onCreateServiceToken(
                                    name,
                                    tokenScopes.toList(),
                                    expiry
                                )
                            }
                        }
                    },
                    enabled = !busy,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(if (busy) "Creating…" else "Create service token")
                }

                HorizontalDivider()

                Text(
                    "Existing tokens",
                    style = MaterialTheme.typography.titleMedium
                )

                if (serviceTokens.isEmpty()) {
                    Text(
                        "No service tokens configured for this device.",
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                } else {
                    serviceTokens.forEach { token ->
                        val expired = token.expiresAt?.let { expiry ->
                            runCatching {
                                java.time.Instant.parse(expiry)
                                    .isBefore(java.time.Instant.now())
                            }.getOrDefault(false)
                        } ?: false

                        val revoked = token.revokedAt != null

                        val status = when {
                            revoked -> "Revoked"
                            expired -> "Expired"
                            else -> "Active"
                        }

                        Card(Modifier.fillMaxWidth()) {
                            Column(
                                Modifier.padding(12.dp),
                                verticalArrangement = Arrangement.spacedBy(5.dp)
                            ) {
                                Text(
                                    token.serviceName,
                                    style = MaterialTheme.typography.titleMedium
                                )

                                Text("Token ID: ${token.tokenId}")
                                Text("Kind: ${token.kind}")
                                Text("Scopes: ${token.scopes.joinToString(", ")}")
                                Text("Status: $status")
                                Text("Expires: ${token.expiresAt ?: "Never"}")
                                Text("Last used: ${token.lastUsedAt ?: "Never"}")

                                TextButton(
                                    onClick = { tokenToRevoke = token },
                                    enabled = !busy && !revoked
                                ) {
                                    Text(
                                        "Revoke token",
                                        color = MaterialTheme.colorScheme.error
                                    )
                                }
                            }
                        }
                    }
                }
            }

            // ---------- Delete device ----------

            HorizontalDivider()

            Text(
                "Delete device",
                style = MaterialTheme.typography.titleLarge,
                color = MaterialTheme.colorScheme.error
            )
            Text(
                "Only a root administrator can delete this device. " +
                        "The server will verify your password and permissions."
            )

            OutlinedButton(
                onClick = { deleteDialog = true },
                enabled = !busy && device.role == "root_admin",
                modifier = Modifier.fillMaxWidth()
            ) {
                Text("Delete device", color = MaterialTheme.colorScheme.error)
            }
        }
    }

    // Role-change confirmation / selection.
    roleTarget?.let { member ->
        val allowedRoles = if (device?.role == "root_admin") {
            listOf("regular", "admin", "root_admin")
        } else {
            listOf("admin")
        }

        AlertDialog(
            onDismissRequest = { roleTarget = null },
            title = { Text("Change member role") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Select the new role for @${member.username ?: member.userId}.")
                    allowedRoles.forEach { role ->
                        OutlinedButton(
                            onClick = {
                                onChangeRole(member.userId, role)
                                roleTarget = null
                            },
                            enabled = !busy && role != member.role,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text(role)
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { roleTarget = null }) {
                    Text("Close")
                }
            }
        )
    }

    // Remove-member confirmation.
    removeTarget?.let { member ->
        AlertDialog(
            onDismissRequest = { removeTarget = null },
            title = { Text("Remove member?") },
            text = {
                Text(
                    "Remove @${member.username ?: member.userId} from this device? " +
                            "Their device membership and associated access will be revoked."
                )
            },
            confirmButton = {
                TextButton(
                    enabled = !busy,
                    onClick = {
                        onRemoveMember(member.userId)
                        removeTarget = null
                    }
                ) {
                    Text("Remove")
                }
            },
            dismissButton = {
                TextButton(onClick = { removeTarget = null }) {
                    Text("Cancel")
                }
            }
        )
    }

    tokenToRevoke?.let { token ->
        AlertDialog(
            onDismissRequest = {
                if (!busy) tokenToRevoke = null
            },
            title = { Text("Revoke service token?") },
            text = {
                Text(
                    "Revoke the token for ${token.serviceName}? " +
                            "Any service using it will lose access immediately."
                )
            },
            confirmButton = {
                TextButton(
                    enabled = !busy,
                    onClick = {
                        onRevokeServiceToken(token.tokenId)
                        tokenToRevoke = null
                    }
                ) {
                    Text(
                        "Revoke",
                        color = MaterialTheme.colorScheme.error
                    )
                }
            },
            dismissButton = {
                TextButton(
                    enabled = !busy,
                    onClick = { tokenToRevoke = null }
                ) {
                    Text("Cancel")
                }
            }
        )
    }

    if (deleteDialog) {
        AlertDialog(
            onDismissRequest = { deleteDialog = false },
            title = { Text("Delete device?") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Enter your account password to confirm.")
                    OutlinedTextField(
                        value = password,
                        onValueChange = { password = it },
                        label = { Text("Account password") },
                        visualTransformation = PasswordVisualTransformation()
                    )
                }
            },
            confirmButton = {
                TextButton(
                    enabled = !busy && password.isNotBlank(),
                    onClick = {
                        onDelete(password)
                        deleteDialog = false
                        password = ""
                    }
                ) {
                    Text("Delete device")
                }
            },
            dismissButton = {
                TextButton(onClick = { deleteDialog = false }) {
                    Text("Cancel")
                }
            }
        )
    }
    revealedServiceToken?.let { created ->
        AlertDialog(
            onDismissRequest = {
                if (tokenAcknowledged && copiedToken) {
                    onDismissRevealedToken()
                }
            },
            title = {
                Text("Service token created")
            },
            text = {
                Column(
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Text(
                        "Copy this secret now. It cannot be retrieved again after " +
                                "this dialog is closed.",
                        color = MaterialTheme.colorScheme.error
                    )

                    OutlinedTextField(
                        value = created.token,
                        onValueChange = {},
                        readOnly = true,
                        label = { Text("Token secret") },
                        modifier = Modifier.fillMaxWidth()
                    )

                    Text("Service: ${created.serviceName}")
                    Text("Scopes: ${created.scopes.joinToString(", ")}")
                    Text("Expires: ${created.expiresAt ?: "Never"}")

                    OutlinedButton(
                        onClick = {
                            val clipboard = context.getSystemService(
                                android.content.ClipboardManager::class.java
                            )

                            if (clipboard != null) {
                                clipboard.setPrimaryClip(
                                    android.content.ClipData.newPlainText(
                                        "SmartChant service token",
                                        created.token
                                    )
                                )
                                copiedToken = true
                            }
                        },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(if (copiedToken) "Copied" else "Copy token")
                    }

                    Row(
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Checkbox(
                            checked = tokenAcknowledged,
                            onCheckedChange = {
                                tokenAcknowledged = it
                            }
                        )

                        Text(
                            "I have copied this token and understand it " +
                                    "cannot be shown again.",
                            style = MaterialTheme.typography.bodySmall
                        )
                    }
                }
            },
            confirmButton = {
                TextButton(
                    enabled = tokenAcknowledged && copiedToken,
                    onClick = onDismissRevealedToken
                ) {
                    Text("Close and discard secret")
                }
            }
        )
    }
}


@Composable
private fun SessionsScreen(
    sessions: List<SessionItem>,
    loading: Boolean,
    error: String?,
    onBack: () -> Unit,
    onRefresh: () -> Unit,
    onRevoke: (String) -> Unit
) {
    Page("Active sessions", onBack) {
        if (error != null) ErrorText(error)

        OutlinedButton(
            onClick = onRefresh,
            enabled = !loading,
            modifier = Modifier.fillMaxWidth()
        ) {
            Text(if (loading) "Loading…" else "Refresh sessions")
        }

        Text(
            "The backend does not currently identify which mobile session is this phone's session. To avoid accidentally signing out this phone, revocation is offered here only for non-mobile sessions.",
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            style = MaterialTheme.typography.bodySmall
        )

        if (loading && sessions.isEmpty()) {
            CircularProgressIndicator()
        } else if (sessions.isEmpty()) {
            Text("No active sessions.")
        } else {
            sessions.forEach { session ->
                SessionCard(session, onRevoke)
            }
        }
    }
}

@Composable
private fun SessionCard(
    session: SessionItem,
    onRevoke: (String) -> Unit
) {
    var confirm by remember { mutableStateOf(false) }

    Card(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(5.dp)
        ) {
            Text(
                session.client.uppercase(),
                style = MaterialTheme.typography.titleMedium
            )
            Text("Last used: ${session.lastUsedAt}")
            Text("Expires: ${session.expiresAt}")
            if (session.deviceId != null) {
                Text("Device ID: ${session.deviceId}")
            }
            if (session.userAgent.isNotBlank()) {
                Text(
                    session.userAgent,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            if (session.client != "mobile") {
                TextButton(onClick = { confirm = true }) {
                    Text("Revoke session")
                }
            } else {
                Text(
                    "Mobile session — revocation is disabled here to protect the current phone session.",
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    style = MaterialTheme.typography.bodySmall
                )
            }
        }
    }

    if (confirm) {
        AlertDialog(
            onDismissRequest = { confirm = false },
            title = { Text("Revoke session?") },
            text = { Text("That session will no longer be able to access your account.") },
            confirmButton = {
                TextButton(onClick = {
                    onRevoke(session.id)
                    confirm = false
                }) {
                    Text("Revoke")
                }
            },
            dismissButton = {
                TextButton(onClick = { confirm = false }) {
                    Text("Cancel")
                }
            }
        )
    }
}

@Composable
private fun ReadOnlyField(label: String, value: String) {
    OutlinedTextField(
        value = value,
        onValueChange = {},
        readOnly = true,
        label = { Text(label) },
        modifier = Modifier.fillMaxWidth(),
        singleLine = true
    )
}

@Composable
private fun ErrorText(value: String) {
    Text(value, color = MaterialTheme.colorScheme.error)
}

@Composable
private fun SuccessText(value: String) {
    Text(value, color = MaterialTheme.colorScheme.primary)
}

@Composable
private fun AuthScreen(
    busy: Boolean,
    error: String?,
    message: String?,
    onClearMessages: () -> Unit,
    onLogin: (String, String) -> Unit,
    onRegister: (RegisterRequest) -> Unit
) {
    var registerMode by remember { mutableStateOf(false) }

    var identifier by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }

    var firstName by remember { mutableStateOf("") }
    var lastName by remember { mutableStateOf("") }
    var username by remember { mutableStateOf("") }
    var email by remember { mutableStateOf("") }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 24.dp, vertical = 40.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Text(
            "SmartChant",
            style = MaterialTheme.typography.headlineMedium,
            fontWeight = FontWeight.Bold
        )
        Spacer(Modifier.height(8.dp))
        Text(
            if (registerMode) "Create your account"
            else "Your chanting system, everywhere.",
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Spacer(Modifier.height(32.dp))

        Card(
            modifier = Modifier.fillMaxWidth(),
            shape = MaterialTheme.shapes.extraLarge
        ) {
            Column(
                modifier = Modifier.padding(24.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                Text(
                    if (registerMode) "Create Account" else "Sign In",
                    style = MaterialTheme.typography.headlineSmall,
                    fontWeight = FontWeight.SemiBold
                )

                if (error != null) ErrorText(error)
                if (message != null) SuccessText(message)

                if (registerMode) {
                    OutlinedTextField(
                        value = firstName,
                        onValueChange = { firstName = it; onClearMessages() },
                        label = { Text("First name") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        value = lastName,
                        onValueChange = { lastName = it; onClearMessages() },
                        label = { Text("Last name") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        value = username,
                        onValueChange = { username = it; onClearMessages() },
                        label = { Text("Username") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        value = email,
                        onValueChange = { email = it; onClearMessages() },
                        label = { Text("Email") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                } else {
                    OutlinedTextField(
                        value = identifier,
                        onValueChange = { identifier = it; onClearMessages() },
                        label = { Text("Username") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                }

                OutlinedTextField(
                    value = password,
                    onValueChange = { password = it; onClearMessages() },
                    label = { Text("Password") },
                    visualTransformation = PasswordVisualTransformation(),
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )

                Button(
                    onClick = {
                        if (registerMode) {
                            onRegister(
                                RegisterRequest(
                                    firstName = firstName.trim(),
                                    lastName = lastName.trim(),
                                    username = username.trim().lowercase(),
                                    email = email.trim().lowercase(),
                                    password = password
                                )
                            )
                        } else {
                            onLogin(identifier, password)
                        }
                    },
                    enabled = !busy,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(52.dp)
                ) {
                    if (busy) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(20.dp),
                            strokeWidth = 2.dp
                        )
                    } else {
                        Text(if (registerMode) "Create account" else "Sign in")
                    }
                }

                TextButton(
                    onClick = {
                        registerMode = !registerMode
                        onClearMessages()
                    },
                    modifier = Modifier.fillMaxWidth(),
                    enabled = !busy
                ) {
                    Text(
                        if (registerMode) "Already have an account? Sign in"
                        else "New to SmartChant? Create account"
                    )
                }
            }
        }
    }
}
