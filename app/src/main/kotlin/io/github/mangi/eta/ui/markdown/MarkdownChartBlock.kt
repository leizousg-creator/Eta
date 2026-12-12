package io.github.mangi.eta.ui.markdown

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme

/** 图表配色，按系列顺序取；超出后循环。 */
private val ChartPalette = listOf(
    Color(0xFF4285F4),
    Color(0xFF34A853),
    Color(0xFFFBBC04),
    Color(0xFFEA4335),
    Color(0xFF9C27B0),
    Color(0xFF00ACC1),
)

/**
 * 图表块：模型给 JSON，这里用 Canvas 自绘折线 / 柱状 / 环形。
 * 解析失败时退回展示原始代码块，内容不丢。
 */
@Composable
internal fun MarkdownChartBlock(block: MarkdownChart, scope: MarkdownRenderScope) {
    val style = scope.style
    val spec = block.spec
    if (spec == null) {
        MarkdownCodeBlockFallback(block, scope)
        return
    }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(style.codeBackground)
            .border(0.5.dp, style.subtleBorderColor, RoundedCornerShape(12.dp)),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 34.dp)
                .background(style.codeHeaderBackground)
                .padding(horizontal = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = spec.title ?: when (spec.kind) {
                    ChartSpec.Kind.LINE -> "折线图"
                    ChartSpec.Kind.BAR -> "柱状图"
                    ChartSpec.Kind.DONUT -> "环形图"
                },
                style = MiuixTheme.textStyles.footnote2.copy(
                    fontSize = 11.5.sp,
                    fontWeight = FontWeight.Medium,
                ),
                color = style.secondaryColor,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(0.5.dp)
                .background(style.subtleBorderColor),
        )
        when (spec.kind) {
            ChartSpec.Kind.DONUT -> DonutChart(spec, style, Modifier.fillMaxWidth().height(220.dp))
            ChartSpec.Kind.LINE, ChartSpec.Kind.BAR ->
                AxisChart(spec, style, Modifier.fillMaxWidth().height(240.dp))
        }
        if (spec.series.size > 1 || spec.kind == ChartSpec.Kind.DONUT) {
            Legend(spec, style)
        }
    }
}

@Composable
private fun MarkdownCodeBlockFallback(block: MarkdownChart, scope: MarkdownRenderScope) {
    // 解析失败：把原文摊开，至少让人看到模型给了什么，不至于白屏。
    val style = scope.style
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(style.codeBackground)
            .border(0.5.dp, style.subtleBorderColor, RoundedCornerShape(12.dp))
            .padding(12.dp),
    ) {
        Text(
            text = "图表数据解析失败，下面是原始内容",
            style = MiuixTheme.textStyles.footnote2.copy(fontSize = 11.sp),
            color = style.secondaryColor,
        )
        Spacer(Modifier.height(6.dp))
        Text(
            text = block.rawSource,
            style = TextStyle(fontFamily = FontFamily.Monospace, fontSize = 11.sp),
            color = style.secondaryColor,
        )
    }
}

