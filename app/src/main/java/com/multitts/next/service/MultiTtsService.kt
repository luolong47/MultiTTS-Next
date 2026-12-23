package com.multitts.next.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.media.AudioFormat
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.speech.tts.SynthesisCallback
import android.speech.tts.SynthesisRequest
import android.speech.tts.TextToSpeech
import android.speech.tts.TextToSpeechService
import android.util.Log
import androidx.core.content.ContextCompat
import com.multitts.next.MainActivity
import com.multitts.next.R
import com.multitts.next.data.storage.Setting
import com.multitts.next.data.storage.VoiceStore
import com.multitts.next.engine.PcmPipeline
import com.multitts.next.engine.DriverCancelToken
import com.multitts.next.engine.RoleRouter
import com.multitts.next.engine.RuntimeLog
import com.multitts.next.engine.TtsRuntimeHub
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import java.util.concurrent.CancellationException

/**
 * Android 系统级 TTS 引擎服务实现
 */
class MultiTtsService : TextToSpeechService() {
    private val synthesis = SystemSynthesisState()

    private val keepAliveLock = Any()
    private val wakeLock = SynthesisWakeLock("TTSService", keepAliveLock)
    private val handler = Handler(Looper.getMainLooper())
    private var idleNotification: Runnable? = null
    @Volatile
    private var destroyed = false
    private var isForeground = false
    private var disablingNotification = false

