package io.github.mangi.eta.ui.markdown.rich

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RichDocumentParserTest {

    @Test
    fun parsesJsonDocument() {
        val spec = RichDocumentParser.parse(
            """{"title":"周报草稿","kind":"article","content":"# 本周进展\n- 修了岛的光圈"}"""
        )
        requireNotNull(spec)
        assertEquals("周报草稿", spec.title)
        assertEquals(DocumentKind.Article, spec.kind)
        assertTrue(spec.content.contains("修了岛的光圈"))
    }

    @Test
    fun plainTextFallsBackToFirstLineTitle() {
        val spec = RichDocumentParser.parse("# 部署说明\n第一步：装包")
        requireNotNull(spec)
        assertEquals("部署说明", spec.title)
        assertEquals(DocumentKind.Generic, spec.kind)
        assertTrue(spec.content.startsWith("# 部署说明"))
    }

    @Test
    fun mapsKindAliases() {
        val spec = RichDocumentParser.parse("""{"content":"x","kind":"mail"}""")
        requireNotNull(spec)
        assertEquals(DocumentKind.Email, spec.kind)
    }

    @Test
    fun blankInputReturnsNull() {
        assertNull(RichDocumentParser.parse("   "))
    }
}
