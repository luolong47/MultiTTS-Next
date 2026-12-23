package com.multitts.next.data

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import java.io.Closeable
import java.util.concurrent.atomic.AtomicReference
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

// Access job slots from the controller's UI dispatcher.
internal class StudioFileJobs(private val scope: CoroutineScope) {
    enum class Kind { EXTRACT, IMPORT, EXPORT }

    private val jobs = mutableMapOf<Kind, Job>()

    fun start(kind: Kind, finished: () -> Unit, work: suspend () -> Unit) {
        if (kind in jobs) return
        val job = scope.launch(start = CoroutineStart.LAZY) {
            val running = coroutineContext[Job]
            try {
                work()
            } finally {
                if (jobs[kind] === running) {
                    jobs.remove(kind)
                    finished()
                }
            }
        }
        jobs[kind] = job
        job.start()
    }

    fun cancelAll() {
        val pending = jobs.values.toList()
        jobs.clear()
        pending.forEach { it.cancel() }
    }
}

internal suspend fun <S : Closeable, T> useStudioFile(
    cancelOpen: () -> Unit, open: () -> S, work: suspend (S) -> T
): T = suspendCancellableCoroutine { continuation ->
    val active = AtomicReference<S?>()
    // A provider can block in open or read. Cancel and close independently of its worker.
    val io = CoroutineScope(Dispatchers.IO)
    val worker = io.launch(start = CoroutineStart.LAZY) {
        try {
            val stream = open()
            active.set(stream)
            val result = try {
                coroutineContext.ensureActive()
                work(stream)
            } finally {
                active.getAndSet(null)?.close()
            }
            continuation.resume(result)
        } catch (error: Exception) {
            if (continuation.isActive) continuation.resumeWithException(error)
        }
    }
    continuation.invokeOnCancellation {
        worker.cancel()
        io.launch { runCatching(cancelOpen) }
        io.launch { runCatching { active.getAndSet(null)?.close() } }
    }
    worker.start()
}
