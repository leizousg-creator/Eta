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
        assertTrue(text.contains("方案：a"))
        assertTrue(text.contains("补充：越快越好"))
        // 没填的字段不出现
        assertTrue(!text.contains("关注点"))
    }

    @Test
    fun emptyControlsReturnsNull() {
        assertNull(RichFormParser.parse("""{"title":"空表单","controls":[]}"""))
    }

    @Test
    fun brokenJsonReturnsNull() {
        assertNull(RichFormParser.parse("{oops"))
    }
}
