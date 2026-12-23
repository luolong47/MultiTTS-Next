package com.multitts.next.data

import com.multitts.next.data.StudioFileJobs.Kind
import java.io.InputStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class StudioFileJobsTest {
    @Test
    fun closingCancelsBlockedReadAndReturnsControlBeforeItCompletes() = runBlocking {
        val reading = CountDownLatch(1)
        val closed = CountDownLatch(1)
        val cancelledOpen = CountDownLatch(1)
        val stream = object : InputStream() {
            override fun read(): Int {
                reading.countDown()
                check(closed.await(5, TimeUnit.SECONDS))
                return -1
            }

            override fun close() = closed.countDown()
        }
        val caller = launch { useStudioFile(cancelledOpen::countDown, { stream }) { it.read() } }
        withContext(Dispatchers.IO) { assertTrue(reading.await(5, TimeUnit.SECONDS)) }
        withTimeout(5_000) { caller.cancelAndJoin() }
        withContext(Dispatchers.IO) {
            assertTrue(closed.await(5, TimeUnit.SECONDS))
            assertTrue(cancelledOpen.await(5, TimeUnit.SECONDS))
        }
    }

    @Test
    fun duplicateExportDoesNotStartAndLeavingCancelsEveryFileJob() = runBlocking {
        val jobs = StudioFileJobs(this)
        val pending = CompletableDeferred<Unit>()
        val started = mutableListOf<Kind>()
        val stopped = mutableListOf<Kind>()
        fun start(kind: Kind) = jobs.start(kind, finished = {}) {
            started += kind
            try { pending.await() } finally { stopped += kind }
        }
        Kind.entries.forEach(::start)
        start(Kind.EXPORT)
        yield()
        assertEquals(Kind.entries, started)
        jobs.cancelAll()
        yield()
        assertEquals(Kind.entries, stopped)
        jobs.start(Kind.EXPORT, finished = {}) { started += Kind.EXPORT }
        yield()
        assertEquals(Kind.EXPORT, started.last())
        assertEquals(4, started.size)
    }
}
