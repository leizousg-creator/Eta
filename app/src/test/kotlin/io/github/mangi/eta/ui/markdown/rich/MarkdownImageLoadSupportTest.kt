package io.github.mangi.eta.ui.markdown.rich

import java.io.ByteArrayInputStream
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 纯 JVM 单元测试：有界读取与 sampleSize/缓存 key 的边界行为。
 * 不依赖 Android 运行时。
 */
class MarkdownImageLoadSupportTest {

    private class FixedLengthInputStream(private val data: ByteArray) : InputStream() {
        private var pos = 0
        override fun read(): Int = if (pos < data.size) (data[pos++].toInt() and 0xFF) else -1
        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (pos >= data.size) return -1
            val n = minOf(len, data.size - pos)
            System.arraycopy(data, pos, b, off, n)
            pos += n
            return n
        }
    }

    /** contentLength() 与实际字节不符的流（模拟 Content-Length 不可信/未知的包装流）。 */
    private class CountedMismatchStream(data: ByteArray) : FilterInputStream(ByteArrayInputStream(data))

    private class BrokenStream : InputStream() {
        override fun read(): Int = throw IOException("boom")
    }

    @Test
    fun `exact limit is accepted`() {
        val data = ByteArray(16) { it.toByte() }
        val result = MarkdownImageLoadSupport.readBounded(FixedLengthInputStream(data), maxBytes = 16)
        assertTrue(data.contentEquals(result!!))
    }

    @Test
    fun `bounded reader probes exactly one byte beyond limit`() {
        var consumed = 0
        val stream = object : InputStream() {
            override fun read(): Int { consumed++; return 1 }
            override fun read(b: ByteArray, off: Int, len: Int): Int {
                val n = minOf(len, 16 - consumed)
                if (n <= 0) return -1
                java.util.Arrays.fill(b, off, off + n, 1.toByte())
                consumed += n
                return n
            }
        }
        assertNull(MarkdownImageLoadSupport.readBounded(stream, maxBytes = 8))
        assertEquals(9, consumed)
    }

    @Test
    fun `limit plus one byte is rejected`() {
        val data = ByteArray(17) { it.toByte() }
        assertNull(MarkdownImageLoadSupport.readBounded(FixedLengthInputStream(data), maxBytes = 16))
    }

    @Test
    fun `unknown length stream is read until EOF`() {
        val data = ByteArray(1000) { (it % 251).toByte() }
        val result = MarkdownImageLoadSupport.readBounded(ByteArrayInputStream(data), maxBytes = 4096)
        assertTrue(data.contentEquals(result!!))
    }

    @Test
    fun `infinite stream is cut off at limit plus one`() {
        val infinite = object : InputStream() {
            override fun read(): Int = 0x41 // 永远吐 'A'，永不返回 -1
            override fun read(b: ByteArray, off: Int, len: Int): Int {
                return len
            }
        }
        assertNull(MarkdownImageLoadSupport.readBounded(infinite, maxBytes = 1024))
    }

    @Test
    fun `counted stream with lying contentLength still bounded`() {
        val data = ByteArray(2048) { 1 }
        assertNull(MarkdownImageLoadSupport.readBounded(CountedMismatchStream(data), maxBytes = 1024))
    }

    @Test
    fun `io exception returns null`() {
        assertNull(MarkdownImageLoadSupport.readBounded(BrokenStream(), maxBytes = 16))
    }

    @Test
    fun `empty stream returns empty array`() {
        val result = MarkdownImageLoadSupport.readBounded(ByteArrayInputStream(ByteArray(0)), maxBytes = 16)
        assertEquals(0, result!!.size)
    }

    @Test
    fun `large limit uses probe without preallocating oversized buffer`() {
        val data = ByteArray(100)
        val result = MarkdownImageLoadSupport.readBounded(FixedLengthInputStream(data), maxBytes = Long.MAX_VALUE / 2)
        assertEquals(100, result!!.size)
    }

    @Test
    fun `sampleSize rejects nonpositive max dimension`() {
        assertNull(MarkdownImageLoadSupport.sampleSizeFor(4000, 3000, 0))
        assertNull(MarkdownImageLoadSupport.sampleSizeFor(4000, 3000, -5))
    }

    @Test
    fun `sampleSize scales down oversized image`() {
        assertEquals(4, MarkdownImageLoadSupport.sampleSizeFor(4000, 3000, 1000))
    }

    @Test
    fun `sampleSize is 1 when within bounds`() {
        assertEquals(1, MarkdownImageLoadSupport.sampleSizeFor(800, 600, 1400))
    }

    @Test
    fun `sampleSize guards against runaway loop`() {
        assertNull(MarkdownImageLoadSupport.sampleSizeFor(Int.MAX_VALUE, Int.MAX_VALUE, 1))
    }

    @Test
    fun `cache key includes target dimension`() {
        val k1 = MarkdownImageLoadSupport.cacheKey("http://x/a.png", 300)
        val k2 = MarkdownImageLoadSupport.cacheKey("http://x/a.png", 1400)
        assertTrue(k1 != k2)
        assertTrue(k1.endsWith("300p"))
    }
}
