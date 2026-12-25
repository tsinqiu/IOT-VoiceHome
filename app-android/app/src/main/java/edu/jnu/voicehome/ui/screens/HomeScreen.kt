package edu.jnu.voicehome.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Air
import androidx.compose.material.icons.outlined.Blinds
import androidx.compose.material.icons.outlined.Home
import androidx.compose.material.icons.outlined.Lightbulb
import androidx.compose.material.icons.outlined.NightsStay
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Sensors
import androidx.compose.material.icons.outlined.Thermostat
import androidx.compose.material.icons.outlined.WbSunny
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import edu.jnu.voicehome.designsys.ControlShape
import edu.jnu.voicehome.designsys.GroupCard
import edu.jnu.voicehome.designsys.GroupedListItem
import edu.jnu.voicehome.designsys.LocalExtraColors
import edu.jnu.voicehome.designsys.LocalLayers
import edu.jnu.voicehome.designsys.SectionHeader
import edu.jnu.voicehome.designsys.Spacing
import edu.jnu.voicehome.designsys.StatusPill
import edu.jnu.voicehome.designsys.TonalIconTile
import edu.jnu.voicehome.designsys.VoiceHomeSwitch
import edu.jnu.voicehome.ui.VoiceHomeUiState

@Composable
fun HomeScreen(
    state: VoiceHomeUiState,
    onAction: (String) -> Unit,
    onRefresh: () -> Unit,
    onOpenSettings: () -> Unit,
) {
    val extras = LocalExtraColors.current
    val layers = LocalLayers.current
    val st = state.status.state
    val sensor = state.status.sensor
    val cal = state.status.calibration
    val storage = state.status.storage
    val shadow = state.status.shadow

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(horizontal = Spacing.lg, vertical = Spacing.md),
        verticalArrangement = Arrangement.spacedBy(Spacing.md),
    ) {
        // Header block (Nodyssey clean top title + live gateway pill)
        item {
            Row(
                modifier = Modifier.fillMaxWidth().padding(top = Spacing.xs),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "智语家 VoiceHome",
                        style = MaterialTheme.typography.headlineSmall,
                        color = MaterialTheme.colorScheme.onBackground,
                    )
                    Spacer(Modifier.height(3.dp))
                    Text(
                        text = "网关 ${state.config.host}:${state.config.port}",
                        style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    StatusPill(
                        text = if (state.connected) "在线 · v${shadow.version}" else "未连接",
                        containerColor = if (state.connected) extras.successContainer else extras.warningContainer,
                        contentColor = if (state.connected) extras.onSuccessContainer else extras.onWarningContainer,
                        dotColor = if (state.connected) extras.success else extras.warning,
                        onClick = onOpenSettings,
                    )
                    IconButton(onClick = onRefresh) {
                        Icon(
                            imageVector = Icons.Outlined.Refresh,
                            contentDescription = "刷新状态",
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }

        // Disconnected banner if needed
        if (!state.connected) {
            item {
                Surface(
                    shape = MaterialTheme.shapes.large,
                    color = extras.warningContainer,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = Spacing.lg, vertical = Spacing.md),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "尚未连接至树莓派 5 局域网网关",
                                style = MaterialTheme.typography.titleSmall,
                                color = extras.onWarningContainer,
                            )
                            Spacer(Modifier.height(2.dp))
                            Text(
                                text = state.errorText ?: "请在「设置」中输入局域网 IP 与访问令牌",
                                style = MaterialTheme.typography.bodySmall,
                                color = extras.onWarningContainer.copy(alpha = 0.85f),
                            )
                        }
                        Spacer(Modifier.width(Spacing.sm))
                        FilledTonalButton(onClick = onOpenSettings, shape = ControlShape) {
                            Text("去配置")
                        }
                    }
                }
            }
        }

        // Scene Linkage Cards
        item {
            val sceneLabel = when (st.scene) {
                "home" -> "当前：回家模式"
                "away" -> "当前：离家模式"
                else -> "当前：待机"
            }
            SectionHeader(title = "一键场景联动", trailing = sceneLabel)
            Spacer(Modifier.height(Spacing.xs))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(Spacing.md),
            ) {
                SceneHeroCard(
                    title = "回家模式",
                    subtitle = "开灯 · 风扇 8s · 开窗帘",
                    icon = Icons.Outlined.Home,
                    active = st.scene == "home",
                    onClick = { onAction("home") },
                    modifier = Modifier.weight(1f),
                )
                SceneHeroCard(
                    title = "离家模式",
                    subtitle = "全关 · 60s 冷却防抢控",
                    icon = Icons.Outlined.NightsStay,
                    active = st.scene == "away",
                    onClick = { onAction("away") },
                    modifier = Modifier.weight(1f),
                )
            }
        }

        // Environment summary strip
        item {
            SectionHeader(title = "环境传感快照", trailing = "ADS1115 I²C · 2s")
            Spacer(Modifier.height(Spacing.xs))
            GroupCard {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = Spacing.md, vertical = 14.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    EnvStatColumn(
                        icon = Icons.Outlined.WbSunny,
                        label = "光照强度",
                        primary = cal.lightPct?.let { "${String.format("%.1f", it)}%" } ?: "—",
                        secondary = sensor.lightV?.let { "${String.format("%.2f", it)} V" } ?: "A0",
                        modifier = Modifier.weight(1f),
                    )
                    EnvStatColumn(
                        icon = Icons.Outlined.Thermostat,
                        label = "环境温度",
                        primary = cal.tempC?.let { "${String.format("%.1f", it)} ℃" } ?: "—",
                        secondary = sensor.thermistorV?.let { "${String.format("%.2f", it)} V" } ?: "A1",
                        modifier = Modifier.weight(1f),
                    )
                    EnvStatColumn(
                        icon = Icons.Outlined.Sensors,
                        label = "槽型红外",
                        primary = when (sensor.slotBlocked) {
                            true -> "遮挡"
                            false -> "畅通"
                            null -> "—"
                        },
                        secondary = if (sensor.slotBlocked == true) "BLOCKED" else "CLEAR",
                        modifier = Modifier.weight(1f),
                    )
                }
            }
        }

        // Single Device Controls in a single flush Nodyssey GroupCard
        item {
            SectionHeader(title = "单设备控制与影子状态", trailing = "来源标记 mobile_app")
            Spacer(Modifier.height(Spacing.xs))
            GroupCard {
                GroupedListItem(
                    headline = "客厅灯 (LED)",
                    supporting = if (st.light) "BCM17 推挽输出 · 已开启" else "BCM17 推挽输出 · 已关闭",
                    showTopDivider = false,
                    leading = {
                        TonalIconTile(icon = Icons.Outlined.Lightbulb, active = st.light)
                    },
                    trailing = {
                        VoiceHomeSwitch(checked = st.light, enabled = state.pendingAction == null)
                    },
                    onClick = { onAction(if (st.light) "light_off" else "light_on") },
                    isSwitchRow = true,
                )

                GroupedListItem(
                    headline = "直流风扇 (TB6612)",
                    supporting = if (st.fan) "PWM 驱动运行中 · 8 s 自动超时保护" else "待机中 · 单次上限 8 s 防堵转",
                    showTopDivider = true,
                    dividerInset = 68.dp,
                    leading = {
                        TonalIconTile(icon = Icons.Outlined.Air, active = st.fan)
                    },
                    trailing = {
                        VoiceHomeSwitch(checked = st.fan, enabled = state.pendingAction == null)
                    },
                    onClick = { onAction(if (st.fan) "fan_off" else "fan_on") },
                    isSwitchRow = true,
                )

                val curtainText = when (st.curtain) {
                    "open" -> "SG90 舵机 · 当前已打开（脉宽已释放）"
                    "closed" -> "SG90 舵机 · 当前已关闭（脉宽已释放）"
                    else -> "SG90 舵机 · 位置未初始化"
                }
                GroupedListItem(
                    headline = "模拟窗帘 (SG90)",
                    supporting = curtainText,
                    showTopDivider = true,
                    dividerInset = 68.dp,
                    leading = {
                        TonalIconTile(icon = Icons.Outlined.Blinds, active = st.curtain == "open")
                    },
                    trailing = {
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            if (st.curtain == "open") {
                                FilledTonalButton(
                                    onClick = { onAction("curtain_open") },
                                    shape = ControlShape,
                                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                                ) { Text("开", style = MaterialTheme.typography.labelMedium) }
                            } else {
                                OutlinedButton(
                                    onClick = { onAction("curtain_open") },
                                    shape = ControlShape,
                                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                                ) { Text("开", style = MaterialTheme.typography.labelMedium) }
                            }
                            if (st.curtain == "closed") {
                                FilledTonalButton(
                                    onClick = { onAction("curtain_closed") },
                                    shape = ControlShape,
                                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                                ) { Text("关", style = MaterialTheme.typography.labelMedium) }
                            } else {
                                OutlinedButton(
                                    onClick = { onAction("curtain_closed") },
                                    shape = ControlShape,
                                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                                ) { Text("关", style = MaterialTheme.typography.labelMedium) }
                            }
                        }
                    },
                )
            }
        }

        // Edge Storage & Infrastructure Status Strip
        item {
            SectionHeader(title = "树莓派边缘栈状态", trailing = state.rttMs?.let { "LAN ${it} ms" })
            Spacer(Modifier.height(Spacing.xs))
            Surface(
                shape = MaterialTheme.shapes.large,
                color = layers.card,
                border = BorderStroke(0.75.dp, layers.cardBorder),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = Spacing.md, vertical = Spacing.md),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    StatusPill(
                        text = if (storage.mysqlOk) "MySQL 5表" else "MySQL 待连",
                        containerColor = if (storage.mysqlOk) extras.successContainer else MaterialTheme.colorScheme.surfaceContainerHigh,
                        contentColor = if (storage.mysqlOk) extras.onSuccessContainer else MaterialTheme.colorScheme.onSurfaceVariant,
                        dotColor = if (storage.mysqlOk) extras.success else MaterialTheme.colorScheme.outline,
                    )
                    StatusPill(
                        text = if (storage.redisOk) "Redis 7 (${storage.redisKeys}键)" else "Redis 待连",
                        containerColor = if (storage.redisOk) extras.successContainer else MaterialTheme.colorScheme.surfaceContainerHigh,
                        contentColor = if (storage.redisOk) extras.onSuccessContainer else MaterialTheme.colorScheme.onSurfaceVariant,
                        dotColor = if (storage.redisOk) extras.success else MaterialTheme.colorScheme.outline,
                    )
                    StatusPill(
                        text = if (shadow.mqttConnected) "MQTT 在线" else "MQTT 本地",
                        containerColor = MaterialTheme.colorScheme.secondaryContainer,
                        contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                    )
                }
            }
        }

        item { Spacer(Modifier.height(12.dp)) }
    }
}

