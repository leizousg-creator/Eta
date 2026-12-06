package io.github.mangi.eta.ui.markdown.rich

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.util.LruCache
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.concurrent.TimeUnit

/**
 * Markdown 图片网格用的轻量加载器。
 *
 * 只做两件事：网络图按需下载、本地图按需解码，带一个内存 LRU。
 * 不引入 Coil 之类的图片库 —— 这里只需要「解码成 ImageBitmap 塞进 Compose」。
 */
internal object MarkdownImageLoader {

    private const val MAX_BYTES = 12L * 1024L * 1024L
    private const val CACHE_BYTES = 32L * 1024L * 1024L

    private val client: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(20, TimeUnit.SECONDS)
            .build()
    }

    private val memoryCache = object : LruCache<String, ImageBitmap>(CACHE_BYTES.toInt()) {
        override fun sizeOf(key: String, value: ImageBitmap): Int = value.width * value.height * 4
    }

    fun isRemote(url: String): Boolean =
        url.startsWith("http://", ignoreCase = true) || url.startsWith("https://", ignoreCase = true)

    /** 加载失败返回 null，调用方显示占位/破图，不影响整条消息。 */
    suspend fun load(context: Context, url: String, maxDimensionPx: Int = 1400): ImageBitmap? {
        val trimmed = url.trim()
        if (trimmed.isEmpty()) return null
        memoryCache.get(trimmed)?.let { return it }
        val bitmap = withContext(Dispatchers.IO) {
            runCatching {
                if (isRemote(trimmed)) decodeRemote(trimmed, maxDimensionPx) else decodeLocal(context, trimmed, maxDimensionPx)
            }.getOrNull()
        } ?: return null
        memoryCache.put(trimmed, bitmap)
        return bitmap
    }

    private fun decodeRemote(url: String, maxDimensionPx: Int): ImageBitmap? {
        val request = Request.Builder().url(url).header("Accept", "image/*").build()
        client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) return null
            val body = response.body ?: return null
            if (body.contentLength() > MAX_BYTES) return null
            val bytes = body.bytes()
            if (bytes.size > MAX_BYTES) return null
            return decodeBytes(bytes, maxDimensionPx)?.asImageBitmap()
        }
    }

    private fun decodeLocal(context: Context, source: String, maxDimensionPx: Int): ImageBitmap? {
        val uri = runCatching { Uri.parse(source) }.getOrNull()
        return when {
            uri != null && (uri.scheme == "content" || uri.scheme == "file") -> {
                val bytes = context.contentResolver.openInputStream(uri)?.use { it.readBytes() } ?: return null
                if (bytes.size > MAX_BYTES) return null
                decodeBytes(bytes, maxDimensionPx)?.asImageBitmap()
            }
            else -> {
                val path = source.removePrefix("file://")
                val file = File(path)
                if (!file.isFile || file.length() > MAX_BYTES) return null
                decodeBytes(file.readBytes(), maxDimensionPx)?.asImageBitmap()
            }
        }
    }

    private fun decodeBytes(bytes: ByteArray, maxDimensionPx: Int): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        var sample = 1
        while (bounds.outWidth / sample > maxDimensionPx || bounds.outHeight / sample > maxDimensionPx) {
            sample *= 2
        }
        val options = BitmapFactory.Options().apply { inSampleSize = sample }
        return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
    }
}
