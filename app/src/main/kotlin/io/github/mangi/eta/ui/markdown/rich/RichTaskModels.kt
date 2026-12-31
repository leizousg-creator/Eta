package io.github.mangi.eta.ui.markdown.rich

import androidx.compose.runtime.Immutable
import org.json.JSONArray
import org.json.JSONObject

/**
 * 任务状态卡的数据契约（参考 eta-flat 的 RichBlockModels，按我们的 JSON 解析风格重写）。
 *
 * 模型在 ```task / eta-task / eta-status 代码块里输出 JSON，字段尽量宽容：
 *
 * ```json
 * {"title":"整理相册","status":"running","progress":0.4,
 *  "steps":[{"title":"扫描文件","state":"completed"},{"title":"去重","state":"running"}]}
 * ```
 */
@Immutable
internal enum class TaskStepState { Pending, Running, Completed, Failed }

@Immutable
internal data class TaskStepSpec(
    val title: String,
    val detail: String? = null,
    val state: TaskStepState,
)

@Immutable
internal data class TaskStatusSpec(
    val title: String,
    val summary: String? = null,
    val status: TaskStepState = TaskStepState.Running,
    val progress: Float? = null,
    val steps: List<TaskStepSpec>,
)

internal object TaskStatusParser {

    fun parse(json: String): TaskStatusSpec? = runCatching {
        val root = JSONObject(json.trim())
        val title = firstNonBlank(root, "title", "name", "task") ?: return null
        val steps = firstArray(root, "steps", "tasks", "items", "subtasks", "stages").toSteps()
        TaskStatusSpec(
            title = title,
            summary = firstNonBlank(root, "summary", "description", "detail"),
            status = parseState(firstNonBlank(root, "status", "state"), TaskStepState.Running),
            progress = root.optDouble("progress", Double.NaN)
                .takeIf { !it.isNaN() }
                ?.let { if (it > 1.0) (it / 100.0).toFloat() else it.toFloat() }
                ?.coerceIn(0f, 1f),
            steps = steps,
        )
    }.getOrNull()

    private fun firstNonBlank(obj: JSONObject, vararg keys: String): String? {
        for (key in keys) {
            val value = obj.optString(key).trim()
            if (value.isNotEmpty()) return value
        }
        return null
    }

    private fun firstArray(obj: JSONObject, vararg keys: String): JSONArray? {
        for (key in keys) {
            obj.optJSONArray(key)?.let { if (it.length() > 0) return it }
        }
        return null
    }

    private fun JSONArray?.toSteps(): List<TaskStepSpec> {
        if (this == null) return emptyList()
        return (0 until length()).mapNotNull { i ->
            when (val item = opt(i)) {
                is JSONObject -> {
                    val title = firstNonBlank(item, "title", "name", "label", "task")
                        ?: return@mapNotNull null
                    TaskStepSpec(
                        title = title,
                        detail = firstNonBlank(item, "detail", "description", "summary"),
                        state = parseState(firstNonBlank(item, "state", "status"), TaskStepState.Pending),
                    )
                }
                is String -> item.takeIf { it.isNotBlank() }
                    ?.let { TaskStepSpec(it, null, TaskStepState.Pending) }
                else -> null
            }
        }
    }

    private fun parseState(raw: String?, fallback: TaskStepState): TaskStepState =
        when (raw?.trim()?.lowercase()) {
            "pending", "queued", "todo", "waiting", "idle" -> TaskStepState.Pending
            "running", "doing", "in_progress", "active", "started" -> TaskStepState.Running
            "completed", "done", "success", "finished", "ok" -> TaskStepState.Completed
            "failed", "error", "cancelled", "canceled", "stopped" -> TaskStepState.Failed
            else -> fallback
        }
}
