package io.github.mangi.eta.agent.overlay

/**
 * 「正在读取主屏幕」的信号灯。
 *
 * 官方行为是：只有 Eta 真的要截屏/读屏时，屏幕边缘才出现一圈光圈，
 * 用来告诉用户「现在正在看你的屏幕」。任务在跑但没读屏时屏幕应该是干净的，
 * 所以氛围光和状态胶囊必须解耦。
 *
 * 截屏发生在无障碍服务、设备控制器等多个位置，它们都不持有 RuntimeService，
 * 这里用一个进程内信号把调用转给注册方（AgentRuntimeService）。
 */
internal object ScreenReadGlowSignal {

    @Volatile
    private var handler: (() -> Unit)? = null

    fun register(block: () -> Unit) {
        handler = block
    }

    fun unregister() {
        handler = null
    }

    /** 读屏前调用；没有注册方（运行时服务未起）时静默忽略。 */
    fun pulse() {
        runCatching { handler?.invoke() }
    }
}
