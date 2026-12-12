package io.github.mangi.eta.ui.markdown.rich

import androidx.compose.runtime.Immutable
import org.json.JSONArray
import org.json.JSONObject

/**
 * 交互表单的数据契约（参考 eta-flat 的 InteractiveUiSpec）。
 *
 * 模型在 ```form / eta-ui 代码块里输出 JSON：
 *
 * ```json
 * {"title":"选个方案","submitLabel":"就这样","controls":[
 *   {"id":"plan","kind":"radio","label":"方案","required":true,
 *    "options":[{"value":"a","label":"方案 A"},{"value":"b","label":"方案 B"}]},
 *   {"id":"note","kind":"text","label":"补充说明","multiline":true}
 * ]}
 * ```
 */
@Immutable
internal enum class UiControlKind { Radio, Checkbox, TextInput, Slider }

@Immutable
internal data class UiOptionSpec(val value: String, val label: String)

@Immutable
internal data class UiControlSpec(
    val id: String,
    val kind: UiControlKind,
    val label: String,
    val description: String?,
    val required: Boolean,
    val options: List<UiOptionSpec>,
    val placeholder: String?,
    val multiline: Boolean,
    val defaultValue: String?,
    val defaultValues: List<String>,
    val min: Float,
    val max: Float,
    val unit: String?,
)

@Immutable
internal data class InteractiveUiSpec(
    val id: String?,
    val title: String,
    val description: String?,
    val submitLabel: String?,
    val controls: List<UiControlSpec>,
)

internal object RichFormParser {

    fun parse(json: String): InteractiveUiSpec? = runCatching {
        val root = JSONObject(json.trim())
        val controls = (root.optJSONArray("controls") ?: root.optJSONArray("fields") ?: root.optJSONArray("items"))
            .toControls()
        if (controls.isEmpty()) return null
        InteractiveUiSpec(
            id = root.optString("id").trim().takeIf { it.isNotEmpty() },
            title = root.optString("title").trim().ifEmpty { "请填写" },
            description = root.optString("description").trim().takeIf { it.isNotEmpty() },
            submitLabel = root.optString("submitLabel").trim().takeIf { it.isNotEmpty() },
            controls = controls,
        )
    }.getOrNull()

    private fun JSONArray?.toControls(): List<UiControlSpec> {
        if (this == null) return emptyList()
        return (0 until length()).mapNotNull { i ->
            val item = optJSONObject(i) ?: return@mapNotNull null
            val id = item.optString("id").trim().ifEmpty { "field_$i" }
            val label = item.optString("label").trim().ifEmpty { id }
            val kind = when (item.optString("kind").trim().lowercase()) {
                "radio", "segmented", "single", "choice" -> UiControlKind.Radio
                "checkbox", "multi", "multiple" -> UiControlKind.Checkbox
                "slider", "range" -> UiControlKind.Slider
                else -> UiControlKind.TextInput
            }
            UiControlSpec(
                id = id,
                kind = kind,
                label = label,
                description = item.optString("description").trim().takeIf { it.isNotEmpty() },
                required = item.optBoolean("required", false),
                options = item.optJSONArray("options").toOptions(),
                placeholder = item.optString("placeholder").trim().takeIf { it.isNotEmpty() },
                multiline = item.optBoolean("multiline", false),
                defaultValue = item.optString("defaultValue").trim().takeIf { it.isNotEmpty() },
                defaultValues = item.optJSONArray("defaultValues").toStringList(),
                min = item.optDouble("min", 0.0).toFloat().takeIf { it.isFinite() } ?: 0f,
                max = item.optDouble("max", 100.0).toFloat().takeIf { it.isFinite() } ?: 100f,
                unit = item.optString("unit").trim().takeIf { it.isNotEmpty() },
            )
        }
    }

    private fun JSONArray?.toOptions(): List<UiOptionSpec> {
        if (this == null) return emptyList()
        return (0 until length()).mapNotNull { i ->
            when (val item = opt(i)) {
                is JSONObject -> {
                    val value = item.optString("value").trim()
                    val label = item.optString("label").trim().ifEmpty { value }
                    if (value.isEmpty()) null else UiOptionSpec(value, label)
                }
                is String -> item.takeIf { it.isNotBlank() }?.let { UiOptionSpec(it, it) }
                else -> null
            }
        }
    }

    private fun JSONArray?.toStringList(): List<String> {
        if (this == null) return emptyList()
        return (0 until length()).mapNotNull { optString(it).takeIf(String::isNotBlank) }
    }

    /**
     * 把用户填的内容整理成一条可直接发送的用户可读消息。
     *
     * 内部存储保留 raw value；此处把 radio/checkbox 映射成选项的 label（找不到 label 时退回 value），
     * checkbox 答案为 JSON 数组字符串。全空答案输出仅标题行，让发送侧自行拦截空提交。
     */
    fun formatSubmission(spec: InteractiveUiSpec, answers: Map<String, String>): String {
        val lines = buildList {
            spec.controls.forEach { control ->
                val answer = answers[control.id].orEmpty()
                if (answer.isBlank()) return@forEach
                val display = when (control.kind) {
                    UiControlKind.Radio ->
                        control.options.firstOrNull { it.value == answer }?.label ?: answer
                    UiControlKind.Checkbox ->
                        RichFormAnswers.checkboxValues(answer).joinToString("、") { v ->
                            control.options.firstOrNull { it.value == v }?.label ?: v
                        }
                    UiControlKind.TextInput, UiControlKind.Slider -> answer
                }
                if (display.isNotBlank()) add("- ${control.label}：$display")
            }
        }
        return buildString {
            append("【").append(spec.title).append("】")
            lines.forEach { append('\n').append(it) }
        }
    }
}
