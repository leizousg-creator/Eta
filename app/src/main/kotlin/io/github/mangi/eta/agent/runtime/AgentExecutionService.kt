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
import io.github.mangi.eta.agent.island.VivoCapsuleExtras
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

        // 原子岛：同一份通知的另一种呈现。岛和 promoted ongoing 同时开，顶部会出现两个胶囊，
        // 所以有岛时不申请 Live Update；GUI 悬浮窗接管顶部视觉位时同样让位。
        // 与 3.4.4 一致：只要真有任务在跑就上岛，不看 suppressLiveUpdate。
        // 那个标志是给 Live Update 用的，拿它门控岛会导致一调用 GUI 工具岛就被撤掉。
        val hasActiveTask = activeRunCount > 0 || leases.count() > 0
        val islandText = if (status != null && VivoCapsuleExtras.isSupported() && hasActiveTask) {
            status.shortText()
        } else {
            null
        }
        if (islandText != null) {
            // 3.4.4 实测可行的唯一路径：把 superx 字段写进通知 extras。
            VivoCapsuleExtras.apply(this, builder, islandText)
            // 岛卡片显示的是通知的 largeIcon：给它彩色的应用图标，
            // 收起后的胶囊走 ic_notification（单色镂空），两者的分工与官方一致。
            launcherLargeIcon()?.let { icon -> builder.setLargeIcon(icon) }
        }

        // 只有 Agent run 在跑、且当前未由 GUI 悬浮窗接管顶部视觉位时才申请提升为 Live Update；
        // GUI 运行或虚拟屏微缩镜显示期间退回普通前台通知，避免顶部同时出现两个胶囊冲突。
        if (status != null && islandText == null && !suppressLiveUpdate &&
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.BAKLAVA
        ) {
            builder
                // bigText 给空串时系统会在卡片中间留一条纯白横条；填上当前动作就消失。
                .setStyle(Notification.BigTextStyle().bigText(status.shortText()))
                .setShortCriticalText(status.shortText())
            if (startedAtSnapshot > 0L) {
                builder
                    .setWhen(startedAtSnapshot)
                    .setShowWhen(true)
                    .setUsesChronometer(true)
            }
            // 请求方法从 API 36.1 才公开；标准 extra 也可供支持该协议的 API 36 系统读取。
            builder.extras.putBoolean("android.requestPromotedOngoing", true)
        }
        return builder.build()
    }

    /**
     * 岛卡片显示的是通知的 largeIcon。这里按自适应图标的方式把彩色图标铺成白底位图，
     * 与桌面上看到的应用图标一致；收起后的胶囊走 ic_notification（单色镂空）。
     */
    private fun launcherLargeIcon(): android.graphics.Bitmap? = runCatching {
        val size = resources.getDimensionPixelSize(android.R.dimen.notification_large_icon_width)
            .coerceAtLeast(192)
        val bitmap = android.graphics.Bitmap.createBitmap(
            size,
            size,
            android.graphics.Bitmap.Config.ARGB_8888,
        )
        val canvas = android.graphics.Canvas(bitmap)
        canvas.drawColor(android.graphics.Color.WHITE)
        getDrawable(R.drawable.ic_launcher_background)?.let { drawable ->
            drawable.setBounds(0, 0, size, size)
            drawable.draw(canvas)
        }
        getDrawable(R.drawable.ic_launcher_foreground)?.let { drawable ->
            drawable.setBounds(0, 0, size, size)
            drawable.draw(canvas)
        }
        bitmap
    }.getOrNull()

    /** 状态栏胶囊约 7 个字符可完整显示；更长时只取动作，具体目标留在应用内。 */    private fun AgentOverlayStatus.shortText(): String = when (this) {
        is AgentOverlayStatus.RunningTool, is AgentOverlayStatus.HostedToolRunning -> getString(R.string.execution_chip_running)
        AgentOverlayStatus.Paused -> getString(R.string.overlay_paused)
        AgentOverlayStatus.Stopping -> getString(R.string.overlay_stopping)
        AgentOverlayStatus.GeneratingAnswer -> getString(R.string.execution_chip_answering)
        else -> getString(R.string.overlay_reasoning)
    }

    companion object {
        private const val CHANNEL = "eta_execution"
        private const val NOTIFICATION_ID = 1107
        private const val ACTION_STOP = "io.github.mangi.eta.action.STOP_USER_EXECUTION"
        private const val BRAND_COLOR = 0xFF4285F4.toInt()

        /** 原子岛续期间隔：必须小于 [VivoCapsuleExtras.CAPSULE_SHOW_SECONDS]。 */
        private const val CAPSULE_HEARTBEAT_MS = 6000L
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
