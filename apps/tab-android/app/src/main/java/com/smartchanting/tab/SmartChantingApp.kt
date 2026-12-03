package com.smartchanting.tab

import android.app.Application
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import com.smartchanting.tab.crypto.DeviceKeyManager
import com.smartchanting.tab.crypto.TokenCipher
import com.smartchanting.tab.data.ApiClient
import com.smartchanting.tab.data.AuthRepository
import com.smartchanting.tab.data.KeystoreDeviceSigner
import com.smartchanting.tab.data.SessionStore

class SmartChantingApp : Application() {

    lateinit var authRepository: AuthRepository
        private set

    override fun onCreate() {
        super.onCreate()
        val keyManager = DeviceKeyManager()
        val tokenCipher = TokenCipher()
        val sessionStore = SessionStore(applicationContext, tokenCipher)

        authRepository = AuthRepository(
            apiClient = ApiClient(),
            deviceSigner = KeystoreDeviceSigner(keyManager),
            sessionStore = sessionStore,
            tokenCipher = tokenCipher
        )
    }

    fun hasActiveNetwork(): Boolean {
        val cm = getSystemService(CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return false
        val active = cm.activeNetwork ?: return false
        val caps = cm.getNetworkCapabilities(active) ?: return false
        // Do not require NET_CAPABILITY_VALIDATED so LAN/dev servers without captive-portal validation still work;
        // let actual API / socket call results decide reachability.
        return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
    }
}