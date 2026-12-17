package com.tunnelgum.app.data.local

import android.content.Context
import com.tunnelgum.app.domain.model.AppSettings
import com.tunnelgum.app.domain.model.EngineMode
import com.tunnelgum.app.domain.model.ThemeMode
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

interface SettingsStore {
    val settings: StateFlow<AppSettings>

    fun update(transform: (AppSettings) -> AppSettings)
}

class SharedPrefsSettingsStore(context: Context) : SettingsStore {
    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val _settings = MutableStateFlow(read())
    override val settings: StateFlow<AppSettings> = _settings.asStateFlow()

    override fun update(transform: (AppSettings) -> AppSettings) {
        val next = transform(_settings.value)
        _settings.value = next
        prefs.edit()
            .putString(KEY_THEME_MODE, next.themeMode.name)
            .putBoolean(KEY_DYNAMIC_COLOR, next.dynamicColor)
            .putString(KEY_ENGINE_MODE, next.engineMode.name)
            .putString(KEY_CUSTOM_BINARY_DIR, next.customBinaryDir)
            .putBoolean(KEY_AUTO_CONNECT_BOOT, next.autoConnectOnBoot)
            .putString(KEY_BOOT_PROFILE_ID, next.bootProfileId)
            .putString(KEY_LAST_USED_PROFILE_ID, next.lastUsedProfileId)
            .apply()
    }

    private fun read(): AppSettings {
        val themeName = prefs.getString(KEY_THEME_MODE, ThemeMode.SYSTEM.name)
        val theme =
            runCatching { ThemeMode.valueOf(themeName ?: ThemeMode.SYSTEM.name) }
                .getOrDefault(ThemeMode.SYSTEM)
        val engineName = prefs.getString(KEY_ENGINE_MODE, EngineMode.AUTO.name)
        val engine =
            runCatching { EngineMode.valueOf(engineName ?: EngineMode.AUTO.name) }
                .getOrDefault(EngineMode.AUTO)
        return AppSettings(
            themeMode = theme,
            dynamicColor = prefs.getBoolean(KEY_DYNAMIC_COLOR, false),
            engineMode = engine,
            customBinaryDir = prefs.getString(KEY_CUSTOM_BINARY_DIR, "") ?: "",
            autoConnectOnBoot = prefs.getBoolean(KEY_AUTO_CONNECT_BOOT, false),
            bootProfileId = prefs.getString(KEY_BOOT_PROFILE_ID, null),
            lastUsedProfileId = prefs.getString(KEY_LAST_USED_PROFILE_ID, null),
        )
    }

    companion object {
        private const val PREFS_NAME = "tunnel_gum_settings"
        private const val KEY_THEME_MODE = "theme_mode"
        private const val KEY_DYNAMIC_COLOR = "dynamic_color"
        private const val KEY_ENGINE_MODE = "engine_mode"
        private const val KEY_CUSTOM_BINARY_DIR = "custom_binary_dir"
        private const val KEY_AUTO_CONNECT_BOOT = "auto_connect_on_boot"
        private const val KEY_BOOT_PROFILE_ID = "boot_profile_id"
        private const val KEY_LAST_USED_PROFILE_ID = "last_used_profile_id"
    }
}
