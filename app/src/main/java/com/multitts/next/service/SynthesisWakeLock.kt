package com.multitts.next.service

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.PowerManager

// Calls and timer callbacks use the owning service's lifecycle monitor.
internal class SynthesisWakeLock(private val tag: String, private val monitor: Any) {
    private val handler = Handler(Looper.getMainLooper())
    private var lock: PowerManager.WakeLock? = null
    private var idleRelease: Runnable? = null

    fun renew(context: Context) {
        cancelIdleRelease()
        try {
            val wakeLock = lock ?: context.getSystemService(PowerManager::class.java)
                .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "MultiTtsNext:$tag")
                .apply { setReferenceCounted(false) }
                .also { lock = it }
            wakeLock.acquire(20 * 60 * 1000L)
        } catch (e: Exception) {
            logKeepAliveError(tag, "获取 WakeLock 失败", e)
        }
    }

    fun releaseWhenIdle() {
        cancelIdleRelease()
        if (lock?.isHeld != true) return
        val task = object : Runnable {
            override fun run() {
                synchronized(monitor) {
                    if (idleRelease === this) release()
                }
            }
        }
        idleRelease = task
        handler.postDelayed(task, 105_000L)
    }

    fun cancelIdleRelease() {
        idleRelease?.let(handler::removeCallbacks)
        idleRelease = null
    }

    fun release() {
        cancelIdleRelease()
        try {
            lock?.let { if (it.isHeld) it.release() }
        } catch (e: Exception) {
            logKeepAliveError(tag, "释放 WakeLock 失败", e)
        }
    }
}
