package io.github.mangi.eta.ui.markdown.rich

import java.io.File
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.concurrent.ConcurrentHashMap
import org.json.JSONException
import org.json.JSONObject

/**
 * 文档卡草稿的稳定键与文件名。
 *
 * 键按 会话 + 消息 + 文档块(id 或 offset) + 原文指纹 隔离：
 * - 有身份（聊天消息内的文档卡）时键跨进程重启稳定，可持久化恢复；
 * - 无身份（非聊天预览、无会话）时由调用方退回纯内存 transient 模式，不落盘、不串文档。
 *
 * 原文指纹保证消息重新生成/编辑导致同一 offset 内容变化后，旧草稿不会错误覆盖新原文。
 */
internal object DocumentDraftKeys {

    /** 原文内容上限，超出直接拒绝落盘，避免把超大消息体整份复制进私有目录。 */
    const val MAX_CONTENT_CHARS: Int = 512 * 1024

    /** 草稿记录格式版本；未来字段变更时递增，读到更高版本按无草稿处理。 */
    const val SUPPORTED_VERSION: Int = 1

    fun fingerprint(content: String): String = sha256Hex(content)

    /**
     * 稳定键字符串。必须有会话 id、消息 id 与非空指纹才生成；
     * 任一缺失（尤其无会话时）返回 null，由调用方退回临时模式，绝不假扮会话作用域。
     *
     * 各段经过转义且块身份带前缀（id:/off:），保证不同输入不会拼出同一个键：
     * - blockId="off:7" 与"无 blockId 且 offset=7"不再是同一个键；
     * - conv/msg 中出现分隔符 `|` 或 `\` 不会与其他段拼接碰撞。
     */
    fun stableKey(
        conversationId: String?,
        messageId: String?,
        blockId: String?,
        blockOffset: Int,
        originalFingerprint: String,
    ): String? {
        if (conversationId.isNullOrBlank() || messageId.isNullOrBlank() || originalFingerprint.isBlank()) return null
        val blockPart = blockPart(blockId, blockOffset)
        return "chat|conv=${escape(conversationId)}|msg=${escape(messageId)}|blk=$blockPart|fp=$originalFingerprint"
    }

    /**
     * 历史格式的键（v1 转义前）。旧版本保存的草稿文件以该键的哈希命名；
     * 恢复/清理时作为回退键传入 [DocumentDraftStore.load]/[DocumentDraftStore.clear]，保证旧稿仍可读回与删除。
     */
    fun legacyKey(
        conversationId: String?,
        messageId: String?,
        blockId: String?,
        blockOffset: Int,
        originalFingerprint: String,
    ): String? {
        if (conversationId.isNullOrBlank() || messageId.isNullOrBlank() || originalFingerprint.isBlank()) return null
        val blockPart = blockId?.takeIf { it.isNotBlank() } ?: "off:$blockOffset"
        return "chat|conv=$conversationId|msg=$messageId|blk=$blockPart|fp=$originalFingerprint"
    }

    private fun blockPart(blockId: String?, blockOffset: Int): String =
        blockId?.takeIf { it.isNotBlank() }?.let { "id:${escape(it)}" } ?: "off:$blockOffset"

    /** 转义字段内分隔符：`\` 与 `|`，防止字段值伪造出其他段的边界。 */
    private fun escape(value: String): String =
        value.replace("\\", "\\\\").replace("|", "\\|")

    /** 文件名取键的 SHA-256 十六进制，避免任意键字符进入路径。 */
    fun fileNameFor(stableKey: String): String = sha256Hex(stableKey) + ".json"

    private fun sha256Hex(text: String): String {
        val digest = java.security.MessageDigest.getInstance("SHA-256").digest(text.toByteArray(Charsets.UTF_8))
        return digest.joinToString("") { "%02x".format(it) }
    }
}

/** 一份已保存的文档草稿。 */
internal data class DocumentDraftRecord(
    val originalFingerprint: String,
    val revisedContent: String,
    val updatedAt: Long,
)

/**
 * 文档卡编辑草稿的原子持久化存储。
 *
 * 文件布局：`<dir>/<sha256(key)>.json`。写入策略：
 * - 先写 `<name>.tmp`，再用 [Files.move]（ATOMIC_MOVE + REPLACE_EXISTING）替换目标；
 * - ATOMIC_MOVE 不被文件系统支持时直接抛错，**绝不 fallback 到删除旧文件再改名**，
 *   保证任何失败路径下旧草稿完整保留（宁可保存失败，不丢最后可用稿）；
 * - 同 key 的 save/clear 通过按文件名互斥锁串行化，避免并发写坏。
 *
 * 所有 IO 都应在后台线程调用；本类只做同步读写，不做线程调度，目录创建也由 [save] 负责。
 */
internal class DocumentDraftStore(val dir: File) {

    /** 读回时的字节上限：readText 前先检查长度，避免对异常大的文件做无界读。 */
    val maxFileBytes: Long = MAX_FILE_BYTES

    /** 校验后安全的单个草稿文件；路径由哈希生成，不存在注入可能。 */
    private fun fileFor(stableKey: String): File {
        require(stableKey.isNotEmpty()) { "stableKey 不能为空" }
        return File(dir, DocumentDraftKeys.fileNameFor(stableKey))
    }

