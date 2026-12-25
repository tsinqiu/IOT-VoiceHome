package edu.jnu.voicehome.ui

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import edu.jnu.voicehome.data.ActionEvent
import edu.jnu.voicehome.data.DiagnosticReport
import edu.jnu.voicehome.data.GatewayConfig
import edu.jnu.voicehome.data.GatewayConfigStore
import edu.jnu.voicehome.data.RuleConfig
import edu.jnu.voicehome.data.StatusResponse
import edu.jnu.voicehome.data.ThemeMode
import edu.jnu.voicehome.data.VoiceHomeApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

data class VoiceHomeUiState(
    val config: GatewayConfig = GatewayConfig(),
    val connected: Boolean = false,
    val loading: Boolean = false,
    val rttMs: Long? = null,
    val errorText: String? = null,
    val status: StatusResponse = StatusResponse(),
    val events: List<ActionEvent> = emptyList(),
    val selectedSource: String = "all",
    val pendingAction: String? = null,
    val diagnostic: DiagnosticReport? = null,
    val testingConnection: Boolean = false,
    // Rule editor drafts
    val darkRuleDraft: RuleConfig = RuleConfig(enabled = false, threshold = 2.5, above = true),
    val hotRuleDraft: RuleConfig = RuleConfig(enabled = false, threshold = 1.45, above = false),
    val rulesDirty: Boolean = false,
)

class VoiceHomeViewModel(application: Application) : AndroidViewModel(application) {

    private val store = GatewayConfigStore(application.applicationContext)
    private val api = VoiceHomeApi()

    private val _uiState = MutableStateFlow(VoiceHomeUiState())
    val uiState: StateFlow<VoiceHomeUiState> = _uiState.asStateFlow()

    private val _toast = MutableSharedFlow<String>(extraBufferCapacity = 4)
    val toast: SharedFlow<String> = _toast.asSharedFlow()

    init {
        viewModelScope.launch {
            store.configFlow.collect { cfg ->
                _uiState.update { it.copy(config = cfg) }
                if (cfg.isConfigured) {
                    refreshNow()
                }
            }
        }
        // Live 2-second LAN polling loop
        viewModelScope.launch {
            while (isActive) {
                delay(2000)
                val cfg = _uiState.value.config
                if (cfg.isConfigured && !_uiState.value.testingConnection) {
                    refreshNow(silent = true)
                }
            }
        }
    }

    fun refreshNow(silent: Boolean = false) {
        val state = _uiState.value
        if (!state.config.isConfigured) {
            _uiState.update { it.copy(connected = false, errorText = "请先在「设置」中填入树莓派局域网地址与令牌") }
            return
        }
        viewModelScope.launch {
            if (!silent) _uiState.update { it.copy(loading = true) }
            try {
                val (statusResp, rtt) = api.fetchStatus(state.config)
                val evList = api.fetchEvents(state.config, source = _uiState.value.selectedSource, limit = 30)
                _uiState.update { cur ->
                    val dark = statusResp.rules["dark"] ?: cur.darkRuleDraft
                    val hot = statusResp.rules["hot"] ?: cur.hotRuleDraft
                    cur.copy(
                        connected = true,
                        loading = false,
                        rttMs = rtt,
                        errorText = null,
                        status = statusResp,
                        events = evList,
                        darkRuleDraft = if (cur.rulesDirty) cur.darkRuleDraft else dark,
                        hotRuleDraft = if (cur.rulesDirty) cur.hotRuleDraft else hot,
                    )
                }
            } catch (e: Exception) {
                _uiState.update {
                    it.copy(
                        connected = false,
                        loading = false,
                        errorText = e.message ?: "网关连接失败",
                    )
                }
            }
        }
    }

    fun sendAction(action: String) {
        val cfg = _uiState.value.config
        if (!cfg.isConfigured) {
            _toast.tryEmit("请先配置树莓派局域网地址与令牌")
            return
        }
        viewModelScope.launch {
            _uiState.update { it.copy(pendingAction = action) }
            try {
                val resp = api.sendAction(cfg, action)
                val latencyInfo = resp.latencyMs?.let { " (${String.format("%.1f", it)} ms)" }.orEmpty()
                _toast.tryEmit("${resp.message}$latencyInfo")
                refreshNow(silent = true)
            } catch (e: Exception) {
                _toast.tryEmit(e.message ?: "指令发送失败")
            } finally {
                _uiState.update { it.copy(pendingAction = null) }
            }
        }
    }

    fun updateDarkDraft(transform: (RuleConfig) -> RuleConfig) {
        _uiState.update { it.copy(darkRuleDraft = transform(it.darkRuleDraft), rulesDirty = true) }
    }

    fun updateHotDraft(transform: (RuleConfig) -> RuleConfig) {
        _uiState.update { it.copy(hotRuleDraft = transform(it.hotRuleDraft), rulesDirty = true) }
    }

    fun saveRules() {
        val st = _uiState.value
        if (!st.config.isConfigured) {
            _toast.tryEmit("请先配置网关连接")
            return
        }
        viewModelScope.launch {
            try {
                val payload = mapOf(
                    "dark" to st.darkRuleDraft.copy(threshold = (st.darkRuleDraft.threshold * 100).toInt() / 100.0),
                    "hot" to st.hotRuleDraft.copy(threshold = (st.hotRuleDraft.threshold * 100).toInt() / 100.0),
                )
                api.saveRules(st.config, payload)
                _uiState.update { it.copy(rulesDirty = false) }
                _toast.tryEmit("规则已同步写入 MySQL + Redis")
                refreshNow(silent = true)
            } catch (e: Exception) {
                _toast.tryEmit(e.message ?: "规则保存失败")
            }
        }
    }

    fun selectSourceFilter(source: String) {
        _uiState.update { it.copy(selectedSource = source) }
        refreshNow(silent = true)
    }

    fun saveConnectionAndTest(host: String, port: String, token: String) {
        viewModelScope.launch {
            store.saveConnection(host, port, token)
            val updated = _uiState.value.config.copy(host = host.trim(), port = port.trim().ifBlank { "8765" }, token = token.trim())
            _uiState.update { it.copy(config = updated, testingConnection = true) }
            val report = api.runDiagnostics(updated)
            _uiState.update { it.copy(diagnostic = report, testingConnection = false) }
            if (report.reachable && report.authOk) {
                _toast.tryEmit("局域网连接成功（延迟 ${report.rttMs} ms）")
                refreshNow(silent = false)
            } else if (report.reachable) {
                _toast.tryEmit("网关在线，但令牌校验失败")
            } else {
                _toast.tryEmit(report.errorMessage ?: "无法连接网关")
            }
        }
    }

    fun runDiagnosticsOnly() {
        val cfg = _uiState.value.config
        viewModelScope.launch {
            _uiState.update { it.copy(testingConnection = true) }
            val report = api.runDiagnostics(cfg)
            _uiState.update { it.copy(diagnostic = report, testingConnection = false) }
        }
    }

    fun setThemeMode(mode: ThemeMode) {
        viewModelScope.launch {
            store.saveTheme(mode)
        }
    }
}
