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
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Air
import androidx.compose.material.icons.outlined.Lightbulb
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import edu.jnu.voicehome.data.NtcHelper
import edu.jnu.voicehome.data.RuleConfig
import edu.jnu.voicehome.designsys.ControlShape
import edu.jnu.voicehome.designsys.GroupCard
import edu.jnu.voicehome.designsys.GroupedListItem
import edu.jnu.voicehome.designsys.LocalExtraColors
import edu.jnu.voicehome.designsys.SectionHeader
import edu.jnu.voicehome.designsys.SensorSparklineCanvas
import edu.jnu.voicehome.designsys.Spacing
import edu.jnu.voicehome.designsys.StatusPill
import edu.jnu.voicehome.designsys.TonalIconTile
import edu.jnu.voicehome.designsys.VoiceHomeSwitch
import edu.jnu.voicehome.ui.VoiceHomeUiState

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MonitorRulesScreen(
    state: VoiceHomeUiState,
    onUpdateDark: ((RuleConfig) -> RuleConfig) -> Unit,
    onUpdateHot: ((RuleConfig) -> RuleConfig) -> Unit,
    onSaveRules: () -> Unit,
) {
    val extras = LocalExtraColors.current
    val darkCool = state.status.cooldowns["dark"] ?: 0
    val hotCool = state.status.cooldowns["hot"] ?: 0
    val storage = state.status.storage

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(horizontal = Spacing.lg, vertical = Spacing.md),
        verticalArrangement = Arrangement.spacedBy(Spacing.md),
    ) {
        item {
            Column(modifier = Modifier.padding(top = Spacing.xs)) {
                Text(
                    text = "环境监控与自动化",
                    style = MaterialTheme.typography.headlineSmall,
                    color = MaterialTheme.colorScheme.onBackground,
                )
                Spacer(Modifier.height(3.dp))
                Text(
                    text = "0.10 V 迟滞防抖 · 手动/语音/App 关设备触发 60 s 冷却防抢控",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }

        // Live Dual-Channel Sensor Curve Card
        item {
            SectionHeader(
                title = "ADS1115 双通道实时电压曲线",
                trailing = "MySQL 累计 ${storage.telemetryRows} 条",
            )
            Spacer(Modifier.height(Spacing.xs))
            GroupCard {
                Column(modifier = Modifier.padding(Spacing.lg)) {
                    SensorSparklineCanvas(
                        points = state.status.telemetry,
                        darkThreshold = if (state.darkRuleDraft.enabled) state.darkRuleDraft.threshold else null,
                        hotThreshold = if (state.hotRuleDraft.enabled) state.hotRuleDraft.threshold else null,
                    )
                }
            }
        }

        // Rule 1: Dark auto-light
        item {
            SectionHeader(
                title = "规则 dark · 暗光自动开灯",
                trailing = if (darkCool > 0) "手动冷却 ${darkCool}s" else "迟滞 ±0.10 V",
            )
            Spacer(Modifier.height(Spacing.xs))
            RuleEditorCard(
                headline = "启用暗光自动开灯",
                supporting = "监测光敏电阻 ADS1115 A0 分压 → 触发开客厅灯",
                icon = Icons.Outlined.Lightbulb,
                rule = state.darkRuleDraft,
                cooldownSeconds = darkCool,
                helperValue = "相对亮度参考：约 ${String.format("%.0f", ((3.3 - state.darkRuleDraft.threshold) / 3.3 * 100.0).coerceIn(0.0, 100.0))}%",
                onUpdate = onUpdateDark,
            )
        }

        // Rule 2: Hot auto-fan
        item {
            SectionHeader(
                title = "规则 hot · 高温自动启风扇",
                trailing = if (hotCool > 0) "手动冷却 ${hotCool}s" else "8 s 超时保护",
            )
            Spacer(Modifier.height(Spacing.xs))
            val estTemp = NtcHelper.voltageToTempC(state.hotRuleDraft.threshold)
            val tempHint = estTemp?.let { "NTC B=3950 对应估算温度：约 ${String.format("%.1f", it)} ℃" } ?: "NTC 分压阈值"
            RuleEditorCard(
                headline = "启用高温自动启风扇",
                supporting = "监测 NTC 热敏电阻 ADS1115 A1 分压 → 触发启风扇",
                icon = Icons.Outlined.Air,
                rule = state.hotRuleDraft,
                cooldownSeconds = hotCool,
                helperValue = tempHint,
                onUpdate = onUpdateHot,
            )
        }

        // Save Action Button
        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (state.rulesDirty) {
                    StatusPill(
                        text = "有未保存更改",
                        containerColor = extras.warningContainer,
                        contentColor = extras.onWarningContainer,
                    )
                } else {
                    StatusPill(
                        text = "已与树莓派同步",
                        containerColor = extras.successContainer,
                        contentColor = extras.onSuccessContainer,
                    )
                }
                Button(
                    onClick = onSaveRules,
                    shape = ControlShape,
                    contentPadding = PaddingValues(horizontal = 20.dp, vertical = 10.dp),
                ) {
                    Text("保存至 MySQL + Redis")
                }
            }
        }

        item { Spacer(Modifier.height(12.dp)) }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun RuleEditorCard(
    headline: String,
    supporting: String,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    rule: RuleConfig,
    cooldownSeconds: Int,
    helperValue: String,
    onUpdate: ((RuleConfig) -> RuleConfig) -> Unit,
) {
    val extras = LocalExtraColors.current
    GroupCard {
        GroupedListItem(
            headline = headline,
            supporting = supporting,
            showTopDivider = false,
            leading = { TonalIconTile(icon = icon, active = rule.enabled) },
            trailing = { VoiceHomeSwitch(checked = rule.enabled) },
            onClick = { onUpdate { it.copy(enabled = !it.enabled) } },
            isSwitchRow = true,
        )

        Column(modifier = Modifier.padding(start = Spacing.lg, end = Spacing.lg, bottom = Spacing.lg, top = 4.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "触发方向",
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                SingleChoiceSegmentedButtonRow {
                    SegmentedButton(
                        selected = rule.above,
                        onClick = { onUpdate { it.copy(above = true) } },
                        shape = SegmentedButtonDefaults.itemShape(index = 0, count = 2),
                    ) { Text("高于阈值") }
                    SegmentedButton(
                        selected = !rule.above,
                        onClick = { onUpdate { it.copy(above = false) } },
                        shape = SegmentedButtonDefaults.itemShape(index = 1, count = 2),
                    ) { Text("低于阈值") }
                }
            }

            Spacer(Modifier.height(10.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "阈值电压",
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    text = "${String.format("%.2f", rule.threshold)} V",
                    style = MaterialTheme.typography.titleMedium.copy(
                        fontFamily = FontFamily.Monospace,
                        fontWeight = FontWeight.Bold,
                    ),
                    color = MaterialTheme.colorScheme.primary,
                )
            }

            Slider(
                value = rule.threshold.toFloat().coerceIn(0.10f, 3.20f),
                onValueChange = { v ->
                    val rounded = (v * 100).toInt() / 100.0
                    onUpdate { it.copy(threshold = rounded) }
                },
                valueRange = 0.10f..3.20f,
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = helperValue,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (cooldownSeconds > 0) {
                    StatusPill(
                        text = "冷却 ${cooldownSeconds}s",
                        containerColor = extras.warningContainer,
                        contentColor = extras.onWarningContainer,
                    )
                }
            }
        }
    }
}
