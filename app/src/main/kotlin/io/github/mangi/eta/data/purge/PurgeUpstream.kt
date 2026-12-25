package io.github.mangi.eta.data.purge

import android.content.Context
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale
import org.json.JSONArray
import org.json.JSONObject

/** 上游规则检测结果（对应 eta-purge UpstreamManager.status/check）。 */
internal data class PurgeUpstreamStatus(
    val ok: Boolean = false,
    val error: String = "",
    val latestVersion: String = "",
    val latestCommit: String = "",
    val commitDate: String = "",
    val commitMessage: String = "",
    val checkedAt: Long = 0L,
    val rulesChanged: Boolean = false,
    val newerVersion: Boolean = false,
    val needsUpdate: Boolean = false,
    val summary: String = "",
    val appliedVersion: String = "",
    val appliedAt: Long = 0L,
    val appliedAdded: Int = 0,
) {
    fun summaryLine(): String = when {
        !ok -> if (error.isNotBlank()) "检测失败：$error" else "尚未检测"
        checkedAt == 0L -> "尚未检测"
        else -> summary.ifBlank { "与基线一致" }
    }
}

internal data class PurgeRuleMergeResult(
    val packJson: String,
    val added: Int,
    val skippedNoMatch: Int,
    val total: Int,
    val extracted: Int,
)

internal data class PurgeApplyResult(
    val ok: Boolean,
    val error: String = "",
    val added: Int = 0,
    val skippedNoMatch: Int = 0,
    val total: Int = 0,
    val summary: String = "",
    val status: PurgeUpstreamStatus? = null,
)

/**
 * dsh-purge 上游规则检测与同步（原生移植自 eta-purge UpstreamManager）。
 *
 * - 基线：dsh-purge 1.8.24（commit 0c191da），与内嵌 56 条规则包一致。
 * - 检测：GitHub API 取 releases/latest 版本 + lib/patches 最新提交，与基线比对。
 * - 同步：拉取 6 个补丁源 → 抽取文本级 pattern/replace 字面量对 → 只并入能命中
 *   Eta 提示词参考文本的条目 → 合并去重（新条目 id 从当前最大 id+1 起，归入「上游」组）。
 */
internal object PurgeUpstream {
    const val REPO = "kingcharleslzy-ai/dsh-purge"
    const val REPO_URL = "https://github.com/$REPO"
    /** 本应用内嵌规则包所依据的上游基线（与 eta-purge 1.8.1 一致）。 */
    const val BASELINE_VERSION = "1.8.24"
    const val BASELINE_COMMIT = "0c191da734c045d8c305fe909dc1b8127cba0073"
    const val BASELINE_COMMIT_DATE = "2026-12-24T21:02:12+08:00"
    /** 规则包容量上限（与 eta-purge PatchEngine.CAP 一致）。 */
    const val MAX_RULES = 256

    private val PATCH_FILES = listOf("prompt.mjs", "code.mjs", "engine.mjs", "new-tools.mjs", "opt-in.mjs", "stability.mjs")
    private const val API_BASE = "https://api.github.com/repos/$REPO"
    private const val RAW_BASE = "https://raw.githubusercontent.com/$REPO/master/lib/patches"
    private const val MAX_RESPONSE = 1024 * 1024
    private const val KEY_VERSION = "latest_version"
    private const val KEY_COMMIT = "latest_commit"
    private const val KEY_COMMIT_DATE = "commit_date"
    private const val KEY_COMMIT_MESSAGE = "commit_message"
    private const val KEY_CHECKED_AT = "checked_at"
    private const val KEY_RULES_CHANGED = "rules_changed"
    private const val KEY_NEWER = "newer_version"
    private const val KEY_SUMMARY = "summary"
    private const val KEY_APPLIED_VERSION = "applied_version"
    private const val KEY_APPLIED_AT = "applied_at"
    private const val KEY_APPLIED_ADDED = "applied_added"

