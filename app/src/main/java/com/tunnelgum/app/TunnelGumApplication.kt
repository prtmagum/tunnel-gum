package com.tunnelgum.app

import android.app.Application
import com.topjohnwu.superuser.Shell
import com.tunnelgum.app.di.AppContainer
import kotlinx.coroutines.launch

class TunnelGumApplication : Application() {
    lateinit var container: AppContainer
        private set

    override fun onCreate() {
        super.onCreate()
        container = AppContainer(this)
        container.appScope.launch {
            container.tunnelController.cleanupOrphansOnStartup()
        }
    }

    companion object {
        init {
            Shell.enableVerboseLogging = BuildConfig.DEBUG
            Shell.setDefaultBuilder(
                Shell.Builder.create()
                    .setFlags(Shell.FLAG_MOUNT_MASTER)
                    .setTimeout(10),
            )
        }
    }
}
