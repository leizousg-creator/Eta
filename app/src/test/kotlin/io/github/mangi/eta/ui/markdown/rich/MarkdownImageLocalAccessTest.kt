package io.github.mangi.eta.ui.markdown.rich

import android.app.Application
import android.content.Context
import java.io.File
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = Application::class)
class MarkdownImageLocalAccessTest {
    private val context: Context get() = RuntimeEnvironment.getApplication()

    @Test
    fun localImageSourcesMustBelongToEtaImageProviderOrGeneratedImageStore() {
        val generated = File(context.filesDir, "generated_images/test.png").apply {
            parentFile?.mkdirs()
            writeBytes(byteArrayOf(1))
        }
        val unrelatedPrivate = File(context.filesDir, "private/test.png").apply {
            parentFile?.mkdirs()
            writeBytes(byteArrayOf(1))
        }
        try {
            assertTrue(MarkdownImageLoader.isAllowedLocalSource(context, generated.absolutePath))
            assertTrue(MarkdownImageLoader.isAllowedLocalSource(context, generated.toURI().toString()))
            assertTrue(MarkdownImageLoader.isAllowedLocalSource(
                context,
                "content://${context.packageName}.fileprovider/generated_images/test.png",
            ))
            assertFalse(MarkdownImageLoader.isAllowedLocalSource(context, unrelatedPrivate.absolutePath))
            assertFalse(MarkdownImageLoader.isAllowedLocalSource(context, "file:///data/data/other.app/private.png"))
            assertFalse(MarkdownImageLoader.isAllowedLocalSource(context, "content://other.app.provider/private/image"))
            assertFalse(MarkdownImageLoader.isAllowedLocalSource(context, "content://media/external/images/media/42"))
        } finally {
            generated.delete()
            unrelatedPrivate.delete()
        }
    }
}
