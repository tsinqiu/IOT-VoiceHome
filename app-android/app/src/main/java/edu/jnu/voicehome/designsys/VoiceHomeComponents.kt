package edu.jnu.voicehome.designsys

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import edu.jnu.voicehome.data.TelemetryPoint

/**
 * 分组标题：轻盈层叠卡片上方的克制小标题
 */
@Composable
fun SectionHeader(
    title: String,
    modifier: Modifier = Modifier,
    trailing: String? = null,
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = Spacing.sm, vertical = Spacing.xs),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = title,
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (trailing != null) {
            Text(
                text = trailing,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

/**
 * Nodyssey 风格 GroupCard：外圆角 16.dp，内部平铺行由 1.dp 内缩发丝线分隔
 */
@Composable
fun GroupCard(
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit,
) {
    val layers = LocalLayers.current
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.large,
        color = layers.card,
        border = BorderStroke(0.75.dp, layers.cardBorder),
        shadowElevation = 0.5.dp,
    ) {
        Column(content = content)
    }
}

/**
 * GroupCard 内的一行：支持点击、开关、Leading 图标块与对齐发丝分割线
 */
@Composable
fun GroupedListItem(
    headline: String,
    modifier: Modifier = Modifier,
    supporting: String? = null,
    showTopDivider: Boolean = false,
    dividerInset: Dp = 16.dp,
    leading: (@Composable () -> Unit)? = null,
    trailing: (@Composable () -> Unit)? = null,
    onClick: (() -> Unit)? = null,
    isSwitchRow: Boolean = false,
) {
    val layers = LocalLayers.current
    Column(modifier = modifier.fillMaxWidth()) {
        if (showTopDivider) {
            HorizontalDivider(
                modifier = Modifier.padding(start = dividerInset),
                thickness = 0.75.dp,
                color = layers.divider,
            )
        }
        val rowMod = if (onClick != null) {
            Modifier
                .fillMaxWidth()
                .clickable(
                    role = if (isSwitchRow) Role.Switch else Role.Button,
                    onClick = onClick,
                )
        } else {
            Modifier.fillMaxWidth()
        }
        Row(
            modifier = rowMod.padding(horizontal = Spacing.lg, vertical = 13.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (leading != null) {
                leading()
                Spacer(Modifier.width(Spacing.md))
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = headline,
                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (!supporting.isNullOrBlank()) {
                    Spacer(Modifier.height(2.dp))
                    Text(
                        text = supporting,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            if (trailing != null) {
                Spacer(Modifier.width(Spacing.sm))
                trailing()
            }
        }
    }
}

/**
 * Nodyssey 风格图标块（40.dp，14.dp ControlShape）
 */
@Composable
fun TonalIconTile(
    icon: ImageVector,
    active: Boolean = false,
    activeContainer: Color = MaterialTheme.colorScheme.primaryContainer,
    activeTint: Color = MaterialTheme.colorScheme.onPrimaryContainer,
) {
    val bg = if (active) activeContainer else MaterialTheme.colorScheme.surfaceContainerHigh
    val fg = if (active) activeTint else MaterialTheme.colorScheme.onSurfaceVariant
    Box(
        modifier = Modifier
            .size(40.dp)
            .clip(ControlShape)
            .background(bg),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = fg,
            modifier = Modifier.size(21.dp),
        )
    }
}

/**
 * Nodyssey 风格开关：开启时滑块内嵌对勾图标，点击整行触发
 */
@Composable
fun VoiceHomeSwitch(
    checked: Boolean,
    enabled: Boolean = true,
) {
    Switch(
        checked = checked,
        onCheckedChange = null,
        enabled = enabled,
        thumbContent = if (checked) {
            {
                Icon(
                    imageVector = Icons.Default.Check,
                    contentDescription = null,
                    modifier = Modifier.size(SwitchDefaults.IconSize),
                )
            }
        } else {
            null
        },
    )
}

/**
 * 胶囊状态标签（支持绿/琥珀/品牌/中性语义色）
 */
@Composable
fun StatusPill(
    text: String,
    containerColor: Color,
    contentColor: Color,
    modifier: Modifier = Modifier,
    dotColor: Color? = null,
    onClick: (() -> Unit)? = null,
) {
    val mod = if (onClick != null) {
        modifier
            .clip(RoundedCornerShape(999.dp))
            .clickable(onClick = onClick)
    } else {
        modifier
    }
    Surface(
        modifier = mod,
        shape = RoundedCornerShape(999.dp),
        color = containerColor,
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            if (dotColor != null) {
                Box(
                    modifier = Modifier
                        .size(7.dp)
                        .clip(CircleShape)
                        .background(dotColor),
                )
            }
            Text(
                text = text,
                style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                color = contentColor,
                maxLines = 1,
            )
        }
    }
}

/**
 * 原生 Compose Canvas 实时双通道传感电压曲线（0 - 3.3V，含阈值参考线）
 */
@Composable
fun SensorSparklineCanvas(
    points: List<TelemetryPoint>,
    darkThreshold: Double?,
    hotThreshold: Double?,
    modifier: Modifier = Modifier,
) {
    val layers = LocalLayers.current
    val gridColor = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f)
    val lightColor = layers.chartLight
    val tempColor = layers.chartTemp

    Column(modifier = modifier.fillMaxWidth()) {
        if (points.size < 2) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(144.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = "等待树莓派 ADS1115 采样点累积（每 2 s 写入 Redis Ring）…",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        } else {
            Canvas(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(148.dp)
                    .padding(vertical = 4.dp),
            ) {
                val padTop = 8.dp.toPx()
                val padBottom = 8.dp.toPx()
                val chartH = size.height - padTop - padBottom
                val chartW = size.width

                fun yForVoltage(v: Double): Float {
                    val clamped = v.coerceIn(0.0, 3.3)
                    return padTop + ((1.0 - clamped / 3.3) * chartH).toFloat()
                }

                // Horizontal grid lines (0V, 1.65V, 3.3V)
                val dashGrid = PathEffect.dashPathEffect(floatArrayOf(8f, 8f), 0f)
                listOf(0.0, 1.1, 2.2, 3.3).forEach { v ->
                    val y = yForVoltage(v)
                    drawLine(
                        color = gridColor,
                        start = Offset(0f, y),
                        end = Offset(chartW, y),
                        strokeWidth = 1.dp.toPx(),
                        pathEffect = dashGrid,
                    )
                }

                // Optional threshold guide lines
                val dashThr = PathEffect.dashPathEffect(floatArrayOf(12f, 6f), 0f)
                if (darkThreshold != null) {
                    val y = yForVoltage(darkThreshold)
                    drawLine(
                        color = lightColor.copy(alpha = 0.45f),
                        start = Offset(0f, y),
                        end = Offset(chartW, y),
                        strokeWidth = 1.2.dp.toPx(),
                        pathEffect = dashThr,
                    )
                }
                if (hotThreshold != null) {
                    val y = yForVoltage(hotThreshold)
                    drawLine(
                        color = tempColor.copy(alpha = 0.45f),
                        start = Offset(0f, y),
                        end = Offset(chartW, y),
                        strokeWidth = 1.2.dp.toPx(),
                        pathEffect = dashThr,
                    )
                }

                val stepX = chartW / (points.size - 1).coerceAtLeast(1)
                val lightPath = Path()
                val tempPath = Path()
                points.forEachIndexed { idx, pt ->
                    val x = idx * stepX
                    val yL = yForVoltage(pt.lightV)
                    val yT = yForVoltage(pt.thermistorV)
                    if (idx == 0) {
                        lightPath.moveTo(x, yL)
                        tempPath.moveTo(x, yT)
                    } else {
                        lightPath.lineTo(x, yL)
                        tempPath.lineTo(x, yT)
                    }
                }

                drawPath(
                    path = lightPath,
                    color = lightColor,
                    style = Stroke(width = 2.6.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round),
                )
                drawPath(
                    path = tempPath,
                    color = tempColor,
                    style = Stroke(width = 2.6.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round),
                )

                // Highlight latest points
                val last = points.last()
                drawCircle(color = lightColor, radius = 4.dp.toPx(), center = Offset(chartW, yForVoltage(last.lightV)))
                drawCircle(color = tempColor, radius = 4.dp.toPx(), center = Offset(chartW, yForVoltage(last.thermistorV)))
            }
        }
        Spacer(Modifier.height(4.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                LegendDot("光敏 A0 (V)", lightColor)
                LegendDot("热敏 A1 (V)", tempColor)
            }
            Text(
                text = "量程 0.0 – 3.3 V",
                style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun LegendDot(label: String, color: Color) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
        Box(modifier = Modifier.size(8.dp).clip(CircleShape).background(color))
        Text(text = label, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}
