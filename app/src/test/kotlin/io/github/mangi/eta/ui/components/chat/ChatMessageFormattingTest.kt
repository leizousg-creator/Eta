package io.github.mangi.eta.ui.components.chat

import io.github.mangi.eta.ui.model.QuotedMessageUi
import java.time.ZoneId
import java.time.ZonedDateTime
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ChatMessageFormattingTest {
    private val zone = ZoneId.of("Asia/Shanghai")
    private val zh = Locale.CHINA
    private val en = Locale.ENGLISH

    private fun millis(year: Int, month: Int, day: Int, hour: Int, minute: Int): Long =
        ZonedDateTime.of(year, month, day, hour, minute, 0, 0, zone).toInstant().toEpochMilli()

    @Test
    fun formatTimestampTodayShowsHourMinuteOnly() {
        val now = millis(2026, 12, 21, 15, 30)
        assertEquals("09:05", formatMessageTimestamp(millis(2026, 12, 21, 9, 5), now, zh, zone))
        assertEquals("15:30", formatMessageTimestamp(now, now, en, zone))
    }

    @Test
    fun formatTimestampSameYearShowsMonthDay() {
        val now = millis(2026, 12, 21, 15, 30)
        val earlier = millis(2026, 3, 8, 7, 4)
        assertEquals("3月8日 07:04", formatMessageTimestamp(earlier, now, zh, zone))
        assertEquals("Mar 8, 07:04", formatMessageTimestamp(earlier, now, en, zone))
    }

    @Test
    fun formatTimestampCrossYearShowsFullDate() {
        val now = millis(2026, 12, 21, 15, 30)
        val lastYear = millis(2025, 11, 2, 20, 15)
        assertEquals("2025年11月2日 20:15", formatMessageTimestamp(lastYear, now, zh, zone))
        assertEquals("2025-11-02 20:15", formatMessageTimestamp(lastYear, now, en, zone))
    }

    @Test
    fun formatTimestampZeroOrNegativeIsEmpty() {
        val now = millis(2026, 12, 21, 15, 30)
        assertEquals("", formatMessageTimestamp(0L, now, zh, zone))
        assertEquals("", formatMessageTimestamp(-5L, now, zh, zone))
    }

    @Test
    fun buildQuotedPreviewCollapsesWhitespaceAndTruncates() {
        assertEquals("第一行 第二行", buildQuotedPreview("第一行\n\n  第二行  "))
        val longText = "字".repeat(200)
        val preview = buildQuotedPreview(longText, maxChars = 20)
        assertEquals("字".repeat(20) + "…", preview)
    }

    @Test
    fun prependQuotedMessageFormatsBlockQuote() {
        val quote = QuotedMessageUi(
            messageId = "m1",
            role = "assistant",
            content = "第一行\n\n第二行",
            preview = "第一行 第二行",
        )
        assertEquals(
            "> 第一行\n>\n> 第二行\n\n我的追问",
            prependQuotedMessage(quote, "  我的追问  "),
        )
    }

    @Test
    fun prependQuotedMessageHandlesBlankAndLongQuote() {
        val quote = QuotedMessageUi(
            messageId = "m1",
            role = "user",
            content = "原话",
            preview = "原话",
        )
        assertEquals("直接提问", prependQuotedMessage(null, " 直接提问 "))
        assertEquals("> 原话", prependQuotedMessage(quote, "   "))
        assertEquals("直接提问", prependQuotedMessage(quote.copy(content = "   "), "直接提问"))

        val longQuote = quote.copy(content = "引".repeat(1000))
        val result = prependQuotedMessage(longQuote, "继续", maxQuoteChars = 50)
        val quoteLine = result.substringBefore("\n\n")
        assertTrue(quoteLine.startsWith("> " + "引".repeat(50) + "…"))
        assertTrue(result.endsWith("\n\n继续"))
    }
}
