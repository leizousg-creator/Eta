package io.github.mangi.eta.ui.markdown.rich

import java.util.concurrent.ConcurrentHashMap
import org.json.JSONObject
import kotlin.math.roundToInt

/**
 * 表单提交宿主：由聊天会话作用域通过 CompositionLocal 注入，替代旧的全局 RichFormSubmitBus。
 *
 * 旧总线是进程级单例 + "同一时刻只有一个前台会话"假设，A/B 双会话会串台、离屏后仍是 stale 回调。
 * 宿主实例按会话组合创建，离开会话（组合销毁）即 [deactivate]，之后一律拒绝提交；
 * 每个宿主持有独立的 [FormSubmissionRepository]，天然做到切会话隔离。
 *
 * 语义边界：[submit] 返回 true 只表示同步发送入口成功接收（accepted），
 * 不承诺服务端已送达、也不承诺跨进程冷启动的精确一次。
 */
internal class RichFormSubmitHost(
    val conversationId: String?,
    private val canSubmitNow: () -> Boolean,
    private val send: (String) -> Boolean,
    val repository: FormSubmissionRepository = FormSubmissionRepository(),
) {
    @Volatile
    private var active = true

    /** 组合销毁（离开会话）时调用；此后宿主拒绝一切提交。 */
    fun deactivate() {
        active = false
    }

    fun isActive(): Boolean = active

    /** null 表示可以提交；否则返回用户可读的拒绝原因。 */
    fun rejectionReason(): String? = when {
        !active -> "此表单所属会话已关闭，无法提交"
        conversationId.isNullOrBlank() -> "当前没有有效的聊天会话，无法提交表单"
        !canSubmitNow() -> "正在生成回复或编辑消息，请等当前操作结束后再提交"
        else -> null
    }

    /**
     * 提交文本。send 抛异常或显式返回 false 都按未受理处理（保留答案、可重试），
     * 只有显式 accepted（true）才算提交成功。
     */
    fun submit(text: String): Boolean {
        if (rejectionReason() != null) return false
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return false
        return try {
            send(trimmed)
        } catch (_: Exception) {
            false
        }
    }
}

/** 表单卡所在组合读取的会话作用域宿主；null（非聊天展示）意味着禁止提交。 */
internal val LocalRichFormSubmitHost = androidx.compose.runtime.compositionLocalOf<RichFormSubmitHost?> { null }

/**
 * 会话作用域的表单状态仓库（纯内存）：按稳定键保存填写内容与提交状态，
 * Lazy 列表滚出屏幕再滚回不丢，切会话由独立宿主实例天然隔离。
 * 不持久化到磁盘：不声称跨进程冷启动恢复，也不保证跨冷启动精确一次。
 */
internal class FormSubmissionRepository {

    internal data class Record(val answersJson: String?, val submitted: Boolean)

    private val records = ConcurrentHashMap<String, Record>()

    fun record(key: String): Record? = records[key]

    fun answersJson(key: String): String? = records[key]?.answersJson

    fun saveAnswers(key: String, answersJson: String) {
        records.compute(key) { _, old ->
            if (old?.submitted == true) old else Record(answersJson = answersJson, submitted = false)
        }
    }

    /** 只有提交显式受理后才调用；同时锁定最终答案快照。 */
    fun markSubmitted(key: String, answersJson: String) {
        records.compute(key) { _, _ -> Record(answersJson = answersJson, submitted = true) }
    }
}

/** 表单卡稳定键：会话 + 消息 + 块(id 或 offset) + 表单指纹，与文档卡草稿键同构。 */
internal object FormSubmissionKeys {

    fun stableKey(
        conversationId: String?,
        messageId: String?,
        blockId: String?,
        blockOffset: Int,
        specFingerprint: String,
    ): String? {
        if (conversationId.isNullOrBlank() || messageId.isNullOrBlank() || specFingerprint.isBlank()) return null
        val blockPart = blockId?.takeIf { it.isNotBlank() }?.let { "id:${encodePart(it)}" } ?: "off:$blockOffset"
        return "form|conv=${encodePart(conversationId)}|msg=${encodePart(messageId)}|blk=$blockPart|fp=${encodePart(specFingerprint)}"
    }

    private fun encodePart(value: String): String = "${value.length}:$value"

    // 结构化数组保留字段边界：选项值含 , = | 等字符时也不会拼出相同指纹。
    fun fingerprint(spec: InteractiveUiSpec): String = DocumentDraftKeys.fingerprint(
        org.json.JSONArray().apply {
            put(spec.id ?: JSONObject.NULL)
            put(spec.title)
            put(spec.description ?: JSONObject.NULL)
            put(spec.submitLabel ?: JSONObject.NULL)
            put(org.json.JSONArray().apply {
                spec.controls.forEach { c ->
                    put(org.json.JSONArray().apply {
                        put(c.id); put(c.kind.name); put(c.label)
                        put(c.description ?: JSONObject.NULL)
                        put(c.required); put(c.multiline)
                        put(org.json.JSONArray().apply {
                            c.options.forEach { put(org.json.JSONArray(listOf(it.value, it.label))) }
                        })
                        put(c.defaultValue ?: JSONObject.NULL)
                        put(org.json.JSONArray(c.defaultValues))
                        put(c.placeholder ?: JSONObject.NULL); put(c.unit ?: JSONObject.NULL)
                        put(c.min.toString()); put(c.max.toString())
                    })
                }
            })
        }.toString()
    )
}

