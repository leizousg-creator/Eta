package io.github.mangi.eta.agent.overlay

/**
 * 「正在读取 / 操作屏幕」的信号灯。
 *
 * 官方行为：Eta 在读屏或操作主屏期间，屏幕边缘的光圈持续亮着，读屏结束就灭。
 * 所以这里用成对的 acquire/release（带引用计数，允许嵌套），而不是一次性脉冲。
 *
 * 截屏发生在无障碍服务、设备控制器等多个位置，它们都不持有 RuntimeService，
 * 这里用一个进程内信号把调用转给注册方（AgentRuntimeService）。
 */
internal object ScreenReadGlowSignal {

    @Volatile
    private var onBegin: (() -> Unit)? = null

    @Volatile
    private var onEnd: (() -> Unit)? = null

    private val depth = java.util.concurrent.atomic.AtomicInteger(0)

    fun register(begin: () -> Unit, end: () -> Unit) {
        onBegin = begin
        onEnd = end
    }

    fun unregister() {
        onBegin = null
        onEnd = null
        depth.set(0)
    }

    /** 开始读屏/操作；计数从 0 变 1 时才真正点亮。 */
    fun acquire() {
        if (depth.incrementAndGet() == 1) runCatching { onBegin?.invoke() }
    }

    /** 结束；计数回到 0 才熄灭，嵌套调用不会提前灭。 */
    fun release() {
        val left = depth.decrementAndGet()
        if (left <= 0) {
            depth.set(0)
            runCatching { onEnd?.invoke() }
        }
    }

    /** 包一段读屏操作：异常也会走 release，不会留下常亮的光圈。 */
    fun <T> around(block: () -> T): T {
        acquire()
        return try {
            block()
        } finally {
            release()
        }
    }
}
