package io.github.mangi.eta.agent.runtime

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.KeyguardManager
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import io.github.mangi.eta.R
import io.github.mangi.eta.agent.overlay.AgentOverlayStatus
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
    private var lastStartId = 0
    @Volatile private var startRejected = false

    /**
     * 系统「锁屏显示敏感内容」默认允许，VISIBILITY_PRIVATE 只在用户主动关闭时才生效；
     * 任务原文可能很私密，因此息屏或锁定期间主动改发脱敏内容。
     * 息屏时键盘锁可能延迟上锁，故 SCREEN_OFF 即视为锁定，直到 USER_PRESENT 或亮屏且未上锁。
     */
    private var lockScreenRedacted = false
    private val lockStateReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            when (intent.action) {
                Intent.ACTION_SCREEN_OFF -> updateLockScreenRedaction(true)
                Intent.ACTION_USER_PRESENT -> updateLockScreenRedaction(false)
                Intent.ACTION_SCREEN_ON -> updateLockScreenRedaction(isKeyguardLocked())
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        instance = this
        leases.attachOwner(owner)
        val manager = getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL, getString(R.string.execution_channel), NotificationManager.IMPORTANCE_LOW),
        )
        lockScreenRedacted = !getSystemService(PowerManager::class.java).isInteractive || isKeyguardLocked()
        ContextCompat.registerReceiver(
            this,
            lockStateReceiver,
            IntentFilter().apply {
                addAction(Intent.ACTION_SCREEN_OFF)
                addAction(Intent.ACTION_SCREEN_ON)
                addAction(Intent.ACTION_USER_PRESENT)
            },
            ContextCompat.RECEIVER_NOT_EXPORTED,
        )
        ensureForeground()
    }

    private fun isKeyguardLocked(): Boolean = getSystemService(KeyguardManager::class.java).isKeyguardLocked

    private fun updateLockScreenRedaction(redacted: Boolean) {
        if (lockScreenRedacted == redacted) return
        lockScreenRedacted = redacted
        if (foregroundActive) refreshNotification()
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
        lastStartId = startId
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
        unregisterReceiver(lockStateReceiver)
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
            // acquire 可能在其他线程发起 startForegroundService：按 startId 停止，有新启动时保留服务并由其 onStartCommand 重新进入前台
            stopSelf(lastStartId)
            // ETA-FORK(原子岛): 任务结束要把岛状态清掉——provider 一直返回上一次文案时，
            // 岛进程每 3 秒轮询到的还是「操作中」，岛就永远撤不下来。
            VivoIslandPublisher.hide(this)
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
        val content = ExecutionNotificationContent.of(resources, status, taskCount, currentTaskTitle, backgroundCommandLabels)
        val tap = if (content.kind == ExecutionNotificationContent.Kind.BACKGROUND_COMMANDS) {
            PendingIntent.getActivity(
                this, 2,
                Intent(this, MainActivity::class.java)
                    .setAction(MainActivity.ACTION_OPEN_TERMINAL)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
        } else {
            open
        }
        // ETA-FORK(原子岛): 正文必须始终有内容——岛卡片要靠 notification 的 android.text 渲染，
        // 空正文会让插件拿不到文本而不建卡。上游 publicText 只在 AGENT_RUN 下为 chip、TASKS 下非空，两条路都满足。
        val builder = NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_notification)
            .setColor(BRAND_COLOR)
            .setContentTitle(if (lockScreenRedacted) content.publicTitle else content.title)
            .setContentText(if (lockScreenRedacted) content.publicText else content.text)
            .setContentIntent(tap)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)

        val publicBuilder = NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_notification)
            .setColor(BRAND_COLOR)
            .setContentTitle(content.publicTitle)
            .setContentText(content.publicText)
            .setOngoing(true)

        when (content.kind) {
            ExecutionNotificationContent.Kind.AGENT_RUN -> {
                builder
                    .addAction(0, getString(R.string.execution_action_open), open)
                    .addAction(0, getString(R.string.execution_action_stop), stop)
                if (startedAtSnapshot > 0L) {
                    builder.setWhen(startedAtSnapshot).setShowWhen(true).setUsesChronometer(true)
                    publicBuilder.setWhen(startedAtSnapshot).setShowWhen(true).setUsesChronometer(true)
                }
            }
            ExecutionNotificationContent.Kind.BACKGROUND_COMMANDS -> builder
                .addAction(0, getString(R.string.execution_action_open), tap)
                .addAction(0, getString(R.string.execution_action_stop), stop)
            ExecutionNotificationContent.Kind.TASKS -> builder.addAction(0, getString(R.string.execution_stop), stop)
        }

        // 只有 Agent run 在跑、且当前未由 GUI 悬浮窗接管顶部视觉位时才申请提升为 Live Update；
        // GUI 运行或虚拟屏微缩镜显示期间退回普通前台通知，避免顶部同时出现两个胶囊冲突。
        // ETA-FORK(原子岛): vivo 上有活跃任务时让岛优先——官方 Eta AI 4.0.0 的 dex 里没有
        // superx/island 字符串，只有 promoted ongoing；vivo 会把它自动渲染成岛胶囊。
        val hasActiveTask = activeRunCount > 0 || leases.count() > 0
        val islandPreferred = VivoCapsuleExtras.isSupported() && hasActiveTask
        if (content.chipText != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.BAKLAVA &&
            (!suppressLiveUpdate || islandPreferred)
        ) {
            if (islandPreferred) {
                // 运行中：不确定进度条形态，岛内显示短文案，默认 30 秒后自动收起（心跳会续期）
                builder
                    .setStyle(NotificationCompat.ProgressStyle().setProgressIndeterminate(true))
                    .setOngoing(true)
                    .setShortCriticalText(status?.islandShortText() ?: "")
                    .setTimeoutAfter(LIVE_UPDATE_TIMEOUT_MS)
            } else {
                // 不设置 Style：标准模板满足提升条件，标题、正文、胶囊与计时器由各 ROM 按字段自行取用。
                // ETA-FORK(原子岛): 胶囊短文案沿用岛专用短词（如 tap_element → 「点击」），不是上游的通用状态词。
                builder.setShortCriticalText(status?.islandShortText() ?: content.chipText)
            }
            // 请求方法从 API 36.1 才公开；标准 extra 也可供支持该协议的 API 36 系统读取。
            builder.setRequestPromotedOngoing(true)
        } else if (status != null && islandPreferred) {
            // Android 15 及以下没有 Live Update（API 36 才有）。
            // extras 那条路实测被 NMS 拒了（日志 superx handle result false value 2210），
            // 第三方应用写 superx 字段在系统侧就被拦。
            // 真正可行的是 hook 岛进程直接投递 bean——originos-notify-island 就是这么做的。
            // superx extras 只认平台 Notification.Builder：先 build 出 Compat 通知拿 extras，
            // 再在平台 builder 上补写岛字段，返回的通知沿用同一 extras 实例。
            val islandExtras = builder.build().extras
            val islandBuilder = Notification.Builder(this, CHANNEL)
                .setSmallIcon(R.drawable.ic_notification)
                .setColor(BRAND_COLOR)
                .setOngoing(true)
                .addExtras(islandExtras)
            VivoCapsuleExtras.apply(this, islandBuilder, status.islandShortText())
            VivoIslandPublisher.publish(
                this,
                status.islandShortText(),
                VivoCapsuleExtras.CAPSULE_SHOW_SECONDS,
            )
        }
        return builder.setPublicVersion(publicBuilder.build()).build()
    }

    /**
     * ETA-FORK(原子岛): 岛内短文案。
     * 工具名本身就是动作，直接用中文短名（「打开应用」「执行命令」「点击元素」），
     * 不再统一成「操作中」；岛收起态只有约 7 个字宽，超出截断避免被系统裁成半截。
     */
    private fun AgentOverlayStatus.islandShortText(): String = when (this) {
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
        private var currentTaskTitle: String = ""
        private var backgroundCommandLabels: List<String> = emptyList()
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
            taskTitle: String = "",
            suppressLiveUpdate: Boolean = false,
        ) {
            mainHandler.post {
                runStatus = status
                this.activeRunCount = activeRunCount
                currentConversationId = conversationId
                currentArchivedSource = archivedSource
                currentArchivedKey = archivedKey
                currentStartedAtEpochMs = startedAtEpochMs
                currentTaskTitle = taskTitle
                this.suppressLiveUpdate = suppressLiveUpdate
                val count = if (activeRunCount > 0) activeRunCount else leases.count()
                val content = ExecutionNotificationContent.of(context.resources, status, count, taskTitle, backgroundCommandLabels)
                val signature = listOf(
                    content, conversationId, archivedSource, archivedKey, startedAtEpochMs, suppressLiveUpdate,
                ).joinToString("|")
                if (signature == publishedSignature) return@post
                publishedSignature = signature
                instance?.takeIf { it.foregroundActive }?.refreshNotification()
            }
        }

        /** 后台命令的说明（无说明时为命令本身），按启动时间倒序；仅在没有 Agent run 时展示。 */
        fun updateBackgroundCommands(labels: List<String>) {
            mainHandler.post {
                if (labels == backgroundCommandLabels) return@post
                backgroundCommandLabels = labels
                instance?.takeIf { it.foregroundActive }?.refreshNotification()
            }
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
