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
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import edu.jnu.voicehome.data.ActionEvent
import edu.jnu.voicehome.designsys.GroupCard
import edu.jnu.voicehome.designsys.GroupedListItem
import edu.jnu.voicehome.designsys.LocalExtraColors
import edu.jnu.voicehome.designsys.SectionHeader
import edu.jnu.voicehome.designsys.Spacing
import edu.jnu.voicehome.designsys.StatusPill
import edu.jnu.voicehome.ui.VoiceHomeUiState

private val SOURCE_FILTERS = listOf(
    "all" to "全部",
    "peacego_offline" to "离线语音",
    "mobile_app" to "手机 App",
    "web" to "Web 看板",
    "mqtt" to "MQTT",
    "rule" to "自动规则",
    "timeout" to "超时保护",
)

private val ACTION_LABELS = mapOf(
    "home" to "回家模式",
    "away" to "离家模式",
    "light_on" to "打开客厅灯",
    "light_off" to "关闭客厅灯",
    "fan_on" to "启动直流风扇",
    "fan_off" to "停止直流风扇",
    "curtain_open" to "打开模拟窗帘",
    "curtain_closed" to "关闭模拟窗帘",
    "boot" to "系统启动复位",
)

private val SOURCE_LABELS = mapOf(
    "peacego_offline" to "离线语音",
    "peacego" to "语音助手",
    "mobile_app" to "手机 App",
    "web" to "Web 看板",
    "mqtt" to "MQTT",
    "timeout" to "8s 超时",
    "system" to "系统",
    "rule:dark" to "规则:暗光",
    "rule:hot" to "规则:高温",
)

@Composable
fun LogsScreen(
    state: VoiceHomeUiState,
    onSelectSource: (String) -> Unit,
) {
    val total = state.status.storage.actionRows

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(vertical = Spacing.md),
        verticalArrangement = Arrangement.spacedBy(Spacing.md),
    ) {
        item {
            Column(modifier = Modifier.padding(horizontal = Spacing.lg, vertical = Spacing.xs)) {
                Text(
                    text = "多源控制审计",
                    style = MaterialTheme.typography.headlineSmall,
                    color = MaterialTheme.colorScheme.onBackground,
                )
                Spacer(Modifier.height(3.dp))
                Text(
                    text = "MySQL action_logs 持久化 · 累计记录 $total 条",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }

        // Nodyssey-style horizontal scrollable pill filter strip
        item {
            LazyRow(
                contentPadding = PaddingValues(horizontal = Spacing.lg),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                items(SOURCE_FILTERS) { (key, label) ->
                    val selected = state.selectedSource == key
                    FilterChip(
                        selected = selected,
                        onClick = { onSelectSource(key) },
                        label = { Text(label, style = MaterialTheme.typography.labelMedium) },
                        shape = RoundedCornerShape(999.dp),
                        colors = FilterChipDefaults.filterChipColors(
                            selectedContainerColor = MaterialTheme.colorScheme.primary,
                            selectedLabelColor = MaterialTheme.colorScheme.onPrimary,
                        ),
                    )
                }
            }
        }

        item {
            Column(modifier = Modifier.padding(horizontal = Spacing.lg)) {
                SectionHeader(
                    title = "最近执行记录",
                    trailing = "显示 ${state.events.size} 条",
                )
                Spacer(Modifier.height(Spacing.xs))
                GroupCard {
                    if (state.events.isEmpty()) {
                        GroupedListItem(
                            headline = "暂无匹配的操作记录",
                            supporting = "切换来源筛选条件或先执行一次设备控制指令",
                        )
                    } else {
                        state.events.forEachIndexed { idx, ev ->
                            EventRow(ev = ev, showTopDivider = idx > 0)
                        }
                    }
                }
            }
        }

        item { Spacer(Modifier.height(12.dp)) }
    }
}

@Composable
private fun EventRow(ev: ActionEvent, showTopDivider: Boolean) {
    val extras = LocalExtraColors.current
    val (bg, fg) = when {
        ev.source == "peacego_offline" || ev.source == "peacego" ->
            MaterialTheme.colorScheme.primaryContainer to MaterialTheme.colorScheme.onPrimaryContainer
        ev.source == "mobile_app" ->
            MaterialTheme.colorScheme.tertiaryContainer to MaterialTheme.colorScheme.onTertiaryContainer
        ev.source == "web" ->
            extras.successContainer to extras.onSuccessContainer
        ev.source.startsWith("rule:") ->
            extras.warningContainer to extras.onWarningContainer
        !ev.ok ->
            MaterialTheme.colorScheme.errorContainer to MaterialTheme.colorScheme.onErrorContainer
        else ->
            MaterialTheme.colorScheme.surfaceContainerHigh to MaterialTheme.colorScheme.onSurfaceVariant
    }

    val actText = ACTION_LABELS[ev.action] ?: ev.action
    val curtainLabel = when (ev.state.curtain) {
        "open" -> "开"
        "closed" -> "关"
        else -> "未知"
    }
    val snapshot = "灯:${if (ev.state.light) "开" else "关"} · 风扇:${if (ev.state.fan) "开" else "关"} · 窗帘:$curtainLabel"
    val msText = if (ev.latencyMs > 0.0) " · ${String.format("%.1f", ev.latencyMs)} ms" else ""

    GroupedListItem(
        headline = "#${ev.id}  $actText",
        supporting = "${ev.at}$msText\n$snapshot",
        showTopDivider = showTopDivider,
        dividerInset = 16.dp,
        trailing = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                StatusPill(
                    text = SOURCE_LABELS[ev.source] ?: ev.source,
                    containerColor = bg,
                    contentColor = fg,
                )
            }
        },
    )
}
