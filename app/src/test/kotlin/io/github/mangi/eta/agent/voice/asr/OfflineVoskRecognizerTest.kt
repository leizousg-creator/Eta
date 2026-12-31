package io.github.mangi.eta.agent.voice.asr

import org.junit.Assert.assertEquals
import org.junit.Test

class OfflineVoskRecognizerTest {
    @Test fun joinsSpacesBetweenChineseCharactersAndPunctuation() {
        assertEquals("今天天气不错", OfflineVoskRecognizer.normalizeVoskTranscript("今天 天气 不错"))
        assertEquals("你好，世界！", OfflineVoskRecognizer.normalizeVoskTranscript("你好 ， 世界 ！"))
    }

    @Test fun keepsSpaceBetweenChineseAndLatinAndTrimsNoise() {
        assertEquals("打开 WiFi 设置", OfflineVoskRecognizer.normalizeVoskTranscript("  打开  WiFi  设置  "))
        assertEquals("", OfflineVoskRecognizer.normalizeVoskTranscript("   "))
    }
}
