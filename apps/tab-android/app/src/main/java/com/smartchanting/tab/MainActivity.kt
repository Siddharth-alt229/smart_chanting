package com.smartchanting.tab

import android.content.Intent
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.viewmodel.compose.viewModel
import com.smartchanting.tab.launcher.AppCatalog
import com.smartchanting.tab.ui.AppViewModel
import com.smartchanting.tab.ui.NetworkMonitor
import com.smartchanting.tab.ui.ScreenState
import com.smartchanting.tab.ui.launcher.LauncherScreen
import com.smartchanting.tab.ui.login.LoginScreen
import com.smartchanting.tab.ui.theme.SmartChantingTabTheme

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        setContent {
            SmartChantingTabTheme {
                Surface(modifier = Modifier.fillMaxSize()) {
                    val context = LocalContext.current
                    val lifecycleOwner = LocalLifecycleOwner.current
                    val appViewModel: AppViewModel = viewModel(
                        factory = AppViewModel.factory(context)
                    )
                    val state by appViewModel.uiState.collectAsState()

                    DisposableEffect(context, lifecycleOwner, appViewModel) {
                        val monitor = NetworkMonitor(
                            context = context,
                            onAvailable = { appViewModel.onNetworkAvailable() },
                            onLost = { appViewModel.onNetworkLost() }
                        )
                        monitor.register()

                        val observer = LifecycleEventObserver { _, event ->
                            when (event) {
                                Lifecycle.Event.ON_START -> {
                                    appViewModel.onForegrounded()
                                }

                                Lifecycle.Event.ON_STOP -> {
                                    appViewModel.onBackgrounded()
                                }

                                else -> Unit
                            }
                        }
                        lifecycleOwner.lifecycle.addObserver(observer)

                        onDispose {
                            lifecycleOwner.lifecycle.removeObserver(observer)
                            monitor.unregister()
                        }
                    }

                    fun openSystemSettings() {
                        runCatching {
                            startActivity(Intent(Settings.ACTION_SETTINGS))
                        }
                    }

                    when (val current = state) {
                        is ScreenState.Locked -> {
                            // Root screen: consume Back as no-op so activity doesn't finish/restart.
                            BackHandler(enabled = true) {}
                            LoginScreen(
                                form = current.form,
                                isAuthenticating = false,
                                onUsernameChange = appViewModel::onUsernameChanged,
                                onPasswordChange = appViewModel::onPasswordChanged,
                                onDeviceNameChange = appViewModel::onDeviceNameChanged,
                                onSubmit = appViewModel::submitLogin,
                                onOpenDebugSettings = ::openSystemSettings
                            )
                        }
                        is ScreenState.Authenticating -> {
                            BackHandler(enabled = true) {}
                            LoginScreen(
                                form = current.form,
                                isAuthenticating = true,
                                onUsernameChange = appViewModel::onUsernameChanged,
                                onPasswordChange = appViewModel::onPasswordChanged,
                                onDeviceNameChange = appViewModel::onDeviceNameChanged,
                                onSubmit = appViewModel::submitLogin,
                                onOpenDebugSettings = ::openSystemSettings
                            )
                        }
                        is ScreenState.LoggedIn -> {
                            // Root launcher screen: consume Back as no-op.
                            BackHandler(enabled = true) {}
                            val tiles = remember(context.packageManager, current.session.role) {
                                AppCatalog.resolveTiles(context.packageManager, current.session.role)
                            }
                            LauncherScreen(
                                session = current.session,
                                tiles = tiles,
                                statusNotice = current.statusNotice,
                                isLoggingOut = current.isLoggingOut,
                                onRetryOffline = appViewModel::manualRetryOffline,
                                onLogout = appViewModel::logout,
                                onLaunchTile = { resolved ->
                                    resolved.launchIntent?.let { intent ->
                                        runCatching { startActivity(intent) }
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