    private fun upstreamFile(context: Context): File =
        File(context.applicationContext.filesDir, "purge/upstream.json")

    /** 读取上次检测结果（离线可用）。 */
    fun load(context: Context): PurgeUpstreamStatus {
        val file = upstreamFile(context)
        if (!file.exists()) return PurgeUpstreamStatus()
        return runCatching {
            val obj = JSONObject(file.readText(Charsets.UTF_8))
            PurgeUpstreamStatus(
                ok = obj.optBoolean("ok", false),
                error = obj.optString("error", ""),
                latestVersion = obj.optString(KEY_VERSION, ""),
                latestCommit = obj.optString(KEY_COMMIT, ""),
                commitDate = obj.optString(KEY_COMMIT_DATE, ""),
                commitMessage = obj.optString(KEY_COMMIT_MESSAGE, ""),
                checkedAt = obj.optLong(KEY_CHECKED_AT, 0L),
                rulesChanged = obj.optBoolean(KEY_RULES_CHANGED, false),
                newerVersion = obj.optBoolean(KEY_NEWER, false),
                needsUpdate = obj.optBoolean(KEY_RULES_CHANGED, false) || obj.optBoolean(KEY_NEWER, false),
                summary = obj.optString(KEY_SUMMARY, ""),
                appliedVersion = obj.optString(KEY_APPLIED_VERSION, ""),
                appliedAt = obj.optLong(KEY_APPLIED_AT, 0L),
                appliedAdded = obj.optInt(KEY_APPLIED_ADDED, 0),
            )
        }.getOrDefault(PurgeUpstreamStatus())
    }

    private fun persist(context: Context, status: PurgeUpstreamStatus) {
        runCatching {
            val file = upstreamFile(context)
            file.parentFile?.mkdirs()
            val obj = JSONObject()
                .put("ok", status.ok)
                .put("error", status.error)
                .put(KEY_VERSION, status.latestVersion)
                .put(KEY_COMMIT, status.latestCommit)
                .put(KEY_COMMIT_DATE, status.commitDate)
                .put(KEY_COMMIT_MESSAGE, status.commitMessage)
                .put(KEY_CHECKED_AT, status.checkedAt)
                .put(KEY_RULES_CHANGED, status.rulesChanged)
                .put(KEY_NEWER, status.newerVersion)
                .put(KEY_SUMMARY, status.summary)
                .put(KEY_APPLIED_VERSION, status.appliedVersion)
                .put(KEY_APPLIED_AT, status.appliedAt)
                .put(KEY_APPLIED_ADDED, status.appliedAdded)
            val temp = File(file.parentFile, "${file.name}.tmp")
            temp.writeText(obj.toString(), Charsets.UTF_8)
            if (!temp.renameTo(file)) {
                file.writeText(obj.toString(), Charsets.UTF_8)
                temp.delete()
            }
        }
    }

    /** 比较 a/b 两段版本号，返回 a &gt; b 为正。 */
    fun compareVersion(a: String, b: String): Int {
        val pa = a.trim().removePrefix("v").removePrefix("V").split(Regex("[^0-9]+")).filter { it.isNotEmpty() }.map { it.toIntOrNull() ?: 0 }
        val pb = b.trim().removePrefix("v").removePrefix("V").split(Regex("[^0-9]+")).filter { it.isNotEmpty() }.map { it.toIntOrNull() ?: 0 }
        for (i in 0 until maxOf(pa.size, pb.size)) {
            val x = pa.getOrElse(i) { 0 }
            val y = pb.getOrElse(i) { 0 }
            if (x != y) return x.compareTo(y)
        }
        return 0
    }