    private val closeKeepAlive = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action != ACTION_CLOSE_KEEPALIVE) return
            synchronized(keepAliveLock) {
                if (destroyed || disablingNotification) return
                disablingNotification = true
                removeKeepAliveNotification()
            }
            val pending = goAsync()
            CoroutineScope(Dispatchers.IO).launch {
                try {
                    VoiceStore.get(context).setSetting(Setting.notify, false)
                } catch (e: Exception) {
                    logKeepAliveError("TTSService", "保存通知保活开关失败", e)
                } finally {
                    synchronized(keepAliveLock) { disablingNotification = false }
                    pending.finish()
                }
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        TtsRuntimeHub.init(applicationContext)
        CoroutineScope(Dispatchers.IO).launch {
            runCatching { VoiceStore.get(applicationContext).snapshot() }
                .onFailure { RuntimeLog.failure("TTSService", "读取声库失败", it) }
        }
        ContextCompat.registerReceiver(this, closeKeepAlive, IntentFilter(ACTION_CLOSE_KEEPALIVE), ContextCompat.RECEIVER_NOT_EXPORTED)
        activeService = this
    }

    override fun onDestroy() {
        if (activeService === this) activeService = null
        unregisterReceiver(closeKeepAlive)
        synchronized(keepAliveLock) {
            destroyed = true
            synthesis.clearSessions()
            wakeLock.release()
            removeKeepAliveNotification()
        }
        onStop()
        super.onDestroy()
    }

    override fun onIsLanguageAvailable(lang: String?, country: String?, variant: String?): Int {
        return TtsLanguages.availability(availableLanguages(), lang, country, variant)
    }

    private fun availableLanguages(): List<TtsLanguages.Language> = runCatching {
        val runtime = if (Looper.myLooper() == Looper.getMainLooper()) {
            TtsRuntimeHub.currentRuntimeSnapshot()
        } else {
            TtsRuntimeHub.resolveRuntimeSnapshot()
        }
        TtsLanguages.catalog(runtime?.let(TtsRuntimeHub::availableLocaleTags).orEmpty())
    }.getOrDefault(emptyList())

    override fun onGetLanguage(): Array<String> = availableLanguages().firstOrNull()?.asArray()
        ?: arrayOf("", "", "")

    override fun onLoadLanguage(lang: String?, country: String?, variant: String?): Int {
        return onIsLanguageAvailable(lang, country, variant)
    }

    override fun onStop() {
        var dispatchCancellation: (() -> Unit)? = null
        synchronized(keepAliveLock) {
            synthesis.stop { dispatchCancellation = it }
        }
        dispatchCancellation?.invoke()
    }

    override fun onSynthesizeText(request: SynthesisRequest?, callback: SynthesisCallback?) {
        if (request == null || callback == null) return
        val token = DriverCancelToken()
        var cancelPrevious: (() -> Unit)? = null
        val session = synchronized(keepAliveLock) {
            if (destroyed) return
            cancelIdleNotification()
            wakeLock.cancelIdleRelease()
            synthesis.begin(request.callerUid, token) { cancelPrevious = it }
        }
        cancelPrevious?.invoke()
        val text = request.charSequenceText?.toString().orEmpty()
        val textLength = "字数=${text.length}"

        val speechRate = request.speechRate
        val rateOverride = speechRate.takeIf { it > 0 }?.let { it / 100f }
        val pitchOverride = request.pitch.takeIf { it > 0 }?.let { it / 100f }
        val output = SystemSynthesisOutput(callback) { !destroyed && !token.isCancelled }
        var completed = false
        var commitMemory: (() -> Unit)? = null

        fun writePcm(bytes: ByteArray): Boolean {
            val written = streamPcm(callback, bytes, token)
            if (!written) output.fail(TextToSpeech.ERROR_OUTPUT)
            return written
        }

        try {
            val runtime = TtsRuntimeHub.resolveRuntimeSnapshot()
            synchronized(keepAliveLock) {
                if (!destroyed && synthesis.current === token && !token.isCancelled) {
                    val settings = VoiceStore.get(applicationContext).state.value
                    if (settings?.wakeLockEnabled ?: runtime.wakeLockEnabled) wakeLock.renew(applicationContext)
                    if (!disablingNotification && (settings?.notifyKeepAlive ?: runtime.notifyKeepAlive)) {
                        showKeepAliveNotification(text)
                    }
                }
            }
            val requestLog = "本地优先=${runtime.localConfigPriority}，外部倍率=${rateOverride ?: "未传入"}，$textLength"
            RuntimeLog.append("INFO", "TTSService", requestLog)
            Log.i("TTSService", requestLog)
            val routed = TtsRuntimeHub.buildRoutedPlaybackPlan(
                runtime = runtime,
                rawText = text,
                explicitVoice = request.voiceName,
                session = session,
                speedOverride = rateOverride,
                pitchOverride = pitchOverride,
                checkCancelled = token::throwIfCancelled,
                onRoleDiscovery = VoiceStore.get(applicationContext).roleDiscovery::offer
            )
            val plan = routed.plan
            commitMemory = routed.commitMemory
            if (plan.chunks.isEmpty()) {
                if (output.start(TtsRuntimeHub.SILENT_SAMPLE_RATE)) {
                    completed = writePcm(TtsRuntimeHub.silentPcm16())
                }
                return
            }

            var sampleRate = 0
            for (chunk in plan.chunks) {
                val audio = TtsRuntimeHub.synthesizeChunk(chunk, token, "系统 TTS")
                val pcm = PcmPipeline.forPlayback(
                    cacheDir, audio, plan.silenceTrimEnabled, token,
                    targetRate = sampleRate, mono = true, trailingPauseMs = chunk.trailingPauseMs
                )
                token.throwIfCancelled()
                if (sampleRate == 0) {
                    sampleRate = pcm.sampleRate
                    if (!output.start(sampleRate)) return
                }
                if (!writePcm(pcm.bytes)) return
            }
            completed = true
        } catch (_: CancellationException) {
            // TextToSpeechService already stopped this callback.
        } catch (_: TtsRuntimeHub.NetworkUnavailableException) {
            output.fail(TextToSpeech.ERROR_NETWORK)
        } catch (e: TtsRuntimeHub.NoVoiceException) {
            RuntimeLog.failure("TTSService", "系统 TTS 合成失败", e, textLength)
            output.fail(TextToSpeech.ERROR_NOT_INSTALLED_YET)
        } catch (e: Exception) {
            if (!token.isCancelled) {
                RuntimeLog.failure("TTSService", "系统 TTS 合成失败", e, textLength)
                output.fail(TextToSpeech.ERROR_SYNTHESIS)
            }
        } finally {
            try {
                if (completed && synthesis.current === token && output.finish()) {
                    synchronized(keepAliveLock) {
                        if (!destroyed && synthesis.current === token) {
                            commitMemory?.let(token::commitIfActive)
                        }
                    }
                }
            } finally {
                synchronized(keepAliveLock) {
                    if (synthesis.finish(token) && !destroyed) {
                        wakeLock.releaseWhenIdle()
                        if (isForeground) idleKeepAliveNotification()
                    }
                }
            }
        }
    }

    private fun streamPcm(callback: SynthesisCallback, bytes: ByteArray, token: DriverCancelToken): Boolean {
        val frameSize = 2
        val bufferSize = callback.maxBufferSize / frameSize * frameSize
        check(bufferSize > 0) { "系统 TTS 缓冲区不足一帧" }
        var offset = 0
        while (offset < bytes.size) {
            token.throwIfCancelled()
            val length = minOf(bufferSize, bytes.size - offset)
            val result = callback.audioAvailable(bytes, offset, length)
            token.throwIfCancelled()
            if (result != TextToSpeech.SUCCESS) return false
            offset += length
        }
        return true
    }

    private fun showKeepAliveNotification(text: String?) {
        if (!canShowTtsNotifications(this)) {
            removeKeepAliveNotification()
            return
        }
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                getSystemService(NotificationManager::class.java).createNotificationChannel(
                    NotificationChannel(TTS_NOTIFICATION_CHANNEL_ID, "系统 TTS 朗读", NotificationManager.IMPORTANCE_LOW)
                )
            }
            val openApp = Intent(this, MainActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            }
            val pendingIntent = PendingIntent.getActivity(
                this,
                NOTIFICATION_ID,
                openApp,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            val summary = text?.lineSequence()?.firstOrNull { it.isNotBlank() }?.trim().orEmpty()
            val builder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                Notification.Builder(this, TTS_NOTIFICATION_CHANNEL_ID)
            } else {
                @Suppress("DEPRECATION")
                Notification.Builder(this).setPriority(Notification.PRIORITY_LOW)
            }
            builder
                .setSmallIcon(R.drawable.ic_launcher_fg)
                .setContentTitle(if (text != null) "正在合成朗读…" else "听书保活中 · 等待下一句")
                .setContentText(if (summary.length > 80) summary.take(80) + "…" else summary)
                .setContentIntent(pendingIntent)
                .setOnlyAlertOnce(true)
                .setOngoing(true)
            val close = PendingIntent.getBroadcast(
                this, NOTIFICATION_ID, Intent(ACTION_CLOSE_KEEPALIVE).setPackage(packageName),
                PendingIntent.FLAG_IMMUTABLE
            )
            builder.addAction(Notification.Action.Builder(null, "关闭保活", close).build())
            val notification = builder.build()

            if (isForeground) {
                getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, notification)
            } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK)
            } else {
                startForeground(NOTIFICATION_ID, notification)
            }
            isForeground = true
        } catch (e: Exception) {
            logKeepAliveError("TTSService", "启动通知保活失败", e)
        }
    }

    private fun idleKeepAliveNotification() {
        showKeepAliveNotification(null)
        val task = object : Runnable {
            override fun run() {
                synchronized(keepAliveLock) {
                    if (idleNotification === this && synthesis.current == null) removeKeepAliveNotification()
                }
            }
        }
        idleNotification = task
        handler.postDelayed(task, 12 * 60 * 1000L)
    }

    private fun cancelIdleNotification() {
        idleNotification?.let(handler::removeCallbacks)
        idleNotification = null
    }

    private fun removeKeepAliveNotification() {
        cancelIdleNotification()
        if (!isForeground) return
        try {
            stopForeground(STOP_FOREGROUND_REMOVE)
            isForeground = false
        } catch (e: Exception) {
            logKeepAliveError("TTSService", "撤下朗读通知失败", e)
        }
    }

    companion object {
        private const val NOTIFICATION_ID = 8775
        private const val ACTION_CLOSE_KEEPALIVE = "com.multitts.next.action.CLOSE_TTS_KEEPALIVE"

        @Volatile
        private var activeService: MultiTtsService? = null

        fun releaseWakeLock() {
            val service = activeService ?: return
            synchronized(service.keepAliveLock) { service.wakeLock.release() }
        }

        fun stopKeepAliveNotification() {
            val service = activeService ?: return
            synchronized(service.keepAliveLock) { service.removeKeepAliveNotification() }
        }
    }
}

