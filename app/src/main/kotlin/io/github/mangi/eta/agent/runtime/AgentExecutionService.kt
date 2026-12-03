package io.github.mangi.eta.agent.runtime

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import io.github.mangi.eta.R
import io.github.mangi.eta.agent.overlay.AgentOverlayStatus
import io.github.mangi.eta.agent.overlay.localizedText
import io.github.mangi.eta.agent.overlay.islandActionText
import io.github.mangi.eta.agent.overlay.toolDisplayName
import io.github.mangi.eta.agent.island.VivoCapsuleExtras
import io.github.mangi.eta.agent.island.VivoIslandPublisher
import io.github.mangi.eta.core.AndroidAgentLogger
import io.github.mangi.eta.core.safeLogType
import io.github.mangi.eta.ui.MainActivity
import java.util.concurrent.atomic.AtomicLong

/** 只在用户任务存活期间持有前台执行生命周期；进程被系统停止后不重放任务。 */
internal class AgentExecutionService : Service() {
    private val stopQueue = ExecutionStopQueue { failure ->
        AndroidAgentLogger.warn("Execution task stop failed: type=${failure.safeLogType()}")
    }
    private val owner = ownerSequence.incrementAndGet()
    private var foregroundActive = false
    @Volatile private var startRejected = false

    override fun onCreate() {
        super.onCreate()
        instance = this
        leases.attachOwner(owner)
        val manager = getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL, getString(R.string.execution_channel), NotificationManager.IMPORTANCE_LOW),
        )
        ensureForeground()
    }

    private fun ensureForeground() {
        if (foregroundActive || startRejected) return
        leases.attachOwner(owner)
        try {
            startForeground(NOTIFICATION_ID, notification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
            foregroundActive = true
            scheduleCapsuleHeartbeat()
        } catch (failure: RuntimeException) {
            startRejected = true
            AndroidAgentLogger.warn("Execution service foreground failed: type=${failure.safeLogType()}")
            stopTasks(startFailed = true)
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopTasks()
        } else {
            ensureForeground()
            refreshNotification()
        }
        return START_NOT_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        if (instance === this) instance = null
        // 销毁时同样收回本服务拥有的任务。回收在独立有界工作线程上完成，不阻塞 Main。
        mainHandler.removeCallbacks(capsuleHeartbeat)
        stopQueue.close(leases.drainOwner(owner))
        super.onDestroy()
    }

    /**
     * 原子岛心跳。
     *
     * superx 的 `showTime` 只有几秒，且系统只在「通知数据变化」时才刷新岛；
     * 任务跑到一半很久没有新事件，岛就会自己消失。这里按固定间隔重发同一条通知续期。
     * SystemUI 侧对相同数据会去重（日志 `data not changed`），不会出现重复动画。
     */
    private fun scheduleCapsuleHeartbeat() {
        mainHandler.removeCallbacks(capsuleHeartbeat)
        mainHandler.postDelayed(capsuleHeartbeat, CAPSULE_HEARTBEAT_MS)
    }

    private val capsuleHeartbeat = object : Runnable {
        override fun run() {
            if (instance !== this@AgentExecutionService || !foregroundActive) return
            // 只在「真的有 agent run 在跑」时续期。
            // 服务可能因为终端会话、Linux 启动等长驻任务长时间停在前台，
            // 那种情况下续期会让岛永久挂在「操作中」，属于明确的回归。
            if (runStatus == null && activeRunCount == 0) {
                AndroidAgentLogger.info("Island heartbeat stopped: no active run")
                return
            }
            refreshNotification()
            if (foregroundActive) mainHandler.postDelayed(this, CAPSULE_HEARTBEAT_MS)
        }
    }

    private fun stopTasks(startFailed: Boolean = false) {
        val callbacks = leases.drain(startFailed)
        stopQueue.submit(callbacks) {
            mainHandler.post { if (instance === this) refreshNotification() }
        }
    }

    private fun refreshNotification() {
        if (leases.closeOwnerIfIdle(owner)) {
            foregroundActive = false
            stopForeground(STOP_FOREGROUND_REMOVE)
            // 任务结束要把岛状态清掉：provider 一直返回上一次的文案时，
            // 岛进程每 3 秒轮询到的还是「操作中」，岛就永远撤不下来。
            VivoIslandPublisher.hide(this)
            stopSelf()
        } else {
            getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, notification())
        }
    }

    private fun notification(): Notification {
        val status = runStatus
        val conversationIdSnapshot = currentConversationId
        val archivedSourceSnapshot = currentArchivedSource
        val archivedKeySnapshot = currentArchivedKey
        val startedAtSnapshot = currentStartedAtEpochMs

        val openIntent = Intent(this, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            .apply {
                when {
                    conversationIdSnapshot.isNotBlank() -> {
                        action = MainActivity.ACTION_OPEN_CONVERSATION_ID
                        putExtra(MainActivity.EXTRA_CONVERSATION_ID, conversationIdSnapshot)
                    }
                    archivedSourceSnapshot.isNotBlank() && archivedKeySnapshot.isNotBlank() -> {
                        action = MainActivity.ACTION_OPEN_ARCHIVED_CONVERSATION
                        putExtra(MainActivity.EXTRA_HANDOFF_SOURCE, archivedSourceSnapshot)
                        putExtra(MainActivity.EXTRA_CONVERSATION_KEY, archivedKeySnapshot)
                    }
                }
            }
        val open = PendingIntent.getActivity(
            this, 0, openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val stop = PendingIntent.getService(
            this, 1, Intent(this, AgentExecutionService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val taskCount = if (activeRunCount > 0) activeRunCount else leases.count()
        val headline = executionHeadline(this, status, taskCount)
        // 正文必须始终有内容：岛卡片要靠 notification 的 android.text 渲染，
        // 只在 status == null 时设 contentText 会让插件拿不到文本而不建卡。
        val summary = resources.getQuantityString(R.plurals.execution_summary, taskCount, taskCount)
        val contentText = when {
            status == null -> summary
            taskCount <= 1 -> status.localizedText(resources)
            else -> "$summary · ${status.localizedText(resources)}"
        }
        val builder = Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_notification)
            .setColor(BRAND_COLOR)
            .setContentTitle(headline)
            .setContentText(contentText)
            .setContentIntent(open)
            .setOngoing(true)
            .setOnlyAlertOnce(true)

        if (status != null) {
            builder
                .addAction(Notification.Action.Builder(null, getString(R.string.execution_action_open), open).build())
                .addAction(Notification.Action.Builder(null, getString(R.string.execution_action_stop), stop).build())
        } else {
            builder
                .addAction(Notification.Action.Builder(null, getString(R.string.execution_stop), stop).build())
        }

        // 原子岛走 Android 16 的 Live Update：vivo 会把 promoted ongoing 的通知
        // 自动渲染成岛胶囊。官方 Eta AI 4.0.0 就是这么做的——
        // 它的 dex 里没有任何 superx/island 字符串，只有
        // ProgressStyle + setShortCriticalText + android.requestPromotedOngoing。
        val hasActiveTask = activeRunCount > 0 || leases.count() > 0
        // vivo 上有活跃任务时让岛优先（理由见上）。
        val islandPreferred = VivoCapsuleExtras.isSupported() && hasActiveTask
        if (status != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.BAKLAVA &&
            (!suppressLiveUpdate || islandPreferred)
        ) {
            if (islandPreferred) {
                // 运行中：不确定进度条形态，岛内显示 shortText，默认 30 秒后自动收起
                builder
                    .setStyle(Notification.ProgressStyle().setProgressIndeterminate(true))
                    .setOngoing(true)
                    .setShortCriticalText(status.shortText())
                    .setTimeoutAfter(LIVE_UPDATE_TIMEOUT_MS)
            } else {
                builder
                    .setStyle(Notification.BigTextStyle().bigText(status.shortText()))
                    .setShortCriticalText(status.shortText())
            }
            if (startedAtSnapshot > 0L) {
                builder
                    .setWhen(startedAtSnapshot)
                    .setShowWhen(true)
                    .setUsesChronometer(true)
            }
            // 请求方法从 API 36.1 才公开；标准 extra 也可供支持该协议的 API 36 系统读取。
            builder.extras.putBoolean("android.requestPromotedOngoing", true)
        } else if (status != null && islandPreferred) {
            // Android 15 及以下没有 Live Update（API 36 才有）。
            // extras 那条路实测被 NMS 拒了（日志 superx handle result false value 2210），
            // 第三方应用写 superx 字段在系统侧就被拦。
            // 真正可行的是 hook 岛进程直接投递 bean——originos-notify-island 就是这么做的。
            VivoCapsuleExtras.apply(this, builder, status.shortText())
            VivoIslandPublisher.publish(
                this,
                status.shortText(),
                VivoCapsuleExtras.CAPSULE_SHOW_SECONDS,
            )
        }
        return builder.build()
    }

    /** 状态栏胶囊约 7 个字符可完整显示；更长时只取动作，具体目标留在应用内。 */
    private fun AgentOverlayStatus.shortText(): String = when (this) {
        // 工具名本身就是动作，直接用中文短名（「打开应用」「执行命令」「点击元素」）。
        // 之前统一成「操作中」，用户看不出在忙什么，等于白占一格状态栏。
        is AgentOverlayStatus.RunningTool -> shortToolText(name)
        is AgentOverlayStatus.HostedToolRunning -> shortToolText(name)
        AgentOverlayStatus.Paused -> getString(R.string.overlay_paused)
        AgentOverlayStatus.Stopping -> getString(R.string.overlay_stopping)
        AgentOverlayStatus.GeneratingAnswer -> getString(R.string.execution_chip_answering)
        else -> getString(R.string.overlay_reasoning)
    }

    /** 岛收起态只有约 7 个字宽，超出直接截断，避免被系统裁成半截。 */
    private fun shortToolText(name: String): String {
        // 先用岛专用短词（「执行命令」「打开应用」「点击」），没有再退回工具中文名。
        val full = islandActionText(name)
            ?: runCatching { toolDisplayName(resources, name) }.getOrNull().orEmpty()
        if (full.isBlank()) return getString(R.string.execution_chip_running)
        return if (full.length <= ISLAND_TEXT_MAX_CHARS) {
            full
        } else {
            full.take(ISLAND_TEXT_MAX_CHARS - 1) + "…"
        }
    }

    companion object {
        /** 岛收起态可完整显示的字符数，超出按「前 N-1 + …」截断。 */
        private const val ISLAND_TEXT_MAX_CHARS = 7
        private const val CHANNEL = "eta_execution"
        private const val NOTIFICATION_ID = 1107
        private const val ACTION_STOP = "io.github.mangi.eta.action.STOP_USER_EXECUTION"
        private const val BRAND_COLOR = 0xFF4285F4.toInt()

        /** 原子岛续期间隔：必须小于 [VivoCapsuleExtras.CAPSULE_SHOW_SECONDS]。 */
        private const val CAPSULE_HEARTBEAT_MS = 6000L

        /** Live Update 存活窗口。对齐那份 4.0.0 fork 的 0x927c0 = 600000ms（10 分钟）。 */
        private const val LIVE_UPDATE_TIMEOUT_MS = 600_000L
        private val leases = ExecutionLeaseRegistry()
        private val ownerSequence = AtomicLong()
        private val mainHandler = Handler(Looper.getMainLooper())
        @Volatile private var instance: AgentExecutionService? = null
        private var runStatus: AgentOverlayStatus? = null
        private var activeRunCount = 0
        private var currentConversationId: String = ""
        private var currentArchivedSource: String = ""
        private var currentArchivedKey: String = ""
        private var currentStartedAtEpochMs: Long = 0L
        private var suppressLiveUpdate: Boolean = false
        private var publishedSignature: String? = null

        /**
         * Agent run 的当前状态，供通知与状态栏胶囊展示；null 表示没有 Agent run 在跑。
         * 只在离散展示字段变化时刷新通知，避免流式事件把通知更新频率推到系统限流。
         */
        fun updateRunStatus(
            context: Context,
            status: AgentOverlayStatus?,
            activeRunCount: Int,
            conversationId: String = "",
            archivedSource: String = "",
            archivedKey: String = "",
            startedAtEpochMs: Long = 0L,
            suppressLiveUpdate: Boolean = false,
        ) {
            mainHandler.post {
                runStatus = status
                this.activeRunCount = activeRunCount
                currentConversationId = conversationId
                currentArchivedSource = archivedSource
                currentArchivedKey = archivedKey
                currentStartedAtEpochMs = startedAtEpochMs
                this.suppressLiveUpdate = suppressLiveUpdate
                val count = if (activeRunCount > 0) activeRunCount else leases.count()
                val headline = executionHeadline(context, status, count)
                val signature = "$headline|$conversationId|$archivedSource|$archivedKey|$count|${status != null}|$suppressLiveUpdate"
                if (signature == publishedSignature) return@post
                publishedSignature = signature
                instance?.takeIf { it.foregroundActive }?.refreshNotification()
            }
        }

        private fun executionHeadline(
            context: Context,
            status: AgentOverlayStatus?,
            taskCount: Int,
        ): String {
            if (status == null) return context.getString(R.string.execution_title)
            val statusLabel = status.localizedText(context.resources)
            return if (taskCount > 1) "$statusLabel · $taskCount" else statusLabel
        }

        /** 必须从有效的用户入口取得引用，再创建会话或子进程；失败时调用方不启动任务。 */
        fun acquire(
            context: Context,
            id: String,
            allowBoundFallback: Boolean = false,
            onStop: () -> Unit,
        ): Boolean {
            if (instance?.startRejected == true) return false
            if (!leases.acquire(id, allowBoundFallback, onStop)) return true
            return try {
                context.applicationContext.startForegroundService(Intent(context, AgentExecutionService::class.java))
                true
            } catch (failure: RuntimeException) {
                leases.release(id)
                AndroidAgentLogger.warn("Execution service start rejected: type=${failure.safeLogType()}")
                false
            }
        }

        fun release(id: String) {
            leases.release(id)
            mainHandler.post { instance?.refreshNotification() }
        }
    }
}
