package com.tunnelgum.app.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.IpPrefix
import android.net.VpnService
import android.os.Build
import android.os.ParcelFileDescriptor
import androidx.core.app.NotificationCompat
import com.tunnelgum.app.MainActivity
import com.tunnelgum.app.TunnelGumApplication
import com.tunnelgum.app.domain.model.Profile
import com.tunnelgum.app.domain.model.RoutingMode
import com.tunnelgum.app.domain.model.TunnelState
import com.tunnelgum.app.engine.userspace.PppNetworkConfig
import com.tunnelgum.app.engine.userspace.VpnServiceBridge
import com.tunnelgum.app.engine.userspace.VpnServiceHost
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.net.InetAddress

class TunnelGumVpnService : VpnService(), VpnServiceHost {
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    @Volatile
    private var tunInterface: ParcelFileDescriptor? = null

    override fun onCreate() {
        super.onCreate()
        ensureChannel()
        activeInstance = this
        pendingHostDeferred?.complete(this)
        promoteForeground(buildNotification("Starting Non-Root VPN", "Establishing VpnService tunnel"))

        val controller = (application as TunnelGumApplication).container.tunnelController
        serviceScope.launch {
            controller.tunnelState.collectLatest { state ->
                val (title, text) =
                    when (state) {
                        is TunnelState.Connected ->
                            "Connected (Non-Root): ${state.profileName}" to
                                "${state.assignedIp} · ${state.interfaceName}"
                        is TunnelState.Connecting ->
                            "Connecting: ${state.profileName}" to state.stage
                        is TunnelState.Reconnecting ->
                            "Reconnecting #${state.attempt}" to state.reason
                        is TunnelState.Disconnecting ->
                            "Disconnecting" to state.profileName
                        is TunnelState.Error ->
                            "Tunnel Error" to state.message
                        TunnelState.Disconnected ->
                            "Tunnel Gum" to "Disconnected"
                    }
                val nm = getSystemService(NotificationManager::class.java)
                nm.notify(NOTIFICATION_ID, buildNotification(title, text))
            }
        }
    }

    override fun onStartCommand(
        intent: Intent?,
        flags: Int,
        startId: Int,
    ): Int {
        if (intent?.action == ACTION_STOP) {
            closeTun()
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
            return START_NOT_STICKY
        }
        activeInstance = this
        pendingHostDeferred?.complete(this)
        promoteForeground(buildNotification("Tunnel Gum (Non-Root)", "Establishing VpnService tunnel"))
        return START_STICKY
    }

    override fun onRevoke() {
        val controller = (application as TunnelGumApplication).container.tunnelController
        controller.disconnect("VPN permission revoked by system")
        closeTun()
        stopSelf()
    }

    override fun onDestroy() {
        closeTun()
        if (activeInstance === this) {
            activeInstance = null
        }
        serviceScope.cancel()
        super.onDestroy()
    }

    override fun establishTun(
        profile: Profile,
        config: PppNetworkConfig,
        effectiveDns: List<String>,
    ): ParcelFileDescriptor? {
        closeTun()
        val builder =
            Builder()
                .setSession("Tunnel Gum · ${profile.name}")
                .setMtu(profile.mtu)
                .setBlocking(true)
                .addAddress(config.localIp, 32)

        effectiveDns.forEach { dns ->
            runCatching { builder.addDnsServer(dns) }
        }

        configureRoutes(builder, profile, config)

        // Prevent routing loops for Tunnel Gum's own protected control sockets
        runCatching { builder.addDisallowedApplication(packageName) }

        val pfd = runCatching { builder.establish() }.getOrNull()
        tunInterface = pfd
        return pfd
    }

    private fun configureRoutes(
        builder: Builder,
        profile: Profile,
        config: PppNetworkConfig,
    ) {
        when (profile.routingMode) {
            RoutingMode.FULL_TUNNEL -> {
                builder.addRoute("0.0.0.0", 0)
                if (profile.bypassLocalLan && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    LOCAL_LAN_PREFIXES.forEach { (ip, prefix) ->
                        runCatching { builder.excludeRoute(IpPrefix(InetAddress.getByName(ip), prefix)) }
                    }
                }
            }
            RoutingMode.SPLIT_TUNNEL -> addSplitRoutes(builder, profile, config)
        }
    }

    private fun addSplitRoutes(
        builder: Builder,
        profile: Profile,
        config: PppNetworkConfig,
    ) {
        profile.splitRoutes.forEach { cidr ->
            val parts = cidr.split('/')
            val prefix = parts.getOrNull(1)?.toIntOrNull()
            if (parts.size == 2 && prefix != null && prefix in 0..32) {
                runCatching { builder.addRoute(parts[0], prefix) }
            }
        }
        if (profile.splitRoutes.isEmpty()) {
            builder.addRoute(config.peerIp, 32)
        }
    }

    override fun closeTun() {
        runCatching { tunInterface?.close() }
        tunInterface = null
    }

    private fun promoteForeground(notification: Notification) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE,
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    private fun ensureChannel() {
        val nm = getSystemService(NotificationManager::class.java)
        val channel =
            NotificationChannel(
                CHANNEL_ID,
                "Tunnel Gum Non-Root VPN",
                NotificationManager.IMPORTANCE_LOW,
            ).apply {
                description = "Persistent status for Tunnel Gum VpnService tunnels"
            }
        nm.createNotificationChannel(channel)
    }

    private fun buildNotification(
        title: String,
        content: String,
    ): Notification {
        val openIntent =
            PendingIntent.getActivity(
                this,
                0,
                Intent(this, MainActivity::class.java).apply {
                    flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
                },
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_sys_vp_phone_call)
            .setContentTitle(title)
            .setContentText(content)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(openIntent)
            .build()
    }

    companion object {
        private const val CHANNEL_ID = "tunnel_gum_vpn_service"
        private const val NOTIFICATION_ID = 4102
        private const val ACTION_START = "com.tunnelgum.app.action.VPN_START"
        private const val ACTION_STOP = "com.tunnelgum.app.action.VPN_STOP"

        private val LOCAL_LAN_PREFIXES =
            listOf(
                "192.168.0.0" to 16,
                "172.16.0.0" to 12,
                "169.254.0.0" to 16,
            )

        @Volatile
        private var activeInstance: TunnelGumVpnService? = null

        @Volatile
        private var pendingHostDeferred: CompletableDeferred<VpnServiceHost>? = null

        fun createBridge(context: Context): VpnServiceBridge =
            object : VpnServiceBridge {
                override suspend fun acquireHost(): VpnServiceHost? {
                    activeInstance?.let { return it }
                    val deferred = CompletableDeferred<VpnServiceHost>()
                    pendingHostDeferred = deferred
                    val intent =
                        Intent(context, TunnelGumVpnService::class.java).apply {
                            action = ACTION_START
                        }
                    context.startForegroundService(intent)
                    return withTimeoutOrNull(5_000L) { deferred.await() }
                }

                override fun stopService() {
                    activeInstance?.closeTun()
                    if (activeInstance != null) {
                        val intent =
                            Intent(context, TunnelGumVpnService::class.java).apply {
                                action = ACTION_STOP
                            }
                        runCatching { context.startService(intent) }
                    }
                }
            }
    }
}
