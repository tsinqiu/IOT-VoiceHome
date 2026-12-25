package edu.jnu.voicehome.data

import android.content.Context
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

private val Context.gatewayDataStore by preferencesDataStore(name = "voicehome_gateway_prefs")

class GatewayConfigStore(private val context: Context) {

    private object Keys {
        val HOST = stringPreferencesKey("gateway_host")
        val PORT = stringPreferencesKey("gateway_port")
        val TOKEN = stringPreferencesKey("gateway_token")
        val THEME = stringPreferencesKey("theme_mode")
    }

    val configFlow: Flow<GatewayConfig> = context.gatewayDataStore.data.map { prefs ->
        val themeName = prefs[Keys.THEME] ?: ThemeMode.SYSTEM.name
        val theme = ThemeMode.entries.firstOrNull { it.name == themeName } ?: ThemeMode.SYSTEM
        GatewayConfig(
            host = prefs[Keys.HOST] ?: "192.168.1.4",
            port = prefs[Keys.PORT] ?: "8765",
            token = prefs[Keys.TOKEN] ?: "",
            themeMode = theme,
        )
    }

    suspend fun saveConnection(host: String, port: String, token: String) {
        context.gatewayDataStore.edit { prefs ->
            prefs[Keys.HOST] = host.trim()
            prefs[Keys.PORT] = port.trim().ifBlank { "8765" }
            prefs[Keys.TOKEN] = token.trim()
        }
    }

    suspend fun saveTheme(mode: ThemeMode) {
        context.gatewayDataStore.edit { prefs ->
            prefs[Keys.THEME] = mode.name
        }
    }
}
