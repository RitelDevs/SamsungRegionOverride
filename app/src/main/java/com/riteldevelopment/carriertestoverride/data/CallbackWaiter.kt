package com.riteldevelopment.carriertestoverride.data

import kotlinx.coroutines.CancellableContinuation
import kotlinx.coroutines.suspendCancellableCoroutine
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/** One outstanding permission prompt. Shizuku can deliver its answer after the caller cancels. */
internal class CallbackWaiter<T> {
    private data class Request<T>(val code: Int, val continuation: CancellableContinuation<T>)

    private val sequence = AtomicInteger()
    private val pending = AtomicReference<Request<T>?>(null)

    suspend fun await(submit: (Int) -> Unit): T = suspendCancellableCoroutine { continuation ->
        val request = Request(sequence.incrementAndGet(), continuation)
        check(pending.compareAndSet(null, request)) { "A callback is already pending" }
        continuation.invokeOnCancellation { pending.compareAndSet(request, null) }
        try {
            if (continuation.isActive) submit(request.code)
        } catch (failure: Exception) {
            if (pending.compareAndSet(request, null)) continuation.resumeWithException(failure)
        }
    }

    fun resume(code: Int, value: T) {
        val request = pending.get() ?: return
        if (request.code == code && pending.compareAndSet(request, null)) request.continuation.resume(value)
    }

    fun fail(error: Throwable) {
        pending.getAndSet(null)?.continuation?.resumeWithException(error)
    }
}
