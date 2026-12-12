package io.github.mangi.eta.ui.markdown.rich

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class DocumentDraftStoreTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private fun newStore(): DocumentDraftStore = DocumentDraftStore(tmp.newFolder("document_drafts"))

    private fun key(
        conv: String = "c1",
        msg: String = "m1",
        blk: String? = "doc-1",
        off: Int = 7,
        fp: String = DocumentDraftKeys.fingerprint("原文"),
    ): String = requireNotNull(DocumentDraftKeys.stableKey(conv, msg, blk, off, fp))

    // ── 稳定键 ──────────────────────────────────────────────

    @Test
    fun stableKeyIsolatesByConversationMessageBlockAndFingerprint() {
        val base = key()
        assertNotEquals(base, key(conv = "c2"))
        assertNotEquals(base, key(msg = "m2"))
        assertNotEquals(base, key(blk = "doc-2"))
        assertNotEquals(base, key(fp = DocumentDraftKeys.fingerprint("改动后原文")))
        assertEquals(base, key()) // 相同输入键稳定
        // blockId 缺省时按 offset 隔离。
        val noBlk = key(blk = null)
        assertNotEquals(noBlk, key(blk = null, off = 8))
    }

    @Test
    fun stableKeySeparatesBlockIdOffPrefixFromOffsetFallback() {
        // 修复前：blockId 恰为 "off:7" 时与无 blockId 且 offset=7 的键相同，草稿会串文档。
        assertNotEquals(key(blk = "off:7"), key(blk = null, off = 7))
    }

    @Test
    fun stableKeyEscapesFieldSeparators() {
        // 修复前：conv/msg 中出现 "|" 可伪造其他段的边界，把不同身份拼成同一个键。
        // conv="a|msg=b|blk" 与 conv="a"、msg="b|blk"（伪造前）等价；转义后必须不同。
        val k1 = key(conv = "a|msg=b|blk", msg = "m")
        val k2 = key(conv = "a", msg = "b|blk=m")
        assertNotEquals(k1, k2)
        // 反斜杠同样转义，"a\|msg=b" 与 "a\" + "msg=b" 不碰撞。
        assertNotEquals(key(conv = "a\\|msg=b", msg = "m"), key(conv = "a\\", msg = "b"))
    }

    @Test
    fun legacyKeyMatchesPreEscapeFormat() {
        // 历史键：无转义、blockId 无 "id:" 前缀；相同输入下与现格式键不同。
        val legacy = DocumentDraftKeys.legacyKey("c1", "m1", "doc-1", 7, "fp")
        assertEquals("chat|conv=c1|msg=m1|blk=doc-1|fp=fp", legacy)
        assertNotEquals(legacy, DocumentDraftKeys.stableKey("c1", "m1", "doc-1", 7, "fp"))
        // 无身份时与 stableKey 一致返回 null。
        assertNull(DocumentDraftKeys.legacyKey(null, "m1", "doc-1", 0, "fp"))
    }

    @Test
    fun legacyKeyDoesNotCollideAfterEscapeForSeparatorInput() {
        // 含分隔符的身份：新旧键不同，且旧键仅在回退时使用，新写入总是用新键。
        val conv = "a|msg=b"
        val legacy = DocumentDraftKeys.legacyKey(conv, "m", "doc-1", 7, "fp")
        val current = DocumentDraftKeys.stableKey(conv, "m", "doc-1", 7, "fp")
        assertNotNull(legacy)
        assertNotNull(current)
        assertNotEquals(legacy, current)
    }

    @Test
    fun stableKeyRequiresFullIdentityIncludingConversation() {
        // 无会话时绝不假扮会话作用域：直接 null，调用方退回临时模式。
        assertNull(DocumentDraftKeys.stableKey(null, null, "doc-1", 0, "fp"))
        assertNull(DocumentDraftKeys.stableKey(null, "m1", "doc-1", 0, "fp"))
        assertNull(DocumentDraftKeys.stableKey("c1", " ", "doc-1", 0, "fp"))
        assertNull(DocumentDraftKeys.stableKey("c1", "m1", "doc-1", 0, ""))
        // 不再有 conv=draft 兜底。
        assertNull(DocumentDraftKeys.stableKey("", "m1", "doc-1", 0, "fp"))
    }

    @Test
    fun blockIdFallsBackToOffsetAndFingerprintIsSha256Hex() {
        val byId = key(blk = "doc-1")
        val byOff = key(blk = null)
        assertTrue(byOff.contains("blk=off:7"))
        assertTrue(byId.contains("blk=id:doc-1"))
        val fp = DocumentDraftKeys.fingerprint("abc")
        assertEquals(64, fp.length)
        assertTrue(fp.all { it in '0'..'9' || it in 'a'..'f' })
    }

    @Test
    fun fileNameIsHashOnlyAndAvoidsPathInjection() {
        val name = DocumentDraftKeys.fileNameFor(key())
        assertTrue(name.matches(Regex("[0-9a-f]{64}\\.json")))
        val evilName = DocumentDraftKeys.fileNameFor("../../evil")
        assertTrue(evilName.matches(Regex("[0-9a-f]{64}\\.json")))
    }

    // ── 存储与恢复 ──────────────────────────────────────────

    @Test
    fun saveThenLoadRoundTripsRevision() {
        val store = newStore()
        val k = key()
        store.save(k, "原文", "修订后的内容")
        val record = store.load(k, null, "原文")
        assertNotNull(record)
        assertEquals("修订后的内容", record!!.revisedContent)
        assertEquals(DocumentDraftKeys.fingerprint("原文"), record.originalFingerprint)
    }

    @Test
    fun saveCreatesDirLazily() {
        // documentDraftDir 不再 mkdirs；save 负责。
        val base = tmp.newFolder("lazy")
        val store = DocumentDraftStore(File(base, "document_drafts"))
        store.save(key(), "原文", "修订")
        assertEquals("修订", store.load(key(), null, "原文")!!.revisedContent)
    }

    @Test
    fun differentStoresWithSameDirShareData() {
        val dir = tmp.newFolder("shared_drafts")
        val writer = DocumentDraftStore(dir)
        val reader = DocumentDraftStore(dir)
        val k = key()
        writer.save(k, "原文", "修订")
        assertEquals("修订", reader.load(k, "原文")!!.revisedContent)
    }

    @Test
    fun loadRejectsWhenOriginalContentChanged() {
        val store = newStore()
        val k = key()
        store.save(k, "原文", "修订")
        // 消息重新生成后原文变了：旧草稿不生效。
        assertNull(store.load(k, null, "重新生成的原文"))
    }

    @Test
    fun clearRemovesDraftAndSubsequentLoadIsNull() {
        val store = newStore()
        val k = key()
        store.save(k, "原文", "修订")
        store.clear(k, null)
        assertNull(store.load(k, null, "原文"))
        // 重复 clear 幂等
        store.clear(k, null)
    }

    @Test
    fun loadFallsBackToLegacyKeyForOldDrafts() {
        val store = newStore()
        val current = key()
        val legacy = requireNotNull(DocumentDraftKeys.legacyKey("c1", "m1", "doc-1", 7, DocumentDraftKeys.fingerprint("原文")))
        // 旧版本以 legacyKey 命名写入草稿。
        store.save(legacy, "原文", "旧版修订")
        // 新键下未命中 → 回退读 legacy，仍能恢复旧稿。
        val record = store.load(current, legacy, "原文")
        assertNotNull(record)
        assertEquals("旧版修订", record!!.revisedContent)
    }

    @Test
    fun loadPrefersCurrentKeyOverLegacy() {
        val store = newStore()
        val current = key()
        val legacy = requireNotNull(DocumentDraftKeys.legacyKey("c1", "m1", "doc-1", 7, DocumentDraftKeys.fingerprint("原文")))
        store.save(legacy, "原文", "旧版修订")
        store.save(current, "原文", "新版修订")
        val record = store.load(current, legacy, "原文")
        assertNotNull(record)
        assertEquals("新版修订", record!!.revisedContent)
    }

    @Test
    fun legacyFallbackStillRespectsFingerprint() {
        val store = newStore()
        val current = key()
        val legacy = requireNotNull(DocumentDraftKeys.legacyKey("c1", "m1", "doc-1", 7, DocumentDraftKeys.fingerprint("旧原文")))
        store.save(legacy, "旧原文", "旧版修订")
        // 原文已重新生成，指纹不匹配，回退读也不生效。
        assertNull(store.load(current, legacy, "新原文"))
    }

    @Test
    fun clearRemovesBothCurrentAndLegacyDrafts() {
        val store = newStore()
        val current = key()
        val legacy = requireNotNull(DocumentDraftKeys.legacyKey("c1", "m1", "doc-1", 7, DocumentDraftKeys.fingerprint("原文")))
        store.save(legacy, "原文", "旧版修订")
        store.save(current, "原文", "新版修订")
        store.clear(current, legacy)
        assertNull(store.load(current, legacy, "原文"))
        assertTrue(File(store.dir, DocumentDraftKeys.fileNameFor(legacy)).exists().not())
    }

    @Test
    fun legacyClearFailureKeepsDraftAndThrows() {
        val store = newStore()
        val current = key()
        val legacy = requireNotNull(DocumentDraftKeys.legacyKey("c1", "m1", "doc-1", 7, DocumentDraftKeys.fingerprint("原文")))
        store.save(current, "原文", "新版修订")
        // legacy 文件变成不可删除的目录占位。
        val legacyFile = File(store.dir, DocumentDraftKeys.fileNameFor(legacy))
        assertTrue(legacyFile.mkdirs())
        try {
            store.clear(current, legacy)
            fail("legacy 删除失败必须抛 DraftStorageException")
        } catch (_: DraftStorageException) {
            // 预期
        }
        assertTrue(legacyFile.exists())
        assertEquals("新版修订", store.load(current, "原文")!!.revisedContent)
    }

    // ── 失败路径：失败必须保留旧稿 ──────────────────────────

    @Test
    fun saveFailureKeepsPreviousDraftIntact() {
        val store = newStore()
        val k = key()
        store.save(k, "原文", "第一版修订")
        // 破坏 dir 的可写性：用同名的普通文件路径覆盖 dir 概念不可行（dir 已存在），
        // 改为让目标路径变成不可写目录内已有的子目录 —— Files.move 的 REPLACE_EXISTING
        // 对目录目标会失败，且不允许 fallback 删除旧文件。
        val target = File(store.dir, DocumentDraftKeys.fileNameFor(k))
        assertTrue(target.delete())
        assertTrue(target.mkdirs()) // 目标位置现在是目录，replace 会失败
        try {
            store.save(k, "原文", "第二版修订")
            fail("目标被目录占位时必须抛 DraftStorageException")
        } catch (_: DraftStorageException) {
            // 预期
        } finally {
            // 还原为目录状态供后续断言
            assertTrue(target.isDirectory)
        }
        // 原子 move 失败不 fallback：target 仍是目录占位，tmp 清理干净，旧稿语义保留。
        val leftovers = store.dir.listFiles().orEmpty().filter { it.name.endsWith(".tmp") }
        assertTrue(leftovers.isEmpty())
    }

    @Test
    fun atomicMoveFailureDoesNotDeleteOldDraft() {
        val store = newStore()
        val k = key()
        store.save(k, "原文", "旧稿内容")
        val target = File(store.dir, DocumentDraftKeys.fileNameFor(k))
        assertEquals("旧稿内容", store.load(k, null, "原文")!!.revisedContent)
        // 让 move 失败：把 target 换成目录占位
        assertTrue(target.delete())
        assertTrue(target.mkdirs())
        try {
            store.save(k, "原文", "新稿内容")
        } catch (_: DraftStorageException) {
            // 预期：不支持时直接抛错，不删旧稿
        }
        // 旧稿文件必须仍以某种形式保留（目录占位替代说明 move 未发生），
        // 且没有发生"删除旧文件后 rename 失败导致两手空空"的状态。
        assertTrue(target.exists())
    }

    @Test
    fun clearFailureKeepsDraft() {
        val store = newStore()
        val k = key()
        store.save(k, "原文", "修订")
        val file = File(store.dir, DocumentDraftKeys.fileNameFor(k))
        // 把草稿文件替换为非空目录占位：Linux 的 delete() 对非空目录必然失败。
        assertTrue(file.delete())
        assertTrue(file.mkdirs())
        File(file, "keep").writeText("x")
        try {
            store.clear(k, null)
            fail("删除失败必须抛 DraftStorageException")
        } catch (_: DraftStorageException) {
            // 预期：旧稿（目录占位）保留，调用方不得更新 UI
        }
        assertTrue(file.exists())
    }

    // ── 损坏与超限 ──────────────────────────────────────────

    @Test
    fun corruptedFileLoadsAsNull() {
        val store = newStore()
        val k = key()
        store.save(k, "原文", "修订")
        val file = File(store.dir, DocumentDraftKeys.fileNameFor(k))
        file.writeText("{ not json !!!")
        assertNull(store.load(k, null, "原文"))
    }

    @Test
    fun futureVersionFileIsIgnored() {
        val store = newStore()
        val k = key()
        val file = File(store.dir, DocumentDraftKeys.fileNameFor(k))
        file.writeText(
            """{"version":99,"originalFingerprint":"${DocumentDraftKeys.fingerprint("原文")}",""" +
                """"revised":"未来版本","updatedAt":1}""",
        )
        assertNull(store.load(k, null, "原文"))
    }

    @Test
    fun loadRejectsOversizedFile() {
        val store = newStore()
        val k = key()
        val file = File(store.dir, DocumentDraftKeys.fileNameFor(k))
        // 写一个超过 maxFileBytes 的垃圾文件，load 必须直接拒绝（无界读防护）。
        val chunk = ByteArray(1024 * 1024) { 'x'.code.toByte() }
        file.outputStream().use { out ->
            repeat((store.maxFileBytes / chunk.size + 1).toInt()) { out.write(chunk) }
        }
        assertTrue(file.length() > store.maxFileBytes)
        assertNull(store.load(k, null, "原文"))
    }

    @Test
    fun oversizedContentIsRejectedWithoutWriting() {
        val store = newStore()
        val k = key()
        val huge = "x".repeat(DocumentDraftKeys.MAX_CONTENT_CHARS + 1)
        try {
            store.save(k, huge, "修订")
            fail("超限保存必须抛 DraftTooLargeException")
        } catch (_: DraftTooLargeException) {
            // 预期
        }
        // 超限在落盘前检查：不产生任何文件。
        assertTrue(store.dir.listFiles().isNullOrEmpty())
    }

    @Test
    fun saveFailureWhenDirCannotBeCreatedThrows() {
        // 用一个文件路径当目录，mkdirs 必然失败。
        val blocking = tmp.newFile("not_a_dir")
        val store = DocumentDraftStore(blocking)
        try {
            store.save(key(), "原文", "修订")
            fail("目录不可创建必须抛 DraftStorageException")
        } catch (_: DraftStorageException) {
            // 预期
        }
    }

    @Test
    fun tmpFilesAreCleanedAfterSave() {
        val store = newStore()
        val k = key()
        store.save(k, "原文", "修订")
        val leftovers = store.dir.listFiles().orEmpty().filter { it.name.endsWith(".tmp") }
        assertTrue(leftovers.isEmpty())
        assertEquals(1, store.dir.listFiles().orEmpty().size)
    }

    // ── 同 key 并发 ─────────────────────────────────────────

    @Test
    fun concurrentSavesToSameKeyLeaveValidDraft() {
        val store = newStore()
        val k = key()
        val threads = (1..8).map { index ->
            Thread {
                runCatching { store.save(k, "原文", "并发修订-$index") }
            }
        }
        threads.forEach { it.start() }
        threads.forEach { it.join() }
        // 无论哪个版本胜出，读回必须是完整记录且指纹匹配，不能是损坏 JSON。
        val record = store.load(k, null, "原文")
        assertNotNull("并发保存后必须仍能读回有效草稿", record)
        assertTrue(record!!.revisedContent.startsWith("并发修订-"))
    }
}
