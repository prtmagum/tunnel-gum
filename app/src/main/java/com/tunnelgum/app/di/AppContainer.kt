package com.tunnelgum.app.di

import android.content.Context
import android.os.Build
import androidx.room.Room
import com.tunnelgum.app.data.crypto.CryptoEngine
import com.tunnelgum.app.data.crypto.KeystoreCryptoEngine
import com.tunnelgum.app.data.local.ProfileRepository
import com.tunnelgum.app.data.local.SettingsStore
import com.tunnelgum.app.data.local.SharedPrefsSettingsStore
import com.tunnelgum.app.data.local.TunnelGumDatabase
import com.tunnelgum.app.engine.diagnostics.DiagnosticToolkit
import com.tunnelgum.app.engine.preflight.PreflightChecker
import com.tunnelgum.app.engine.root.BinaryResolver
import com.tunnelgum.app.engine.root.LibsuRootShell
import com.tunnelgum.app.engine.root.RootShell
import com.tunnelgum.app.engine.tunnel.TunnelController
import com.tunnelgum.app.service.TunnelForegroundService
import com.tunnelgum.app.service.TunnelGumVpnService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import java.io.File

class AppContainer(
    context: Context,
    rootShellOverride: RootShell? = null,
    cryptoEngineOverride: CryptoEngine? = null,
    inMemoryDb: Boolean = false,
) {
    val appScope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    val database: TunnelGumDatabase =
        if (inMemoryDb) {
            Room.inMemoryDatabaseBuilder(context, TunnelGumDatabase::class.java)
                .allowMainThreadQueries()
                .build()
        } else {
            Room.databaseBuilder(context, TunnelGumDatabase::class.java, "tunnel_gum.db")
                .fallbackToDestructiveMigration()
                .build()
        }

    val cryptoEngine: CryptoEngine = cryptoEngineOverride ?: KeystoreCryptoEngine()

    val profileRepository: ProfileRepository =
        ProfileRepository(
            profileDao = database.profileDao(),
            connectionRecordDao = database.connectionRecordDao(),
            cryptoEngine = cryptoEngine,
        )

    val settingsStore: SettingsStore = SharedPrefsSettingsStore(context)

    val rootShell: RootShell = rootShellOverride ?: LibsuRootShell()

    val binaryResolver: BinaryResolver =
        BinaryResolver(
            nativeLibraryDir = context.applicationInfo.nativeLibraryDir.orEmpty(),
            rootShell = rootShell,
        )

    val preflightChecker: PreflightChecker =
        PreflightChecker(
            rootShell = rootShell,
            binaryResolver = binaryResolver,
            deviceAbiProvider = { Build.SUPPORTED_ABIS.firstOrNull() ?: "arm64-v8a" },
        )

    val diagnosticToolkit: DiagnosticToolkit = DiagnosticToolkit(rootShell = rootShell)

    val runtimeDir: String = File(context.filesDir, "runtime").apply { mkdirs() }.absolutePath

    val tunnelController: TunnelController =
        TunnelController(
            runtimeDir = runtimeDir,
            rootShell = rootShell,
            binaryResolver = binaryResolver,
            profileRepository = profileRepository,
            settingsStore = settingsStore,
            scope = appScope,
            onForegroundServiceToggle = { active ->
                runCatching { TunnelForegroundService.setRunning(context, active) }
            },
            vpnServiceBridge = TunnelGumVpnService.createBridge(context),
        )
}
