package io.github.mangi.eta.agent.island

import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri

/**
 * 把「当前岛状态」暴露给 vivo 小 V 进程里的桥。
 *
 * 为什么不走广播：实测 Eta（普通应用）与 shell 发出的广播，系统都记成
 * `Enqueued broadcast … : 0` 个接收者，尽管 dumpsys 里能看到我们注册的 filter。
 * 也不走状态文件：`/data/local/tmp` 是 shell_data_file，system_app 读不到。
 *
 * provider 只暴露一行纯文本状态，不含任何个人信息；没有任务时 status 为空串。
 */
class IslandStateProvider : ContentProvider() {

    override fun onCreate(): Boolean = true

    override fun query(
        uri: Uri,
        projection: Array<out String>?,
        selection: String?,
        selectionArgs: Array<out String>?,
        sortOrder: String?,
    ): Cursor {
        val text = VivoIslandPublisher.currentState()
        return MatrixCursor(arrayOf(COLUMN_STATUS)).apply {
            addRow(arrayOf<Any?>(text))
        }
    }

    override fun getType(uri: Uri): String = "vnd.android.cursor.item/vnd.$AUTHORITY.status"

    override fun insert(uri: Uri, values: ContentValues?): Uri? = null

    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0

    override fun update(
        uri: Uri,
        values: ContentValues?,
        selection: String?,
        selectionArgs: Array<out String>?,
    ): Int = 0

    companion object {
        const val AUTHORITY = "io.github.mangi.eta.islandstate"
        const val PATH_STATUS = "status"
        const val COLUMN_STATUS = "status"
        val CONTENT_URI: Uri = Uri.parse("content://$AUTHORITY/$PATH_STATUS")
    }
}
