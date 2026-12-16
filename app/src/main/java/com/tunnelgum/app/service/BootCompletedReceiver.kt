package com.tunnelgum.app.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.tunnelgum.app.TunnelGumApplication
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

class BootCompletedReceiver : BroadcastReceiver() {
    override fun onReceive(
        context: Context,
        intent: Intent?,
    ) {
        if (intent?.action != Intent.ACTION_BOOT_COMPLETED) return
        val app = context.applicationContext as? TunnelGumApplication ?: return
        val settings = app.container.settingsStore.settings.value
        if (!settings.autoConnectOnBoot) return
        val pendingResult = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                val targetId = settings.bootProfileId ?: settings.lastUsedProfileId
                val profile =
                    targetId?.let { app.container.profileRepository.getProfile(it) }
                        ?: app.container.profileRepository.getPinnedProfile()
                if (profile != null) {
                    app.container.tunnelController.connect(profile)
                }
            } finally {
                pendingResult.finish()
            }
        }
    }
}