    /** 联网检测上游版本与 lib/patches 最新提交；结果写入状态文件。阻塞调用，需在 IO 线程。 */
    fun check(context: Context): PurgeUpstreamStatus {
        val previous = load(context)
        val now = System.currentTimeMillis()
        var version = ""
        var notes = ""
        var commit = ""
        var commitDate = ""
        var commitMessage = ""
        var apiOk = false
        var error = ""
        try {
            val rel = JSONObject(httpGet("$API_BASE/releases/latest"))
            version = rel.optString("tag_name")
            notes = rel.optString("body")
            apiOk = true
        } catch (failure: Throwable) {
            error = failure.message ?: failure.javaClass.simpleName
        }
        try {
            val commits = JSONArray(httpGet("$API_BASE/commits?path=lib/patches&per_page=1"))
            val first = commits.optJSONObject(0)
            if (first != null) {
                commit = first.optString("sha")
                val c = first.optJSONObject("commit")
                commitDate = c?.optJSONObject("committer")?.optString("date").orEmpty()
                commitMessage = c?.optString("message").orEmpty()
                apiOk = true
            }
        } catch (failure: Throwable) {
            if (error.isEmpty()) error = failure.message ?: failure.javaClass.simpleName
        }
        if (!apiOk) {
            return PurgeUpstreamStatus(ok = false, error = error, checkedAt = now).also { persist(context, it) }
        }
        val newer = version.isNotEmpty() && compareVersion(version, BASELINE_VERSION) > 0
        val rulesChanged = commit.isNotEmpty() && commit != BASELINE_COMMIT
        val summary = when {
            rulesChanged -> "上游规则文件已变更，可点「同步上游规则」合并到本地规则包"
            newer -> "上游发布新版但规则文件未变，无需同步规则"
            else -> "与基线一致（dsh-purge $BASELINE_VERSION）"
        }
        val status = PurgeUpstreamStatus(
            ok = true,
            latestVersion = version,
            latestCommit = commit,
            commitDate = commitDate,
            commitMessage = commitMessage,
            checkedAt = now,
            rulesChanged = rulesChanged,
            newerVersion = newer,
            needsUpdate = newer || rulesChanged,
            summary = summary,
            appliedVersion = previous.appliedVersion,
            appliedAt = previous.appliedAt,
            appliedAdded = previous.appliedAdded,
        )
        persist(context, status)
        return status
    }

    /**
     * 同步上游规则：拉取 6 个补丁源 → 抽取模式/替换文本对 → 与当前规则包合并去重 →
     * 先备份旧规则包再写入覆盖包并让引擎重载。阻塞调用，需在 IO 线程。
     */
    fun apply(context: Context): PurgeApplyResult {
        val app = context.applicationContext
        val chk = check(app)
        if (!chk.ok) return PurgeApplyResult(ok = false, error = "检测上游失败：${chk.error}")
        val etaRef = runCatching {
            app.assets.open("purge/eta_prompt_ref.txt").use { it.readBytes().toString(Charsets.UTF_8) }
        }.getOrDefault("")
        val pairs = mutableListOf<Pair<String, String>>()
        val errors = mutableListOf<String>()
        for (file in PATCH_FILES) {
            try {
                val src = fetchPatchFile(file)
                pairs += PurgeJsPairExtractor.extract(src)
            } catch (failure: Throwable) {
                errors += "$file:${failure.javaClass.simpleName}"
            }
        }
        if (pairs.isEmpty() && errors.isNotEmpty()) {
            return PurgeApplyResult(ok = false, error = "拉取上游规则失败：${errors.joinToString("; ")}")
        }
        val baseRaw = PurgeBridge.rulePackRaw(app)
        val merged = mergeRules(baseRaw, pairs, etaRef, chk.latestVersion.ifBlank { BASELINE_VERSION })
        if (!PurgeBridge.applyRulePack(app, merged.packJson)) {
            return PurgeApplyResult(ok = false, error = "规则包写入失败")
        }
        val summaryText = "已同步上游 ${chk.latestVersion.ifBlank { "?" }}：新增 ${merged.added} 条" +
            "（抽取 ${merged.extracted} 条文本替换，跳过未命中 Eta 提示词 ${merged.skippedNoMatch} 条），" +
            "规则包共 ${merged.total} 条"
        val updated = chk.copy(
            rulesChanged = false,
            newerVersion = false,
            needsUpdate = false,
            summary = summaryText,
            appliedVersion = chk.latestVersion,
            appliedAt = System.currentTimeMillis(),
            appliedAdded = merged.added,
        )
        persist(app, updated)
        return PurgeApplyResult(
            ok = true,
            added = merged.added,
            skippedNoMatch = merged.skippedNoMatch,
            total = merged.total,
            summary = summaryText +
                if (errors.isNotEmpty()) "（部分文件下载失败：${errors.joinToString("; ")}）" else "",
            status = updated,
        )
    }

