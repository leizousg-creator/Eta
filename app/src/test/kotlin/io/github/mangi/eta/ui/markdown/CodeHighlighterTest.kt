package io.github.mangi.eta.ui.markdown

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class CodeHighlighterTest {

    private fun styledSpans(code: String, language: String?, dark: Boolean = true): List<Pair<String, Color>> {
        val result = CodeHighlighter.highlight(AnnotatedString(code), language, dark)
        // 高亮只加颜色 span，文本必须逐字不变
        assertEquals(code, result.text)
        return result.spanStyles.map { code.substring(it.start, it.end) to it.item.color }
    }

    @Test
    fun kotlinKeywordsStringsAndCommentsAreColored() {
        val code = """
            // 注释
            val name = "Eta"
            fun run() = 1
        """.trimIndent()
        val spans = styledSpans(code, "kotlin")
        val texts = spans.map { it.first }
        assertTrue("关键字 val 应被着色", "val" in texts)
        assertTrue("字符串应被着色", "\"Eta\"" in texts)
        assertTrue("注释应被着色", "// 注释" in texts)
        assertTrue("函数名应被着色", "run" in texts)
    }

    @Test
    fun unknownLanguageIsReturnedUntouched() {
        val base = AnnotatedString("plain text without highlighting")
        val result = CodeHighlighter.highlight(base, "brainfuck", isDark = true)
        assertSame(base, result)
    }

    @Test
    fun blankCodeDoesNotCrashOrAddSpans() {
        val spans = styledSpans("   \n  ", "kotlin")
        assertTrue(spans.isEmpty())
    }

    @Test
    fun lightAndDarkUseDifferentPalettes() {
        val code = "val x = 1"
        val dark = styledSpans(code, "kotlin", dark = true)
        val light = styledSpans(code, "kotlin", dark = false)
        val darkKeyword = dark.firstOrNull { it.first == "val" }?.second
        val lightKeyword = light.firstOrNull { it.first == "val" }?.second
        assertTrue("两种主题都应给关键字着色", darkKeyword != null && lightKeyword != null)
        assertTrue("深浅主题颜色应不同", darkKeyword != lightKeyword)
    }
}
