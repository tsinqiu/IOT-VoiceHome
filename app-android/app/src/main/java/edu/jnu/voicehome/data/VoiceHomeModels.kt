package edu.jnu.voicehome.data

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlin.math.ln

enum class ThemeMode(val label: String) {
    SYSTEM("跟随系统"),
    LIGHT("浅色"),
    DARK("深色"),
}

data class GatewayConfig(
    val host: String = "192.168.1.4",
    val port: String = "8765",
    val token: String = "",
    val themeMode: ThemeMode = ThemeMode.SYSTEM,
) {
    val baseUrl: String
        get() = UrlHelper.normalizeBaseUrl(host, port)

    val isConfigured: Boolean
        get() = host.isNotBlank() && token.length >= 16
}

object UrlHelper {
    fun normalizeBaseUrl(rawHost: String, rawPort: String): String {
        val cleaned = rawHost.trim().removeSuffix("/")
        if (cleaned.startsWith("http://") || cleaned.startsWith("https://")) {
            return cleaned
        }
        val portNum = rawPort.trim().toIntOrNull()?.coerceIn(1, 65535) ?: 8765
        val hostOnly = cleaned.substringBefore("/")
        return if (hostOnly.contains(":")) {
            "http://$hostOnly"
        } else {
            "http://$hostOnly:$portNum"
        }
    }
}

object NtcHelper {
    fun voltageToTempC(v: Double, vcc: Double = 3.3, rPullup: Double = 10000.0, r25: Double = 10000.0, beta: Double = 3950.0): Double? {
        if (v <= 0.15 || v >= vcc - 0.15) return null
        val rNtc = rPullup * v / (vcc - v)
        val invT = (1.0 / 298.15) + ln(rNtc / r25) / beta
        return (1.0 / invT) - 273.15
    }
}

@Serializable
data class HealthResponse(
    val ok: Boolean = false,
    val service: String = "",
    val version: String = "",
    val storage: String = "",
    @SerialName("mysql_ok") val mysqlOk: Boolean = false,
    @SerialName("redis_ok") val redisOk: Boolean = false,
)

@Serializable
data class DeviceState(
    val light: Boolean = false,
    val fan: Boolean = false,
    val curtain: String = "unknown",
    val scene: String = "idle",
)

@Serializable
data class SensorReading(
    @SerialName("light_v") val lightV: Double? = null,
    @SerialName("thermistor_v") val thermistorV: Double? = null,
    @SerialName("slot_blocked") val slotBlocked: Boolean? = null,
)

@Serializable
data class CalibrationReading(
    @SerialName("light_pct") val lightPct: Double? = null,
    @SerialName("temp_c") val tempC: Double? = null,
)

@Serializable
data class RuleConfig(
    val enabled: Boolean = false,
    val threshold: Double = 2.0,
    val above: Boolean = true,
)

@Serializable
data class ShadowMeta(
    val version: Long = 0,
    @SerialName("updated_at") val updatedAt: String = "",
    @SerialName("sync_status") val syncStatus: String = "synced",
    @SerialName("mqtt_connected") val mqttConnected: Boolean = false,
)

@Serializable
data class TelemetryPoint(
    val at: String = "",
    @SerialName("sampled_at") val sampledAt: String = "",
    @SerialName("light_v") val lightV: Double = 0.0,
    @SerialName("thermistor_v") val thermistorV: Double = 0.0,
    @SerialName("light_pct") val lightPct: Double? = null,
    @SerialName("temp_c") val tempC: Double? = null,
    @SerialName("slot_blocked") val slotBlocked: Boolean = false,
)

@Serializable
data class StorageStats(
    val backend: String = "mysql+redis",
    @SerialName("mysql_ok") val mysqlOk: Boolean = false,
    @SerialName("redis_ok") val redisOk: Boolean = false,
    val tables: Int = 5,
    @SerialName("telemetry_rows") val telemetryRows: Long = 0,
    @SerialName("action_rows") val actionRows: Long = 0,
    @SerialName("redis_keys") val redisKeys: Int = 0,
)

@Serializable
data class RegisteredDevice(
    @SerialName("device_id") val deviceId: String = "",
    val name: String = "",
    val type: String = "",
    @SerialName("node_id") val nodeId: String = "",
    @SerialName("gpio_pin") val gpioPin: String = "",
    @SerialName("online_status") val onlineStatus: String = "online",
    @SerialName("last_heartbeat") val lastHeartbeat: String = "",
    @SerialName("sync_status") val syncStatus: String = "synced",
    val version: Long = 0,
)

@Serializable
data class StatusResponse(
    val state: DeviceState = DeviceState(),
    val sensor: SensorReading = SensorReading(),
    val calibration: CalibrationReading = CalibrationReading(),
    val rules: Map<String, RuleConfig> = emptyMap(),
    val shadow: ShadowMeta = ShadowMeta(),
    val cooldowns: Map<String, Int> = emptyMap(),
    val telemetry: List<TelemetryPoint> = emptyList(),
    val devices: List<RegisteredDevice> = emptyList(),
    val storage: StorageStats = StorageStats(),
)

@Serializable
data class ActionEvent(
    val id: Long = 0,
    @SerialName("cmd_id") val cmdId: String = "",
    val at: String = "",
    val source: String = "",
    val action: String = "",
    val ok: Boolean = true,
    val message: String = "",
    @SerialName("latency_ms") val latencyMs: Double = 0.0,
    val state: DeviceState = DeviceState(),
)

@Serializable
data class ActionRequest(
    val action: String,
    val source: String = "mobile_app",
)

@Serializable
data class ActionResponse(
    val ok: Boolean = false,
    val message: String = "",
    val state: DeviceState? = null,
    val version: Long? = null,
    @SerialName("latency_ms") val latencyMs: Double? = null,
)

@Serializable
data class RulesResponse(
    val ok: Boolean = false,
    val rules: Map<String, RuleConfig> = emptyMap(),
    val message: String = "",
)

data class DiagnosticReport(
    val reachable: Boolean,
    val rttMs: Long,
    val health: HealthResponse? = null,
    val authOk: Boolean = false,
    val errorMessage: String? = null,
)
