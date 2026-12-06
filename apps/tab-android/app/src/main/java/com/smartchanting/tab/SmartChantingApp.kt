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
import com.smartchanting.tab.data.database.MediaDatabase
import com.smartchanting.tab.data.repository.LocalSyncOutboxRepository
import com.smartchanting.tab.data.sync.CloudMediaApiClient
import com.smartchanting.tab.data.sync.LyricsTransferCoordinator
import com.smartchanting.tab.data.sync.TabletSyncEngine
import com.smartchanting.tab.media.id.UuidV4IdGenerator
import com.smartchanting.tab.media.storage.HashingService
import com.smartchanting.tab.media.storage.MediaStorageManager
import com.smartchanting.tab.data.sync.IncomingLyricsTransferCoordinator
import com.smartchanting.tab.data.sync.IncomingMediaTransferCoordinator
import com.smartchanting.tab.media.library.MediaLibraryRepository
import com.smartchanting.tab.media.metadata.MediaMetadataReader
import com.smartchanting.tab.data.repository.LocalSyncOutboxRepository
import com.smartchanting.tab.media.storage.HashingService
import com.smartchanting.tab.media.storage.MediaStorageManager
import com.smartchanting.tab.media.id.UuidV4IdGenerator

class SmartChantingApp : Application() {

    lateinit var authRepository: AuthRepository
        private set

    lateinit var mediaDatabase: MediaDatabase
        private set

    lateinit var mediaDao: com.smartchanting.tab.data.database.MediaDao
        private set

    lateinit var lyricsTransferCoordinator: LyricsTransferCoordinator
        private set

    lateinit var incomingLyricsTransferCoordinator:
            IncomingLyricsTransferCoordinator
        private set

    lateinit var incomingMediaTransferCoordinator:
            IncomingMediaTransferCoordinator
        private set

    lateinit var syncEngine: TabletSyncEngine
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

        mediaDatabase = MediaDatabase.build(applicationContext)
        mediaDao = mediaDatabase.mediaDao()

        val idGenerator = UuidV4IdGenerator()
        val outbox = LocalSyncOutboxRepository(
            dao = mediaDao,
            idGenerator = idGenerator
        )

        val storageManager = MediaStorageManager(applicationContext)
        val hashingService = HashingService()
        val cloudApi = CloudMediaApiClient()

        lyricsTransferCoordinator = LyricsTransferCoordinator(
            dao = mediaDao,
            storageManager = storageManager,
            hashingService = hashingService,
            api = cloudApi,
            authRepository = authRepository,
            outbox = outbox,
            idGenerator = idGenerator
        )

        incomingLyricsTransferCoordinator = IncomingLyricsTransferCoordinator(
            dao = mediaDao,
            storageManager = storageManager,
            hashingService = hashingService,
            api = cloudApi,
            authRepository = authRepository,
            idGenerator = idGenerator
        )

        incomingMediaTransferCoordinator = IncomingMediaTransferCoordinator(
            dao = mediaDao,
            storageManager = storageManager,
            hashingService = hashingService,
            api = cloudApi,
            authRepository = authRepository,
            idGenerator = idGenerator
        )

        syncEngine = TabletSyncEngine(
            dao = mediaDao,
            outbox = outbox,
            api = cloudApi,
            authRepository = authRepository,
            lyricsCoordinator = lyricsTransferCoordinator,
            incomingLyricsCoordinator = incomingLyricsTransferCoordinator,
            incomingMediaCoordinator = incomingMediaTransferCoordinator
        )
    }

    fun createMediaLibrary(deviceId: String): MediaLibraryRepository {
        val idGenerator = UuidV4IdGenerator()

        return MediaLibraryRepository(
            dao = mediaDao,
            storageManager = MediaStorageManager(applicationContext),
            hashingService = HashingService(),
            metadataReader = MediaMetadataReader(),
            idGenerator = idGenerator,
            syncOutbox = LocalSyncOutboxRepository(
                dao = mediaDao,
                idGenerator = idGenerator
            ),
            canonicalDeviceId = deviceId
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