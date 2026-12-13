package io.github.mangi.eta.ui.markdown.rich

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.util.LruCache
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import java.io.File
import io.github.mangi.eta.agent.imagegen.GeneratedImageStore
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
 *
 * 资源安全约束：
 * - 所有流式读取走 [MarkdownImageLoadSupport.readBounded]，最多 MAX_BYTES+1 探测，超限返回 null；
 *   远程未知长度（chunked / contentLength == -1）与 content/file URI 不再无界 readBytes；
 * - callTimeout 兜底慢速无限流，readTimeout 单独限制读间隔；
 * - maxDimensionPx 非正直接拒绝，避免 sampleSize 死循环；
 * - 缓存 key 包含目标尺寸，防止「先缩略后大图」命中模糊缓存。
 */
internal object MarkdownImageLoader {

    private const val CACHE_BYTES = 32L * 1024L * 1024L
    private val MAX_BYTES = MarkdownImageLoadSupport.MAX_BYTES

    private val client: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(20, TimeUnit.SECONDS)
            // 兜底：即使服务器持续缓慢吐字节（慢速无限流），整体调用也有限时。
            .callTimeout(30, TimeUnit.SECONDS)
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
        if (maxDimensionPx <= 0) return null
        val key = MarkdownImageLoadSupport.cacheKey(trimmed, maxDimensionPx)
        memoryCache.get(key)?.let { return it }
        val bitmap = withContext(Dispatchers.IO) {
            runCatching {
                if (isRemote(trimmed)) decodeRemote(trimmed, maxDimensionPx) else decodeLocal(context, trimmed, maxDimensionPx)
            }.getOrNull()
        } ?: return null
        memoryCache.put(key, bitmap)
        return bitmap
    }

    private fun decodeRemote(url: String, maxDimensionPx: Int): ImageBitmap? {
        val request = Request.Builder().url(url).header("Accept", "image/*").build()
        client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) return null
            val body = response.body
            // 预检保留：已知长度且超限时直接拒绝，避免无谓读取。
            if (body.contentLength() > MAX_BYTES) return null
            // contentLength == -1（chunked/未知长度）不再走无界 body.bytes()，改有界读取。
            val bytes = body.byteStream().use { MarkdownImageLoadSupport.readBounded(it, MAX_BYTES) }
                ?: return null
            return decodeBytes(bytes, maxDimensionPx)?.asImageBitmap()
        }
    }

    internal fun isAllowedLocalSource(context: Context, source: String): Boolean {
        val uri = runCatching { Uri.parse(source) }.getOrNull() ?: return false
        return when (uri.scheme?.lowercase()) {
            "content" -> uri.authority == "${context.packageName}.fileprovider" &&
                (uri.path.orEmpty().startsWith("/generated_images/") ||
                    uri.path.orEmpty().startsWith("/shared_images/"))
            "file", null -> {
                val path = if (uri.scheme == "file") uri.path.orEmpty() else source
                GeneratedImageStore.isManagedGeneratedFile(context, File(path))
            }
            else -> false
        }
    }

    private fun decodeLocal(context: Context, source: String, maxDimensionPx: Int): ImageBitmap? {
        if (!isAllowedLocalSource(context, source)) return null
        val uri = Uri.parse(source)
        if (uri.scheme.equals("content", ignoreCase = true)) {
            val bytes = context.contentResolver.openInputStream(uri)?.use {
                MarkdownImageLoadSupport.readBounded(it, MAX_BYTES)
            } ?: return null
            return decodeBytes(bytes, maxDimensionPx)?.asImageBitmap()
        }
        // 本地路径只允许 Eta 生图库自己的受管文件，不读取任意 app 私有文件或共享存储路径。
        val file = File(if (uri.scheme.equals("file", ignoreCase = true)) uri.path.orEmpty() else source)
        if (!file.isFile || file.length() > MAX_BYTES) return null
        val bytes = file.inputStream().use { MarkdownImageLoadSupport.readBounded(it, MAX_BYTES) } ?: return null
        return decodeBytes(bytes, maxDimensionPx)?.asImageBitmap()
    }

    private fun decodeBytes(bytes: ByteArray, maxDimensionPx: Int): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        val sample = MarkdownImageLoadSupport.sampleSizeFor(bounds.outWidth, bounds.outHeight, maxDimensionPx)
            ?: return null
        val options = BitmapFactory.Options().apply { inSampleSize = sample }
        return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
    }
}
