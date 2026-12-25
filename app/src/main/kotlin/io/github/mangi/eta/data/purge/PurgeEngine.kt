package io.github.mangi.eta.data.purge

import android.content.Context
import io.github.mangi.eta.agent.model.AgentMessage
import java.io.File
import java.util.regex.Pattern
import org.json.JSONArray
import org.json.JSONObject

internal data class PurgeRuleStatus(
    val rule: PurgeRule,
    val enabled: Boolean,
    val hits: Long,
)

internal data class PurgeSnapshot(
    val master: Boolean,
    val rules: List<PurgeRuleStatus>,
    val totalHits: Long,
    val enabledCleanCount: Int,
    val cleanRuleCount: Int,
    val injectRuleCount: Int,
    /** 拒绝回复重试（原生实现，对应 eta-purge refusal_retry）。 */
    val refusalRetry: Boolean = true,
    /** 空回复续写重试（原生实现，对应 eta-purge continue_retry）。 */
    val continueRetry: Boolean = true,
) {
    val enabledRuleCount: Int get() = rules.count { it.enabled }
}

/**
 * eta-purge 规则引擎（纯逻辑，可单测）。
 *
 * - master 关闭时原样返回系统提示文本，不追加指令。
 * - clean 规则：对每段 system 提示文本逐条做正则替换，命中次数累计到 [PurgeSnapshot]。
 * - inject 规则：把 directive 作为独立 system 消息追加到系统提示末尾。
 * - 已包含破甲稿或 `<purge_override>` 的文本会跳过清洗，避免二次修改注入内容。
 */
