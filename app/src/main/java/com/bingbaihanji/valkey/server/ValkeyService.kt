package com.bingbaihanji.valkey.server

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.wifi.WifiManager
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import com.bingbaihanji.valkey.MainActivity
import com.bingbaihanji.valkey.R
import com.bingbaihanji.valkey.ValkeyApplication
import com.bingbaihanji.valkey.container.AppContainer
import com.bingbaihanji.valkey.data.settings.ServerConfig
import com.bingbaihanji.valkey.util.NetworkUtils
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

class ValkeyService : Service() {

    private val container: AppContainer
        get() = (application as ValkeyApplication).container
    private val manager: ValkeyServerManager
        get() = container.serverManager
    private val settings
        get() = container.settings

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var stateJob: Job? = null
    private var configJob: Job? = null

    private var currentConfig = ServerConfig()
    private var keepCpuAwake = true
    private var foregroundStarted = false

    private var wakeLock: PowerManager.WakeLock? = null
    private var wifiLock: WifiManager.WifiLock? = null

    override fun onCreate() {
        super.onCreate()
        ValkeyNotifications.createChannel(this)

        configJob = scope.launch {
            settings.configFlow.collectLatest { currentConfig = it }
        }
        stateJob = scope.launch {
            manager.state.collectLatest { state ->
                updateNotification(state)
                if (state.phase == ServerPhase.RUNNING) {
                    keepCpuAwake = settings.current().keepCpuAwake
                    acquireLocks()
                } else {
                    releaseLocks()
                }
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        startForegroundNow(buildNotification(manager.state.value))

        when (intent?.action) {
            ACTION_START -> scope.launch(Dispatchers.IO) {
                settings.setWantRunning(true)
                manager.start()
            }

            ACTION_STOP -> scope.launch(Dispatchers.IO) {
                settings.setWantRunning(false)
                manager.stop()
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
            }

            ACTION_RESTART -> scope.launch(Dispatchers.IO) {
                settings.setWantRunning(true)
                manager.restart()
            }

            else -> scope.launch(Dispatchers.IO) {
                if (settings.isWantRunning()) {
                    manager.start()
                } else {
                    stopForeground(STOP_FOREGROUND_REMOVE)
                    stopSelf()
                }
            }
        }
        return START_STICKY
    }

    override fun onDestroy() {
        stateJob?.cancel()
        configJob?.cancel()
        releaseLocks()
        scope.cancel()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun startForegroundNow(notification: Notification) {
        if (Build.VERSION.SDK_INT >= 34) {
            ServiceCompat.startForeground(
                this,
                ValkeyNotifications.NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE,
            )
        } else {
            startForeground(ValkeyNotifications.NOTIFICATION_ID, notification)
        }
        foregroundStarted = true
    }

    private fun updateNotification(state: ServerState) {
        if (!foregroundStarted) return
        val notificationManager = getSystemService(NotificationManager::class.java)
        notificationManager.notify(
            ValkeyNotifications.NOTIFICATION_ID,
            buildNotification(state),
        )
    }

    private fun buildNotification(state: ServerState): Notification {
        val effectiveConfig = state.appliedConfig ?: currentConfig
        val allowLan = effectiveConfig.allowLan
        val address = if (allowLan) NetworkUtils.primaryAddress() else "127.0.0.1"
        val port = effectiveConfig.port
        val title = when (state.phase) {
            ServerPhase.STOPPED -> "Valkey 已停止"
            ServerPhase.STARTING -> "Valkey 正在启动"
            ServerPhase.RUNNING -> "Valkey 运行中 · $address:$port"
            ServerPhase.STOPPING -> "Valkey 正在停止"
            ServerPhase.RESTARTING -> "Valkey 正在重启"
            ServerPhase.ERROR -> "Valkey 服务异常"
        }
        val text = state.errorMessage ?: when (state.phase) {
            ServerPhase.RUNNING ->
                if (allowLan) "局域网设备可连接，点击打开 App" else "仅本机可连接，点击打开 App"
            ServerPhase.ERROR -> "点击查看日志"
            else -> "正在处理…"
        }

        return NotificationCompat.Builder(this, ValkeyNotifications.CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_valkey_notification)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(openAppPendingIntent())
            .addAction(0, "停止", stopPendingIntent())
            .build()
    }

    private fun openAppPendingIntent(): PendingIntent {
        val intent = Intent(this, MainActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP)
        }
        return PendingIntent.getActivity(
            this,
            0,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }

    private fun stopPendingIntent(): PendingIntent {
        val intent = Intent(this, ValkeyService::class.java).setAction(ACTION_STOP)
        return PendingIntent.getService(
            this,
            1,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }

    private fun acquireLocks() {
        if (keepCpuAwake) {
            if (wakeLock == null) {
                val powerManager = getSystemService(PowerManager::class.java)
                wakeLock = powerManager
                    .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "Valkey::ServerWakeLock")
                    .apply {
                        setReferenceCounted(false)
                        acquire()
                    }
            }
        } else {
            releaseWakeLock()
        }

        if (wifiLock == null) {
            val wifiManager = getSystemService(WifiManager::class.java)
            wifiLock = wifiManager
                .createWifiLock(WifiManager.WIFI_MODE_FULL_LOW_LATENCY, "Valkey::WifiLock")
                .apply {
                    setReferenceCounted(false)
                    acquire()
                }
        }
    }

    private fun releaseLocks() {
        releaseWakeLock()
        wifiLock?.let { lock ->
            if (lock.isHeld) lock.release()
        }
        wifiLock = null
    }

    private fun releaseWakeLock() {
        wakeLock?.let { lock ->
            if (lock.isHeld) lock.release()
        }
        wakeLock = null
    }

    companion object {
        const val ACTION_START = "com.bingbaihanji.valkey.action.START_SERVER"
        const val ACTION_STOP = "com.bingbaihanji.valkey.action.STOP_SERVER"
        const val ACTION_RESTART = "com.bingbaihanji.valkey.action.RESTART_SERVER"
    }
}

object ValkeyNotifications {
    const val CHANNEL_ID = "valkey_server"
    const val NOTIFICATION_ID = 1001

    fun createChannel(context: Context) {
        val manager = context.getSystemService(NotificationManager::class.java)
        val channel = NotificationChannel(
            CHANNEL_ID,
            context.getString(R.string.notification_channel_name),
            NotificationManager.IMPORTANCE_LOW,
        ).apply {
            description = context.getString(R.string.notification_channel_description)
            setShowBadge(false)
        }
        manager.createNotificationChannel(channel)
    }
}
