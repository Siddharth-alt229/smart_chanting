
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

private enum class Screen {
    HOME, ACCOUNT, DEVICES, SESSIONS, DEVICE_DETAIL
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
                                    onRefresh = controller::refreshOverview,
                                    onLogout = controller::logout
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
                                    busy = state.busy,
                                    error = state.error,
                                    message = state.message,
                                    onBack = {
                                        controller.loadDevices()
                                        screen = Screen.DEVICES
                                    },
                                    onRename = { name ->
                                        selectedDeviceId?.let {
                                            controller.renameDevice(it, name)
                                        }
                                    },
                                    onDelete = { password ->
                                        selectedDeviceId?.let {
                                            controller.deleteDevice(it, password)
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

@Composable
private fun CenterLoading() {
    Box(
        modifier = Modifier.fillMaxSize(),
        contentAlignment = Alignment.Center
    ) {
        CircularProgressIndicator()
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
    onLogout: () -> Unit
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
                        .clickable { onOpen(device.deviceId) }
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
private fun DeviceDetailScreen(
    device: DeviceDetail?,
    busy: Boolean,
    error: String?,
    message: String?,
    onBack: () -> Unit,
    onRename: (String) -> Unit,
    onDelete: (String) -> Unit
) {
    var name by remember(device?.id) {
        mutableStateOf(device?.deviceName.orEmpty())
    }
    var deleteDialog by remember { mutableStateOf(false) }
    var password by remember { mutableStateOf("") }

    Page("Device details", onBack) {
        if (error != null) ErrorText(error)
        if (message != null) SuccessText(message)

        if (device == null) {
            if (message == "Device deleted.") {
                SuccessText(message)
                Button(
                    onClick = onBack,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text("Back to devices")
                }
            } else {
                CircularProgressIndicator()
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

            if (device.role != "root_admin") {
                Text(
                    "Only a root administrator can rename this device.",
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            HorizontalDivider()

            Text(
                "Delete device",
                style = MaterialTheme.typography.titleLarge,
                color = MaterialTheme.colorScheme.error
            )
            Text(
                "Only a root administrator can delete this device. The server will verify your password and permissions."
            )
            OutlinedButton(
                onClick = { deleteDialog = true },
                enabled = !busy && device.role == "root_admin",
                modifier = Modifier.fillMaxWidth()
            ) {
                Text("Delete device", color = MaterialTheme.colorScheme.error)
            }
            if (device.role != "root_admin") {
                Text(
                    "You need the root_admin role to delete this device.",
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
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