@Composable
private fun SceneHeroCard(
    title: String,
    subtitle: String,
    icon: ImageVector,
    active: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val layers = LocalLayers.current
    val bg = if (active) MaterialTheme.colorScheme.primaryContainer else layers.card
    val fg = if (active) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurface
    val subFg = if (active) MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.78f) else MaterialTheme.colorScheme.onSurfaceVariant
    val border = if (active) BorderStroke(1.2.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.5f)) else BorderStroke(0.75.dp, layers.cardBorder)

    Surface(
        onClick = onClick,
        modifier = modifier,
        shape = RoundedCornerShape(18.dp),
        color = bg,
        border = border,
        shadowElevation = if (active) 1.dp else 0.5.dp,
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = if (active) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(26.dp),
            )
            Spacer(Modifier.height(12.dp))
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium,
                color = fg,
            )
            Spacer(Modifier.height(3.dp))
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = subFg,
                maxLines = 2,
            )
        }
    }
}

@Composable
private fun EnvStatColumn(
    icon: ImageVector,
    label: String,
    primary: String,
    secondary: String,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.primary,
            modifier = Modifier.size(20.dp),
        )
        Spacer(Modifier.height(6.dp))
        Text(
            text = primary,
            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
            color = MaterialTheme.colorScheme.onSurface,
        )
        Spacer(Modifier.height(2.dp))
        Text(
            text = "$label · $secondary",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}
