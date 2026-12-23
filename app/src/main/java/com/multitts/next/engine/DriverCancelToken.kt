package com.multitts.next.engine

import java.util.concurrent.CancellationException

class DriverCancelToken {
    private val lock = Any()
    private val callbacks = mutableSetOf<() -> Unit>()

    @Volatile
    var isCancelled: Boolean = false
        private set

    fun throwIfCancelled() {
        if (isCancelled) throw CancellationException("合成已取消")
    }

    internal fun commitIfActive(commit: () -> Unit) = synchronized(lock) {
        if (!isCancelled) commit()
    }

    fun onCancel(callback: () -> Unit): AutoCloseable {
        val entry = { callback() }
        val registered = synchronized(lock) {
            if (isCancelled) false else callbacks.add(entry)
        }
        if (!registered) runCatching(entry)
        return AutoCloseable { synchronized(lock) { callbacks.remove(entry) } }
    }

    fun cancel(dispatch: (() -> Unit) -> Unit = { it() }) {
        val pending = synchronized(lock) {
            if (isCancelled) return
            isCancelled = true
            callbacks.toList().also { callbacks.clear() }
        }
        if (pending.isNotEmpty()) dispatch { pending.forEach { runCatching(it) } }
    }
}