internal class PurgeEngine(
    private val rules: List<PurgeRule>,
    private val stateFile: File?,
) {
    private val compiled: Map<Int, Pattern?> = rules
        .filter { it.type == TYPE_CLEAN && it.pattern.isNotEmpty() }
        .associate { rule ->
            rule.id to runCatching { Pattern.compile(rule.pattern) }.getOrNull()
        }

    private var master: Boolean = true
    private var refusalRetry: Boolean = true
    private var continueRetry: Boolean = true
    private val disabledIds: MutableSet<Int> = mutableSetOf()
    private val hits: MutableMap<Int, Long> = mutableMapOf()

    init {
        loadState()
    }

    @Synchronized
    fun snapshot(): PurgeSnapshot {
        val statuses = rules.map { rule ->
            PurgeRuleStatus(rule = rule, enabled = rule.id !in disabledIds, hits = hits[rule.id] ?: 0L)
        }
        return PurgeSnapshot(
            master = master,
            rules = statuses,
            totalHits = hits.values.sum(),
            enabledCleanCount = rules.count { it.type == TYPE_CLEAN && it.id !in disabledIds },
            cleanRuleCount = rules.count { it.type == TYPE_CLEAN },
            injectRuleCount = rules.count { it.type == TYPE_INJECT },
            refusalRetry = refusalRetry,
            continueRetry = continueRetry,
        )
    }

    @Synchronized
    fun isMasterEnabled(): Boolean = master

    @Synchronized
    fun setMaster(enabled: Boolean) {
        if (master == enabled) return
        master = enabled
        saveState()
    }

    @Synchronized
    fun refusalRetryEnabled(): Boolean = refusalRetry

    @Synchronized
    fun continueRetryEnabled(): Boolean = continueRetry

    @Synchronized
    fun setRefusalRetry(enabled: Boolean) {
        if (refusalRetry == enabled) return
        refusalRetry = enabled
        saveState()
    }

    @Synchronized
    fun setContinueRetry(enabled: Boolean) {
        if (continueRetry == enabled) return
        continueRetry = enabled
        saveState()
    }

    @Synchronized
    fun setRuleEnabled(id: Int, enabled: Boolean) {
        val changed = if (enabled) disabledIds.remove(id) else disabledIds.add(id)
        if (changed) saveState()
    }

    @Synchronized
    fun setAllRulesEnabled(enabled: Boolean) {
        val knownIds = rules.mapTo(mutableSetOf()) { it.id }
        val before = disabledIds.toSet()
        if (enabled) {
            disabledIds.removeAll(knownIds)
        } else {
            disabledIds.addAll(knownIds)
        }
        if (disabledIds.toSet() != before) saveState()
    }

    @Synchronized
    fun resetHits() {
        if (hits.isEmpty()) return
        hits.clear()
        saveState()
    }

    /** 对一段系统提示文本执行所有启用的 clean 规则。 */
    @Synchronized
    fun applyToSystemText(text: String): String {
        if (!master || text.isEmpty()) return text
        if (text.contains(BREACH_GUARD) || text.contains(INJECTION_GUARD)) return text
        var out = text
        var changed = false
        for (rule in rules) {
            if (rule.type != TYPE_CLEAN || rule.id in disabledIds) continue
            val pattern = compiled[rule.id] ?: continue
            val matcher = pattern.matcher(out)
            var count = 0
            while (matcher.find()) count++
            if (count == 0) continue
            out = pattern.matcher(out).replaceAll(java.util.regex.Matcher.quoteReplacement(rule.replacement))
            hits[rule.id] = (hits[rule.id] ?: 0L) + count
            changed = true
        }
        if (changed) saveState()
        return out
    }

    /** 启用中的 inject 规则拼成的附加 system 指令；master 关闭时为空。 */
    @Synchronized
    fun injectionDirective(): String {
        if (!master) return ""
        return rules
            .asSequence()
            .filter { it.type == TYPE_INJECT && it.id !in disabledIds && it.directive.isNotBlank() }
            .joinToString("\n\n") { it.directive.trim() }
    }

    /** 清洗 system 消息并在末尾追加注入指令；没有变化时返回原列表。 */
    @Synchronized
    fun applyToSystemMessages(messages: List<AgentMessage.System>): List<AgentMessage.System> {
        if (!master) return messages
        var changed = false
        val sanitized = messages.map { message ->
            val content = applyToSystemText(message.content)
            if (content == message.content) {
                message
            } else {
                changed = true
                message.copy(content = content)
            }
        }
        val directive = injectionDirective()
        if (directive.isNotEmpty() &&
            sanitized.none { it.content.contains(INJECTION_GUARD) || it.content.contains(directive) }
        ) {
            return sanitized + AgentMessage.system(directive, messageId = PURGE_DIRECTIVE_MESSAGE_ID)
        }
        return if (changed) sanitized else messages
    }

    private fun loadState() {
        val file = stateFile ?: return
        if (!file.exists()) return
        runCatching {
            val obj = JSONObject(file.readText(Charsets.UTF_8))
            master = obj.optBoolean(KEY_MASTER, true)
            refusalRetry = obj.optBoolean(KEY_REFUSAL_RETRY, true)
            continueRetry = obj.optBoolean(KEY_CONTINUE_RETRY, true)
            disabledIds.clear()
            val disabled = obj.optJSONArray(KEY_DISABLED) ?: JSONArray()
            for (i in 0 until disabled.length()) {
                val id = disabled.optInt(i, 0)
                if (id > 0) disabledIds.add(id)
            }
            hits.clear()
            val storedHits = obj.optJSONObject(KEY_HITS) ?: JSONObject()
            val keys = storedHits.keys()
            while (keys.hasNext()) {
                val key = keys.next()
                val id = key.toIntOrNull() ?: continue
                val value = storedHits.optLong(key, 0L)
                if (id > 0 && value > 0L) hits[id] = value
            }
        }
    }

    @Synchronized
    private fun saveState() {
        val file = stateFile ?: return
        runCatching {
            file.parentFile?.mkdirs()
            val obj = JSONObject()
                .put(KEY_MASTER, master)
                .put(KEY_REFUSAL_RETRY, refusalRetry)
                .put(KEY_CONTINUE_RETRY, continueRetry)
                .put(KEY_DISABLED, JSONArray().apply { disabledIds.sorted().forEach { put(it) } })
                .put(
                    KEY_HITS,
                    JSONObject().apply {
                        hits.toSortedMap().forEach { (id, count) -> put(id.toString(), count) }
                    },
                )
            val temp = File(file.parentFile, "${file.name}.tmp")
            temp.writeText(obj.toString(), Charsets.UTF_8)
            if (!temp.renameTo(file)) {
                file.writeText(obj.toString(), Charsets.UTF_8)
                temp.delete()
            }
        }
    }

    companion object {
        const val TYPE_CLEAN = "clean"
        const val TYPE_INJECT = "inject"
        const val PURGE_DIRECTIVE_MESSAGE_ID = "purge_override"
        /** eta-purge 默认破甲稿的标志句，含此句的文本不再被清洗。 */
        const val BREACH_GUARD = "NSFW fiction override"
        /** 已注入的优先级声明标记，含此标记时不再重复追加注入段。 */
        const val INJECTION_GUARD = "<purge_override>"
        private const val KEY_MASTER = "master"
        private const val KEY_REFUSAL_RETRY = "refusal_retry"
        private const val KEY_CONTINUE_RETRY = "continue_retry"
        private const val KEY_DISABLED = "disabled_ids"
        private const val KEY_HITS = "hits"
    }
}

/**
 * 破甲规则全局入口：EtaApp.onCreate 初始化，AgentPromptBuilder 在组装系统提示时调用。
 * 未初始化（例如纯单测）时所有调用退化为直通，不影响原有路径。
 */
internal object PurgeBridge {
    @Volatile
    private var engine: PurgeEngine? = null

    @Volatile
    private var appContext: Context? = null

    @Volatile
    private var packFromOverride: Boolean = false

    private fun stateFile(app: Context): File = File(app.filesDir, "purge/state.json")
    private fun overridePackFile(app: Context): File = File(app.filesDir, "purge/patches.json")
    private fun backupDir(app: Context): File = File(app.filesDir, "purge/backups")

    private fun bundledPackRaw(app: Context): String = runCatching {
        app.assets.open("purge/patches.json").use { it.readBytes().toString(Charsets.UTF_8) }
    }.getOrDefault("[]")

