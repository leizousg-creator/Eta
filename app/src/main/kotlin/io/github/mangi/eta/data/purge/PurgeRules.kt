package io.github.mangi.eta.data.purge

import org.json.JSONArray

/**
 * eta-purge 的单条注入/清洗规则。
 *
 * 规则包以 `assets/purge/patches.json` 形式内嵌在 APK 中（56 条：55 条 clean + 1 条 inject），
 * 文本来源与字段含义保持与 eta-purge 一致，便于后续对比升级。
 */
internal data class PurgeRule(
    val id: Int,
    val key: String,
    val group: String,
    val name: String,
    val desc: String,
    /** clean：对系统提示做正则替换；inject：作为独立 system 消息追加到提示词末尾。 */
    val type: String,
    val pattern: String = "",
    val replacement: String = "",
    val directive: String = "",
)

internal object PurgeRuleCatalog {
    /** 当前内嵌规则包对应的 eta-purge 上游版本，仅用于状态展示。 */
    const val RULES_SOURCE_VERSION = "1.8.1"

    fun parse(rawJson: String): List<PurgeRule> = runCatching {
        val array = JSONArray(rawJson)
        buildList {
            for (index in 0 until array.length()) {
                val obj = array.optJSONObject(index) ?: continue
                val id = obj.optInt("id", 0)
                if (id <= 0) continue
                val name = obj.optString("name").trim()
                if (name.isEmpty()) continue
                add(
                    PurgeRule(
                        id = id,
                        key = obj.optString("key"),
                        group = obj.optString("group").ifBlank { "其他" },
                        name = name,
                        desc = obj.optString("desc"),
                        type = obj.optString("type", "clean").ifBlank { "clean" },
                        pattern = obj.optString("pattern"),
                        replacement = obj.optString("replacement"),
                        directive = obj.optString("directive"),
                    ),
                )
            }
        }.sortedBy { it.id }
    }.getOrDefault(emptyList())
}