    /** 保存修订；原文超限或写入失败时抛异常，目标位置的旧草稿保证原样保留。 */
    fun save(stableKey: String, originalContent: String, revisedContent: String) {
        if (originalContent.length > DocumentDraftKeys.MAX_CONTENT_CHARS ||
            revisedContent.length > DocumentDraftKeys.MAX_CONTENT_CHARS
        ) {
            throw DraftTooLargeException()
        }
        val target = fileFor(stableKey)
        val lock = lockFor(target.name)
        synchronized(lock) {
            if (!dir.isDirectory && !dir.mkdirs()) {
                throw DraftStorageException("无法创建草稿目录")
            }
            val payload = JSONObject().apply {
                put(KEY_VERSION, DocumentDraftKeys.SUPPORTED_VERSION)
                put(KEY_FINGERPRINT, DocumentDraftKeys.fingerprint(originalContent))
                put(KEY_REVISED, revisedContent)
                put(KEY_UPDATED_AT, System.currentTimeMillis())
            }
            val tmp = File(dir, target.name + ".tmp")
            try {
                tmp.writeText(payload.toString(), Charsets.UTF_8)
                try {
                    Files.move(
                        tmp.toPath(),
                        target.toPath(),
                        StandardCopyOption.ATOMIC_MOVE,
                        StandardCopyOption.REPLACE_EXISTING,
                    )
                } catch (e: AtomicMoveNotSupportedException) {
                    // 不允许删除旧文件做非原子替换：旧稿必须原样保留。
                    throw DraftStorageException("文件系统不支持原子替换，草稿未保存", e)
                } catch (e: java.io.IOException) {
                    throw DraftStorageException("草稿原子替换失败", e)
                }
            } finally {
                // tmp 可能是普通文件；异常路径下也可能是残留目录，两者都清理，但不影响 target。
                if (tmp.isDirectory) tmp.deleteRecursively() else tmp.delete()
            }
        }
    }

    /**
     * 读取草稿；文件缺失、超字节上限、损坏、版本不识别或指纹不匹配时返回 null（视为无草稿）。
     *
     * 提供 legacyKey 时先读当前键，未命中再回退读历史键（旧版本写入的草稿仍可恢复）。
     */
    fun load(stableKey: String, legacyKey: String?, currentOriginalContent: String): DocumentDraftRecord? {
        loadOne(stableKey, currentOriginalContent)?.let { return it }
        if (legacyKey != null && legacyKey != stableKey) return loadOne(legacyKey, currentOriginalContent)
        return null
    }

    fun load(stableKey: String, currentOriginalContent: String): DocumentDraftRecord? =
        load(stableKey, null, currentOriginalContent)

    private fun loadOne(stableKey: String, currentOriginalContent: String): DocumentDraftRecord? {
        val file = fileFor(stableKey)
        if (!file.isFile) return null
        // readText 前先做字节上限检查，拒绝无界读。
        val length = runCatching { file.length() }.getOrDefault(-1L)
        if (length < 0L || length > maxFileBytes) return null
        val text = runCatching { file.readText(Charsets.UTF_8) }.getOrNull() ?: return null
        return runCatching { parseRecord(text) }.getOrNull()
            ?.takeIf { it.originalFingerprint == DocumentDraftKeys.fingerprint(currentOriginalContent) }
    }

    /**
     * 恢复原文：删除草稿文件。删除失败或路径处于异常状态（存在但不是普通文件）时抛异常，
     * 旧草稿保留，调用方不得提前更新 UI。
     *
     * 提供 legacyKey 时当前键与历史键都已删除（各自幂等）才算成功，
     * 避免旧键草稿删除失败后仍被新键路径判为无草稿而误更新 UI。
     */
    fun clear(stableKey: String, legacyKey: String? = null) {
        // 先清历史副本，再删当前版本；历史路径异常时不能先丢掉当前的有效草稿。
        if (legacyKey != null && legacyKey != stableKey) clearOne(legacyKey)
        clearOne(stableKey)
    }

    private fun clearOne(stableKey: String) {
        val file = fileFor(stableKey)
        val lock = lockFor(file.name)
        synchronized(lock) {
            if (!file.exists()) return
            if (!file.isFile || !file.delete()) {
                // 存在但删不掉：旧稿仍在原位，明确抛错让调用方保留草稿与提示。
                throw DraftStorageException("草稿删除失败")
            }
        }
    }

    private fun parseRecord(text: String): DocumentDraftRecord? {
        val root = try {
            JSONObject(text)
        } catch (_: JSONException) {
            return null
        }
        if (root.optInt(KEY_VERSION, -1) != DocumentDraftKeys.SUPPORTED_VERSION) return null
        val fingerprint = root.optString(KEY_FINGERPRINT)
        val revised = root.optString(KEY_REVISED)
        if (fingerprint.isEmpty() || revised.length > DocumentDraftKeys.MAX_CONTENT_CHARS) return null
        return DocumentDraftRecord(
            originalFingerprint = fingerprint,
            revisedContent = revised,
            updatedAt = root.optLong(KEY_UPDATED_AT, 0L),
        )
    }

    companion object {
        private const val KEY_VERSION = "version"
        private const val KEY_FINGERPRINT = "originalFingerprint"
        private const val KEY_REVISED = "revised"
        private const val KEY_UPDATED_AT = "updatedAt"

        /** 单文件字节上限：MAX_CONTENT_CHARS 的 UTF-8 上界 4 字节/字符 + JSON 头余量，取 4 MiB。 */
        private const val MAX_FILE_BYTES: Long = 4L * 1024 * 1024

        /** 同 key 互斥锁；key 为哈希文件名，数量有限，不做淘汰。 */
        private val KEY_LOCKS = ConcurrentHashMap<String, Any>()

        private fun lockFor(fileName: String): Any = KEY_LOCKS.computeIfAbsent(fileName) { Any() }
    }
}

internal class DraftStorageException(message: String, cause: Throwable? = null) : Exception(message, cause)

internal class DraftTooLargeException : Exception("草稿内容超出可持久化上限")
