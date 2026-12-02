package com.riteldevelopment.carriertestoverride.data

import android.content.ServiceConnection
import android.os.IBinder
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import java.lang.reflect.Proxy

class ServiceBindingTest {
    private class Fixture(timeout: Long = 2_000) {
        val binds = mutableListOf<ServiceConnection>()
        val unbinds = mutableListOf<ServiceConnection>()
        val binding = ServiceBinding(
            bind = { binds.add(it) },
            unbind = { unbinds.add(it) },
            asService = { it },
            failure = { IllegalStateException("bind failed") },
            timeoutMillis = timeout,
        )
        fun binder(): IBinder = Proxy.newProxyInstance(
            IBinder::class.java.classLoader, arrayOf(IBinder::class.java)
        ) { _, method, _ -> method.name == "isBinderAlive" } as IBinder
    }

    @Test(timeout = 5_000) fun timeoutUnbindsAndLateCallbacksCannotReplaceRetry() = runBlocking {
        val f = Fixture(100)
        assertEquals("bind failed", runCatching { f.binding.await() }.exceptionOrNull()?.message)
        val old = f.binds.single()
        assertSame(old, f.unbinds.single())
        val new = async(start = CoroutineStart.UNDISPATCHED) { f.binding.await() }
        old.onServiceConnected(null, f.binder())
        old.onServiceDisconnected(null)
        assertNull(f.binding.connectedService())
        val binder = f.binder()
        f.binds.last().onServiceConnected(null, binder)
        assertSame(binder, new.await())
        assertSame(binder, f.binding.await())
        assertEquals(2, f.binds.size)
    }

    @Test(timeout = 5_000) fun cancellationNullAndDeadBindingsReleaseEachRegistration() = runBlocking {
        val f = Fixture()
        val cancelled = async(start = CoroutineStart.UNDISPATCHED) { f.binding.await() }
        cancelled.cancelAndJoin()
        val failed = async(start = CoroutineStart.UNDISPATCHED) { runCatching { f.binding.await() } }
        f.binds.last().onNullBinding(null)
        assertTrue(failed.await().isFailure)
        val first = async(start = CoroutineStart.UNDISPATCHED) { f.binding.await() }
        val binder = f.binder()
        f.binds.last().onServiceConnected(null, binder)
        assertSame(binder, first.await())
        f.binds.last().onBindingDied(null)
        assertNull(f.binding.connectedService())
        assertEquals(f.binds, f.unbinds)
    }

    @Test fun oldOwnerReleasingDoesNotRemoveNewOwnersConnection() {
        var starts = 0
        var stops = 0
        val owners = SharedLifetime({ starts++ }, { stops++ })
        owners.acquire()
        owners.acquire()
        owners.release()
        assertEquals(1, starts)
        assertEquals(0, stops)
        owners.release()
        assertEquals(1, stops)
        owners.acquire()
        assertEquals(2, starts)
    }
}
