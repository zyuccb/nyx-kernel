package me.weishu.kernelsu.ui

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import me.weishu.kernelsu.ui.screen.settings.NyxPolicyStore
import me.weishu.kernelsu.ui.util.execKsud

class NyxAutoHideService : Service() {
    private var lastPkg = ""
    private val handler = Handler(Looper.getMainLooper())
    private val tick = object : Runnable {
        override fun run() {
            runCatching { scan() }
            handler.postDelayed(this, 2500)
        }
    }

    override fun onCreate() {
        super.onCreate()
        startForeground(NOTIFY_ID, buildNotification())
        handler.post(tick)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int = START_STICKY

    override fun onDestroy() {
        handler.removeCallbacks(tick)
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun scan() {
        val usm = getSystemService(Context.USAGE_STATS_SERVICE) as UsageStatsManager
        val now = System.currentTimeMillis()
        val events: UsageEvents = usm.queryEvents(now - 15000, now)
        val e = UsageEvents.Event()
        var top = lastPkg
        while (events.hasNextEvent()) {
            events.getNextEvent(e)
            if (e.eventType == UsageEvents.Event.MOVE_TO_FOREGROUND) top = e.packageName
        }
        if (top == lastPkg) return
        lastPkg = top
        val denied = runCatching { NyxPolicyStore.denied(this) }.getOrDefault(emptySet())
        val strict = denied.contains(top) || BANK_APPS.any { top.startsWith(it) }
        val keys = if (strict) STRICT_KEYS else NORMAL_KEYS
        runCatching { keys.forEach { (k, v) -> execKsud("susfs config set " + k + " " + v) } }
    }

    private fun buildNotification(): Notification {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val ch = NotificationChannel(CHANNEL_ID, "Nyx 自动隐藏", NotificationManager.IMPORTANCE_LOW)
        nm.createNotificationChannel(ch)
        return Notification.Builder(this, CHANNEL_ID)
            .setContentTitle("Nyx 自动隐藏运行中")
            .setContentText("检测到银行类应用时自动切严格隐藏")
            .setSmallIcon(me.weishu.kernelsu.R.drawable.ic_launcher_foreground)
            .setOngoing(true)
            .build()
    }

    companion object {
        private const val CHANNEL_ID = "nyx_auto_hide"
        private const val NOTIFY_ID = 20101
        val BANK_APPS = listOf(
            "com.icbc", "cmb.pb", "com.chinamworld", "com.android.bankabc",
            "com.unionpay", "com.eg.android.AlipayGphone", "com.tencent.mm",
        )
        val STRICT_KEYS = listOf(
            "hide_sus_mounts_for_all_procs" to "1",
            "enable_cleanup_residue" to "1",
            "enable_avc_log_spoofing" to "1",
            "uname_value" to "4.14.186-build_QY-12.18",
        )
        val NORMAL_KEYS = listOf(
            "hide_sus_mounts_for_all_procs" to "0",
            "enable_avc_log_spoofing" to "0",
            "uname_value" to "",
        )
    }
}
