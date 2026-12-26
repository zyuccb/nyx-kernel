package me.weishu.kernelsu.ui.util

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import me.weishu.kernelsu.data.nyx.NyxRepository
import me.weishu.kernelsu.data.nyx.NyxStore
import me.weishu.kernelsu.data.nyx.NyxTriggerEngine
import me.weishu.kernelsu.data.nyx.localTriggerDetectors
import me.weishu.kernelsu.ui.MainActivity

/**
 * 检测器监测前台服务（只做管理器本地检测与既有本地动作，无内核写入）：
 * - 只有配置中存在“触发本地策略”模式检测器时才会启动/保持运行；全部仅观察时 ViewModel 不会启动；
 * - 不监听开机广播、不自动重启（START_NOT_STICKY）；进程/服务不在时不会触发；
 * - 轮询检测器运行/前台状态，交由 NyxTriggerEngine 记录触发并通过既有 Natives profile API 执行本地动作；
 * - 服务通知常驻并明确显示“Nyx 监测”，不伪装系统通知；停止触发模式/关闭本地动作时 stopSelf。
 */
class NyxMonitorService : Service() {
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var loopJob: Job? = null
    private lateinit var store: NyxStore
    private lateinit var repo: NyxRepository
    private lateinit var engine: NyxTriggerEngine
    private lateinit var notificationManager: NotificationManager

    companion object {
        const val CHANNEL_ID = "nyx_monitor_channel"
        const val NOTIFICATION_ID = 0x4E59
        private const val INTERVAL_MS = 5_000L

        @Volatile
        var isRunning: Boolean = false
            private set

        @Volatile
        var lastSummary: String = ""
            private set

        fun start(context: Context) {
            val intent = Intent(context.applicationContext, NyxMonitorService::class.java)
            runCatching { context.applicationContext.startForegroundService(intent) }
        }

        fun stop(context: Context) {
            val intent = Intent(context.applicationContext, NyxMonitorService::class.java)
            runCatching { context.applicationContext.stopService(intent) }
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        store = NyxStore(applicationContext)
        repo = NyxRepository(applicationContext)
        engine = NyxTriggerEngine(applicationContext)
        notificationManager = getSystemService(NotificationManager::class.java)
        createChannel()
        isRunning = true
        lastSummary = "监测服务启动中"
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val config = store.loadConfig()
        // 只有“触发本地策略”检测器且已发布目标/UID 有效时才需要前台监测；否则服务必须停止。
        val triggerEnabled = triggerReady(config)
        val notification = buildNotification("正在读取检测器状态")
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE,
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
        if (!triggerEnabled) {
            lastSummary = "没有具备有效已发布目标/UID 的触发检测器；监测服务停止"
            stopSelf()
            return START_NOT_STICKY
        }
        if (loopJob?.isActive != true) {
            loopJob = serviceScope.launch { monitorLoop() }
        }
        return START_NOT_STICKY
    }

    private fun triggerReady(config: me.weishu.kernelsu.data.nyx.NyxControlConfig): Boolean =
        config.localTriggerDetectors.isNotEmpty() &&
            config.localPolicyActionsEnabled &&
            runCatching { store.hasEligibleTriggerTarget(config) }.getOrDefault(false)

    private suspend fun monitorLoop() {
        while (serviceScope.isActive) {
            val config = runCatching { store.loadConfig() }.getOrNull()
            if (config == null) {
                lastSummary = "读取配置失败；监测停止"
                stopSelf()
                break
            }
            if (!triggerReady(config)) {
                lastSummary = "触发模式已移除，或已发布目标/UID 失效；监测停止"
                stopSelf()
                break
            }
            try {
                val policyState = store.loadPolicyState()
                val statuses = repo.probeDetectors(config.detectors)
                val tick = engine.onStatuses(config, policyState.published, statuses)
                lastSummary = tick.summary
                updateNotification(tick.summary)
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (error: Throwable) {
                lastSummary = "监测轮询失败：${error.message ?: error.javaClass.simpleName}"
                runCatching { updateNotification(lastSummary) }
            }
            delay(INTERVAL_MS)
        }
    }

    private fun createChannel() {
        val channel = NotificationChannel(
            CHANNEL_ID,
            "Nyx 检测器监测",
            NotificationManager.IMPORTANCE_LOW,
        ).apply {
            description = "管理器本地检测器触发监测（仅本地动作，无内核写入）"
            setShowBadge(false)
            enableLights(false)
            enableVibration(false)
            setSound(null, null)
        }
        notificationManager.createNotificationChannel(channel)
    }

    private fun buildNotification(text: String) =
        NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_notify_sync)
            .setContentTitle("Nyx 监测")
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setContentIntent(
                PendingIntent.getActivity(
                    this,
                    0,
                    Intent(this, MainActivity::class.java).addFlags(
                        Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP,
                    ),
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
                ),
            )
            .build()

    private fun updateNotification(text: String) {
        runCatching {
            notificationManager.notify(NOTIFICATION_ID, buildNotification(text))
        }
    }

    override fun onDestroy() {
        isRunning = false
        lastSummary = ""
        loopJob?.cancel()
        serviceScope.cancel()
        stopForeground(STOP_FOREGROUND_REMOVE)
        super.onDestroy()
    }
}
