package io.github.mangi.eta.fork.backup

import android.content.Context

/** AutoBackup 的 internals 是 private；测试通过反射驱动 prune，并暴露常量。 */
internal object AutoBackupTestSupport {
    const val FOLDER = "EtaAutoBackup"
    const val PREFIX = "eta-auto-"

    /** 通过反射调用 private prune(context)，返回删除数量。 */
    fun invokePrune(context: Context): Int {
        val method = AutoBackup::class.java.getDeclaredMethod("prune", Context::class.java)
        method.isAccessible = true
        return method.invoke(AutoBackup, context) as Int
    }
}
