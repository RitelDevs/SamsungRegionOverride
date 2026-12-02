package com.riteldevelopment.carriertestoverride.data

import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ConcurrentLinkedQueue
import kotlin.concurrent.thread

class CallbackWaiterTest {
    @Test(timeout = 5_000) fun competingCallbacksResumeOnlyOnce() = runBlocking {
        val waiter = CallbackWaiter<Int>()
        var code = -1
        val result = async(start = CoroutineStart.UNDISPATCHED) { waiter.await { code = it } }
        val start = CountDownLatch(1)
        val errors = ConcurrentLinkedQueue<Throwable>()
        val workers = (0 until 16).map { value ->
            thread {
                start.await()
                try { waiter.resume(code, value) } catch (failure: Throwable) { errors.add(failure) }
            }
        }
        start.countDown()
        workers.forEach { it.join() }
        assertTrue(result.await() in 0 until 16)
        assertTrue(errors.isEmpty())
    }

    @Test(timeout = 5_000) fun cancelledPromptCannotAnswerNewRequest() = runBlocking {
        val waiter = CallbackWaiter<Boolean>()
        var oldCode = -1
        var newCode = -1
        val first = async(start = CoroutineStart.UNDISPATCHED) { waiter.await { oldCode = it } }
        first.cancelAndJoin()
        val next = async(start = CoroutineStart.UNDISPATCHED) { waiter.await { newCode = it } }
        assertNotEquals(oldCode, newCode)
        waiter.resume(oldCode, false)
        waiter.resume(newCode, true)
        assertTrue(next.await())
    }

    @Test(timeout = 5_000) fun disconnectAndSubmissionFailureAllowRetry() = runBlocking {
        val waiter = CallbackWaiter<Int>()
        val failed = async(start = CoroutineStart.UNDISPATCHED) { runCatching { waiter.await {} } }
        waiter.fail(IllegalStateException("disconnected"))
        assertEquals("disconnected", failed.await().exceptionOrNull()?.message)
        assertEquals("submission", runCatching { waiter.await { error("submission") } }.exceptionOrNull()?.message)
        assertEquals(7, waiter.await { waiter.resume(it, 7) })
    }
}