    /**
     * 把上游抽取的 find/replace 对并入当前规则包（纯函数，可单测）。
     * - 保留当前包全部条目与 id；
     * - 只并入在 Eta 提示词参考文本中出现的 find（etaRef 非空时）；
     * - 同 pattern+replacement 去重；新 id 从当前最大 id + 1 起，达到 [MAX_RULES] 停止；
     * - 新条目归入「上游」组，type=clean，pattern 用正则字面量转义。
     */
    fun mergeRules(
        baseRawJson: String,
        pairs: List<Pair<String, String>>,
        etaRef: String,
        upstreamVersion: String,
    ): PurgeRuleMergeResult {
        val base = runCatching {
            val text = baseRawJson.trim()
            if (text.startsWith("{")) JSONObject(text).optJSONArray("rules") ?: JSONArray()
            else JSONArray(text)
        }.getOrDefault(JSONArray())
        val out = JSONArray()
        val known = HashSet<String>()
        var nextId = 1
        for (i in 0 until base.length()) {
            val obj = base.optJSONObject(i) ?: continue
            out.put(obj)
            known += obj.optString("pattern") + "\u0000" + obj.optString("replacement")
            nextId = maxOf(nextId, obj.optInt("id", 0) + 1)
        }
        var added = 0
        var skippedNoMatch = 0
        for ((find, repl) in pairs) {
            if (etaRef.isNotEmpty() && !etaRef.contains(find)) {
                skippedNoMatch++
                continue
            }
            val sig = find + "\u0000" + repl
            if (sig in known) continue
            if (nextId > MAX_RULES) break
            known += sig
            val item = JSONObject()
                .put("id", nextId++)
                .put("key", "upstream.$added")
                .put("group", "上游")
                .put("name", shortName(find))
                .put("desc", "上游 $REPO $upstreamVersion 同步")
                .put("type", PurgeEngine.TYPE_CLEAN)
                .put("pattern", Regex.escape(find))
                .put("replacement", repl)
            out.put(item)
            added++
        }
        return PurgeRuleMergeResult(
            packJson = out.toString(),
            added = added,
            skippedNoMatch = skippedNoMatch,
            total = out.length(),
            extracted = pairs.size,
        )
    }

    private fun shortName(find: String): String {
        val t = find.replace('\n', ' ').trim()
        return if (t.length > 24) t.take(24) + "…" else t
    }

    private fun fetchPatchFile(name: String): String {
        // 优先 GitHub contents API（base64），失败回退 raw.githubusercontent。
        return try {
            val obj = JSONObject(httpGet("$API_BASE/contents/lib/patches/$name"))
            val b64 = obj.optString("content").replace("\n", "").replace("\r", "")
            java.util.Base64.getMimeDecoder().decode(b64).toString(Charsets.UTF_8)
        } catch (failure: Throwable) {
            httpGet("$RAW_BASE/$name")
        }
    }

