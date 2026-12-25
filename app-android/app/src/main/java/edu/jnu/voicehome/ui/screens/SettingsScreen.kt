package edu.jnu.voicehome.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Dns
import androidx.compose.material.icons.outlined.Key
import androidx.compose.material.icons.outlined.Memory
import androidx.compose.material.icons.outlined.Router
import androidx.compose.material.icons.outlined.Storage
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import edu.jnu.voicehome.data.ThemeMode
import edu.jnu.voicehome.designsys.ControlShape
import edu.jnu.voicehome.designsys.GroupCard
import edu.jnu.voicehome.designsys.GroupedListItem
import edu.jnu.voicehome.designsys.LocalExtraColors
import edu.jnu.voicehome.designsys.SectionHeader
import edu.jnu.voicehome.designsys.Spacing
import edu.jnu.voicehome.designsys.StatusPill
import edu.jnu.voicehome.designsys.TonalIconTile
import edu.jnu.voicehome.ui.VoiceHomeUiState

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(
    state: VoiceHomeUiState,
    onSaveConnection: (host: String, port: String, token: String) -> Unit,
    onDiagnose: () -> Unit,
    onSetTheme: (ThemeMode) -> Unit,
) {
    val extras = LocalExtraColors.current
    var hostInput by remember { mutableStateOf(state.config.host) }
    var portInput by remember { mutableStateOf(state.config.port) }
    var tokenInput by remember { mutableStateOf(state.config.token) }
    var showToken by remember { mutableStateOf(false) }

    LaunchedEffect(state.config.host, state.config.port, state.config.token) {
        if (hostInput.isBlank()) hostInput = state.config.host
        if (portInput.isBlank()) portInput = state.config.port
        if (tokenInput.isBlank() && state.config.token.isNotBlank()) tokenInput = state.config.token
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(horizontal = Spacing.lg, vertical = Spacing.md),
        verticalArrangement = Arrangement.spacedBy(Spacing.md),
    ) {
        item {
            Column(modifier = Modifier.padding(top = Spacing.xs)) {
                Text(
                    text = "网关与外观设置",
                    style = MaterialTheme.typography.headlineSmall,
                    color = MaterialTheme.colorScheme.onBackground,
                )
                Spacer(Modifier.height(3.dp))
                Text(
                    text = "手动填写树莓派局域网地址即可直连，零公网与零云端依赖",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }

        // Manual LAN Gateway Configuration GroupCard
        item {
            SectionHeader(title = "树莓派 5 局域网地址配置", trailing = "HTTP REST")
            Spacer(Modifier.height(Spacing.xs))
            GroupCard {
                Column(
                    modifier = Modifier.padding(Spacing.lg),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        OutlinedTextField(
                            value = hostInput,
                            onValueChange = { hostInput = it },
                            label = { Text("树莓派 IP / 主机") },
                            placeholder = { Text("192.168.1.4") },
                            singleLine = true,
                            shape = ControlShape,
                            modifier = Modifier.weight(2.2f),
                        )
                        OutlinedTextField(
                            value = portInput,
                            onValueChange = { portInput = it.filter { ch -> ch.isDigit() }.take(5) },
                            label = { Text("端口") },
                            placeholder = { Text("8765") },
                            singleLine = true,
                            shape = ControlShape,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                            modifier = Modifier.weight(1f),
                        )
                    }

                    // Quick LAN presets
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        AssistChip(
                            onClick = { hostInput = "192.168.1.4"; portInput = "8765" },
                            label = { Text("局域网 192.168.1.4") },
                            shape = ControlShape,
                        )
                        AssistChip(
                            onClick = { hostInput = "192.168.10.201"; portInput = "8765" },
                            label = { Text("实验室局域网") },
                            shape = ControlShape,
                        )
                    }

                    OutlinedTextField(
                        value = tokenInput,
                        onValueChange = { tokenInput = it },
                        label = { Text("Bearer 访问令牌 (IOT_DESIGN_TOKEN)") },
                        placeholder = { Text("粘贴树莓派 service.env 中的令牌") },
                        singleLine = true,
                        shape = ControlShape,
                        visualTransformation = if (showToken) VisualTransformation.None else PasswordVisualTransformation(),
                        trailingIcon = {
                            IconButton(onClick = { showToken = !showToken }) {
                                Icon(
                                    imageVector = if (showToken) Icons.Outlined.VisibilityOff else Icons.Outlined.Visibility,
                                    contentDescription = "切换令牌明文显示",
                                )
                            }
                        },
                        modifier = Modifier.fillMaxWidth(),
                    )

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Button(
                            onClick = { onSaveConnection(hostInput, portInput, tokenInput) },
                            enabled = !state.testingConnection,
                            shape = ControlShape,
                            modifier = Modifier.weight(1f),
                        ) {
                            Text(if (state.testingConnection) "连接探测中…" else "保存并连接")
                        }
                        OutlinedButton(
                            onClick = onDiagnose,
                            enabled = !state.testingConnection,
                            shape = ControlShape,
                        ) {
                            Text("网络体检")
                        }
                    }
                }
            }
        }

        // Nodyssey-style Network & Storage Diagnostics Verdict Card
        item {
            SectionHeader(title = "链路与边缘存储体检", trailing = state.diagnostic?.let { if (it.reachable) "${it.rttMs} ms" else "不可达" })
            Spacer(Modifier.height(Spacing.xs))
            val diag = state.diagnostic
            val storage = state.status.storage
            val mysqlReady = diag?.health?.mysqlOk ?: storage.mysqlOk
            val redisReady = diag?.health?.redisOk ?: storage.redisOk

            GroupCard {
                GroupedListItem(
                    headline = "HTTP 局域网接口",
                    supporting = state.config.baseUrl,
                    showTopDivider = false,
                    leading = { TonalIconTile(icon = Icons.Outlined.Router, active = state.connected) },
                    trailing = {
                        StatusPill(
                            text = if (state.connected || diag?.reachable == true) "连通" else "未通",
                            containerColor = if (state.connected || diag?.reachable == true) extras.successContainer else extras.warningContainer,
                            contentColor = if (state.connected || diag?.reachable == true) extras.onSuccessContainer else extras.onWarningContainer,
                        )
                    },
                )
                GroupedListItem(
                    headline = "Bearer Token 鉴权",
                    supporting = "常量时间 hmac.compare_digest 校验",
                    showTopDivider = true,
                    dividerInset = 68.dp,
                    leading = { TonalIconTile(icon = Icons.Outlined.Key, active = state.connected) },
                    trailing = {
                        StatusPill(
                            text = if (state.connected || diag?.authOk == true) "已认证" else "待验证",
                            containerColor = if (state.connected || diag?.authOk == true) extras.successContainer else MaterialTheme.colorScheme.surfaceContainerHigh,
                            contentColor = if (state.connected || diag?.authOk == true) extras.onSuccessContainer else MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    },
                )
                GroupedListItem(
                    headline = "MySQL 持久化引擎 (5 表)",
                    supporting = "遥测 ${storage.telemetryRows} 条 · 审计 ${storage.actionRows} 条",
                    showTopDivider = true,
                    dividerInset = 68.dp,
                    leading = { TonalIconTile(icon = Icons.Outlined.Storage, active = mysqlReady) },
                    trailing = {
                        StatusPill(
                            text = if (mysqlReady) "正常" else "未知",
                            containerColor = if (mysqlReady) extras.successContainer else MaterialTheme.colorScheme.surfaceContainerHigh,
                            contentColor = if (mysqlReady) extras.onSuccessContainer else MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    },
                )
                GroupedListItem(
                    headline = "Redis 7 实时设备影子",
                    supporting = "活跃缓存键 ${storage.redisKeys} 个 · 60 点遥测环",
                    showTopDivider = true,
                    dividerInset = 68.dp,
                    leading = { TonalIconTile(icon = Icons.Outlined.Memory, active = redisReady) },
                    trailing = {
                        StatusPill(
                            text = if (redisReady) "在线" else "未知",
                            containerColor = if (redisReady) extras.successContainer else MaterialTheme.colorScheme.surfaceContainerHigh,
                            contentColor = if (redisReady) extras.onSuccessContainer else MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    },
                )
                GroupedListItem(
                    headline = "注册硬件节点",
                    supporting = if (state.status.devices.isNotEmpty()) "${state.status.devices.size} 个物理/逻辑节点在线" else "连接后加载 devices 表",
                    showTopDivider = true,
                    dividerInset = 68.dp,
                    leading = { TonalIconTile(icon = Icons.Outlined.Dns, active = state.status.devices.isNotEmpty()) },
                    trailing = {
                        Text(
                            text = "${state.status.devices.size}",
                            style = MaterialTheme.typography.titleSmall.copy(fontFamily = FontFamily.Monospace),
                            color = MaterialTheme.colorScheme.primary,
                        )
                    },
                )
            }
        }

        // Theme Mode (Nodyssey-style segmented button)
        item {
            SectionHeader(title = "外观与主题", trailing = "石墨青 #35606E")
            Spacer(Modifier.height(Spacing.xs))
            GroupCard {
                Column(modifier = Modifier.padding(Spacing.lg)) {
                    SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                        ThemeMode.entries.forEachIndexed { idx, mode ->
                            SegmentedButton(
                                selected = state.config.themeMode == mode,
                                onClick = { onSetTheme(mode) },
                                shape = SegmentedButtonDefaults.itemShape(index = idx, count = ThemeMode.entries.size),
                            ) {
                                Text(mode.label)
                            }
                        }
                    }
                }
            }
        }

        // Project Information
        item {
            SectionHeader(title = "关于智语家 VoiceHome")
            Spacer(Modifier.height(Spacing.xs))
            GroupCard {
                GroupedListItem(
                    headline = "江南大学 · 自动化与智能科学学院",
                    supporting = "物联网工程 物联网2304 · 标量题 5 · 第 4-7 组（王坤、陈浩）",
                )
                GroupedListItem(
                    headline = "版本与技术栈",
                    supporting = "v2.0.0-lan · Kotlin + Jetpack Compose M3 · MySQL + Redis 7",
                    showTopDivider = true,
                )
            }
        }

        item { Spacer(Modifier.height(12.dp)) }
    }
}
