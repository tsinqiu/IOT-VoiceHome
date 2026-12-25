package edu.jnu.voicehome.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.util.concurrent.TimeUnit

class VoiceHomeApi {

    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
        encodeDefaults = true
    }

    private val client = OkHttpClient.Builder()
        .connectTimeout(3500, TimeUnit.MILLISECONDS)
        .readTimeout(4500, TimeUnit.MILLISECONDS)
        .writeTimeout(4500, TimeUnit.MILLISECONDS)
        .build()

    private val jsonMedia = "application/json; charset=utf-8".toMediaType()

    suspend fun pingHealth(config: GatewayConfig): Pair<HealthResponse, Long> = withContext(Dispatchers.IO) {
        val url = "${config.baseUrl}/api/health"
        val t0 = System.nanoTime()
        val req = Request.Builder().url(url).get().build()
        client.newCall(req).execute().use { resp ->
            val rtt = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - t0)
            val body = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) {
                throw IOException("HTTP ${resp.code}: $body")
            }
            json.decodeFromString<HealthResponse>(body) to rtt
        }
    }

    suspend fun fetchStatus(config: GatewayConfig): Pair<StatusResponse, Long> = withContext(Dispatchers.IO) {
        val url = "${config.baseUrl}/api/status"
        val t0 = System.nanoTime()
        val req = Request.Builder()
            .url(url)
            .header("Authorization", "Bearer ${config.token}")
            .get()
            .build()
        client.newCall(req).execute().use { resp ->
            val rtt = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - t0)
            val body = resp.body?.string().orEmpty()
            if (resp.code == 401) throw IOException("访问令牌无效 (HTTP 401)")
            if (!resp.isSuccessful) throw IOException("网关响应异常 (HTTP ${resp.code})")
            json.decodeFromString<StatusResponse>(body) to rtt
        }
    }

    suspend fun fetchEvents(
        config: GatewayConfig,
        source: String = "all",
        limit: Int = 30,
    ): List<ActionEvent> = withContext(Dispatchers.IO) {
        val query = if (source == "all") "limit=$limit" else "source=$source&limit=$limit"
        val url = "${config.baseUrl}/api/events?$query"
        val req = Request.Builder()
            .url(url)
            .header("Authorization", "Bearer ${config.token}")
            .get()
            .build()
        client.newCall(req).execute().use { resp ->
            val body = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) throw IOException("事件查询失败 (HTTP ${resp.code})")
            json.decodeFromString<List<ActionEvent>>(body)
        }
    }

    suspend fun sendAction(config: GatewayConfig, action: String): ActionResponse = withContext(Dispatchers.IO) {
        val url = "${config.baseUrl}/api/action"
        val payload = json.encodeToString(ActionRequest(action = action, source = "mobile_app"))
        val req = Request.Builder()
            .url(url)
            .header("Authorization", "Bearer ${config.token}")
            .post(payload.toRequestBody(jsonMedia))
            .build()
        client.newCall(req).execute().use { resp ->
            val body = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) {
                val err = runCatching { json.decodeFromString<ActionResponse>(body).message }.getOrNull()
                throw IOException(err?.ifBlank { null } ?: "指令下发失败 (HTTP ${resp.code})")
            }
            json.decodeFromString<ActionResponse>(body)
        }
    }

    suspend fun saveRules(config: GatewayConfig, rules: Map<String, RuleConfig>): RulesResponse = withContext(Dispatchers.IO) {
        val url = "${config.baseUrl}/api/rules"
        val payload = json.encodeToString(rules)
        val req = Request.Builder()
            .url(url)
            .header("Authorization", "Bearer ${config.token}")
            .post(payload.toRequestBody(jsonMedia))
            .build()
        client.newCall(req).execute().use { resp ->
            val body = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) {
                val err = runCatching { json.decodeFromString<RulesResponse>(body).message }.getOrNull()
                throw IOException(err?.ifBlank { null } ?: "规则保存失败 (HTTP ${resp.code})")
            }
            json.decodeFromString<RulesResponse>(body)
        }
    }

    suspend fun runDiagnostics(config: GatewayConfig): DiagnosticReport {
        return try {
            val (health, rtt) = pingHealth(config)
            val authOk = if (config.token.length >= 16) {
                runCatching { fetchStatus(config) }.isSuccess
            } else {
                false
            }
            DiagnosticReport(
                reachable = health.ok,
                rttMs = rtt,
                health = health,
                authOk = authOk,
                errorMessage = if (!authOk && config.token.isNotBlank()) "健康检查通过，但 Bearer Token 鉴权未通过" else null,
            )
        } catch (e: Exception) {
            DiagnosticReport(
                reachable = false,
                rttMs = -1,
                errorMessage = e.message ?: "无法连接树莓派局域网网关",
            )
        }
    }
}