// The service serializes mutations with keepAliveLock. Callback dispatch can run after releasing it.
internal class SystemSynthesisState {
    private val sessions = RoleRouter.Sessions<Int>()
    private var lastCallerUid: Int? = null

    @Volatile
    var current: DriverCancelToken? = null
        private set

    fun begin(callerUid: Int, token: DriverCancelToken, dispatch: (() -> Unit) -> Unit): RoleRouter.Session {
        current?.cancel(dispatch)
        current = token
        lastCallerUid = callerUid
        return sessions.forChannel(callerUid)
    }

    fun finish(token: DriverCancelToken): Boolean {
        if (current !== token) return false
        current = null
        return true
    }

    fun stop(dispatch: (() -> Unit) -> Unit) {
        // Android may stop the platform item just after the engine finishes synthesizing it.
        lastCallerUid?.let(sessions::reset)
        lastCallerUid = null
        current?.cancel(dispatch)
    }

    fun clearSessions() = sessions.clear()
}

// Only the synthesis thread calls these methods. Stop signals through isActive.
internal class SystemSynthesisOutput(
    private val callback: SynthesisCallback,
    private val isActive: () -> Boolean
) {
    private var startAttempted = false
    private var started = false
    private var terminated = false

    fun start(sampleRate: Int): Boolean {
        if (startAttempted || !isActive()) return false
        startAttempted = true
        started = callback.start(sampleRate, AudioFormat.ENCODING_PCM_16BIT, 1) == TextToSpeech.SUCCESS
        return started && isActive()
    }

    fun fail(errorCode: Int) {
        if (terminated || !isActive()) return
        // Android finalizes and dispatches errors only for started callbacks.
        if (!startAttempted && !start(TtsRuntimeHub.SILENT_SAMPLE_RATE)) return
        if (started && isActive()) {
            terminated = true
            callback.error(errorCode)
        }
    }

    fun finish(): Boolean {
        if (terminated || !started || !isActive()) return false
        terminated = true
        return callback.done() == TextToSpeech.SUCCESS
    }
}

internal fun logKeepAliveError(tag: String, message: String, error: Exception) {
    RuntimeLog.failure(tag, message, error)
}
