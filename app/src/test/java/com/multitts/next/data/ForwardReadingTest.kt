package com.multitts.next.data

import com.multitts.next.service.ForwardServerState
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ForwardReadingTest {
    @Test
    fun runningServerStillPersistsTheSetting() = runBlocking {
        val states = MutableStateFlow(ForwardServerState(running = true, generation = 3))
        val persisted = mutableListOf<Long>()
        assertTrue(ensureForwardRunning(states, { error("already running") }, { persisted += it }, { error("timed out") }))
        assertEquals(listOf(3L), persisted)
    }

    @Test
    fun checksLatestGenerationAfterPersistence() = runBlocking {
        for (afterWrite in listOf(ForwardServerState(generation = 3), ForwardServerState(running = true, generation = 4))) {
            val states = MutableStateFlow(ForwardServerState())
            val result = ensureForwardRunning(
                states = states,
                start = {
                    states.value = ForwardServerState(starting = true, generation = 3)
                    launch { states.value = ForwardServerState(running = true, generation = 3) }
                    3L
                },
                persist = { generation ->
                    assertEquals(3L, generation)
                    states.value = afterWrite
                },
                onTimeout = { error("timed out") }
            )
            assertFalse(result)
        }
    }

    @Test
    fun callerCancellationDoesNotInterruptPersistence() = runBlocking {
        val states = MutableStateFlow(ForwardServerState(running = true, generation = 3))
        val writing = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val persisted = CompletableDeferred<Long>()
        val caller = launch {
            ensureForwardRunning(states, { error("already running") }, { generation ->
                writing.complete(Unit)
                release.await()
                persisted.complete(generation)
            }, { error("timed out") })
        }
        writing.await()
        caller.cancel()
        release.complete(Unit)
        caller.join()
        assertTrue(persisted.isCompleted)
        assertEquals(3L, persisted.await())
    }
}
