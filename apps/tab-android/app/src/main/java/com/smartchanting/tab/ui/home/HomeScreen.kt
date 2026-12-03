package com.smartchanting.tab.ui.home

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.smartchanting.tab.data.ActiveSession

@Composable
fun HomeScreen(
    session: ActiveSession,
    statusNotice: String?,
    isLoggingOut: Boolean,
    onRetryOffline: () -> Unit,
    onLogout: () -> Unit
) {
    val fullName = listOfNotNull(session.user.firstName, session.user.lastName)
        .filter { it.isNotBlank() }
        .joinToString(" ")
        .ifEmpty { session.user.username }

    val badgeText = if (session.isOnline) "ONLINE" else "OFFLINE"
    val logoutEnabled = session.isOnline && !isLoggingOut

    Row(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 40.dp, vertical = 24.dp),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(
            modifier = Modifier.widthIn(max = 640.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = "Smart Chanting Tab — Home",
                    style = MaterialTheme.typography.headlineSmall
                )
                Spacer(modifier = Modifier.width(12.dp))
                Text(
                    text = "[$badgeText]",
                    style = MaterialTheme.typography.labelLarge,
                    color = if (session.isOnline) {
                        MaterialTheme.colorScheme.primary
                    } else {
                        MaterialTheme.colorScheme.error
                    }
                )
            }

            Text(
                text = "User: $fullName (@${session.user.username})",
                style = MaterialTheme.typography.bodyLarge
            )
            if (!session.user.email.isNullOrBlank()) {
                Text(
                    text = "Email: ${session.user.email}",
                    style = MaterialTheme.typography.bodyMedium
                )
            }
            Text(
                text = "User ID: ${session.user.id}",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            Spacer(modifier = Modifier.height(6.dp))

            Text(
                text = "Device Name: ${session.deviceName}",
                style = MaterialTheme.typography.bodyLarge
            )
            Text(
                text = "Device ID: ${session.deviceId}",
                style = MaterialTheme.typography.bodyMedium
            )
            Text(
                text = "Role: ${session.role} (membership v${session.membershipVersion})",
                style = MaterialTheme.typography.bodyMedium
            )

            if (!statusNotice.isNullOrBlank()) {
                Text(
                    text = statusNotice,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.error
                )
            }

            Spacer(modifier = Modifier.height(14.dp))

            Row(verticalAlignment = Alignment.CenterVertically) {
                if (!session.isOnline) {
                    OutlinedButton(onClick = onRetryOffline) {
                        Text("Retry now")
                    }
                    Spacer(modifier = Modifier.width(12.dp))
                }

                Button(
                    onClick = onLogout,
                    enabled = logoutEnabled
                ) {
                    if (isLoggingOut) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(18.dp),
                            strokeWidth = 2.dp
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text("Logging out...")
                    } else {
                        Text("Log out")
                    }
                }
            }
        }
    }
}