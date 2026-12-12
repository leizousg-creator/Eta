package io.github.mangi.eta.ui.markdown.rich

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FormSubmissionStateTest {

    private fun spec(json: String): InteractiveUiSpec = requireNotNull(RichFormParser.parse(json.trimIndent()))

    private fun host(
        conversationId: String? = "conv-1",
        canSubmit: () -> Boolean = { true },
        send: (String) -> Boolean = { true },
        repository: FormSubmissionRepository = FormSubmissionRepository(),
    ): RichFormSubmitHost = RichFormSubmitHost(conversationId, canSubmit, send, repository)

    // ---- 会话隔离 ----

    @Test
    fun repositoriesAreIsolatedPerHostInstance() {
        val repoA = FormSubmissionRepository()
        val repoB = FormSubmissionRepository()
        val hostA = host(send = { true }, repository = repoA)
        val hostB = host(conversationId = "conv-2", send = { true }, repository = repoB)
        val key = FormSubmissionKeys.stableKey("conv-1", "msg-1", null, 10, "fp")
        repoA.saveAnswers(key!!, RichFormAnswers.encode(mapOf("plan" to "a")))
        assertTrue(repoA.answersJson(key)!!.contains("plan"))
        assertNull(repoB.answersJson(key))
        // 双宿主提交互不影响
        var aSent = 0
        var bSent = 0
        val a = RichFormSubmitHost("conv-1", { true }, { aSent++; true }, repoA)
        val b = RichFormSubmitHost("conv-2", { true }, { bSent++; true }, repoB)
        assertTrue(a.submit("A 的提交"))
        assertTrue(b.submit("B 的提交"))
        assertEquals(1, aSent)
        assertEquals(1, bSent)
        assertTrue(hostA.isActive() && hostB.isActive())
    }

    // ---- 宿主失效 ----

    @Test
    fun deactivatedHostRejectsAndSurvivesErrors() {
        val h = host()
        h.deactivate()
        assertFalse(h.isActive())
        assertFalse(h.submit("任何内容"))
        assertEquals("此表单所属会话已关闭，无法提交", h.rejectionReason())
        // 失活不抛异常，之后再次调用仍安全
        assertFalse(h.submit("再次"))
    }

    // ---- 无 handler / 无宿主 ----

    @Test
    fun missingHostIsRejectedByGate() {
        val decision = FormSubmissionGate.evaluate(host = null, alreadySubmitted = false)
        assertTrue(decision is FormSubmissionGate.Decision.Rejected)
        assertTrue((decision as FormSubmissionGate.Decision.Rejected).reason.contains("聊天"))
    }

    @Test
    fun hostWithoutConversationIsRejected() {
        var called = false
        val h = host(conversationId = null, send = { called = true; true })
        assertFalse(h.submit("表单内容"))
        assertFalse(called)
        assertTrue(h.rejectionReason()!!.contains("有效的聊天会话"))
    }

    @Test
    fun emptySubmitIsRejectedWithoutCallingSend() {
        var called = 0
        val h = host(send = { called++; true })
        assertFalse(h.submit("   "))
        assertEquals(0, called)
    }

    // ---- throw & retry ----

    @Test
    fun sendThrowKeepsAnswersAndAllowsRetry() {
        var shouldThrow = true
        var calls = 0
        val h = host(send = { calls++; if (shouldThrow) throw IllegalStateException("boom"); true })
        assertFalse(h.submit("第一次"))
        assertEquals(1, calls)
        shouldThrow = false
        assertTrue(h.submit("重试"))
        assertEquals(2, calls)
    }

    @Test
    fun sendExplicitFalseCountsAsNotAccepted() {
        val h = host(send = { false })
        assertFalse(h.submit("内容"))
    }

    // ---- 流式等锁定状态 ----

    @Test
    fun lockedSessionRejectsWithReason() {
        val h = host(canSubmit = { false })
        val decision = FormSubmissionGate.evaluate(h, alreadySubmitted = false)
        assertTrue(decision is FormSubmissionGate.Decision.Rejected)
        assertFalse(h.submit("内容"))
    }

    // ---- 去重 ----

    @Test
    fun dedupWhenAlreadySubmitted() {
        val decision = FormSubmissionGate.evaluate(host = host(), alreadySubmitted = true)
        assertEquals(FormSubmissionGate.Decision.Deduped, decision)
    }

    // ---- 仓库滚动重用 ----

    @Test
    fun repositorySurvivesRecordLossAndRestoreCycle() {
        val repo = FormSubmissionRepository()
        val key = FormSubmissionKeys.stableKey("conv-1", "msg-9", "blk", 42, "fp")!!
        repo.saveAnswers(key, RichFormAnswers.encode(mapOf("note" to "草稿")))
        // Lazy 滚出再滚回：同一 key 读回答案
        assertEquals(RichFormAnswers.encode(mapOf("note" to "草稿")), repo.answersJson(key))
        assertFalse(repo.record(key)!!.submitted)
        // 提交受理后锁定
        repo.markSubmitted(key, RichFormAnswers.encode(mapOf("note" to "草稿")))
        assertTrue(repo.record(key)!!.submitted)
        // 后续 saveAnswers 不丢 submitted 标志
        repo.saveAnswers(key, RichFormAnswers.encode(mapOf("note" to "再改")))
        assertTrue(repo.record(key)!!.submitted)
    }

    // ---- 稳定键 ----

    @Test
    fun stableKeyRequiresIdentityAndSeparatesSessions() {
        assertNull(FormSubmissionKeys.stableKey(null, "msg", null, 0, "fp"))
        assertNull(FormSubmissionKeys.stableKey("conv", null, null, 0, "fp"))
        assertNull(FormSubmissionKeys.stableKey("conv", "msg", null, 0, ""))
        val a = FormSubmissionKeys.stableKey("conv-1", "msg", null, 7, "fp")!!
        val b = FormSubmissionKeys.stableKey("conv-2", "msg", null, 7, "fp")!!
        val c = FormSubmissionKeys.stableKey("conv-1", "msg", "blk", 7, "fp")!!
        val d = FormSubmissionKeys.stableKey("conv-1", "msg", null, 8, "fp")!!
        assertNotEquals(a, b)
        assertNotEquals(a, c)
        assertNotEquals(a, d)
        // blockId 优先于 offset：同 id 不同 offset 同键
        assertEquals(c, FormSubmissionKeys.stableKey("conv-1", "msg", "blk", 99, "fp"))
    }

    @Test
    fun fingerprintDistinguishesSpecs() {
        val s1 = spec("""{"title":"t","controls":[{"id":"r","kind":"radio","options":[{"value":"a","label":"A"}]}]}""")
        val s2 = spec("""{"title":"t","controls":[{"id":"r","kind":"radio","options":[{"value":"a","label":"B"}]}]}""")
        assertNotEquals(FormSubmissionKeys.fingerprint(s1), FormSubmissionKeys.fingerprint(s2))
        assertEquals(FormSubmissionKeys.fingerprint(s1), FormSubmissionKeys.fingerprint(spec(
            """{"title":"t","controls":[{"id":"r","kind":"radio","options":[{"value":"a","label":"A"}]}]}"""
        )))
    }

    @Test
    fun fingerprintIncludesAllSpecFields() {
        val base = """{"title":"t","controls":[{"id":"r","kind":"radio","options":[{"value":"a","label":"A"}]}]}"""
        // label 差异必须改变指纹（否则结构不同的表单撞键、滚回串答案）
        val diffLabel = """{"title":"t","controls":[{"id":"r","kind":"radio","label":"L","options":[{"value":"a","label":"A"}]}]}"""
        val diffMultiline = """{"title":"t","controls":[{"id":"t","kind":"text","multiline":true}]}"""
        val diffMultiline2 = """{"title":"t","controls":[{"id":"t","kind":"text","multiline":false}]}"""
        val diffUnit = """{"title":"t","controls":[{"id":"s","kind":"slider","unit":"%","min":0,"max":100}]}"""
        val diffUnit2 = """{"title":"t","controls":[{"id":"s","kind":"slider","unit":"px","min":0,"max":100}]}"""
        val diffPlaceholder = """{"title":"t","controls":[{"id":"t","kind":"text","placeholder":"p1"}]}"""
        val diffPlaceholder2 = """{"title":"t","controls":[{"id":"t","kind":"text","placeholder":"p2"}]}"""
        val fp = FormSubmissionKeys::fingerprint
        assertNotEquals(fp(spec(base)), fp(spec(diffLabel)))
        assertNotEquals(fp(spec(diffMultiline)), fp(spec(diffMultiline2)))
        assertNotEquals(fp(spec(diffUnit)), fp(spec(diffUnit2)))
        assertNotEquals(fp(spec(diffPlaceholder)), fp(spec(diffPlaceholder2)))
    }

    @Test
    fun concurrentSaveAndMarkSubmittedPreservesLock() {
        val repo = FormSubmissionRepository()
        val key = "k"
        val threads = (1..8).map { i ->
            Thread {
                repeat(200) {
                    if (i % 2 == 0) repo.saveAnswers(key, """{"t":"$i"}""")
                    else repo.markSubmitted(key, """{"t":"$i"}""")
                }
            }
        }
        threads.forEach { it.start() }
        threads.forEach { it.join() }
        // 最后一次 markSubmitted 或 saveAnswers 后 submitted 标志不能被读改写竞态回退为 false 的旧值覆盖后丢失：
        // compute 保证串行合并，最终状态必为二者之一的合法结果
        val record = repo.record(key)
        requireNotNull(record)
        assertTrue(record.answersJson!!.startsWith("{\"t\":\""))
        assertTrue("Concurrent answer updates must never erase an accepted submission lock", record.submitted)
    }

    @Test
    fun nonFiniteSliderBoundsAreRejectedAtValidation() {
        val spec = spec("""{"title":"t","controls":[{"id":"s","kind":"slider","required":true,"min":0,"max":100}]}""")
        assertEquals("「s」的数值无效，请重新调整", RichFormAnswers.validationError(spec, mapOf("s" to "NaN")))
        assertEquals("「s」的数值无效，请重新调整", RichFormAnswers.validationError(spec, mapOf("s" to "Infinity")))
        assertEquals("「s」的数值无效，请重新调整", RichFormAnswers.validationError(spec, mapOf("s" to "-Infinity")))
        assertEquals("「s」的数值无效，请重新调整", RichFormAnswers.validationError(spec, mapOf("s" to "abc")))
        assertNull(RichFormAnswers.validationError(spec, mapOf("s" to "50")))
        // 边界值合法
        assertNull(RichFormAnswers.validationError(spec, mapOf("s" to "0")))
        assertNull(RichFormAnswers.validationError(spec, mapOf("s" to "100")))
        assertEquals("「s」的数值无效，请重新调整", RichFormAnswers.validationError(spec, mapOf("s" to "-1")))
        assertEquals("「s」的数值无效，请重新调整", RichFormAnswers.validationError(spec, mapOf("s" to "101")))
    }

    // ---- checkbox JSON 编码 ----

    @Test
    fun checkboxValuesSurviveCommasInValues() {
        val encoded = RichFormAnswers.encodeCheckbox(setOf("a,b", "c"))
        assertEquals(listOf("a,b", "c"), RichFormAnswers.checkboxValues(encoded))
        // 旧逗号分隔格式兼容读回
        assertEquals(listOf("x", "y"), RichFormAnswers.checkboxValues("x,y"))
        assertNull(RichFormAnswers.checkboxValues(null).takeIf { it.isNotEmpty() })
    }

    @Test
    fun answersEncodeDecodeRoundTrip() {
        val map = mapOf("t" to "hello", "c" to RichFormAnswers.encodeCheckbox(setOf("a")))
        assertEquals(map, RichFormAnswers.decode(RichFormAnswers.encode(map)))
        assertEquals(emptyMap<String, String>(), RichFormAnswers.decode(null))
        assertEquals(emptyMap<String, String>(), RichFormAnswers.decode("{bad json"))
    }
    @Test
    fun stableKeysAndFingerprintsPreserveFieldBoundaries() {
        assertNotEquals(
            FormSubmissionKeys.stableKey("c", "m", "off:7", 7, "fp"),
            FormSubmissionKeys.stableKey("c", "m", null, 7, "fp"),
        )
        assertNotEquals(
            FormSubmissionKeys.stableKey("a|msg=b", "c", null, 7, "fp"),
            FormSubmissionKeys.stableKey("a", "b|msg=c", null, 7, "fp"),
        )
        val one = spec("""{"controls":[{"id":"r","kind":"radio","options":[{"value":"a=b","label":"c"}]}]}""")
        val two = spec("""{"controls":[{"id":"r","kind":"radio","options":[{"value":"a","label":"b=c"}]}]}""")
        assertNotEquals(FormSubmissionKeys.fingerprint(one), FormSubmissionKeys.fingerprint(two))
    }

    @Test
    fun acceptedAnswerSnapshotCannotBeOverwrittenByLateDraftSave() {
        val repo = FormSubmissionRepository()
        repo.markSubmitted("key", "accepted")
        repo.saveAnswers("key", "late draft")
        assertEquals("accepted", repo.answersJson("key"))
        assertTrue(repo.record("key")!!.submitted)
    }

}
