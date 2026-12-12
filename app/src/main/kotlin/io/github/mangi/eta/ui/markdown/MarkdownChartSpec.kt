package io.github.mangi.eta.ui.markdown

import androidx.compose.runtime.Immutable
import org.json.JSONArray
import org.json.JSONObject

/**
 * 图表数据协议：模型在 ```chart 代码块里输出 JSON，前端按 [kind] 自绘。
 *
 * 支持的形状（尽量宽松，缺字段就退化）：
 *
 * ```json
 * {"type":"line","title":"月度活跃","labels":["1月","2月"],
 *  "series":[{"name":"Eta","values":[12,30]}]}
 * ```
 *
 * - `type`：line / bar / donut，缺省 line
 * - `labels`：横轴标签；donut 时是各扇区名
 * - `series`：多系列；也允许直接给 `values` 当作单系列
 */
@Immutable
internal data class ChartSpec(
    val kind: Kind,
    val title: String?,
    val labels: List<String>,
    val series: List<Series>,
) {
    enum class Kind { LINE, BAR, DONUT }

    @Immutable
    data class Series(val name: String?, val values: List<Float>)

    /** 所有系列里的最大值，用来定 Y 轴；全 0 时返回 1 避免除零。 */
    val maxValue: Float
        get() = series.flatMap { it.values }.maxOrNull()?.takeIf { it > 0f } ?: 1f

    val minValue: Float
        get() = series.flatMap { it.values }.minOrNull()?.coerceAtMost(0f) ?: 0f

    val pointCount: Int
        get() = series.maxOfOrNull { it.values.size } ?: 0
}

internal object ChartSpecParser {

    fun parse(json: String): ChartSpec? = runCatching {
        val root = JSONObject(json.trim())
        val kind = when (root.optString("type").lowercase()) {
            "bar", "column" -> ChartSpec.Kind.BAR
            "donut", "pie", "ring" -> ChartSpec.Kind.DONUT
            else -> ChartSpec.Kind.LINE
        }
        val labels = root.optJSONArray("labels").toStringList()
        val parsedSeries = root.optJSONArray("series").toSeries()
            .ifEmpty { root.optJSONArray("values").toValues()?.let { listOf(ChartSpec.Series(null, it)) }.orEmpty() }
        val series = if (kind == ChartSpec.Kind.DONUT) {
            parsedSeries.map { it.copy(values = it.values.filter { value -> value > 0f }) }
                .filter { it.values.isNotEmpty() }
        } else parsedSeries
        if (series.isEmpty()) return null
        val points = series.maxOfOrNull { it.values.size } ?: 0
        if (points == 0) return null
        ChartSpec(
            kind = kind,
            title = root.optString("title").takeIf { it.isNotBlank() },
            labels = labels,
            series = series,
        )
    }.getOrNull()

    private fun JSONArray?.toStringList(): List<String> {
        if (this == null) return emptyList()
        return (0 until length()).map { optString(it).orEmpty() }
    }

    private fun JSONArray?.toValues(): List<Float>? {
        if (this == null) return null
        val out = (0 until length()).mapNotNull { i -> optDouble(i, Double.NaN).takeIf { it.isFinite() && it <= Float.MAX_VALUE && it >= -Float.MAX_VALUE }?.toFloat() }
        return out.ifEmpty { null }
    }

    private fun JSONArray?.toSeries(): List<ChartSpec.Series> {
        if (this == null) return emptyList()
        return (0 until length()).mapNotNull { i ->
            val item = optJSONObject(i) ?: return@mapNotNull null
            val values = item.optJSONArray("values").toValues() ?: return@mapNotNull null
            ChartSpec.Series(item.optString("name").takeIf { it.isNotBlank() }, values)
        }
    }
}
