package io.github.mangi.eta.ui.markdown.rich

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ImageGridParserTest {

    @Test
    fun parsesItemsWithCaptionAndRatio() {
        val spec = ImageGridParser.parse(
            """{"title":"参考图","items":[{"url":"https://a/1.jpg","caption":"正面","aspectRatio":1.5},
               {"src":"https://a/2.jpg","alt":"背面"}]}"""
        )
        requireNotNull(spec)
        assertEquals("参考图", spec.title)
        assertEquals(2, spec.items.size)
        assertEquals("https://a/1.jpg", spec.items[0].url)
        assertEquals("正面", spec.items[0].caption)
        assertEquals(1.5f, spec.items[0].aspectRatio!!, 0.001f)
        assertEquals("https://a/2.jpg", spec.items[1].url)
        assertEquals("背面", spec.items[1].caption)
    }

    @Test
    fun acceptsPlainUrlArrayShorthand() {
        val spec = ImageGridParser.parse("""{"images":["https://a/1.jpg","https://a/2.jpg"]}""")
        requireNotNull(spec)
        assertEquals(2, spec.items.size)
        assertTrue(spec.items.all { it.caption == null })
    }

    @Test
    fun emptyItemsReturnsNull() {
        assertNull(ImageGridParser.parse("""{"title":"空"}"""))
    }

    @Test
    fun brokenJsonReturnsNull() {
        assertNull(ImageGridParser.parse("not json at all"))
    }
}