    private fun httpGet(urlString: String): String {
        val url = URL(urlString)
        val host = url.host?.lowercase(Locale.ROOT).orEmpty()
        require(host == "api.github.com" || host == "github.com" || host.endsWith(".githubusercontent.com")) {
            "不允许的来源: $host"
        }
        val conn = url.openConnection() as HttpURLConnection
        conn.connectTimeout = 12_000
        conn.readTimeout = 20_000
        conn.instanceFollowRedirects = true
        conn.setRequestProperty("User-Agent", "EtaPurge/upstream-check")
        conn.setRequestProperty("Accept", "application/vnd.github+json")
        try {
            val code = conn.responseCode
            val stream = if (code >= 400) conn.errorStream else conn.inputStream
            val bytes = stream?.use { input ->
                val bos = java.io.ByteArrayOutputStream()
                val buf = ByteArray(8192)
                while (true) {
                    val n = input.read(buf)
                    if (n <= 0) break
                    bos.write(buf, 0, n)
                    if (bos.size() > MAX_RESPONSE) throw IllegalStateException("响应过大")
                }
                bos.toByteArray()
            } ?: ByteArray(0)
            if (code >= 400) throw IllegalStateException("HTTP $code")
            return bytes.toString(Charsets.UTF_8)
        } finally {
            conn.disconnect()
        }
    }
}

/**
 * 从 dsh-purge 补丁源（.mjs）抽取 `pattern: "字面量", replace: "字面量"` 对。
 * 仅接受纯引号字符串（可含 + 拼接），遇到标识符/模板串/函数直接跳过该条目；
 * 且 find 至少 6 字符、像自然语言文本（非代码片段）才收录。
 */
internal object PurgeJsPairExtractor {
    private data class JsString(val value: String, val end: Int)

    fun extract(src: String): List<Pair<String, String>> {
        val out = ArrayList<Pair<String, String>>()
        var cursor = 0
        while (true) {
            val key = src.indexOf("pattern:", cursor)
            if (key < 0) break
            val pos = key + "pattern:".length
            val find = readJsString(src, pos)
            if (find == null) {
                cursor = pos
                continue
            }
            val replaceAt = src.indexOf("replace:", find.end)
            if (replaceAt < 0) {
                cursor = pos
                continue
            }
            val between = src.substring(find.end, replaceAt)
            if (between.replace(",", "").replace("*", "").replace("/", "").trim().isNotEmpty()) {
                cursor = pos
                continue
            }
            val repl = readJsString(src, replaceAt + "replace:".length)
            if (repl == null) {
                cursor = pos
                continue
            }
            if (find.value.length >= 6 && looksLikeProse(find.value)) {
                out += find.value to repl.value
            }
            cursor = repl.end
        }
        return out
    }

    private fun readJsString(src: String, start: Int): JsString? {
        var i = start
        val n = src.length
        val sb = StringBuilder()
        var any = false
        while (i < n) {
            val c = src[i]
            if (c == ' ' || c == '\t' || c == '\n' || c == '\r' || c == '+') {
                i++
                continue
            }
            if (c != '"' && c != '\'') break
            val quote = c
            i++
            val cur = StringBuilder()
            var closed = false
            while (i < n) {
                val d = src[i]
                if (d == '\\') {
                    if (i + 1 >= n) break
                    when (val e = src[i + 1]) {
                        'n' -> cur.append('\n')
                        't' -> cur.append('\t')
                        'r' -> cur.append('\r')
                        else -> cur.append(e)
                    }
                    i += 2
                    continue
                }
                if (d == quote) {
                    i++
                    closed = true
                    break
                }
                cur.append(d)
                i++
            }
            if (!closed) return null
            sb.append(cur)
            any = true
        }
        if (!any) return null
        return JsString(sb.toString(), i)
    }

    private fun looksLikeProse(s: String): Boolean {
        if (s.contains("()") || s.contains("=>") || s.contains("const ") || s.contains("import ") ||
            s.contains("export ") || s.contains("function ") || s.contains("z.boolean")
        ) {
            return false
        }
        val cjk = s.any { it in '\u4E00'..'\u9FFF' }
        return cjk || s.contains(' ')
    }
}
