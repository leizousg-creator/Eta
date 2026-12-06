package io.github.mangi.eta.ui.markdown.rich

/**
 * 表单提交出口。
 *
 * 表单卡片埋在 markdown 渲染层里，逐层把 onSend 传下来会污染整条调用链；
 * 这里用进程内总线：聊天界面在组合时注册自己的发送回调，表单提交时直接调用。
 * 同一时刻只有一个前台会话，不存在串台问题。
 */
internal object RichFormSubmitBus {

    @Volatile
    var submitter: ((String) -> Unit)? = null

    fun submit(text: String) {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return
        runCatching { submitter?.invoke(trimmed) }
    }
}
