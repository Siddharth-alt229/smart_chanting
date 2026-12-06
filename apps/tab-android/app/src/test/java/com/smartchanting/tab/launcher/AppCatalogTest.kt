package com.smartchanting.tab.launcher

import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.lang.reflect.Proxy

class AppCatalogTest {

    private fun fakePackageManager(installedPackages: Set<String>): PackageManager {
        return Proxy.newProxyInstance(
            PackageManager::class.java.classLoader,
            arrayOf(PackageManager::class.java)
        ) { _, method, args ->
            if (method.name == "getLaunchIntentForPackage" && args != null && args.isNotEmpty()) {
                val pkg = args[0] as String
                if (pkg in installedPackages) {
                    Intent(Intent.ACTION_MAIN).apply {
                        component = ComponentName(pkg, "$pkg.MainActivity")
                    }
                } else {
                    null
                }
            } else {
                null
            }
        } as PackageManager
    }

    @Test
    fun adminGetsSettingsTileAndMissingAppsShowNotInstalled() {
        val pm = fakePackageManager(
            installedPackages = setOf("com.android.chrome")
        )

        val resolved = AppCatalog.resolveTiles(pm, role = "admin")
        assertTrue(resolved.any { it.spec is LauncherTileSpec.SystemSettings })

        val chrome = resolved.first { it.spec.id == "chrome" }
        assertTrue(chrome.isInstalled)
        assertEquals(null, chrome.badgeText)

        val spotify = resolved.first { it.spec.id == "spotify" }
        assertFalse(spotify.isInstalled)
        assertEquals("Not installed", spotify.badgeText)

        val sanctum = resolved.first { it.spec.id == "sanctum" }
        assertEquals("Media Player", sanctum.badgeText)
    }

    @Test
    fun nonAdminRoleDoesNotGetSettingsTile() {
        val tiles = AppCatalog.tilesForRole("regular")
        assertFalse(tiles.any { it.specTypeOrIsSettings() })
    }

    private fun LauncherTileSpec.specTypeOrIsSettings(): Boolean = this is LauncherTileSpec.SystemSettings
}