@Composable
private fun Legend(spec: ChartSpec, style: MarkdownStyle) {
    val names = if (spec.kind == ChartSpec.Kind.DONUT) spec.labels else spec.series.map { it.name ?: "系列" }
    if (names.isEmpty()) return
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 14.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        names.take(6).forEachIndexed { index, name ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    modifier = Modifier
                        .size(8.dp)
                        .clip(RoundedCornerShape(4.dp))
                        .background(ChartPalette[index % ChartPalette.size]),
                )
                Spacer(Modifier.width(5.dp))
                Text(
                    text = name,
                    style = MiuixTheme.textStyles.footnote2.copy(fontSize = 11.sp),
                    color = style.secondaryColor,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@Composable
private fun AxisChart(spec: ChartSpec, style: MarkdownStyle, modifier: Modifier) {
    val measurer = rememberTextMeasurer()
    val axisColor = style.subtleBorderColor
    val labelStyle = TextStyle(fontSize = 9.sp, color = style.secondaryColor)
    Canvas(modifier = modifier.padding(horizontal = 10.dp, vertical = 10.dp)) {
        val leftPad = 34.dp.toPx()
        val bottomPad = 18.dp.toPx()
        val topPad = 8.dp.toPx()
        val plotWidth = size.width - leftPad
        val plotHeight = size.height - bottomPad - topPad
        if (plotWidth <= 0f || plotHeight <= 0f) return@Canvas

        val maxValue = spec.maxValue
        val minValue = spec.minValue
        val span = (maxValue - minValue).takeIf { it > 0f } ?: 1f
        fun yFor(value: Float): Float =
            topPad + plotHeight * (1f - ((value - minValue) / span)).coerceIn(0f, 1f)

        // 横向网格 + Y 轴刻度
        val gridLines = 4
        repeat(gridLines + 1) { i ->
            val value = minValue + span * i / gridLines
            val y = yFor(value)
            drawLine(
                color = axisColor.copy(alpha = 0.5f),
                start = Offset(leftPad, y),
                end = Offset(size.width, y),
                strokeWidth = 1f,
            )
            val label = measurer.measure(formatAxisValue(value), labelStyle)
            drawText(
                textLayoutResult = label,
                topLeft = Offset(
                    x = (leftPad - label.size.width - 4.dp.toPx()).coerceAtLeast(0f),
                    y = y - label.size.height / 2f,
                ),
            )
        }

        val points = spec.pointCount
        val step = if (points > 1) plotWidth / (points - 1) else plotWidth
        fun xFor(index: Int): Float = leftPad + step * index

        when (spec.kind) {
            ChartSpec.Kind.BAR -> {
                val groupWidth = plotWidth / points.coerceAtLeast(1)
                val barWidth = (groupWidth * 0.6f / spec.series.size.coerceAtLeast(1)).coerceAtLeast(2f)
                val zeroY = yFor(0f)
                spec.series.forEachIndexed { seriesIndex, series ->
                    series.values.forEachIndexed { index, value ->
                        val x = leftPad + groupWidth * index + groupWidth * 0.2f + barWidth * seriesIndex
                        val valueY = yFor(value)
                        val top = minOf(valueY, zeroY)
                        val height = kotlin.math.abs(valueY - zeroY)
                        if (height > 0f) {
                            drawRect(
                                color = ChartPalette[seriesIndex % ChartPalette.size],
                                topLeft = Offset(x, top),
                                size = Size(barWidth, height),
                            )
                        }
                    }
                }
            }
            else -> {
                spec.series.forEachIndexed { seriesIndex, series ->
                    if (series.values.size < 2) {
                        series.values.forEachIndexed { index, value ->
                            drawCircle(
                                color = ChartPalette[seriesIndex % ChartPalette.size],
                                radius = 3.dp.toPx(),
                                center = Offset(xFor(index), yFor(value)),
                            )
                        }
                    } else {
                        val path = Path()
                        series.values.forEachIndexed { index, value ->
                            val x = xFor(index)
                            val y = yFor(value)
                            if (index == 0) path.moveTo(x, y) else path.lineTo(x, y)
                        }
                        drawPath(
                            path = path,
                            color = ChartPalette[seriesIndex % ChartPalette.size],
                            style = Stroke(width = 2.dp.toPx()),
                        )
                        series.values.forEachIndexed { index, value ->
                            drawCircle(
                                color = ChartPalette[seriesIndex % ChartPalette.size],
                                radius = 2.5.dp.toPx(),
                                center = Offset(xFor(index), yFor(value)),
                            )
                        }
                    }
                }
            }
        }

        // X 轴标签（最多 6 个，避免挤在一起）
        val labelCount = minOf(spec.labels.size, points)
        if (labelCount > 0) {
            val stride = ((labelCount + 5) / 6).coerceAtLeast(1)
            spec.labels.take(labelCount).forEachIndexed { index, label ->
                if (index % stride != 0) return@forEachIndexed
                val measured = measurer.measure(label, labelStyle)
                val x = leftPad + step * index - measured.size.width / 2f
                drawText(
                    textLayoutResult = measured,
                    topLeft = Offset(
                        x = x.coerceIn(leftPad, (size.width - measured.size.width).coerceAtLeast(leftPad)),
                        y = size.height - bottomPad + 3.dp.toPx(),
                    ),
                )
            }
        }
    }
}

@Composable
private fun DonutChart(spec: ChartSpec, style: MarkdownStyle, modifier: Modifier) {
    val measurer = rememberTextMeasurer()
    val labelStyle = TextStyle(fontSize = 10.sp, color = style.secondaryColor)
    Canvas(modifier = modifier.padding(12.dp)) {
        val values = spec.series.firstOrNull()?.values.orEmpty()
        val total = values.sum().takeIf { it > 0f } ?: return@Canvas
        val diameter = size.minDimension
        val stroke = diameter * 0.22f
        val topLeft = Offset((size.width - diameter) / 2f + stroke / 2f, (size.height - diameter) / 2f + stroke / 2f)
        val arcSize = Size(diameter - stroke, diameter - stroke)
        var start = -90f
        values.forEachIndexed { index, value ->
            val sweep = 360f * (value / total)
            drawArc(
                color = ChartPalette[index % ChartPalette.size],
                startAngle = start,
                sweepAngle = sweep - 1.5f,
                useCenter = false,
                topLeft = topLeft,
                size = arcSize,
                style = Stroke(width = stroke),
            )
            start += sweep
        }
        val center = measurer.measure(formatAxisValue(total), labelStyle.copy(fontSize = 13.sp))
        drawText(
            textLayoutResult = center,
            topLeft = Offset(
                x = (size.width - center.size.width) / 2f,
                y = (size.height - center.size.height) / 2f,
            ),
        )
    }
}

/** 轴刻度用的紧凑数字：整数直接显示，小数保留一位。 */
private fun formatAxisValue(value: Float): String =
    if (value == value.toInt().toFloat()) value.toInt().toString() else String.format("%.1f", value)
