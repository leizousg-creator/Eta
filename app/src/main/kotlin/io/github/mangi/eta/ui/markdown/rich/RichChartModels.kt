package io.github.mangi.eta.ui.markdown.rich

import androidx.compose.runtime.Immutable
import kotlinx.serialization.Serializable

@Serializable
internal enum class ChartKind {
    Bar,
    Line,
    Donut,
}

@Immutable
@Serializable
internal data class ChartDataPoint(
    val label: String,
    val value: Float,
    val colorHex: String? = null,
)

@Immutable
@Serializable
internal data class ChartSeries(
    val name: String,
    val values: List<Float>,
    val colorHex: String? = null,
)

@Immutable
@Serializable
internal data class ChartBlockSpec(
    val kind: ChartKind,
    val title: String? = null,
    val subtitle: String? = null,
    val unit: String? = null,
    val labels: List<String> = emptyList(),
    val series: List<ChartSeries> = emptyList(),
    val slices: List<ChartDataPoint> = emptyList(),
)

