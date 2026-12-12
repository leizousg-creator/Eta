package io.github.mangi.eta.ui.markdown.rich

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RichFormParserTest {

    private val sample = """
        {"title":"选个方案","submitLabel":"就这样","controls":[
          {"id":"plan","kind":"radio","label":"方案","required":true,
           "options":[{"value":"a","label":"方案 A"},{"value":"b","label":"方案 B"}]},
          {"id":"tags","kind":"checkbox","label":"关注点","options":["速度","体积"]},
          {"id":"note","kind":"text","label":"补充","multiline":true,"placeholder":"随便写"}
        ]}
    """.trimIndent()

    @Test
    fun parsesControlsAndOptions() {
        val spec = RichFormParser.parse(sample)
        requireNotNull(spec)
        assertEquals("选个方案", spec.title)
        assertEquals("就这样", spec.submitLabel)
        assertEquals(3, spec.controls.size)
        val plan = spec.controls[0]
        assertEquals(UiControlKind.Radio, plan.kind)
        assertTrue(plan.required)
        assertEquals(listOf("方案 A", "方案 B"), plan.options.map { it.label })
        assertEquals(UiControlKind.Checkbox, spec.controls[1].kind)
        assertEquals(listOf("速度", "体积"), spec.controls[1].options.map { it.value })
        assertEquals(UiControlKind.TextInput, spec.controls[2].kind)
        assertTrue(spec.controls[2].multiline)
    }

    @Test
    fun formatsSubmissionAsReadableMessage() {
        val spec = RichFormParser.parse(sample)!!
        val text = RichFormParser.formatSubmission(spec, mapOf("plan" to "a", "note" to "越快越好"))
        assertTrue(text.contains("【选个方案】"))
        // radio 输出用户可读 label，不是 raw value
        assertTrue(text.contains("方案：方案 A"))
        assertTrue(text.contains("补充：越快越好"))
        // 没填的字段不出现
        assertTrue(!text.contains("关注点"))
    }

    @Test
    fun checkboxSubmissionUsesLabelsAndHandlesCommaValues() {
        val spec = RichFormParser.parse(sample)!!
        val answers = mapOf("tags" to RichFormAnswers.encodeCheckbox(setOf("速度")))
        val text = RichFormParser.formatSubmission(spec, answers)
        assertTrue(text.contains("关注点：速度"))
        // raw value 含逗号的 option 不会被错误拆分
        val spec2 = RichFormParser.parse("""
            {"title":"t","controls":[{"id":"c","kind":"checkbox","options":[
              {"value":"a,b","label":"A或B"},{"value":"c","label":"C"}]}]}
        """.trimIndent())!!
        val ans2 = mapOf("c" to RichFormAnswers.encodeCheckbox(setOf("a,b")))
        val text2 = RichFormParser.formatSubmission(spec2, ans2)
        assertTrue(text2.contains("A或B"))
        assertTrue(!text2.contains("、C"))
        // 多选 raw value 即使含分隔符也按 JSON 数组语义保留。
        assertEquals(listOf("a,b"), RichFormAnswers.checkboxValues(ans2["c"]))
    }

    @Test
    fun defaultValuesAreValidatedBeforeApplying() {
        val spec = RichFormParser.parse("""
            {"title":"t","controls":[
              {"id":"r","kind":"radio","defaultValue":"nope","options":[{"value":"a","label":"A"}]},
              {"id":"c","kind":"checkbox","defaultValues":["a","bad"],"options":[{"value":"a","label":"A"}]},
              {"id":"s","kind":"slider","defaultValue":"NaN","min":0,"max":100},
              {"id":"t","kind":"text","defaultValue":"ok"}
            ]}
        """.trimIndent())!!
        val answers = RichFormAnswers.initial(spec)
        assertTrue(!answers.containsKey("r"))
        assertEquals(listOf("a"), RichFormAnswers.checkboxValues(answers["c"]))
        assertEquals("0", answers["s"])
        assertEquals("ok", answers["t"])
    }

    @Test
    fun requiredValidationChecksSelectionValidity() {
        val spec = RichFormParser.parse("""
            {"title":"t","controls":[
              {"id":"r","kind":"radio","required":true,"options":[{"value":"a","label":"A"}]},
              {"id":"c","kind":"checkbox","required":true,"options":[{"value":"a","label":"A"}]}
            ]}
        """.trimIndent())!!
        assertEquals("「r」还没选", RichFormAnswers.validationError(spec, emptyMap()))
        assertEquals(
            "「c」至少勾选一项",
            RichFormAnswers.validationError(spec, mapOf("r" to "a", "c" to "[]")),
        )
        assertEquals(
            "「r」的选择无效，请重新选择",
            RichFormAnswers.validationError(spec, mapOf("r" to "bogus", "c" to RichFormAnswers.encodeCheckbox(setOf("a")))),
        )
        assertNull(RichFormAnswers.validationError(spec, mapOf("r" to "a", "c" to RichFormAnswers.encodeCheckbox(setOf("a")))))
    }

    @Test
    fun emptyControlsReturnsNull() {
        assertNull(RichFormParser.parse("""{"title":"空表单","controls":[]}"""))
    }

    @Test
    fun brokenJsonReturnsNull() {
        assertNull(RichFormParser.parse("{oops"))
    }

    @Test
    fun nonFiniteBoundsFallBackToDefaults() {
        // JSON 大数溢出 Float.MAX_VALUE 后 toFloat 变 Infinity，必须回退默认，不把 Infinity 带进 UI
        val spec = RichFormParser.parse("""
            {"title":"t","controls":[{"id":"s","kind":"slider","min":1e300,"max":-1e300}]}
        """.trimIndent())!!
        val slider = spec.controls[0]
        assertEquals(0f, slider.min)
        assertEquals(100f, slider.max)
    }

    @Test
    fun sliderDefaultsRespectBoundsAndCoercion() {
        val spec = RichFormParser.parse("""
            {"title":"t","controls":[
              {"id":"a","kind":"slider","defaultValue":"150","min":0,"max":100},
              {"id":"b","kind":"slider","defaultValue":"-5","min":0,"max":100},
              {"id":"c","kind":"slider","min":0,"max":100},
              {"id":"d","kind":"slider","defaultValue":"NaN","min":0,"max":100}
            ]}
        """.trimIndent())!!
        val answers = RichFormAnswers.initial(spec)
        assertEquals("100", answers["a"])
        assertEquals("0", answers["b"])
        assertEquals("0", answers["c"])
        assertEquals("0", answers["d"])
    }

    @Test
    fun emptyCheckboxSelectionCountsAsMissing() {
        // "[]"（全取消勾选）不能被 isBlank 误判为已填
        val spec = RichFormParser.parse("""
            {"title":"t","controls":[{"id":"c","kind":"checkbox","required":true,"options":[{"value":"a","label":"A"}]}]}
        """.trimIndent())!!
        val answers = mapOf("c" to RichFormAnswers.encodeCheckbox(emptySet()))
        assertEquals("「c」至少勾选一项", RichFormAnswers.validationError(spec, answers))
    }
}
