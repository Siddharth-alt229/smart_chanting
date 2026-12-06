package com.smartchanting.tab.launcher

import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.drawable.Drawable
import android.provider.Settings
import com.smartchanting.tab.data.isAllowedTabRole

sealed interface LauncherTileSpec {
    val id: String
    val title: String

    data class ExternalApp(
        override val id: String,
        override val title: String,
        val packageName: String
    ) : LauncherTileSpec

    data class Placeholder(
        override val id: String,
        override val title: String,
        val statusLabel: String = "Coming soon"
    ) : LauncherTileSpec

    data object FileManager : LauncherTileSpec {
        override val id: String = "file_manager"
        override val title: String = "File Manager"
    }

    data object Sanctum : LauncherTileSpec {
        override val id: String = "sanctum"
        override val title: String = "Sanctum"
    }

    data object SystemSettings : LauncherTileSpec {
        override val id: String = "settings"
        override val title: String = "Settings"
    }
}

data class ResolvedLauncherTile(
    val spec: LauncherTileSpec,
    val launchIntent: Intent?,
    val appIcon: Drawable?,
    val isInstalled: Boolean,
    val badgeText: String?
)

object AppCatalog {

    private val baseTiles: List<LauncherTileSpec> = listOf(
        LauncherTileSpec.ExternalApp(
            id = "spotify",
            title = "Spotify",
            packageName = "com.spotify.music"
        ),
        LauncherTileSpec.ExternalApp(
            id = "chatgpt",
            title = "ChatGPT",
            packageName = "com.openai.chatgpt"
        ),
        LauncherTileSpec.ExternalApp(
            id = "youtube",
            title = "YouTube",
            packageName = "com.google.android.youtube"
        ),
        LauncherTileSpec.ExternalApp(
            id = "google",
            title = "Google",
            packageName = "com.google.android.googlequicksearchbox"
        ),
        LauncherTileSpec.ExternalApp(
            id = "chrome",
            title = "Chrome",
            packageName = "com.android.chrome"
        ),
        LauncherTileSpec.ExternalApp(
            id = "drive",
            title = "Drive",
            packageName = "com.google.android.apps.docs"
        ),
        LauncherTileSpec.ExternalApp(
            id = "google_home",
            title = "Google Home",
            packageName = "com.google.android.apps.chromecast.app"
        ),
        LauncherTileSpec.Sanctum(
            id = "sanctum",
            title = "Sanctum",
            statusLabel = "Coming soon"
        ),
        LauncherTileSpec.FileManager
    )

    fun tilesForRole(role: String?): List<LauncherTileSpec> {
        return if (isAllowedTabRole(role)) {
            baseTiles + LauncherTileSpec.SystemSettings
        } else {
            baseTiles
        }
    }

    fun resolveTiles(packageManager: PackageManager, role: String?): List<ResolvedLauncherTile> {
        return tilesForRole(role).map { spec ->
            when (spec) {
                is LauncherTileSpec.ExternalApp -> {
                    val intent = packageManager.getLaunchIntentForPackage(spec.packageName)
                    val installed = intent != null
                    val icon = if (installed) {
                        runCatching { packageManager.getApplicationIcon(spec.packageName) }.getOrNull()
                    } else {
                        null
                    }
                    ResolvedLauncherTile(
                        spec = spec,
                        launchIntent = intent,
                        appIcon = icon,
                        isInstalled = installed,
                        badgeText = if (installed) null else "Not installed"
                    )
                }
                is LauncherTileSpec.Placeholder -> {
                    ResolvedLauncherTile(
                        spec = spec,
                        launchIntent = null,
                        appIcon = null,
                        isInstalled = true,
                        badgeText = spec.statusLabel
                    )
                }

                LauncherTileSpec.Sanctum -> {
                    ResolvedLauncherTile(
                        spec = spec,
                        launchIntent = null,
                        appIcon = null,
                        isInstalled = true,
                        badgeText = "Media Player"
                    )
                }
                LauncherTileSpec.FileManager -> {
                    ResolvedLauncherTile(
                        spec = spec,
                        launchIntent = null,
                        appIcon = null,
                        isInstalled = true,
                        badgeText = "Local Library"
                    )
                }
                LauncherTileSpec.SystemSettings -> {
                    val settingsIntent = Intent(Settings.ACTION_SETTINGS)
                    val settingsIcon = runCatching {
                        packageManager.resolveActivity(settingsIntent, 0)?.loadIcon(packageManager)
                    }.getOrNull()
                    ResolvedLauncherTile(
                        spec = spec,
                        launchIntent = settingsIntent,
                        appIcon = settingsIcon,
                        isInstalled = true,
                        badgeText = null
                    )
                }
            }
        }
    }
}