package io.github.mangi.eta.fork.backup

import android.app.Application
import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.provider.MediaStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowContentResolver

/**
 * 直接调 [AutoBackup.runNow]，绕开 maybeRun 的 Robolectric 短路与 6 小时间隔闸门。
 *
 * MediaStore 用注册到 ShadowContentResolver 的内存 FakeMediaStoreProvider 模拟
 * insert / update / query / delete，并可切换 update 返回 0 来模拟 publish 失败。
 * Robolectric 的 ShadowContentResolver 只在注册过 provider 时才把 CR 调用转发给它，
 * 未注册时 insert/update 直接走 shadow 自身的记录逻辑，因此这里必须注册。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = Application::class)
class AutoBackupPruneTest {
    private lateinit var context: Context
    private lateinit var provider: FakeMediaStoreProvider

    @Before
    fun setUp() {
        context = RuntimeEnvironment.getApplication()
        context.getSharedPreferences("eta_auto_backup", Context.MODE_PRIVATE)
            .edit().clear().commit()
        io.github.mangi.eta.data.datastore.SettingsDataStore.init(context)
        io.github.mangi.eta.data.repository.AgentMemoryRepository.init(context)
        provider = FakeMediaStoreProvider()
        provider.attach(context)
        // authority 无所谓，覆盖 media/external 之外的所有 content uri 查询；
        // AutoBackup 只用 MediaStore.Downloads.EXTERNAL_CONTENT_URI（content://media/external/...），
        // Robolectric 默认把 media authority 交给系统 provider，未注册时返回 null —— 所以注册它。
        val authority = "media"
        Shadows.shadowOf(context.contentResolver)
        ShadowContentResolver.registerProviderInternal(authority, provider)
    }

    private fun listBackups(): List<Pair<String, Int>> = provider.rows()
        .filter { it.name.startsWith(AutoBackupTestSupport.PREFIX) }
        .map { it.name to it.pending }

    private fun seedBackup(name: String, pending: Int) {
        provider.insert(
            MediaStore.Downloads.EXTERNAL_CONTENT_URI,
            ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, name)
                put(MediaStore.Downloads.MIME_TYPE, "application/json")
                put(MediaStore.Downloads.RELATIVE_PATH, "Download/${AutoBackupTestSupport.FOLDER}")
                put(MediaStore.Downloads.IS_PENDING, pending)
            },
        )
    }

    @Test
    fun `markReady 失败时不更新 last_at 且清理 pending 文件`() = runBlocking(Dispatchers.IO) {
        provider.failNextUpdate = true

        val result = AutoBackup.runNow(context)

        assertTrue("publish 失败必须整体失败: $result", result.isFailure)
        // publish 失败时该次备份不得写入 last_at，下次启动可重试
        assertEquals(0L, AutoBackup.lastBackupAt(context))
        // 失败路径会删除自己的 pending 残片，不污染备份目录
        assertTrue("失败后不应残留 pending 文件: ${listBackups()}", listBackups().none { it.second == 1 })
    }

    @Test
    fun `pending 残片不能挤掉三份已发布的有效备份`() {
        seedBackup("eta-auto-20260101-0000.eta-backup.json", 0)
        seedBackup("eta-auto-20260102-0000.eta-backup.json", 0)
        seedBackup("eta-auto-20260103-0000.eta-backup.json", 0)
        seedBackup("eta-auto-20260104-0000.eta-backup.json", 1)

        AutoBackupTestSupport.invokePrune(context)

        val names = listBackups().map { it.first }.toSet()
        assertFalse("pending 不能被当成已完成备份", "eta-auto-20260104-0000.eta-backup.json" in names)
        assertTrue("eta-auto-20260103-0000.eta-backup.json" in names)
        assertTrue("eta-auto-20260102-0000.eta-backup.json" in names)
        assertTrue("三份已完成备份都应保留", "eta-auto-20260101-0000.eta-backup.json" in names)
    }

    @Test
    fun `成功路径先 publish 再记录 last_at`() = runBlocking(Dispatchers.IO) {
        val result = AutoBackup.runNow(context)

        assertTrue("runNow 应成功: $result", result.isSuccess)
        val name = result.getOrThrow()
        assertTrue(
            "文件应已 publish（IS_PENDING=0）",
            listBackups().any { it.first == name && it.second == 0 },
        )
        assertTrue("last_at 应已记录", AutoBackup.lastBackupAt(context) > 0L)
    }
}

/** MediaStore.Downloads 的内存模拟；rows: (id, name, isPending)。 */
internal class FakeMediaStoreProvider : ContentProvider() {
    data class Row(val id: Long, val name: String, val pending: Int)

    private val backing = mutableListOf<Row>()
    private var nextId = 1L

    /** 置 true 时下一次 update 返回 0（模拟 publish 失败），之后恢复。 */
    var failNextUpdate = false

    fun rows(): List<Row> = backing.toList()

    override fun onCreate(): Boolean = true

    override fun getType(uri: Uri): String? = null

    override fun insert(uri: Uri, values: ContentValues?): Uri? {
        values ?: return null
        val id = nextId++
        backing += Row(
            id = id,
            name = values.getAsString(MediaStore.Downloads.DISPLAY_NAME).orEmpty(),
            pending = values.getAsInteger(MediaStore.Downloads.IS_PENDING) ?: 0,
        )
        val created = Uri.parse("content://media/external/$id")
        // Robolectric 的 ShadowContentResolver.openOutputStream 在未注册 supplier 时走真实
        // ContentResolver（mContext 为 null）→ NPE；为每个新建 uri 注册临时文件流。
        context?.let { ctx ->
            val file = java.io.File.createTempFile("fake-backup", ".json", ctx.cacheDir)
            tempFiles[created] = file
            Shadows.shadowOf(ctx.contentResolver).registerOutputStream(created, java.io.FileOutputStream(file))
        }
        return created
    }

    override fun update(uri: Uri, values: ContentValues?, selection: String?, args: Array<out String>?): Int {
        values ?: return 0
        if (failNextUpdate) {
            failNextUpdate = false
            return 0
        }
        val id = uri.lastPathSegment?.toLongOrNull() ?: return 0
        var updated = 0
        backing.replaceAll { row ->
            if (row.id == id) {
                updated++
                row.copy(
                    name = values.getAsString(MediaStore.Downloads.DISPLAY_NAME) ?: row.name,
                    pending = values.getAsInteger(MediaStore.Downloads.IS_PENDING) ?: row.pending,
                )
            } else {
                row
            }
        }
        return updated
    }

    override fun delete(uri: Uri, selection: String?, args: Array<out String>?): Int {
        val id = uri.lastPathSegment?.toLongOrNull() ?: return 0
        val before = backing.size
        backing.removeAll { it.id == id }
        return before - backing.size
    }

    override fun query(
        uri: Uri,
        projection: Array<out String>?,
        selection: String?,
        args: Array<out String>?,
        sort: String?,
    ): Cursor? {
        val cursor = MatrixCursor(arrayOf(MediaStore.Downloads._ID, MediaStore.Downloads.DISPLAY_NAME, MediaStore.Downloads.IS_PENDING))
        backing.forEach { row -> cursor.addRow(arrayOf<Any>(row.id, row.name, row.pending)) }
        return cursor
    }

    private val tempFiles = java.util.concurrent.ConcurrentHashMap<Uri, java.io.File>()
    private var context: Context? = null

    fun attach(context: Context) { this.context = context }
}
