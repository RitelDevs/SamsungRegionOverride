package com.riteldevelopment.carriertestoverride.data

import android.content.ComponentName
import android.content.ServiceConnection
import android.os.IBinder
import androidx.annotation.MainThread
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull

/** Shizuku 13.1.5 unbinds all connections for a service key. Only the last UI owner may unbind. */
internal class SharedLifetime(private val start: () -> Unit, private val stop: () -> Unit) {
    private var owners = 0

    @MainThread fun acquire() {
        if (owners == 0) start()
        owners++
    }

    @MainThread fun release() {
        check(owners > 0)
        if (--owners == 0) stop()
    }
}

/** Both Android and Shizuku deliver ServiceConnection callbacks on the UI thread. */
internal class ServiceBinding<T : Any>(
    private val bind: (ServiceConnection) -> Boolean,
    private val unbind: (ServiceConnection) -> Unit,
    private val asService: (IBinder) -> T?,
    private val failure: () -> Exception,
    private val timeoutMillis: Long = 15_000,
) {
    private data class Connected<T>(val binder: IBinder, val service: T)

    private val lock = Mutex()
    private var active: Attempt? = null
    @Volatile private var connected: Connected<T>? = null

    fun connectedService(): T? = connected?.takeIf { it.binder.isBinderAlive }?.service

    private inner class Attempt : ServiceConnection {
        val reply = CompletableDeferred<T>()

        override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
            if (active !== this) return
            val remote = service?.takeIf { it.isBinderAlive }?.let(asService)
            if (service == null || remote == null) {
                discard(this)
            } else {
                connected = Connected(service, remote)
                reply.complete(remote)
            }
        }

        override fun onServiceDisconnected(name: ComponentName?) = discard(this)
        override fun onBindingDied(name: ComponentName?) = discard(this)
        override fun onNullBinding(name: ComponentName?) = discard(this)
    }

    @MainThread suspend fun await(): T = lock.withLock {
        connectedService()?.let { return@withLock it }
        release()
        val attempt = Attempt()
        active = attempt
        try {
            if (!bind(attempt)) throw failure()
            withTimeoutOrNull(timeoutMillis) { attempt.reply.await() } ?: throw failure()
        } catch (error: Throwable) {
            discard(attempt)
            throw error
        }
    }

    @MainThread fun release() {
        active?.let(::discard)
    }

    private fun discard(attempt: Attempt) {
        if (active !== attempt) return
        active = null
        connected = null
        runCatching { unbind(attempt) }
        attempt.reply.completeExceptionally(failure())
    }
}