/** 提交前的纯判定逻辑，独立于 Compose 以便单测。 */
internal object FormSubmissionGate {

    sealed class Decision {
        /** 同一表单已提交过，重复点击去重。 */
        object Deduped : Decision()

        /** 拒绝提交，reason 为用户可读原因。 */
        data class Rejected(val reason: String) : Decision()

        /** 允许调用 host.submit。 */
        object Proceed : Decision()
    }

    fun evaluate(host: RichFormSubmitHost?, alreadySubmitted: Boolean): Decision = when {
        alreadySubmitted -> Decision.Deduped
        host == null -> Decision.Rejected("当前不在聊天会话中，无法提交表单")
        else -> host.rejectionReason()?.let { Decision.Rejected(it) } ?: Decision.Proceed
    }
}

/**
 * 表单答案的内部存储与初始化。
 *
 * 内部一律存 raw value；checkbox 用 JSON 数组字符串（如 `["a","b"]`）而不是逗号分隔，
 * 避免 option value 本身含逗号时被错误拆分。对外展示（formatSubmission）才映射成用户可读 label。
 */
internal object RichFormAnswers {

    fun encode(answers: Map<String, String>): String {
        val root = JSONObject()
        answers.forEach { (id, value) -> root.put(id, value) }
        return root.toString()
    }

    fun decode(json: String?): Map<String, String> {
        if (json.isNullOrBlank()) return emptyMap()
        return runCatching {
            val root = JSONObject(json)
            val map = linkedMapOf<String, String>()
            root.keys().forEach { key -> map[key] = root.optString(key) }
            map
        }.getOrDefault(emptyMap())
    }

    /** checkbox 答案（JSON 数组字符串）拆成 value 列表；解析失败退回逗号分隔兼容。 */
    fun checkboxValues(answer: String?): List<String> {
        if (answer.isNullOrBlank()) return emptyList()
        return runCatching {
            val array = org.json.JSONArray(answer)
            (0 until array.length()).mapNotNull { array.optString(it).takeIf(String::isNotEmpty) }
        }.getOrElse {
            answer.split(',').map { it.trim() }.filter { it.isNotEmpty() }
        }
    }

    fun encodeCheckbox(values: Set<String>): String =
        org.json.JSONArray(values.toList()).toString()

    /** 按控件默认值初始化答案；invalid 默认值一律忽略（radio 不在选项内、slider 非有限数值等）。 */
    fun initial(spec: InteractiveUiSpec): Map<String, String> = buildMap {
        spec.controls.forEach { control ->
            when (control.kind) {
                UiControlKind.Checkbox -> {
                    val valid = control.defaultValues.filter { v -> control.options.any { it.value == v } }
                    if (valid.isNotEmpty()) put(control.id, encodeCheckbox(valid.toSet()))
                }
                UiControlKind.Radio -> {
                    val def = control.defaultValue?.trim().orEmpty()
                    if (def.isNotEmpty() && control.options.any { it.value == def }) put(control.id, def)
                }
                UiControlKind.Slider -> {
                    val min = control.min
                    val max = control.max.takeIf { it > min } ?: (min + 100f)
                    val def = control.defaultValue?.toFloatOrNull()?.takeIf { it.isFinite() } ?: min
                    put(control.id, def.coerceIn(min, max).roundToInt().toString())
                }
                UiControlKind.TextInput -> {
                    if (!control.defaultValue.isNullOrBlank()) put(control.id, control.defaultValue!!)
                }
            }
        }
    }

    /** 必填与合法性校验；返回第一条用户可读错误，null 表示通过。 */
    fun validationError(spec: InteractiveUiSpec, answers: Map<String, String>): String? {
        spec.controls.forEach { control ->
            val answer = answers[control.id].orEmpty()
            when (control.kind) {
                UiControlKind.Radio -> {
                    if (control.required && answer.isBlank()) return "「${control.label}」还没选"
                    if (answer.isNotBlank() && control.options.isNotEmpty() && control.options.none { it.value == answer }) {
                        return "「${control.label}」的选择无效，请重新选择"
                    }
                }
                UiControlKind.Checkbox -> {
                    if (control.required && checkboxValues(answer).isEmpty()) return "「${control.label}」至少勾选一项"
                    if (control.options.isNotEmpty() && checkboxValues(answer).any { v -> control.options.none { it.value == v } }) {
                        return "「${control.label}」的勾选项无效，请重新选择"
                    }
                }
                UiControlKind.Slider -> {
                    if (control.required && answer.isBlank()) return "「${control.label}」还没填"
                    if (answer.isNotBlank()) {
                        val value = answer.toFloatOrNull()
                        val max = control.max.takeIf { it > control.min } ?: (control.min + 100f)
                        if (value == null || !value.isFinite() || value !in control.min..max) {
                            return "「${control.label}」的数值无效，请重新调整"
                        }
                    }
                }
                UiControlKind.TextInput -> {
                    if (control.required && answer.isBlank()) return "「${control.label}」还没填"
                }
            }
        }
        return null
    }
}