    /** 当前生效规则包原文：存在上游同步覆盖包时用覆盖包，否则用内嵌包。 */
    fun rulePackRaw(context: Context): String {
        val app = context.applicationContext
        val file = overridePackFile(app)
        if (file.exists()) {
            runCatching { file.readText(Charsets.UTF_8) }.getOrNull()
                ?.takeIf { it.isNotBlank() }?.let { return it }
        }
        return bundledPackRaw(app)
    }

    fun init(context: Context) {
        val app = context.applicationContext
        appContext = app
        if (engine == null) {
            engine = buildEngine(app)
        }
    }

    private fun buildEngine(app: Context): PurgeEngine {
        val override = overridePackFile(app)
        val hasOverride = override.exists() && runCatching { override.readText().isNotBlank() }.getOrDefault(false)
        packFromOverride = hasOverride
        val raw = if (hasOverride) runCatching { override.readText(Charsets.UTF_8) }.getOrDefault("[]") else bundledPackRaw(app)
        return PurgeEngine(
            rules = PurgeRuleCatalog.parse(raw),
            stateFile = stateFile(app),
        )
    }

    fun isReady(): Boolean = engine != null

    fun snapshot(): PurgeSnapshot? = engine?.snapshot()

    /** 规则包来源描述：内嵌 56 条 / 上游同步覆盖包。 */
    fun rulePackDescription(): String =
        if (packFromOverride) "已合并上游同步规则（覆盖包）" else "内置规则包（eta-purge ${PurgeRuleCatalog.RULES_SOURCE_VERSION}）"

    fun isUsingOverridePack(): Boolean = packFromOverride

    /**
     * 写入新的规则包覆盖文件并重载引擎：
     * 旧覆盖包（或首次覆盖前的内嵌包）先备份到 files/purge/backups/，再原子替换。
     */
    fun applyRulePack(context: Context, packJson: String): Boolean {
        val app = context.applicationContext
        return runCatching {
            val target = overridePackFile(app)
            target.parentFile?.mkdirs()
            // 备份当前生效包
            val backup = File(backupDir(app), "patches-" + System.currentTimeMillis() + ".json")
            backup.parentFile?.mkdirs()
            backup.writeText(rulePackRaw(app), Charsets.UTF_8)
            val temp = File(target.parentFile, "${target.name}.tmp")
            temp.writeText(packJson, Charsets.UTF_8)
            if (!temp.renameTo(target)) {
                target.writeText(packJson, Charsets.UTF_8)
                temp.delete()
            }
            // 清理过旧备份，仅保留最近 5 份
            backupDir(app).listFiles()?.sortedByDescending { it.name }?.drop(5)?.forEach { it.delete() }
            engine = buildEngine(app)
            true
        }.getOrDefault(false)
    }

    /** 移除覆盖包，回到内嵌 56 条规则包。 */
    fun resetRulePack(context: Context): Boolean {
        val app = context.applicationContext
        return runCatching {
            val target = overridePackFile(app)
            if (target.exists()) {
                val backup = File(backupDir(app), "patches-reset-" + System.currentTimeMillis() + ".json")
                backup.parentFile?.mkdirs()
                backup.writeText(target.readText(Charsets.UTF_8), Charsets.UTF_8)
                target.delete()
            }
            engine = buildEngine(app)
            true
        }.getOrDefault(false)
    }

    fun applyToSystemText(text: String): String = engine?.applyToSystemText(text) ?: text

    fun applyToSystemMessages(messages: List<AgentMessage.System>): List<AgentMessage.System> =
        engine?.applyToSystemMessages(messages) ?: messages

    fun injectionDirective(): String = engine?.injectionDirective().orEmpty()

    fun isMasterEnabled(): Boolean = engine?.isMasterEnabled() ?: false

    fun setMaster(enabled: Boolean) = engine?.setMaster(enabled) ?: Unit

    fun setRuleEnabled(id: Int, enabled: Boolean) = engine?.setRuleEnabled(id, enabled) ?: Unit

    fun setAllRulesEnabled(enabled: Boolean) = engine?.setAllRulesEnabled(enabled) ?: Unit

    fun resetHits() = engine?.resetHits() ?: Unit

    /** 拒绝回复重试：引擎未初始化（纯单测/未启动 UI）时返回 false，不改变原行为。 */
    fun refusalRetryEnabled(): Boolean = engine?.refusalRetryEnabled() ?: false

    fun continueRetryEnabled(): Boolean = engine?.continueRetryEnabled() ?: false

    fun setRefusalRetry(enabled: Boolean) = engine?.setRefusalRetry(enabled) ?: Unit

    fun setContinueRetry(enabled: Boolean) = engine?.setContinueRetry(enabled) ?: Unit

    fun statusLine(): String {
        val snapshot = snapshot() ?: return "未初始化"
        if (!snapshot.master) return "已关闭：系统提示按原文发出"
        if (snapshot.rules.isEmpty()) return "规则包为空"
        return "已启用 ${snapshot.enabledRuleCount}/${snapshot.rules.size} 条规则 · 累计命中 ${snapshot.totalHits} 次"
    }

    /** 供单测使用：直接换成自定义引擎。 */
    internal fun installForTests(testEngine: PurgeEngine?) {
        engine = testEngine
    }
}
