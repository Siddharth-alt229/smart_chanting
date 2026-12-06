package com.smartchanting.tab.ui.launcher

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.drawable.Drawable
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.smartchanting.tab.data.ActiveSession
import com.smartchanting.tab.filemanager.ui.FileManagerScreen
import com.smartchanting.tab.launcher.LauncherTileSpec
import com.smartchanting.tab.launcher.ResolvedLauncherTile
import com.smartchanting.tab.sanctum.ui.SanctumScreen

@Composable
fun LauncherScreen(
    session: ActiveSession,
    tiles: List<ResolvedLauncherTile>,
    statusNotice: String?,
    isLoggingOut: Boolean,
    onRetryOffline: () -> Unit,
    onLogout: () -> Unit,
    onLaunchTile: (ResolvedLauncherTile) -> Unit
) {
    val context = LocalContext.current
    var activePlaceholder by remember { mutableStateOf<LauncherTileSpec.Placeholder?>(null) }
    var fileManagerOpen by remember { mutableStateOf(false) }
    var sanctumOpen by remember { mutableStateOf(false) }

    if (fileManagerOpen) {
        BackHandler(enabled = true) {
            fileManagerOpen = false
        }
        FileManagerScreen(
            context = context,
            session = session,
            onBackToLauncher = { fileManagerOpen = false }
        )
        return
    }

    if (sanctumOpen) {
        BackHandler(enabled = true) {
            sanctumOpen = false
        }

        SanctumScreen(
            session = session,
            onBack = { sanctumOpen = false }
        )
        return
    }

    if (activePlaceholder != null) {
        val placeholder = activePlaceholder!!
        BackHandler(enabled = true) {
            activePlaceholder = null
        }

        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 40.dp, vertical = 28.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            Text(
                text = placeholder.title,
                style = MaterialTheme.typography.headlineMedium,
                fontWeight = FontWeight.SemiBold
            )
            Text(
                text = placeholder.statusLabel,
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(modifier = Modifier.height(8.dp))
            OutlinedButton(onClick = { activePlaceholder = null }) {
                Text("Back to launcher")
            }
        }
        return
    }

    val userDisplay = listOfNotNull(session.user.firstName, session.user.lastName)
        .filter { it.isNotBlank() }
        .joinToString(" ")
        .ifEmpty { session.user.username }

    val badgeLabel = if (session.isOnline) "ONLINE" else "OFFLINE"
    val logoutEnabled = session.isOnline && !isLoggingOut

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 32.dp, vertical = 20.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = session.deviceName,
                        style = MaterialTheme.typography.headlineSmall,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Spacer(modifier = Modifier.width(12.dp))
                    Surface(
                        color = if (session.isOnline) {
                            MaterialTheme.colorScheme.primaryContainer
                        } else {
                            MaterialTheme.colorScheme.errorContainer
                        },
                        shape = MaterialTheme.shapes.small
                    ) {
                        Text(
                            text = badgeLabel,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                            style = MaterialTheme.typography.labelMedium,
                            color = if (session.isOnline) {
                                MaterialTheme.colorScheme.onPrimaryContainer
                            } else {
                                MaterialTheme.colorScheme.onErrorContainer
                            }
                        )
                    }
                }
                Text(
                    text = "$userDisplay (@${session.user.username}) · ${session.role}",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }

            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                if (!session.isOnline) {
                    OutlinedButton(onClick = onRetryOffline) {
                        Text("Retry now")
                    }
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

        if (!statusNotice.isNullOrBlank()) {
            Text(
                text = statusNotice,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.error
            )
        }

        LazyVerticalGrid(
            columns = GridCells.Fixed(4),
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(bottom = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(20.dp),
            verticalArrangement = Arrangement.spacedBy(20.dp)
        ) {
            items(tiles, key = { it.spec.id }) { tile ->
                val isPlaceholder = tile.spec is LauncherTileSpec.Placeholder
                val isFileManager = tile.spec is LauncherTileSpec.FileManager
                val isSanctum = tile.spec is LauncherTileSpec.Sanctum

                val clickable = isPlaceholder || isFileManager || isSanctum || tile.isInstalled

                Surface(
                    onClick = {
                        when (tile.spec) {
                            is LauncherTileSpec.Placeholder -> activePlaceholder = tile.spec
                            is LauncherTileSpec.FileManager -> fileManagerOpen = true
                            LauncherTileSpec.Sanctum -> sanctumOpen = true
                            else -> if (tile.isInstalled) onLaunchTile(tile)
                        }
                    },
                    enabled = clickable,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(184.dp)
                        .alpha(if (clickable) 1f else 0.55f),
                    shape = RoundedCornerShape(22.dp),
                    tonalElevation = if (clickable) 4.dp else 1.dp
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(horizontal = 16.dp, vertical = 18.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.Center
                    ) {
                        TileLogo(
                            tile = tile,
                            iconSize = 76.dp
                        )

                        Spacer(modifier = Modifier.height(14.dp))

                        Text(
                            text = tile.spec.title,
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold,
                            textAlign = TextAlign.Center,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )

                        if (tile.badgeText != null) {
                            Spacer(modifier = Modifier.height(4.dp))
                            Text(
                                text = tile.badgeText,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                textAlign = TextAlign.Center,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun TileLogo(
    tile: ResolvedLauncherTile,
    iconSize: Dp
) {
    val sizePx = with(LocalDensity.current) { iconSize.roundToPx().coerceAtLeast(1) }
    val bitmap = remember(tile.spec.id, tile.appIcon, sizePx) {
        tile.appIcon?.toImageBitmap(sizePx)
    }

    if (bitmap != null) {
        Image(
            bitmap = bitmap,
            contentDescription = tile.spec.title,
            modifier = Modifier
                .size(iconSize)
                .clip(RoundedCornerShape(18.dp))
        )
        return
    }

    when (tile.spec.id) {
        "sanctum" -> SanctumPlaceholderLogo(iconSize)
        "file_manager" -> FileManagerPlaceholderLogo(iconSize)
        else -> MonogramFallbackLogo(title = tile.spec.title, iconSize = iconSize)
    }
}

@Composable
private fun SanctumPlaceholderLogo(iconSize: Dp) {
    val bg = Color(0xFF283593)
    val accent = Color(0xFFFFD54F)
    Box(
        modifier = Modifier
            .size(iconSize)
            .clip(RoundedCornerShape(18.dp))
            .background(bg),
        contentAlignment = Alignment.Center
    ) {
        Canvas(modifier = Modifier.size(iconSize * 0.68f)) {
            val center = Offset(size.width / 2f, size.height / 2f)
            val maxR = size.minDimension / 2f
            drawCircle(
                color = accent.copy(alpha = 0.35f),
                radius = maxR,
                center = center,
                style = Stroke(width = 3.dp.toPx())
            )
            drawCircle(
                color = accent.copy(alpha = 0.7f),
                radius = maxR * 0.65f,
                center = center,
                style = Stroke(width = 3.dp.toPx())
            )
            drawCircle(
                color = accent,
                radius = maxR * 0.28f,
                center = center
            )
        }
    }
}

@Composable
private fun FileManagerPlaceholderLogo(iconSize: Dp) {
    val bg = Color(0xFF00695C)
    val folderColor = Color(0xFF80CBC4)
    val tabColor = Color(0xFFB2DFDB)
    Box(
        modifier = Modifier
            .size(iconSize)
            .clip(RoundedCornerShape(18.dp))
            .background(bg),
        contentAlignment = Alignment.Center
    ) {
        Canvas(modifier = Modifier.size(iconSize * 0.64f)) {
            val w = size.width
            val h = size.height
            drawRoundRect(
                color = tabColor,
                topLeft = Offset(0f, h * 0.14f),
                size = Size(w * 0.44f, h * 0.24f),
                cornerRadius = CornerRadius(6.dp.toPx(), 6.dp.toPx())
            )
            drawRoundRect(
                color = folderColor,
                topLeft = Offset(0f, h * 0.26f),
                size = Size(w, h * 0.62f),
                cornerRadius = CornerRadius(8.dp.toPx(), 8.dp.toPx())
            )
        }
    }
}

@Composable
private fun MonogramFallbackLogo(title: String, iconSize: Dp) {
    val initial = title.trim().firstOrNull()?.uppercaseChar()?.toString() ?: "?"
    Box(
        modifier = Modifier
            .size(iconSize)
            .clip(RoundedCornerShape(18.dp))
            .background(MaterialTheme.colorScheme.surfaceVariant),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = initial,
            style = MaterialTheme.typography.headlineMedium,
            fontWeight = FontWeight.Bold,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

private fun Drawable.toImageBitmap(sizePx: Int): ImageBitmap {
    val bitmap = Bitmap.createBitmap(sizePx, sizePx, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(bitmap)
    setBounds(0, 0, canvas.width, canvas.height)
    draw(canvas)
    return bitmap.asImageBitmap()
}