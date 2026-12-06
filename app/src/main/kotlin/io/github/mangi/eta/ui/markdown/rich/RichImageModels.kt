package io.github.mangi.eta.ui.markdown.rich

import androidx.compose.runtime.Immutable
import org.json.JSONArray
import org.json.JSONObject

/**
 * 图片网格的数据契约。
 *
 * 模型在 ```image / ```gallery 代码块里输出 JSON：
 *
 * ```json
 * {"title":"参考图","items":[{"url":"https://…","caption":"正面","aspectRatio":1.5}]}
 * ```
 *
 * 也接受简写：`{"images":["https://…","https://…"]}`。
 */
@Immutable
internal data class ImageGridItemSpec(
    val url: String,
    val caption: String?,
    val aspectRatio: Float?,
)

@Immutable
internal data class ImageGridSpec(
    val title: String?,
    val items: List<ImageGridItemSpec>,
)

internal object ImageGridParser {

    fun parse(json: String): ImageGridSpec? = runCatching {
        val root = JSONObject(json.trim())
        val items = root.optJSONArray("items").toItems()
            .ifEmpty { root.optJSONArray("images").toStringItems() }
            .ifEmpty { root.optJSONArray("urls").toStringItems() }
        if (items.isEmpty()) return null
        ImageGridSpec(
            title = root.optString("title").trim().takeIf { it.isNotEmpty() },
            items = items,
        )
    }.getOrNull()

    private fun JSONArray?.toItems(): List<ImageGridItemSpec> {
        if (this == null) return emptyList()
        return (0 until length()).mapNotNull { i ->
            when (val item = opt(i)) {
                is JSONObject -> {
                    val url = item.optString("url").trim().ifEmpty { item.optString("src").trim() }
                    if (url.isEmpty()) return@mapNotNull null
                    ImageGridItemSpec(
                        url = url,
                        caption = item.optString("caption").trim()
                            .ifEmpty { item.optString("alt").trim() }
                            .takeIf { it.isNotEmpty() },
                        aspectRatio = item.optDouble("aspectRatio", Double.NaN)
                            .takeIf { !it.isNaN() && it > 0 }
                            ?.toFloat(),
                    )
                }
                is String -> item.trim().takeIf { it.isNotEmpty() }?.let { ImageGridItemSpec(it, null, null) }
                else -> null
            }
        }
    }

    private fun JSONArray?.toStringItems(): List<ImageGridItemSpec> {
        if (this == null) return emptyList()
        return (0 until length()).mapNotNull { i ->
            optString(i).trim().takeIf { it.isNotEmpty() }?.let { ImageGridItemSpec(it, null, null) }
        }
    }
}
