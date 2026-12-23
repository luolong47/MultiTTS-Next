package com.multitts.next.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.content.ContextCompat
import com.multitts.next.MainActivity
import com.multitts.next.R
import com.multitts.next.data.storage.VoiceStore
import com.multitts.next.engine.TtsRuntimeHub
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/**
 * 独立承载 HTTP 转发服务的保活 ForegroundService，不随主界面销毁而停止。
 */
class ForwardForegroundService : Service() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var restoreJob: Job? = null
    private var startupJob: Job? = null
    private var generation: Long? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        TtsRuntimeHub.init(applicationContext)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        restoreJob?.cancel()
        when (intent?.action) {
            ACTION_STOP -> {
                ForwardHttpServer.stop()
                stopForegroundCompat()
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_START -> {
                val token = intent.getLongExtra(EXTRA_GENERATION, 0L)
                if (ForwardHttpServer.stateFlow.value.generation != token ||
                    ForwardHttpServer.stateFlow.value.let { !it.starting && !it.running }
                ) {
                    stopSelf(startId)
                    return START_NOT_STICKY
                }
                if (!promoteForegroundOrFail(token, startId)) return START_NOT_STICKY
                startServer(token, startId)
                return START_STICKY
            }
            null -> {
                val token = ForwardHttpServer.beginStart(DEFAULT_PORT)
                generation = token
                if (!promoteForegroundOrFail(token, startId)) return START_NOT_STICKY
                restoreJob = serviceScope.launch {
                    val shouldRun = runCatching { VoiceStore.get(applicationContext).snapshot().settings.autoStartForward }
                        .getOrDefault(false)
                    if (shouldRun) {
                        startServer(token, startId)
                    } else {
                        ForwardHttpServer.stop(token)
                        stopForegroundCompat()
                        stopSelf(startId)
                    }
                }
                return START_STICKY
            }
            else -> return START_NOT_STICKY
        }
    }

    override fun onDestroy() {
        serviceScope.cancel()
        generation?.let { ForwardHttpServer.stop(it) }
        stopForegroundCompat()
        super.onDestroy()
    }

    private fun startServer(token: Long, startId: Int) {
        generation = token
        startupJob?.cancel()
        ForwardHttpServer.start(applicationContext, DEFAULT_PORT, token)
        startupJob = serviceScope.launch {
            val stopped = ForwardHttpServer.stateFlow.first {
                it.generation > token || it.generation == token && !it.starting && !it.running
            }
            if (stopped.generation == token && stopped.lastError != null && stopSelfResult(startId)) {
                stopForegroundCompat()
            }
        }
    }

    private fun promoteForegroundOrFail(token: Long, startId: Int): Boolean {
        return try {
            val nm = getSystemService(NotificationManager::class.java)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && nm != null) {
                val ch = NotificationChannel(
                    CHANNEL_ID,
                    "HTTP 转发服务",
                    NotificationManager.IMPORTANCE_LOW
                ).apply {
                    description = "保持 127.0.0.1:8774 HTTP TTS 转发在后台运行"
                }
                nm.createNotificationChannel(ch)
            }

            val openIntent = Intent(this, MainActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            }
            val pi = PendingIntent.getActivity(
                this,
                0,
                openIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )

            val builder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                Notification.Builder(this, CHANNEL_ID)
            } else {
                @Suppress("DEPRECATION")
                Notification.Builder(this)
            }
            val notification = builder
                .setSmallIcon(R.drawable.ic_launcher_fg)
                .setContentTitle("MultiTTS Next HTTP 转发运行中")
                .setContentText("监听 127.0.0.1:$DEFAULT_PORT")
                .setContentIntent(pi)
                .setOngoing(true)
                .build()

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK)
            } else {
                startForeground(NOTIFICATION_ID, notification)
            }
            true
        } catch (e: Exception) {
            ForwardHttpServer.reportStartupFailure(
                token, "HTTP 转发启动失败", e
            )
            stopSelf(startId)
            false
        }
    }

    private fun stopForegroundCompat() {
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                stopForeground(STOP_FOREGROUND_REMOVE)
            } else {
                @Suppress("DEPRECATION")
                stopForeground(true)
            }
        }
    }

    companion object {
        private const val CHANNEL_ID = "multitts_forward_channel"
        private const val NOTIFICATION_ID = 8774
        private const val DEFAULT_PORT = 8774
        private const val ACTION_START = "com.multitts.next.action.START_FORWARD"
        private const val ACTION_STOP = "com.multitts.next.action.STOP_FORWARD"
        private const val EXTRA_GENERATION = "forwardGeneration"

        fun start(context: Context): Long {
            val appCtx = context.applicationContext
            val token = ForwardHttpServer.beginStart(DEFAULT_PORT)
            val intent = Intent(appCtx, ForwardForegroundService::class.java).setAction(ACTION_START)
                .putExtra(EXTRA_GENERATION, token)
            try {
                ContextCompat.startForegroundService(appCtx, intent)
            } catch (e: Exception) {
                ForwardHttpServer.reportStartupFailure(
                    token, "HTTP 转发前台服务启动失败", e
                )
            }
            return token
        }

        fun stop(context: Context) {
            val appCtx = context.applicationContext
            ForwardHttpServer.stop()
            val intent = Intent(appCtx, ForwardForegroundService::class.java).setAction(ACTION_STOP)
            runCatching { appCtx.stopService(intent) }
        }
    }
}
