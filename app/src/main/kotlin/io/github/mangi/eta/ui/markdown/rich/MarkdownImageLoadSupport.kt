package io.github.mangi.eta.ui.markdown.rich

import java.io.IOException
import java.io.InputStream

/**
 * Markdown 图片加载的纯 JVM 可测试辅助逻辑。
 *
 * 不依赖 Android 类型，便于单元测试覆盖流读取边界。
 */
internal object MarkdownImageLoadSupport {

    /** 网络图/流式读取的最大字节数。 */
    const val MAX_BYTES: Long = 12L * 1024L * 1024L

    /**
     * 有界读取：最多读 [maxBytes] + 1 字节用于探测超限。
     * 读取超过 [maxBytes] 时返回 null（不抛异常、不保留超大缓冲）；
     * 流正常结束（含未知长度/chunked/counted 包装流）时返回已读字节。
     */
    fun readBounded(input: InputStream, maxBytes: Long = MAX_BYTES): ByteArray? {
        require(maxBytes in 1 until Long.MAX_VALUE) { "maxBytes must be positive and leave room for the probe byte" }
        val buffer = java.io.ByteArrayOutputStream(minOf(maxBytes, 64L * 1024L).toInt())
        val chunk = ByteArray(64 * 1024)
        var total = 0L
        try {
            while (true) {
                // 只多读 1 字节确认超限，不因固定缓冲区多吞几十 KiB。
                val allowed = minOf(chunk.size.toLong(), maxBytes - total + 1L).toInt()
                val n = input.read(chunk, 0, allowed)
                if (n < 0) break
                if (n == 0) {
                    val one = input.read()
                    if (one < 0) break
                    if (total == maxBytes) return null
                    buffer.write(one)
                    total++
                    continue
                }
                if (n.toLong() > maxBytes - total) return null
                buffer.write(chunk, 0, n)
                total += n
            }
        } catch (_: IOException) {
            return null
        }
        return buffer.toByteArray()
    }

    /**
     * 计算 inSampleSize：[maxDimensionPx] 非正时直接拒绝（避免除零/死循环），
     * 图片在界限内时返回 1。
     */
    fun sampleSizeFor(width: Int, height: Int, maxDimensionPx: Int): Int? {
        if (maxDimensionPx <= 0) return null
        if (width <= 0 || height <= 0) return null
        var sample = 1
        // 解码器按向上取整计算采样后的尺寸，不能用整数向下取整提前退出。
        while ((width.toLong() + sample - 1) / sample > maxDimensionPx ||
            (height.toLong() + sample - 1) / sample > maxDimensionPx
        ) {
            if (sample >= (1 shl 30)) return null
            sample *= 2
        }
        return sample
    }

    /** 缓存 key：必须包含目标尺寸，否则「先缩略后大图」会命中模糊的旧缓存。 */
    fun cacheKey(url: String, maxDimensionPx: Int): String = "$url#@${maxDimensionPx}p"
}
