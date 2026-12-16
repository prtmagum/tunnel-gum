package com.tunnelgum.app

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.getValue
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.tunnelgum.app.ui.screens.TunnelGumApp
import com.tunnelgum.app.ui.state.TunnelGumViewModel
import com.tunnelgum.app.ui.state.TunnelGumViewModelFactory
import com.tunnelgum.app.ui.theme.TunnelGumTheme

class MainActivity : ComponentActivity() {
    private val requestNotificationPermission =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { _ -> }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        maybeRequestNotificationsPermission()

        val container = (application as TunnelGumApplication).container

        setContent {
            val viewModel: TunnelGumViewModel =
                viewModel(
                    factory = TunnelGumViewModelFactory(container),
                )
            val uiState by viewModel.uiState.collectAsStateWithLifecycle()

            TunnelGumTheme(
                themeMode = uiState.settings.themeMode,
                dynamicColor = uiState.settings.dynamicColor,
            ) {
                TunnelGumApp(
                    uiState = uiState,
                    viewModel = viewModel,
                )
            }
        }
    }

    private fun maybeRequestNotificationsPermission() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val granted =
                ContextCompat.checkSelfPermission(
                    this,
                    Manifest.permission.POST_NOTIFICATIONS,
                ) == PackageManager.PERMISSION_GRANTED
            if (!granted) {
                requestNotificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
        }
    }
}
