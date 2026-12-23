package com.multitts.next.engine

import java.io.FilterInputStream
import java.net.Socket
import java.net.SocketTimeoutException
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ExecutionException
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

internal class OnlineDeadline(
    timeoutMs: Int,
    private val token: DriverCancelToken,
    private val message: String,
    private val nanoTime: () -> Long = System::nanoTime
) {
    private val deadline = nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMs.toLong())

    private fun remainingNanos(): Long {
        token.throwIfCancelled()
        return (deadline - nanoTime()).takeIf { it > 0 } ?: throw SocketTimeoutException(message)
    }

    fun remainingMillis(): Int =
        TimeUnit.NANOSECONDS.toMillis(remainingNanos()).coerceAtLeast(1).toInt()

    fun inputOf(socket: Socket) = object : FilterInputStream(socket.getInputStream()) {
        override fun read(): Int {
            socket.soTimeout = remainingMillis()
            return super.read()
        }

        override fun read(bytes: ByteArray, offset: Int, count: Int): Int {
            socket.soTimeout = remainingMillis()
            return super.read(bytes, offset, count)
        }
    }

    fun <T> await(result: CompletableFuture<T>): T {
        return try {
            result.get(remainingNanos(), TimeUnit.NANOSECONDS).also { remainingNanos() }
        } catch (_: TimeoutException) {
            token.throwIfCancelled()
            throw SocketTimeoutException(message)
        } catch (e: ExecutionException) {
            throw e.cause ?: e
        }
    }

    fun <T> closeOnStop(close: () -> Unit, block: () -> T): T {
        val timer = scheduler.schedule({ runCatching(close) }, remainingNanos(), TimeUnit.NANOSECONDS)
        try {
            token.onCancel(close).use {
                return block().also { remainingNanos() }
            }
        } catch (e: Exception) {
            remainingNanos()
            throw e
        } finally {
            timer.cancel(false)
        }
    }

    private companion object {
        val scheduler = ScheduledThreadPoolExecutor(1) { task ->
            Thread(task, "online-deadline").apply { isDaemon = true }
        }.apply { removeOnCancelPolicy = true }
    }
}
