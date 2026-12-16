package com.tunnelgum.app.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.ConnectivityManager
import android.net.Network
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import com.tunnelgum.app.MainActivity
import com.tunnelgum.app.R
import com.tunnelgum.app.TunnelGumApplication
import com.tunnelgum.app.domain.model.TunnelState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

class TunnelForegroundService : Service() {
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var connectivityManager: ConnectivityManager? = null
    private var networkCallback: ConnectivityManager.NetworkCallback? = null
    private var isForegroundPromoted = false

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
        val container = (application as TunnelGumApplication).container
        promoteToForeground(buildNotification(container.tunnelController.tunnelState.value))
        registerNetworkHandoverCallback()
        observeTunnelState()
    }

    override fun onStartCommand(
        intent: Intent?,
        flags: Int,
        startId: Int,
    ): Int {
        val container = (application as TunnelGumApplication).container
        // Always guarantee startForeground() before any possible stopSelf() to satisfy Android 12-16 FGS rules.
        promoteToForeground(buildNotification(container.tunnelController.tunnelState.value))

        when (intent?.action) {
            ACTION_DISCONNECT -> {
                container.tunnelController.disconnect("Disconnected from notification")
                stopGracefully()
                return START_NOT_STICKY
            }
            ACTION_STOP -> {
                stopGracefully()
                return START_NOT_STICKY
            }
        }

        if (shouldStopForState(container.tunnelController.tunnelState.value)) {
            stopGracefully()
            return START_NOT_STICKY
        }

        return START_STICKY
    }

    override fun onDestroy() {
        isRunning = false
        networkCallback?.let { cb ->
            runCatching { connectivityManager?.unregisterNetworkCallback(cb) }
        }
        serviceScope.cancel()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun promoteToForeground(notification: Notification) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE,
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
        isForegroundPromoted = true
    }

    private fun stopGracefully() {
        if (isForegroundPromoted) {
            stopForeground(STOP_FOREGROUND_REMOVE)
        }
        stopSelf()
    }

    private fun shouldStopForState(state: TunnelState): Boolean =
        state is TunnelState.Disconnected || (state is TunnelState.Error && !state.killSwitchHolding)

    private fun observeTunnelState() {
        val container = (application as TunnelGumApplication).container
        val manager = getSystemService(NotificationManager::class.java)
        serviceScope.launch {
            container.tunnelController.tunnelState.collect { state ->
                if (shouldStopForState(state)) {
                    stopGracefully()
                } else {
                    manager.notify(NOTIFICATION_ID, buildNotification(state))
                }
            }
        }
    }

    private fun registerNetworkHandoverCallback() {
        val cm = getSystemService(ConnectivityManager::class.java) ?: return
        connectivityManager = cm
        val callback =
            object : ConnectivityManager.NetworkCallback() {
                private var seenInitialNetwork = false

                override fun onAvailable(network: Network) {
                    if (seenInitialNetwork) {
                        val container = (application as TunnelGumApplication).container
                        container.tunnelController.onUnderlyingNetworkChanged()
                    }
                    seenInitialNetwork = true
                }
            }
        networkCallback = callback
        runCatching { cm.registerDefaultNetworkCallback(callback) }
    }

    private fun createNotificationChannel() {
        val channel =
            NotificationChannel(
                CHANNEL_ID,
                getString(R.string.notification_channel_name),
                NotificationManager.IMPORTANCE_LOW,
            ).apply {
                description = getString(R.string.notification_channel_description)
                setShowBadge(false)
            }
        getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
    }

    private fun buildNotification(state: TunnelState): Notification {
        val openIntent =
            PendingIntent.getActivity(
                this,
                0,
                Intent(this, MainActivity::class.java),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
        val disconnectIntent =
            PendingIntent.getService(
                this,
                1,
                Intent(this, TunnelForegroundService::class.java).apply { action = ACTION_DISCONNECT },
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )

        val (title, text) =
            when (state) {
                is TunnelState.Connected -> {
                    val titleStr = "${state.profileName} (${state.protocol.shortLabel})"
                    val textStr =
                        "${state.interfaceName} · ${state.assignedIp}" +
                            if (state.killSwitchActive) " · Kill Switch ON" else ""
                    titleStr to textStr
                }
                is TunnelState.Connecting -> "Connecting ${state.profileName}" to state.stage
                is TunnelState.Reconnecting ->
                    "Reconnecting ${state.profileName}" to "Retry #${state.attempt} in ${state.nextRetrySec}s"
                is TunnelState.Disconnecting -> "Disconnecting" to state.profileName
                is TunnelState.Error -> "Tunnel Error" to state.message
                TunnelState.Disconnected -> "Tunnel Gum" to "Disconnected"
            }

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_tunnel_tile)
            .setContentTitle(title)
            .setContentText(text)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(openIntent)
            .addAction(0, "Disconnect", disconnectIntent)
            .build()
    }

    companion object {
        private const val CHANNEL_ID = "tunnel_gum_active_tunnel"
        private const val NOTIFICATION_ID = 1042
        private const val ACTION_DISCONNECT = "com.tunnelgum.app.action.DISCONNECT"
        private const val ACTION_STOP = "com.tunnelgum.app.action.STOP"

        @Volatile
        private var isRunning = false

        fun setRunning(
            context: Context,
            active: Boolean,
        ) {
            if (active) {
                isRunning = true
                val intent = Intent(context, TunnelForegroundService::class.java)
                context.startForegroundService(intent)
            } else if (isRunning) {
                // Deliver ACTION_STOP instead of stopService() so any queued startForegroundService()
                // still runs onStartCommand -> startForeground() before stopping cleanly.
                val stopIntent = Intent(context, TunnelForegroundService::class.java).apply { action = ACTION_STOP }
                runCatching { context.startService(stopIntent) }
            }
        }
    }
}
